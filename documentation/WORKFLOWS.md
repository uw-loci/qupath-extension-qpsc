# QPSC Data Collection Workflows

QPSC connects QuPath to your microscope via Pycro-Manager and Micro-Manager. You draw annotations or define coordinates in QuPath, and QPSC moves the stage, captures tiles, stitches them, and imports the result back into your project -- all without leaving QuPath. This page helps you choose the right workflow and understand how the tools fit together. For installation instructions, see the [main README](../README.md).

![QPSC in use: the Acquisition Wizard, acquisition workflow progress, the Live Viewer, and the Stage Map open together over a whole-slide image in QuPath](images/Docs_WorkflowOverview_Desktop.png)

> **First time with brightfield / PPM?** See the **[Brightfield Quick Start](QUICKSTART-BF.md)** to get your first image in 15 minutes.
>
> **First time with laser scanning / SHG?** See the **[Laser Scanning Quick Start](QUICKSTART-LSM.md)** for multiphoton-specific setup.

---

## Quick Reference

| I want to... | Workflow | Menu Path |
|--------------|----------|-----------|
| Scan a rectangular region by stage coordinates | [Bounded Acquisition](#workflow-1-bounded-acquisition) | Extensions -> QP Scope -> Acquisition controls -> Bounded Acquisition |
| Acquire high-res images of annotated regions on an overview slide | [Acquire from Existing Image](#workflow-2-acquire-from-existing-image) | Extensions -> QP Scope -> Acquisition controls -> Acquire from Existing Image |
| Acquire multi-channel widefield immunofluorescence (IF, BF+IF, or LC-PolScope) | [Multi-Channel Acquisition](#multi-channel-acquisition-widefield-if-bfif) | Same menu entries as Bounded / Existing Image (under Acquisition controls) |
| Calibrate the coordinate link between a scanner image and the microscope | [Microscope Alignment](#workflow-3-microscope-alignment) | Extensions -> QP Scope -> Utilities -> Microscope Alignment |
| Get guided help through the full setup-to-acquisition process | [Acquisition Wizard](#acquisition-wizard) | Extensions -> QP Scope -> Acquisition Wizard... |

> **Multi-channel note:** Widefield immunofluorescence, combined Brightfield + IF, and LC-PolScope are **not** separate menu items. They dispatch through the regular Bounded Acquisition and Acquire from Existing Image workflows whenever the selected acquisition profile's modality declares a `channels:` library in YAML. See [Multi-Channel Acquisition](#multi-channel-acquisition-widefield-if-bfif) below for what the picker looks like and how files land on disk.

---

## Before You Begin

### Platform Requirements

QPSC requires **Windows 10+** for microscope control. Most microscope hardware drivers (stages, cameras, rotation stages) are Windows-only, and Micro-Manager's device adapter ecosystem is most complete on Windows. Development and testing are done on Windows; Linux and macOS are not supported for acquisition.

### Startup Order (Every Session)

The three components must be started in this order:

| Step | Application | What to Do |
|------|-------------|------------|
| 1 | **Micro-Manager** | Launch and load your hardware configuration. Verify the camera and stage respond. |
| 2 | **Python Server** | Run `start_server.bat` (or `python -m microscope_command_server.server.qp_server`). Wait for "Server ready." |
| 3 | **QuPath** | Launch QuPath. The QP Scope menu will auto-connect if enabled in preferences. |

> **Tip:** If you installed QPSC with the [PPM-QuPath.ps1 installer](https://github.com/uw-loci/QPSC), it creates a `Launch-QPSC.ps1` script in your install directory that starts the Python server (and optionally QuPath) with package verification. You still need to start Micro-Manager manually first.
>
> For a simpler approach, create desktop shortcuts for all three applications arranged left-to-right in startup order. The `start_server.bat` script (in the microscope_command_server folder) activates the virtual environment and launches the server -- ideal as a desktop shortcut.

### First-Time Setup Checklist

If this is your first time, complete these additional steps. The **Acquisition Wizard** (Extensions -> QP Scope -> Acquisition Wizard...) checks each prerequisite and launches the right tool for you.

1. **Install QPSC and its dependencies.**
   The extension JAR, the tiles-to-pyramid extension JAR, and the Python microscope server must all be installed. See the [main README](../README.md) and [Installation Guide](INSTALLATION.md) for details.

2. **Create a microscope configuration file.**
   The **Setup Wizard** appears automatically on first launch and walks you through hardware selection, pixel size calibration, and server connection. See [Setup Wizard docs](tools/setup-wizard.md).

3. **Collect background images.**
   Used for flat-field correction. See [Background Collection docs](tools/background-collection.md).

4. **Calibrate white balance (JAI cameras only).**
   If using a JAI 3-CCD prism camera. See [White Balance Calibration docs](tools/white-balance-calibration.md).

5. **Configure autofocus (recommended).**
   Set search range, step size, and scoring method per objective. See [Autofocus Editor docs](tools/autofocus-editor.md) and [Autofocus System Overview](AUTOFOCUS.md) for how the system works.

6. **Configure laser scanning hardware (if applicable).**
   For SHG/multiphoton systems, configure laser, Pockels cell, PMT, and zoom settings. See [Laser Scanning Quick Start](QUICKSTART-LSM.md).

---

## Workflow 1: Bounded Acquisition

### What It Does

Bounded Acquisition scans a rectangular region of the slide defined by stage coordinates. QPSC creates a tile grid over the region, acquires every tile through the microscope, stitches them into a single high-resolution image, and adds that image to a QuPath project. Everything is configured in a single dialog.

### When You Need It

- You want to scan a region and do not have an existing overview/macro image of the slide.
- You know the approximate stage coordinates of the area you want (or you can read them from the Live Viewer or Stage Map).
- You are setting up a new sample and want a quick initial scan.

**Time-lapse:** The acquisition dialog has a collapsible **Time-Lapse Options** pane. Enable it to repeat the full region acquisition over multiple timepoints at a fixed interval. If a timepoint runs longer than the interval, QPSC shows a one-time "falling behind" warning (a modal dialog plus a push notification if alerts are configured) and continues to completion.

See [full documentation](tools/bounded-acquisition.md) for step-by-step instructions, all options, and troubleshooting.

---

## Workflow 2: Acquire from Existing Image

### What It Does

This workflow lets you target specific regions on an existing macro or overview image for high-resolution acquisition. You draw annotations on the overview image in QuPath, and QPSC transforms those annotation coordinates into physical stage positions, acquires tiles covering each annotated region, stitches them, and adds the results to your project.

### When You Need It

- You have a macro or overview image of your slide (from a slide scanner, low-magnification scan, or previous Bounded Acquisition).
- You want to acquire specific regions at higher magnification.
- You want to use tissue detection or manual annotations to define what to scan.

### Automatic Alignment for QPSC-Acquired Images

When you run this workflow on an image that was previously acquired through QPSC (Bounded Acquisition, Acquire from Existing Image, etc.), the workflow automatically detects the acquisition metadata embedded in that image and uses it for alignment. You do not need to manually create an alignment transform or specify a saved preset — QPSC-acquired images are recognized and aligned automatically. This is especially helpful for multi-step acquisitions where you acquire at low magnification, then acquire sub-regions at higher magnification from those results.

### Variations

**No annotations on the image:** If you start the workflow without annotations, QPSC offers three options: run automatic tissue detection (artifact-aware filtering is applied by default -- see [Preferences](PREFERENCES.md#tissue-detection-parameters) for tuning), draw annotations manually, or cancel.

**First-time alignment:** If no saved transform exists, the workflow prompts you to create one via the Microscope Alignment process. Once saved, the workflow continues from where it left off.

**Single-tile refinement:** When selected, QPSC acquires one reference tile and shows you the result so you can verify alignment before scanning all annotations. This catches minor drift without a full re-alignment. Note: single-tile corrects only the *offset* (translation) -- it re-anchors the alignment at the one tile you refine but cannot correct a *rotation*. If a slide has shifted or rotated in its holder slot, the alignment will be accurate at the refined tile but drift further off with distance from it.

**Multi-tile refinement:** When a slide may have rotated in its holder slot (common with the multi-slide vertical holder), choose multi-tile refinement. You add 2 or more reference tiles spread across the slide; for each, the stage moves to its predicted position and an embedded capture pane appears where SIFT (or a manual nudge) captures where it actually is. QPSC then solves a rotation + scale correction from all the points -- not just an offset -- so the alignment stays accurate across the whole slide. The refinement panel shows the recovered rotation and scale live as diagnostics (a non-zero rotation confirms slide play; a scale far from 1.0 hints at a pixel-size/objective mismatch). If the correction appears implausibly large (rotation > 10° or scale < 0.9 / > 1.1), a red warning appears indicating the base alignment does not match the stage — investigate before saving. Spread the points far apart and avoid a straight line for the best rotation estimate. This is faster than a full manual re-alignment because it starts from the existing alignment.

**Click the stage position:** Center the stage on a spot you can recognize on the slide image (a tissue corner, a scratch, an edge), then **Shift+click** that same spot on the slide image in QuPath, or on the Stage Map's slide overview. QPSC reads the stage position and shows how far the alignment moves so the clicked point sits there; **Use this** saves it for the slide. Like single-tile refinement it corrects only the offset; rotation, scale and flip stay those of the alignment it starts from (the scanner preset, or the slide's own saved alignment). A click on the slide image is as accurate as your click and the centering; a Stage Map click is only as accurate as the macro image (tens of micrometers). Steps: [Existing Image Acquisition](tools/existing-image-acquisition.md#refinement-options).

See [full documentation](tools/existing-image-acquisition.md) for step-by-step instructions, all options, and troubleshooting.

### Multi-Slide Acquisition

> See the [Multi-Slide Acquisition tool page](tools/multi-slide-acquisition.md) for a step-by-step version of everything below.

The **Multi-Slide Acquisition...** menu entry appears automatically when the active microscope config defines a multi-slide holder (carrier); it is hidden otherwise (no preference to toggle). It is a shepherding layer over Workflow 2 for slide carriers that hold multiple slides (currently the 4-slide vertical holder, `quad_v`):

1. Pick the carrier in the assignment dialog.
2. Configure slide rotations:
   - **Rotate all slides** (dropdown at the top of the dialog): Set every slot's rotation at once when slides are usually mounted the same way. The dropdown defaults based on the insert type: **horizontal inserts** (e.g. `single_h`) default to **0°**, while **vertical inserts** (e.g. `quad_v`, `single_v`) use your last-saved quarter-turn choice. Individual per-slot pickers below override this for exceptions.
3. For each slot, assign one project macro entry and set its **Rotation** to match how the slide is physically mounted:
   - **0°** – slide is mounted in its normal orientation
   - **90°** – slide is rotated 90° clockwise
   - **180°** – slide is upside down
   - **270°** – slide is rotated 270° clockwise (or 90° counter-clockwise)
   - Each non-zero rotation creates or reuses a rotated duplicate entry in the project so acquisition aligns correctly to the mounted orientation.
   - **Live preview:** Open the Stage Map beside this dialog to see all assigned slides at their chosen rotations rendered over the holder's slots. Adjust rotations in real time and watch the Stage Map preview update live, so you can verify placement before acquisition starts. The preview remains visible after the dialog closes, serving as a layout reference through the per-slide alignments that follow.
   - Leave a slot empty when no slide is in it. Check the box for "Skip" when a slide is in the slot but should not be acquired this run: the slide stays in its slot and on the Stage Map, and starts as **Skipped** in the batch panel.
4. Run the slots. The batch panel is organized into collapsible sections: **Slots** (per-slide table), **Alignment**, **Refinement**, and **Advanced / SIFT settings**. The slots table shows each slide's entry, rotation, current status, and per-row actions. The **Alignment** section shows Stage Map view controls and autofocus-on-slot-jump status (read-only during batch runs). The **Advanced / SIFT settings** section lets you toggle autofocus-on-slot-jump, auto-Camera-View, auto-zoom-to-tissue, SIFT auto-align trust, and SIFT confidence threshold. The controls are **color-coded by mode**: the **Slots** table is framed in **green** ("one slide at a time" — the per-row manual controls), and the automated drivers are grouped in a **blue** "AUTOMATED RUN" frame at the bottom of the panel. 
   
   **Collapse the panel during alignment:** The panel's banner bar includes a **Collapse** button. Click it to shrink the panel to a thin bar so it doesn't cover your alignment views (Stage Map, refinement capture pane, etc.). The window stays draggable and closable, and the **Abort Batch** button remains accessible from the refinement dialog. Click **Expand** on the bar to restore the full panel. This is useful during interactive alignment and refinement steps when you need maximum screen real estate for the Stage Map and other dialogs. **Note:** The panel also auto-collapses when you click into another window during the Setup phase, so it stays out of your way during interactive dialogs. This auto-collapse is disabled during the unattended Acquire phase so the progress panel remains visible while slides are being acquired.

   **Dialogs dock beside the panel:** During a batch, each per-slot dialog (the acquisition-config dialog, green-box preview, tile selection, and refinement) opens **docked beside the progress panel** — on whichever side has room to the screen edge — instead of stacking on top of the alignment views. This is only the *initial* placement: if you use the Dialog Position Manager extension, any dialog you have moved keeps its saved position (the dock only seeds first-time placement). Move a dialog wherever you like and, with the Dialog Position Manager installed, it will return there next time.
   
   **Estimated run time:** The panel displays a live estimate of how long the whole-batch acquisition will take. Before any slides are set up, the estimate shows "Estimated run time: set up slides to see an estimate." Once you complete **Step 1: Set Up All Remaining**, each slot's acquisition settings and annotations are finalized, and the estimate computes and displays:
   - **During setup and before acquisition:** Shows total slides, total tiles, and includes a qualifier "(measured timing)" or "(rough -- no measured timing yet)".
   - **During the unattended acquire pass (Step 2):** The estimate **updates live** as each slide finishes — a "Remaining ~Xs of ~Ys" line shows the shrinking predicted time for slides not yet done, the count of remaining slides and tiles, and the same timing qualifier.
   - **After all acquisitions complete:** Shows "Run complete" and the final total time and tile count.
   
   Tiles are counted the way the tiler makes them: only the tiles that touch each annotation's shape, not a grid over its bounding box, so an irregular region is not counted at the size of its box. The count reads each slide's annotations as last saved in the project.

   The estimate is **annotation-aware**: it accounts for the fact that many small regions cost more than one large region at equal tile count. Each annotation (region) incurs a startup overhead (region move + focus pass, ~6 seconds), so an acquisition with 20 small 5-tile regions costs noticeably more than one 100-tile region, even though both acquire 100 tiles. The estimate uses the learned per-file wall-clock cost when available (which self-calibrates after every run), plus per-annotation and per-slide startup overhead. No measured timing yet? The estimate uses a conservative fallback and is labeled "rough -- no measured timing yet" until at least one full acquisition run completes on this microscope.

   Whenever the panel is idle, an **attention pulse glows the recommended next step** (Step 1 → Step 2 → Finish) so you always know what to click next. There are two ways to run the batch, and you can mix them:
   - **Two-pass (unattended acquire)** -- for a walk-away batch, follow the two numbered steps in the blue AUTOMATED RUN frame. First click **Step 1: Set Up All Remaining**: this runs the interactive align + refine + tissue pass on every slot *without acquiring*, so each slot advances to **Set up (ready to acquire)** and remembers its acquisition settings. Then click **Step 2: Acquire All Set-Up**: the panel acquires every set-up slot **unattended, with no dialogs**, replaying each slot's settings against the alignment saved during setup. The acquire pass **pipelines over stitching**: each slot advances to the next as soon as its acquisition (stage work) completes, while stitching and image import happen in the background. This allows overlapped stitching and faster batch throughput — later slots start acquiring while earlier slots are still stitching. The batch is fully complete when all slots have finished acquiring and all stitching has settled. **Alerts during acquisition:** Per-slide completion alerts (system beep + toast notification) are sent when each slide's acquisition finishes. An additional batch-complete push notification is sent once all stitching is done. (Push notifications require ntfy.sh to be configured in Communication Settings; see [Alerts](PREFERENCES.md#alerts-qupath-scope-alerts).) **Saturation summary:** After all acquisitions and stitching complete, a combined saturation summary dialog appears (if any tiles had concerning saturation). The dialog lists every acquisition with saturation flagged at the top (worst-first), shows a scrollable per-sample list (flagged samples expanded by default, clean ones collapsed), and allows you to double-click tiles to navigate the stage to them. If no concerning saturation was detected across the entire run, no dialog appears. Stitched images are added to the project but never opened in the viewer (true of every acquisition since 2026-10-27, not only batches: a background import must not pull the viewer away from whatever you are doing); open them from the Project browser, which refreshes once the batch finishes. Front-load all your decisions in the setup pass, then leave it running. **Tip:** choose **single-tile refinement** during each slot's setup -- the focus Z it establishes is carried into the unattended acquire pass to seed that slot's first-tile autofocus, so acquisition starts near focus instead of hunting. (With no refinement, the acquire pass still autofocuses from the current stage Z; it just has no head-start.) When the alignment check before a slide refocuses, that Z is saved as the slide's focus seed, so running **Acquire All Set-Up** again without setting up again starts from it. **With Disable All Autofocus (Danger) on**, every tile is taken at the set-up focus: before the pass starts, an **Autofocus is off** dialog lists any slide whose set-up focus points are further apart than half the autofocus search range. **OK** starts anyway; **Cancel** stops so you can turn autofocus back on in Preferences.
   - Or drive one slot manually: Use the **Status** dropdown to set each slot to **Done** (if you acquired it outside the batch) or **Skipped** (to exclude it). Click **Open** to switch to that slot's macro entry. Right-click a slot's entry name to see **Run Single**, which launches the regular workflow on that slot. (Entry names display without the rotation/flip suffix for clarity; hover over them to see the full name.)

   **Control buttons:**
   - **Step 1: Set Up All Remaining** and **Step 2: Acquire All Set-Up** — the two-pass batch drivers, grouped in the blue AUTOMATED RUN frame; both respect the "Stop after current slide" checkbox. The idle attention pulse points you to whichever step is next.
   - **Stop after current slide** — Tick this checkbox to halt any of the batch drivers cleanly once the running slide finishes (an in-flight acquisition is never interrupted).
   - **Abort All** — Click this button (styled in red in the footer) to stop the batch driver immediately and prevent further slides from starting. When no acquisition is in flight, this immediately closes the batch panel. When an acquisition IS running, clicking Abort All shows a confirmation dialog; if you confirm, the running acquisition is canceled (the CANCEL command is sent to the microscope, tiles already captured are kept, and the current tile is discarded). The button displays "Canceling..." while waiting for the acquire loop to unwind, then "Aborted" once the acquisition has finished unwinding. (If the microscope does not confirm the cancel within a timeout, a warning advises you to verify the stage state -- QPSC sends the cancel but does not itself guarantee the hardware lands in a safe mid-tile state.) No further slides will be opened after this button is clicked. The Abort All button remains reachable even during an active acquisition. During an interactive alignment refinement, the refinement dialog also carries an **Abort Batch** button (it can otherwise cover the panel's Abort All): clicking it keeps the current slide's alignment, closes the dialog, and trips the same batch abort.
   
   A slot advances to **Done** on a successful acquisition, or stays **In Progress** / **Set up** (so you can retry or manually set to Skipped) if a run is canceled at a gate or hits a handled error.
5. Once every slot is Done or Skipped, click **Finish**. A combined saturation summary is shown (if any tiles had concerning saturation during the run).

**Alignment during multi-slide runs:** By default, during all multi-slide batch passes (Set Up All Remaining or Acquire All Set-Up), each slide's alignment is **always fresh** (never reused from a saved per-slide alignment created for a different stage insert). This is by design: a slide's position in the holder depends on its current mount (slot location, orientation) and a prior alignment from a single-slide layout is meaningless for the holder.

   **TEST-ONLY alignment reuse:** When the preference **Reuse saved alignment (TESTING ONLY)** is enabled, the batch asks for one-time confirmation and then reuses each slot's saved per-slide alignment instead of re-deriving it (skipping alignment and single-tile refinement). **This is UNSAFE for real acquisition** — it assumes every slide is still physically mounted exactly as when its alignment was captured; any slide remount invalidates the reused transform. Slots with no valid saved alignment automatically fall back to fresh alignment, and so does a slot whose saved alignment places the slide in a different slot of the holder. See [Preferences: Reuse saved alignment (TESTING ONLY)](PREFERENCES.md#reuse-saved-alignment-testing-only) for details and when to enable it.

   **How fresh alignment is created** (when reuse is not enabled):
   - **Primary path (when available):** The workflow re-detects tissue location on the slide using the green-box + scanner-preset path. The scanner preset provides optical orientation/scale (calibrated at setup time), and per-slide re-detection ensures the tissue is correctly located on each slide in the holder. The holder's per-slot center calibration provides a rough auto-move to position the stage near the first tile.
   - **Fallback path (when no preset available):** If no usable scanner preset exists, the workflow falls back to the complete 3-point manual landmark alignment (three measured points establish the slide's true position AND rotation).
   - **Refinement after primary/fallback:** A refinement step follows the initial alignment to correct the per-slot position and capture focus Z for unattended acquisition. **Single-tile** corrects only the offset (fast, but cannot fix a slide that sits rotated in its slot). **Multi-tile** captures 2+ spread reference tiles and solves a rotation + scale correction, keeping the alignment accurate across the whole slide. **Full manual** re-aligns from scratch. For a **multi-slide vertical holder** (e.g. `quad_v`), each slide sits loosely in a tall slot and can rotate, so the dialog now **defaults to Multi-tile** for these holders; single vertical slides and horizontal inserts still default to single-tile. If acquisition is accurate near one spot but drifts off with distance after a single-tile refine, switch that slot to multi-tile.
   - **Autofocus on each refinement jump:** When you select (or the workflow moves to) a refinement tile, the stage jumps to that tile's predicted position and then **autofocuses before the refinement dialog/capture pane appears**, so the live view is already in focus when you arrive. This honors the same **Autofocus on slot jump** toggle (Advanced / SIFT settings section, default on) as the between-slot jump; turn it off to focus by hand. The autofocus uses your configured Live Viewer method: with **Streaming** (default) it runs a full focus **search** while the Live Viewer stream stays open — the right choice for slot jumps, which can land far from the previous slide's focus. It falls back to the **Sweep** drift-check only when the method is set to Sweep or no Live Viewer stream is open; note Sweep is a narrow-range drift check and can report success without finding focus if the stage starts far from focus, so keep a Live Viewer stream open during multi-slide alignment.
   - **Numbered alignment steps (multi-tile):** The multi-tile refinement panel lists the steps in order, each color-matched to its button: **1. Select tile** (blue) moves the stage to a tile you pick; **2. Auto-Align (SIFT)** (amber) snaps onto it — a link opens the alignment docs and the SIFT **Settings...** if it struggles, and **2b** lets you nudge via the Stage Map and re-run SIFT; **3. Add reference point** (teal) records the point once the live view matches; **4. Solve & Save** (green) becomes available with 2+ points. An attention pulse glows the next action — the panel points you to **Select tile** / **Solve**, and inside a point it moves from **Auto-Align (SIFT)** to **Add reference point** once SIFT lands a match. Repeat 1–3 per point, spreading points far apart (not in a line) for the best rotation estimate.
   - **Stage Map view during refinement:** The Stage Map switches to **Camera View** when refinement opens (before a tile is picked), at each multi-tile **Select tile** (before the stage moves and autofocuses), and again when the stage arrives; this applies in single-slide workflows too. In a multi-slide batch it also zooms to the **tissue bounding box** (if one is set) when the stage reaches the single-tile refinement tile or the first multi-tile point. The switch to Camera View always happens; the zoom follows the **Zoom Stage Map to tissue on alignment start** preference (on by default in Advanced / SIFT settings). If the Stage Map is closed or no bounding box is previewed, nothing happens; the log says which. Turn off the zoom toggle if you prefer to set the Stage Map's zoom yourself during refinement.

   The setup pass always creates a fresh per-slide alignment JSON specific to that slide's position in the current holder; the acquire pass then replays that JSON. The system records which stage insert each alignment was made on. If you have a saved alignment from a prior run and switch to a different stage insert (e.g., from a single-slide layout to a multi-slide holder), the workflow detects the insert mismatch and treats the old alignment as invalid. Even if an old alignment JSON exists, the dialog will recommend "Single-tile refinement" with a message explaining that the alignment is not being used because it was built for a different insert. This safety mechanism prevents accidental use of mismatched alignments.

   **What you see:** When the workflow starts multi-slide batch acquisition and detects that a saved alignment was made for a different insert, a message appears in the Refinement Options section recommending fresh refinement. For a **multi-slide vertical holder** it recommends multi-tile: "[i] Recommendation: Multi-tile refinement -- this slide is aligned fresh in a multi-slide vertical holder, where slot play adds rotation and scale that single-tile (translation-only) cannot correct. Multi-tile solves rotation + scale from 2+ tiles and also captures the focus depth for unattended acquisition." For other inserts it recommends single-tile: "[i] Recommendation: Single-tile refinement -- this slide is aligned fresh for the holder; any saved alignment was for a different insert and is not used. Single-tile verifies the alignment and captures the focus depth for unattended acquisition." Either recommendation is a default you can override per slide.

**Slide orientation (label on either end):** each slot's orientation is established by *its own alignment during setup*, not by the holder calibration. The holder calibration is just a slot **center** (the midpoint of two diagonal corners), which is invariant to how the slide is rotated. Placing a slide with its label at the opposite end is a pure **180-degree rotation** about the slot center -- no mirror or inversion -- so tissue at the center stays centered and off-center tissue moves to the opposite end. A **manual (landmark) alignment** measures that rotation directly, so a rotated slide is handled correctly. The slot center feeds the alignment workflow's auto-move feature: when you select the first reference tile, the stage moves roughly to the slot region (the calibration knows where the slot is, not where the tissue smear sits within it), so you drive a short distance to the tissue rather than navigating from scratch.

Each assigned entry gets `slide_position`, `slide_carrier`, and `ms_run_id` metadata so the run is auditable and partial runs are recoverable after a crash. The acquisition and alignment logic of each slot is unchanged from the single-slide Workflow 2 -- the two-pass mode just splits that same workflow into a setup half (which persists the per-slide alignment) and an acquire half (which replays it).

---

## Workflow 3: Microscope Alignment

### What It Does

Microscope Alignment creates a coordinate transformation (affine transform) that maps pixel positions in your overview/macro image to physical stage positions on the microscope. Without it, the Existing Image workflow cannot navigate the stage to the correct locations.

### When You Need It

- **First time with a new scanner/microscope combination.** Each slide scanner produces images with different coordinate systems.
- **After hardware changes.** If the microscope stage, scanner, or optical path has been modified.
- **When acquired images do not line up with annotations.** This indicates the saved transform is no longer accurate.

You do *not* need to re-run alignment every time you load a new slide from the same scanner, as long as the slides are loaded consistently and the hardware has not changed.

### SIFT Auto-Alignment

An **Auto-Align (SIFT)** button is available in two places:

1. **Per-tile confirm during the 3-point Microscope Alignment workflow** -- once the stage is roughly close to a calibration tile, click Auto-Align (SIFT) to refine the last few microns before clicking *Current Position is Accurate*.
2. **The post-alignment Single-Tile Refinement step in the Existing Image Workflow** -- the dialog also offers Save / Skip / New Alignment because that step writes the per-slide JSON.

SIFT works best on tissue with visible structural features and handles different pixel sizes between the WSI and microscope automatically. It is a *refinement*, not a search -- the live view must already partially overlap the target tile (rule of thumb: a few hundred microns) for matching to succeed. Falls back to manual alignment if SIFT cannot find enough features.

Cross-modality matching (16-bit monochrome camera against 8-bit H&E WSI, the typical OWS3 / PPM brightfield case) is handled by configurable color-to-grayscale conversion (`GREEN` for H&E; default) plus bit-depth normalization (`PERCENTILE` / `MIN_MAX` / `BIT_SHIFT`) plus optional CLAHE in the SIFT Settings dialog. Defaults are tuned for that scenario.

See [full documentation](tools/microscope-alignment.md) for step-by-step instructions, point distribution guidelines, flip/invert settings, and troubleshooting.

---

## Multi-Channel Acquisition (Widefield IF, BF+IF, LC-PolScope)

### When It Applies

There is no new menu entry for multi-channel acquisition. Any acquisition profile whose modality declares a `channels:` library in the microscope YAML automatically takes the channel path when you run it through either [Bounded Acquisition](#workflow-1-bounded-acquisition) or [Acquire from Existing Image](#workflow-2-acquire-from-existing-image). Three modality types use the channel system:

- **Widefield immunofluorescence** (`type: widefield`) — fluorescence-only channels.
- **Combined brightfield + IF** (`type: bf_if`) — brightfield channel plus fluorescence channels.
- **Liquid-crystal polarization** (modality name `lcpolscope`, `type: polarized`) — electrical LC states as channels. Note the distinction: dispatch keys off the modality *name*, while `type` describes the sample physics and is shared with PPM.

All three flow through the same UI and the same acquisition code path. Angle-based modalities (PPM) and channel-based modalities are mutually exclusive per acquisition. If a profile has a channel library, the angle axis is suppressed; if it does not, the workflow falls back to the existing single-snap / multi-angle path unchanged.

### Picking a Channel-Based Profile

The modality dropdown in the sample setup dialog now shows enhanced profile keys (e.g. `Fluorescence_10x`, `BF_IF_20x`) rather than raw modality types. Picking any enhanced key that resolves to a `widefield` or `bf_if` modality lights up the Fluorescence Channels panel further down the dialog. If your OWS3 (or other scope with a channel library) has both a `Fluorescence_10x` and a `BF_IF_10x` profile, pick the one that matches what you want to collect -- there is no way to toggle BF on/off after the fact because the BF entry is declared in the library for `bf_if` only.

### What You See in the UI

When a channel-based profile is selected, the acquisition dialog grows a **Fluorescence Channels** panel below the main settings. The panel shows:

- A **"Customize channel selection for this acquisition"** master checkbox.
- One row per channel from the library, each with:
  - A **Use** checkbox
  - The channel's display name
  - A per-channel **Exposure (ms)** spinner
  - A per-channel **Intensity** spinner (only for channels whose YAML library entry declares an `intensity_property`; grayed out otherwise)
  - A **Focus** radio button (one and only one channel per acquisition can be the focus channel)
  - A **Split** checkbox (write this channel as its own separate stitched file instead of merging; only enabled when the row is selected)
- A **Preset** bar (when master checkbox is enabled) with a dropdown to load saved presets, and **Save...** / **Delete** buttons to manage them. This lets you quickly recall and reapply previous channel configurations.
- A **Test Current Channel** button (when master checkbox is enabled) to verify a single selected channel's hardware settings by applying it to the microscope and opening the Live Viewer. Useful for dialing in exposure and intensity values before starting a full acquisition.
- A **Stitched output** dropdown (above the channel grid) to control how the stitched channels are grouped: **Single combined file** merges all channels into one multichannel image, or **Separate file per channel** writes each channel as its own file. Individual per-channel "Split" checkboxes give finer control: when set to "Single combined file," only the split channels are written separately and the rest are merged.

Default behavior (master checkbox OFF): the acquisition uses every channel in the library at its YAML-declared exposure and intensity. The Use/Exposure/Intensity controls are grayed out. The Focus radio buttons remain active so you can pick which channel drives autofocus even when you are not customizing anything else.

Customized behavior (master checkbox ON): the per-row controls are enabled. Only checked channels are acquired, in library order, at the exposure and intensity values shown in their spinners. Per-channel selections, exposures, intensities, and the focus-channel pick are persisted between sessions (see [PREFERENCES.md](PREFERENCES.md#channel-picker-persistent-preferences) for the exact keys).

**Focus channel:** The channel you mark as the focus channel is always collected first for every tile. Autofocus runs against that channel's image, and the resulting Z position is reused for the remaining channels in the tile. Pick the channel with the strongest, most focus-sensitive signal for your sample -- DAPI for nuclear stains, FITC/GFP for cytoplasmic markers, BF for BF+IF profiles with bright transmitted light. Picking a dim or sparse channel as the focus channel is a fast way to get drifted, out-of-focus stacks.

If the master checkbox is on and you uncheck every channel row, the workflow refuses to start the acquisition with a clear error -- zero-channel acquisitions are blocked rather than silently falling back to the full library.

**LC-PolScope exception:** the panel is titled **LC-PolScope states** and does not offer the per-state controls above. Every state is always acquired, at one **Exposure, all states (ms)** value that starts from the longest exposure in the microscope YAML. Intensity, Split, the preset bar and the master checkbox are hidden; the Focus and Align columns remain. The default focus state is never the extinction state (see [AUTOFOCUS.md](AUTOFOCUS.md#focus-channel-interaction)). The microscope server also refuses an LC-PolScope run that leaves out a state or uses unequal exposures, before any stage motion.

### What Lands on Disk

Each channel gets its own per-tile directory, mirroring the PPM per-angle layout:

```
{projectsFolder}/{sample}/{profile}_{n}/{annotation}/
    BF/tile_0_0.tif
    BF/tile_0_1.tif
    DAPI/tile_0_0.tif
    DAPI/tile_0_1.tif
    FITC/...
    TRITC/...
    Cy5/...
    TileConfiguration.txt
```

After the tile loop finishes, each channel subdirectory is stitched independently into its own single-channel pyramidal OME-TIFF (via `StitchingHelper.stitchChannelDirectories`, which reuses the same helper that PPM uses per angle).

**Channel Grouping in Output:** The stitched channels are then partitioned based on the "Stitched output" dropdown and per-channel "Split" settings:

- **Channels marked "Split" or when "Separate file per channel" is selected** are imported into the QuPath project as individual entries, one per channel.
- **Remaining channels** (unmarked when "Single combined file" is selected) are merged into a single multichannel output with `ChannelMerger` / `ChannelMergeImageServer` from the [qupath-extension-tiles-to-pyramid](https://github.com/uw-loci/qupath-extension-tiles-to-pyramid) extension. If only one channel remains to be merged, it is imported directly as its own entry (the merger requires at least two inputs).

**Merged Filename Convention**

Merged (multichannel) files use a short-modality prefix:

```
<sample>_<short_modality>_NNN.ome.tif
```

For example: `PollenIF_fl_001.ome.tif` for a widefield fluorescence acquisition of the `PollenIF` sample, or `SkinBiopsy_bf_if_003.ome.tif` for the third combined BF+IF acquisition on `SkinBiopsy`. The short modality slug (`fl` for `widefield`, `bf_if` for `bf_if`) is chosen per modality type and the zero-padded counter is per annotation.

Split (per-channel) files keep the name of their own per-channel stitched pyramid (which encodes the channel id) and are imported as separate project entries.

When the "Single combined file" default is used with no channels split, only the merged multichannel file is added to the QuPath project; the per-channel intermediate OME-TIFFs are written with `skipProjectImport: true` so they never clutter the project tree (you will not see single-channel entries flash into existence during acquisition). Once the merge succeeds, those per-channel files are deleted, because the merged file holds every channel; if the merge fails, they stay on disk as recovery artifacts. Channels you split out -- and every channel under "Separate file per channel" -- are instead imported as their own entries.

### BF+IF on Single-Camera Scopes

On instruments with one camera that can be switched between a transmitted port and an epi port (e.g. OWS3), combined brightfield + IF acquisition is available as its own `bf_if` modality. A single profile (e.g. `BF_IF_20x`) acquires the BF tile and the N IF channels in sequence for every tile position. There is nothing special about the BF step in the code path -- it is just one entry in the channel library. Its `mm_setup_presets` switch the light path back to transmitted before the snap, and its `intensity_property` points at the transmitted lamp (e.g. `DiaLamp.Intensity`) rather than at a DLED wavelength so the Intensity spinner in the channel picker controls the brightfield lamp directly.

Everything downstream (per-tile layout, per-channel stitching, multichannel merge, merged filename with `bf_if` prefix) is identical to pure IF. You can mark BF as the focus channel on BF+IF profiles, which is typically the right choice on samples with strong transmitted contrast because BF focuses far more reliably than sparse fluorescence.

### Autofocus Strategy Override (partial feature)

When the v2 `autofocus_<scope>.yml` schema is present, the per-modality autofocus strategy (dense / sparse / dark-field / manual_only / etc.) is resolved at acquisition start and logged as part of the run banner. You can see which strategy was picked in the server log under the autofocus loader.

> **Note:** The Java UI dropdown for "AF strategy: from config / dense / sparse / dark-field / manual_only" is **not yet wired up**. Selecting a strategy in the GUI has no effect at acquisition time. To tune AF strategies today, hand-edit `autofocus_<scope>.yml` in your microscope configurations directory and restart the acquisition. A full GUI editor for per-modality strategies is a follow-up feature and is deliberately deferred.

### Learn More / Troubleshooting

- [CHANNELS.md](CHANNELS.md) -- YAML schema, profile-level overrides, the extended `device_properties` merge rule, and channel-specific troubleshooting.
- [TROUBLESHOOTING.md](TROUBLESHOOTING.md#multi-channel-acquisition) -- quick fixes for the most common multi-channel failures.
- `../../QPSC/docs/multichannel-if-overview.md` -- cross-repo design overview and the end-to-end OWS3 example.

---

## Calibration & Setup Tools

Configure these before your first acquisition. Most only need to be run once (or when hardware changes). Click each link for full documentation.

| Tool | When to Run | Docs |
|------|-------------|------|
| **Acquisition Wizard** | Use for guided setup -- checks all prerequisites and launches the right tools. | [Acquisition Wizard](tools/acquisition-wizard.md) |
| **Communication Settings** | Configure and test the socket connection to the microscope server. Set up push notifications for long acquisitions. | [Communication Settings](tools/server-connection.md) |
| **Background Collection** | Collect flat-field correction images. Run after changing objectives, detectors, or illumination. | [Background Collection](tools/background-collection.md) |
| **White Balance Calibration** | Calibrate per-channel R/G/B exposures for JAI 3-CCD cameras. Run before background collection. | [White Balance Calibration](tools/white-balance-calibration.md) |
| **Autofocus Editor** | Configure per-objective autofocus parameters (search range, step count, frequency). | [Autofocus Editor](tools/autofocus-editor.md) |
| **Setup Wizard** | First-time microscope configuration. Creates YAML config files. Appears automatically when no config is found. | [Setup Wizard](tools/setup-wizard.md) |

---

## Utility Tools

These tools help you monitor and control the microscope during your work session.

| Tool | What It Does | Docs |
|------|-------------|------|
| **Live Viewer** | Real-time camera feed with stage controls, histogram, and noise statistics. Use to navigate, verify focus, and check exposure. | [Live Viewer](tools/live-viewer.md) |
| **Stage Map** | Bird's-eye view of the stage insert showing slide positions and current objective location. Double-click to navigate. | [Stage Map](tools/stage-map.md) |
| **Camera Control** | View and test camera exposure/gain settings from calibration profiles. Testing only -- changes are not saved to YAML. | [Camera Control](tools/camera-control.md) |
| **Stitching Recovery** | Re-run stitching on previously acquired tiles if stitching failed. | -- |
| **[Propagation Manager](tools/propagation-manager.md)** | Transfer annotations/detections between base images and sub-images. Supports forward (base->sub) and back (sub->base); back copies results onto the base and each of its companions (e.g. "(Camera View)" or "(rotated N) (Camera View)"). | [Guide](tools/propagation-manager.md) |
| **[Z-Stack / Time-Lapse](tools/z-stack-timelapse.md)** | Single-tile Z-stack or time-lapse acquisition at the current stage position. | [Guide](tools/z-stack-timelapse.md) |

---

## Putting It All Together: Typical Session

A typical data collection session looks like this:

1. **Start the microscope server** on the microscope computer.
2. **Open QuPath** and verify the connection via the Acquisition Wizard or Communication Settings.
3. **Load your slide** on the microscope stage.
4. **Quick look around** -- Open the Live Viewer to navigate the slide and find the area of interest. Use the Stage Map for orientation.
5. **Choose your workflow:**
   - If you have an overview/macro image -> [Acquire from Existing Image](#workflow-2-acquire-from-existing-image)
   - If you want to scan by coordinates -> [Bounded Acquisition](#workflow-1-bounded-acquisition)
6. **Run the acquisition.** Configure the dialog, click OK, and monitor the progress bar.
7. **Review results** in the QuPath project. Inspect stitched images, overlay with annotations, and proceed to analysis.

---

## See Also

- [Utilities Reference](UTILITIES.md) -- All tools with full option documentation
- [Preferences Reference](PREFERENCES.md) -- Every setting explained
- [Troubleshooting Guide](TROUBLESHOOTING.md) -- Common issues and solutions
- [Main README](../README.md) -- Installation and system overview
