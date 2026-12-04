# Workflow chains: saved steps and the chain runner

Current truth for saving a set-up acquisition as a step and running saved steps in order. Read
before changing `controller/chain/`, `ui/chain/`, the save-only paths in
`BoundedAcquisitionWorkflow` and `AcquisitionManager`, or the step file format. The design for
what comes next (triggers, scripts, annotation-driven follow-up acquisitions) is in
`claude-reports/design/2026-12-04_workflow-chains-triggers-and-scripts.md`.

## What a step is

`controller/chain/WorkflowStep` (record) is one fully set-up acquisition that can be sent again
with no dialogs:

| Field | Meaning |
|---|---|
| `workflow` | `existing_image` or `bounded` |
| `name` | `<sample> - <scan type> - <region>`, shown in the chain window |
| `command` | the ACQUIRE message exactly as sent (hint, autofocus tiles, survey and background flags applied), without the end marker |
| `projectsFolder`, `sample`, `scanType`, `region` | the `--projects`, `--sample`, `--scan-type`, `--region` it was set up in |
| `tileConfiguration` | the region's `TileConfiguration.txt` (stage um) |
| `acquisitionInfo` | the scan type's `acquisition_info.txt`, or null (Bounded writes none) |
| `microscopeConfig`, `modality`, `objective`, `detector`, `pixelSizeUm` | the hardware it was set up for |
| `backgroundFolder` | the background folder the command uses, or null |
| `recordedAt` | ISO-8601 |

`WorkflowStep.record(...)` builds it from the region's files at the point where the command is
final, and `writeToWorkflowsFolder()` writes it to
**`<projects folder>/<sample>/workflows/<scan type>_<region>.json`** (one folder per sample, which
is also the QuPath project folder).

### Where steps are saved

- **Acquire from Existing Image**, **Align and Save Workflow...**: the whole Existing Image path
  runs (alignment, refinement, tiling, checks). `AcquisitionManager` records the step for each
  region right after the command is built and, with `WorkflowState.saveWorkflowOnly`, returns
  before sending ACQUIRE. Not offered in a multi-slide set-up pass.
- **Bounded Acquisition**, **Save Workflow**: `BoundedAcquisitionWorkflow` records the step and
  ends the run with `CancellationException(WORKFLOW_SAVED)`, so no monitor or stitching runs.
- Every real acquisition also records its step, so any finished run can be replayed.

In a save-only run nothing reports an acquisition: the progress toast reads *Saving workflow step
N of M*, the end shows *Workflow Saved* (no `ACQUISITION_COMPLETE` notification), and
`ModalityUi.confirmBeforeAcquiring(modality, savingWorkflow=true)` lets a modality word its last
check for the later run (LC-PolScope: *Before this workflow runs: ...*, button **Save
workflow**). `WorkflowChainWindow.stepSaved(path)` lists each saved file in the **Workflow Steps
Saved** window, which offers **Add to Workflow Chain**.

## File format

A step file and a chain file are the same format: a Flamingo_Control pipeline, `format_version`
`1.1`, `written_by.format_name` `qpsc_workflow_chain`. Each step is a node with
`node_type: "WORKFLOW"`, inputs `trigger` / `position` / `z_range`, outputs `volume` /
`file_path` / `completed`, Flamingo's own config keys written with neutral values, and QPSC's
record under `config.qpsc`. A chain connects each node's `completed` to the next node's `trigger`;
`readPipeline` follows those connections (file order when there are none) and skips nodes that
are not QPSC WORKFLOW nodes. A chain file holds full copies of its steps, so it does not depend
on the step files.

## Running a chain

`ui/chain/WorkflowChainWindow` (Extensions > QuPath SCope > Acquisition controls > Workflow
Chain...) lists steps (add, drop files, Up/Down, save/load a chain; the file choosers open in the
open project's `workflows` folder). `controller/chain/WorkflowChainRunner`:

1. **Check, then send nothing on any problem** (`check`): server connected; command and tiles
   present; same microscope config file; the mounted objective and camera
   (`MountedHardware.detect`) equal the step's; the background folder and sample folder exist.
2. For each step, on the run thread: `prepareFolder` creates the **next free scan-type folder**
   for the sample (`nextScanType`: highest `<base>_<n>` on disk + 1), writes the saved
   `TileConfiguration.txt` and `acquisition_info.txt`, and the command is sent with only
   `--scan-type` rewritten (`commandForScanType`). Waits for the server to be idle, then
   `startAcquisition` + `monitorAcquisition`, answering manual focus, hardware error and
   saturation prompts on the FX thread. Live is stopped and the stage locked for the whole chain.
3. A step that does not complete stops the chain; later steps are not run.
4. **Stitching:** each completed step is stitched on a single background thread, in step order,
   while the next step acquires: `ChainStitcher` calls the acquisition's own
   `StitchingHelper.performRegionStitching` (channel folders merged into one multichannel image,
   the modality's derived outputs such as LC-PolScope retardance/orientation as images of their
   own, PPM angles from the command's `--angles`/`--exposures`). After a successful stitch,
   `TileCleanupHelper.performCleanup` applies the tile handling preference to the scan-type
   folder; a step that does not stitch keeps its tiles. The chain reports finished only when every
   stitch has ended. Stop cancels the running acquisition, not the stitches of finished steps.
5. **Progress:** the window shows a whole-chain bar, the running step's tiles with time left, and
   each step's acquire and stitch state. With the Live Viewer's **Show Tiles** ticked, the newest
   tile is shown during each step.

### Not repeated from the original run

A step does not save what the original stitch knew beyond the folder: a replayed Existing Image
image is **not linked to the image it was planned on** (no parent entry, offsets, flips,
`base_image`), no stage-bounds alignment is registered for a replayed region, and stitching uses
the default `StitchingOptions`. The stage-frame watchdog is not armed during a replayed step, and
the background's age is not compared with the LC calibration. Tracked in
`claude-reports/TODO_LIST.md` (workflow chaining).

## Invariants

- A replay never overwrites an earlier run: every run of a step gets a new scan-type folder.
- Nothing is sent unless every step passes `check`.
- Only `--scan-type` differs between the saved command and the sent one.
- Stitching of a replay goes through the acquisition's stitcher, never a copy of it (a
  Re-stitch-based copy imported every LC-PolScope state separately, 2026-12-03).
- Save-only runs must not say they acquired anything.

## Tests

`WorkflowStepTest` (format round trip, scan-type rewrite, next free folder, workflows folder and
file names), `ChainStitcherTest` (angles from the command). End-to-end on the demo microscope:
Bounded 2-step chain (both stitched, distinct names), an LC-PolScope step (one merged state image
plus retardance, orientation, orientation_color), tile handling Delete, Show Tiles.
