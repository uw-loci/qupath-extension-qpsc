# Propagation Manager

> Menu: Extensions > QP Scope > Utilities > Project Tools > Propagation Manager...
> [Back to README](../../README.md) | [All Tools](../UTILITIES.md)

![Propagation Manager dialog](../images/Docs_PropagationManager.png)

## Purpose

Transfer annotations and detections between base images (whole-slide scans) and their acquired sub-images (stitched acquisitions). Supports both directions:

- **Forward Propagation**: Copy objects FROM the base image TO sub-images. Use this to push tissue region annotations, landmarks, or classification labels drawn on the overview into each acquired sub-image.
- **Back Propagation**: Copy objects FROM sub-images TO the base image. Use this to consolidate analysis results (cell detections, classified regions) from multiple sub-images back onto the overview for a unified view.

## Prerequisites

- A QuPath project with at least one base image and one or more sub-images
- Sub-images must have `base_image` metadata (automatically set during acquisition)
- One of the three placement sources described under [How It Works](#how-it-works) for each sub-image: a recorded source rectangle, tile detections left on the image it was acquired from, or a slide alignment for the base image (created by Microscope Alignment). The alignment is sought in order: macro-frame JSON, derived/ sub-frame JSON (for no-macro bases that are themselves stitched acquisitions).
- For the alignment source only: sub-images must have stage-bounds metadata or `xy_offset_x_microns` and `xy_offset_y_microns` metadata (both set automatically during acquisition)
- For cross-scope projects (sub acquired on one microscope, project opened on another), the source scope's config (`config_<sourceScope>.yml`) must be next to the active config so FOV can be resolved offline; if it is missing, the dialog surfaces a warning naming the missing file
- Microscope server connection is **not** required when the data above is present

## How It Works

### Coordinate Transform

Both directions use **one** mapping per sub-image, between the sub-image's pixels and the pixels of the unflipped, unrotated base. Forward applies it one way and Back the other, so a round trip returns to where it started.

**The working image.** A sub-image is acquired from a *working image*: the base itself, or a companion of it such as `MetroHealth_142.svs (Camera View)` or, on a rotated slide holder, `MetroHealth_142.svs (rotated 270) (Camera View)`. The companion's pixels are the base turned by a quarter turn and then mirrored. Both are read from the companion's metadata (`lp_rotation_deg` and the baked parity), found through the sub-image's `original_image_id`, and applied as one step. The entry name is never parsed.

**Where the sub-image sits.** Three sources are tried in order, per sub-image. The results pane names the one used ("placed from ..."):

1. **Recorded source rectangle** (`source_roi_*_px` metadata on the sub-image): the rectangle the sub-image covers on the base, with the rotation and mirror of the image it was taken from. Written automatically by source 2, or by hand with **Record source ROI**. A rectangle recorded at a different rotation than the working image's is ignored and replaced.
2. **Tile detections** on the working image: the detections named `<index>_<annotation_name>` with a `TileNumber` measurement that the acquisition left there. Their bounding box is the area the camera covered, and the sub-image has the working image's orientation. If tiles were deleted afterwards so that the box no longer matches the sub-image's size (5% tolerance), this source is skipped.
3. **Slide alignment**: sub-image pixels to stage microns (from the stage bounds stamped at stitching, or else `xy_offset - half a field of view`), then stage to working-image pixels through the inverse of the base's alignment, then to base pixels through the working image's rotation and mirror.

Sources 1 and 2 do not involve the stage, so they stay right after the slide is realigned, moved to another slot or holder, or the stage's zero has shifted. Source 3 is only right while the alignment on file is the one the sub-image was acquired with. A sub-image that lands entirely off its base through source 3 is logged with a warning saying so.

A sub-image acquired from another sub-image is mapped through its parent's own mapping.

For cross-scope projects, source 3 uses the alignment of the microscope the sub-image was acquired on (`acquired_on_microscope`), so the recorded stage position is read in its own stage frame.

Objects whose bounding box falls outside the target image bounds are filtered or clipped to image bounds.

### SIFT refinement

With **SIFT refinement** on, each position's reference sub-image is matched against the base region the mapping pairs it with, and the objects just written are moved by the measured difference. The base region is turned and mirrored into the sub-image's orientation before matching, and for Back the measured shift is carried into the base's (and each companion's) axes. Needs a connected microscope server.

## Options

### Direction

| Option | Description |
|--------|-------------|
| Forward (Base -> Sub-images) | Copy objects from base images into their sub-images |
| Back (Sub-images -> Base) | Copy objects from sub-images back to their base image |

### Group Selection

The dialog shows one row per base-image group, with a checkbox to enable that group for propagation, and per-row indicators for sibling count, sub-acquisition count, and whether an alignment file was found. "Select all" and "Select none" buttons act on the group list. Multi-group runs aggregate results and warnings into one status pane.

Each group corresponds to one base entry (e.g., `MetroHealth_142.svs`) together with its companions. Forward always reads objects from the unflipped, unrotated base. Back writes to that base and then copies the result onto every companion ("(Camera View)", "(rotated N) (Camera View)") through that companion's own rotation and mirror.

### Sub-Image Selection

A checkbox list shows all sub-images for the checked groups, with section headers per group. Check or uncheck individual sub-images to control which ones participate in propagation.

### Object Classes

Select which annotation/detection classes to propagate. The class list refreshes based on the current direction:
- **Forward**: Shows classes found in the selected base image
- **Back**: Shows classes found in the selected sub-images

Use the "Refresh Classes" button to rescan after changing image or direction selections.

### Skip Partially-Contained Objects (Forward Only)

When enabled, this option restricts forward propagation to annotations whose transformed bounding box lies **entirely within** the sub-image. Annotations that merely overlap the sub-image are skipped instead of being clipped to its bounds.

| Option | Description |
|--------|-------------|
| Skip annotations that don't fit fully inside the sub-image | **Forward propagation only.** When checked, only annotations whose entire bounding box fits within the target sub-image are copied. Annotations that partially overlap the sub-image are dropped. Use this when sub-acquisitions target specific objects and you want to exclude nearby annotations that would otherwise be clipped. This option is disabled when back-propagation is selected. |

## Workflow

### Forward Propagation (Typical Use)

1. Draw region annotations on the base image (e.g., mark tumor regions, tissue boundaries)
2. Open **Propagation Manager** from the QP Scope menu
3. Select **Forward** direction
4. Check the base group(s) to push from. Objects are read from the unflipped, unrotated base of each group
5. Verify sub-images and classes are correctly selected
6. Click **Propagate**
7. Open a sub-image to verify the annotations landed in the correct positions

### Back Propagation (Typical Use)

1. Run analysis on sub-images (e.g., cell detection, classification)
2. Open **Propagation Manager** from the QP Scope menu
3. Select **Back** direction
4. Check one or more base groups (use **Select all** for whole-project consolidation)
5. Select which sub-images to pull objects from
6. Click **Propagate**
7. Open the unflipped base image to see all results consolidated on the overview. The viewer is automatically reloaded after the worker writes so the new objects appear without you having to re-open the entry.

The first run for each sub-image, in either direction, records its source rectangle from the tile detections on the image it was acquired from. Later runs use that record, so they still work after the tile detections are deleted.

### Recording a source ROI manually

If the tile detections are missing and the slide alignment no longer matches (the slide was realigned or moved), use **Record source ROI**:

1. Open the unflipped base image
2. Draw a single annotation that bounds the area you originally acquired
3. Select that annotation
4. Click **Record source ROI** in the dialog
5. The rectangle is stamped on every sub-acquisition in the checked groups whose base matches the open entry
6. Run the propagation in either direction; it uses the recorded rectangle, with the orientation of the image each sub-image was acquired from. The rectangle should bound the whole stitched image, which reaches about half a field of view beyond the annotation that was acquired

## Output

- Objects are added to the target image's hierarchy and saved automatically
- The status area shows per-image results: `source_image -> target_image: N objects`
- Failed propagations are reported with error messages

## Tips & Troubleshooting

- **Objects appear in the wrong position**: The results pane says which source placed each sub-image, and the log line `Forward: '<sub>' via ...` / `Back: '<sub>' -> ...` gives the rotation, mirror and rectangle used. "placed from slide alignment" on a slide that has since been realigned, re-seated or moved to another holder slot is the usual cause: the alignment on file is no longer the one the image was acquired with. Use **Record source ROI**, or re-run with the tile detections still on the working image.
- **Objects land rotated by a quarter turn or mirrored**: The working image's `lp_rotation_deg` or baked parity is missing or wrong. The log names the parent entry and the rotation and mirror read from it.
- **Half-tile offset**: Not possible with the rectangle or tile sources. With the alignment source on a sub-image that has no stage-bounds metadata, the half field of view comes from `fov_x_um`/`fov_y_um` metadata on the sub-image, an entry in the active or source-scope config, or a live microscope connection.
- **Cross-scope: missing config warning**: The dialog flags subs whose source scope's config file is not next to the active config. Add `config_<sourceScope>.yml` to the same directory and retry.
- **No sub-images found**: Sub-images must have `base_image` metadata. This is set automatically during acquisition workflows.
- **FAILED (no stamped rectangle, no tile detections on the parent image and no slide alignment)**: None of the three sources exists for that sub-image. Record a source ROI, or run Microscope Alignment on the base. The alignment is looked up as a macro-frame JSON first, then a derived/ sub-frame JSON (for no-macro bases that are themselves auto-registered stitches).
- **Objects missing after propagation**: Objects whose bounding box falls outside the target image bounds are clipped or filtered. This is expected.
- **Dialog auto-closes when switching images**: Fixed (2026-05-05) — the dialog no longer initOwners to the QuPath stage, so it stays open across image switches.
- **Empty class list on first open**: Toggle the direction and toggle back, or click "Refresh Classes" to rescan.
- Propagation can be run multiple times. Duplicate objects may accumulate -- clear the target hierarchy first if you want a clean propagation.

## See Also

- [Microscope Alignment](microscope-alignment.md) -- Create the alignment transform needed for propagation
- [Bounded Acquisition](bounded-acquisition.md) -- Acquire sub-images with automatic metadata
- [Existing Image Acquisition](existing-image-acquisition.md) -- Acquire from existing images with coordinate tracking
