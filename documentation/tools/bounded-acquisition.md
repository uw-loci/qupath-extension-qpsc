# Bounded Acquisition

> Menu: Extensions > QP Scope > Acquisition controls > Bounded Acquisition
> [Back to README](../../README.md) | [All Tools](../UTILITIES.md) | [All Workflows](../WORKFLOWS.md)

## Purpose

Acquire high-resolution images by defining stage coordinates directly. This workflow creates a new QuPath project and acquires a rectangular region of the slide. Use this when starting fresh without an existing overview image, when you know the stage coordinates of the region you want, or when setting up a new sample for imaging.

![Bounded Acquisition dialog](../images/Docs_BoundedAcquisition.png)

QPSC covers the chosen region with a tile grid and acquires every tile, here shown overlaid on detected specimens with labeled annotation boxes:

![Tile grid overlaid on a region, with labeled annotation boxes around individual specimens](../images/Docs_BoundedAcquisition_TileGrid.png)

The dialog does not block the rest of QuPath, so you can drive the Live Viewer while it is
open -- which is what **"Use Current Position as Center"** and **"Get Stage Position"** are
for, since both read the center of the Live Viewer field of view. Only one copy can be open
at a time; choosing the menu item again brings the existing window to the front.

## The window

The window opens at 880 x 700 (shorter on a short screen, so the buttons are never below its
edge). Across the top, a band in the modality's color names the window and the modality, with
the **?** help button at the right.

On the left, a list of sections: **Project & Sample**, **Hardware Configuration**,
**Acquisition Region**, **Autofocus**, **Modality-Specific Options**, **Z-Stack Options**,
**Time-Lapse Options** and **Summary**. Click one (or move with the Up and Down keys and press
Enter) to show it on the right; only one section shows at a time. Each item says what its section
needs:

| Mark in the list | Meaning |
|------------------|---------|
| Check mark | The section is complete. |
| Warning sign and **Fix** | A field in this section is missing or invalid. |
| **On** / **Off** | Z-Stack Options and Time-Lapse Options: whether that option is switched on. A Z-stack or time-lapse left on from the last run shows **On** here without opening its section. |
| Nothing | Modality-Specific Options when the modality has no options of its own. |

Two things stay in view whichever section is open:

- **The acquisition preview** in the colored band at the top, two figures per row: tile grid,
  total images, estimated time and storage, updated as you type.
- **The error list** under the section, while anything needs fixing. **Start Acquisition** stays
  grayed out until the list is empty. Each line names its section; click it to open that section.

**Summary** lists the key value of every section on one page, each with a link to its section,
and the full acquisition estimate (region, field of view, tile grid, angles or channels, images,
time, completion, storage). Read it before **Start Acquisition**.

The line at the bottom shows the microscope connection, the stage position (or "Stage position
unknown") and the modality and objective.

## Prerequisites

- Python microscope server running
- Microscope hardware initialized in Micro-Manager
- Valid microscope configuration file loaded
- Background images collected (recommended)

## Options

### Project & Sample

| Option | Type | Required | Description |
|--------|------|----------|-------------|
| Sample Name | TextField | Yes | Name for this acquisition (e.g., "MySample01"). Validated for cross-platform compatibility; invalid characters and Windows reserved names (CON, NUL, etc.) are blocked. |
| Projects Folder | Directory Picker | Yes* | Root folder for projects. Only required if no project is currently open. |

The dialog follows QuPath's open project while it is up. If you open or close a project after the dialog appears, the Project & Sample rows update to match, and Start Acquisition writes to the project open at that moment.

### Hardware Configuration

| Option | Type | Default | Description |
|--------|------|---------|-------------|
| Modality | ComboBox | From config | Imaging modality (e.g., ppm_20x, bf_10x). **Modality changes sync across all open dialogs** (Acquisition Wizard, Live Viewer Camera tab, Background Collection, Sample Setup, etc.), so selecting a modality here updates all other open dialogs' selectors automatically and drives the hardware via APPLYPR (filter cube, lamp, condenser, etc.). |
| Quick Start (link, next to Modality) | Hyperlink | - | Opens the Acquisition Wizard pre-focused on the current modality so prerequisite checklists (server, white balance, background, alignment, AF) can be run without leaving this dialog. |
| Objective | ComboBox | From config | Objective lens. List updates based on selected modality. **Objective changes sync across all open dialogs** (Acquisition Wizard, Live Viewer Camera Control, Background Collection, Existing-Image Acquisition, etc.), so selecting a new objective here updates all other open dialogs' selectors automatically. |
| Detector | ComboBox | From config | Camera/detector. List updates based on selected objective. |
| WB Mode | ComboBox | From preference | White balance mode (JAI cameras only): Off, Camera AWB, Simple, or Per-angle calibrated exposures (Simple and Per-angle appear only for PPM). Applies immediately on selection. Lives under Hardware (rather than Modality-Specific Options) because the choice is camera-specific and the underlying calibration set is loaded the moment the detector changes. |
| Background profile | ComboBox + Manage... | Active profile | The [background profile](background-profiles.md) for the sample setup on the stage now (carrier, slide source, medium). Shows the QuPath-wide active profile and sets it for every acquisition dialog; the background status for the chosen hardware sits beside it. (none) runs without background correction. When the profile keeps no white balance for the chosen PPM WB mode, the run asks first: **Use scope-wide white balance** or **Cancel**. |
| Flat-field correction | ComboBox + folder | Background images | Monochrome detectors only. **None**, **Background images**, or, for laser-scanning and widefield modalities (not BF+IF), **BaSiC profile**, with its folder. Use one or the other, not both; see [Background Profiles](background-profiles.md#basic-profiles-when-there-is-no-background-image). |
| Save raw tiles (no flat-field correction) | CheckBox | Unticked | For this run only: every tile is saved as the camera delivers it, with no background image and no flat-field profile applied. Corrected tiles are the recommended output; tick this only when you need the raw data. You are asked to confirm before the run starts (Cancel is the default). The box is unticked every time the window opens and is never remembered. Not shown for LC-PolScope. See [Acquiring raw tiles on purpose](background-collection.md#acquiring-raw-tiles-on-purpose). |

Only valid hardware combinations are shown via cascading selection.

A pixel-size warning appears at the top of the dialog if the active objective's microscope-config pixel size disagrees with what MicroManager reports for the currently-mounted optics. Acquiring under a mismatch produces tiles with wrong physical dimensions; resolve via the Setup Wizard or by re-running objective-calibration before continuing.

When the acquisition starts, QPSC compares the two pixel sizes again. More than 5% apart means the wrong objective is in the light path, and the acquisition is canceled. From 0.5% to 5% apart is treated as calibration drift: the acquisition goes ahead, the QuPath log gets a WARNING with both values, and a notification shows them once per session. Tile registration absorbs a drift that size, so the stitch still lines up, but the config value is worth re-measuring and updating (`pixel_size_xy_um` for the objective).

### Acquisition Region

Two input modes are available:

**Center Point + Size Mode:**

The center position defines the midpoint of the acquisition area. Tiles extend equally in all directions from this point.

| Option | Type | Description |
|--------|------|-------------|
| Center X (um) | Text | Center X coordinate of the acquisition region in micrometers |
| Center Y (um) | Text | Center Y coordinate of the acquisition region in micrometers |
| Width (um) | Text | Total width of the acquisition region in micrometers |
| Height (um) | Text | Total height of the acquisition region in micrometers |
| Use Current Position as Center | Button | Set center coordinates from the current stage position (Live Viewer field of view center). While connected, the button has a red halo whenever the stage is more than 1 um from the Center X / Center Y typed beside it (or those are empty), and its tooltip gives the stage position; pressing it, or typing the stage's coordinates, clears the halo. |
| Tile count | Display | Shown beside **Use Current Position as Center**: how many tiles the region will take at the selected objective and detector, e.g. `20 tiles (10 x 2)`. It includes the half-field margin on each side and the tile overlap, and matches **Tile Grid** in the acquisition preview in the band at the top. A region that fits inside one field takes a single tile centered on it, with no margin; the same holds for one direction alone, so a thin strip takes one row or one column. |

**Two Corners Mode:**

| Option | Type | Description |
|--------|------|-------------|
| Corner 1 X/Y | Text | First corner coordinates (um) |
| Corner 2 X/Y | Text | Opposite corner coordinates (um) |
| Get Stage Position | Button | Populate each corner from current stage position |
| Tile count | Display | Shown under the Corner 2 inputs; the same count as in Center Point + Size mode. |

### Modality-Specific Options

| Option | Type | Description |
|--------|------|-------------|
| Angle Overrides | Various | Modality-specific options. See below for details per modality. |
| Save as MicroManager MDA... | Button | Export the current bounding-box acquisition setup as a Micro-Manager MDA (Multi-Dimensional Acquisition) file. Requires sample name, projects folder, hardware configuration, and complete bounding-box coordinates. The MDA file can then be run directly in Micro-Manager to re-acquire the same region. |

**Brightfield Exposure Override:**

When using a brightfield modality, an exposure panel appears showing:
- **Live readout:** A display of the resolved acquisition values — the profile name, the exposure that will be used (with its source: Background Collection, last used, or override), and the illumination intensity. These values update live as you change the objective or detector, so you can verify what the acquisition will actually use before starting.
- **Resolution rule:** How the exposure is determined at acquisition time (the exposure in the active [background profile](background-profiles.md)'s background set for the current detector, magnification and WB mode, when background correction is on; otherwise the last unified exposure). A red warning appears in the readout if background correction is ON but not calibrated — in that case, acquisition will fail until Background Collection is run.
- **Override exposure (ms):** An optional field to pin a specific camera exposure for this run, bypassing the resolved value. Use this to correct an over-exposed ("blinding") acquisition without leaving the dialog.

⚠️ **Active warning dialog:** When acquisition starts, if the exposures differ from what the background was collected at, a confirmation dialog appears showing the mismatch. This is **non-blocking** — you can click "Proceed anyway" to continue, but flat-field correction will be applied against the wrong reference and tiles may show intensity/vignetting seams. Recommended: re-run Background Collection at the new exposure if you need proper flat-field correction.

**PPM Angle Selection & Exposure:**

When using a PPM modality, the acquisition dialog includes a **PPM Polarization Angles** panel with:

- **Angles to acquire (checkboxes):** Select which polarization angles are captured -- minus, zero, plus, and/or uncrossed. On first launch minus, zero, and plus are selected and uncrossed is off. Your angle selections persist across QuPath sessions, so your choices are automatically restored when the acquisition dialog reopens.
- **Live readout:** A display of the resolved acquisition values — the exposure (in milliseconds) that will be used for each selected angle. These values update live as you change the objective, detector, white-balance mode, or angle selections, so you can verify what the acquisition will actually use before starting.
- **Exposure times (auto-derived):** Exposure for each angle is automatically resolved using this priority: background flat-field exposure (so divide-correction matches) → config file exposure → persistent preferences. Users do not manually set exposures per angle.
- **Angle overrides (optional):** If "Override default angles for this acquisition" is checked, spinners for plus and minus angles allow one-time adjustment without changing the configuration.

The angle selection and override controls are set upfront in this dialog -- there is no per-image angle popup during acquisition. This design supports unattended multi-slide workflows.

**Orientation color image (LC-PolScope only):**

The LC-PolScope panel has an **Orientation color image** dropdown that chooses the color map of the display-only `orientation_color` image for the next runs. The choices are **As in the config** (the default; uses `reconstruction.display_colormap` from the microscope YAML), **Uniform lightness**, **PPM colors** (listed only when the config has a PPM hue calibration) and **HSV rainbow (OpenPolScope)**. The choice is remembered across QuPath sessions. It changes the tiles reconstructed from then on and never the retardance or orientation values; tiles already written keep their colors.

Next to it, **Full brightness at [nm] nm retardance** sets the retardance shown at full brightness in the orientation color image, and the top of the display range a stitched retardance image opens with. It starts at the config's `reconstruction.display_retardance_ceiling_nm` (20 nm by default), is remembered across sessions, and **Config (N nm)** returns to the config's value. Raise it for a mounting medium or a thicker section that gives more retardance than the default is made for. See [CHANNELS.md](../CHANNELS.md#5-the-lcpolscope-modality-type-liquid-crystal-polarization) for what each map shows.

**Dedicated focus channel (optional):**

Autofocus normally runs under whichever channel the previous tile happened to leave on the light path, so which channel focuses the run depends on acquisition order. Ticking **Focus on a dedicated channel** names one channel to focus on and gives it its own exposure and intensity:

| Option | Type | Description |
|--------|------|-------------|
| Focus on a dedicated channel | CheckBox | Off by default. When off, autofocus behavior is unchanged. |
| Channel | ComboBox | The channel every focus attempt uses. **It does not have to be one of the acquired channels** -- focusing on a bright, well-covered stain while imaging dim ones is the main use. |
| Focus exposure (ms) | Spinner | Exposure for focus frames only. A focus frame needs contrast, not image quality, so this is usually well below the imaging exposure and makes every focus attempt cheaper. |
| Intensity | Spinner | Illumination for focus frames only. Only sent for channels that declare an `intensity_property`. Hidden for LC-PolScope, whose focus frames use the exposure alone. |
| Test Focus Settings | Button | Applies exactly what autofocus will use -- that channel, exposure and intensity -- and opens the Live Viewer, so you can see the frame autofocus will score and focus on it with the Z controls before committing a run. |

The settings apply to the pre-acquisition focus search and to every per-tile autofocus. They never affect acquired images: the acquisition loop re-applies each channel's own hardware state and exposure before it snaps.

**Fluorescence / Widefield IF channel presets:**

When using a fluorescence-style modality with a channel library, a channel-preset bar appears below the per-channel checkbox and spinner fields:

| Option | Type | Description |
|--------|------|-------------|
| Preset Dropdown | ComboBox | Select a saved channel preset to apply its checked channels, exposures and intensities. Starts empty each time the dialog opens -- the spinners show each channel's own last-used values until you pick a preset, so a name is never shown for settings that are not loaded. The list refreshes when you open the dropdown, so a preset just saved in the Live Viewer appears without reopening the dialog. |
| Save... | Button | Capture the current checkbox and spinner state (which channels are checked, their exposure and intensity values) as a named preset. Preset names must be unique and under 40 characters. |
| Delete | Button | Delete the currently-selected preset. |

Presets are shared with the [Live Viewer](live-viewer.md) Camera tab, so a preset saved during acquisition setup in the bounded-acquisition dialog is immediately available in the Live Viewer, and vice versa.

The **Intensity** spinner's range comes from Micro-Manager when the microscope is connected: QPSC asks the device what values the channel's `intensity_property` accepts and limits the spinner to that (so a 0-100 LED will not accept 105). If the scope is offline, or the property has no numeric limits, the spinner keeps its default wide range and the hardware remains the final arbiter.

### Time-Lapse Options

The **Time-Lapse Options** section repeats the entire acquisition over multiple timepoints at a fixed interval. Its item in the section list says **On** while the time-lapse is switched on.

| Option | Type | Description |
|--------|------|-------------|
| Enable time-lapse acquisition | CheckBox | Turns the time-lapse loop on. When off, the acquisition runs once (no behavior change from earlier builds). |
| Timepoints | Spinner | Number of times the full region acquisition is repeated, at least 2. Digits only. |
| Interval (s) | Spinner | Seconds between the *start* of consecutive timepoints. |
| Autofocus off for time-lapse | CheckBox | On by default. While time-lapse is enabled, the run sends `--af-disabled`: no autofocus at any timepoint, whatever the autofocus settings and preferences say, so every timepoint is taken at the same Z. Clear it to refocus during the time-lapse as configured. |
| Timepoint projection | Dropdown | How the timepoints are combined, as the Z projection combines Z planes. **None** (default) keeps every timepoint: the stitched image is a time series. **Mean**, **Max Intensity**, **Min Intensity**, **Sum** or **Std Deviation** reduce each tile over the timepoints after the last one (for example **Mean** to average out noise), and the stitched image has one timepoint. With **Save raw tiles** on, the individual timepoints are kept in the raw folder; otherwise they are removed once the projection is written. LC-PolScope orientation images are never averaged (orientations are angles) and keep their timepoints. For PPM, **Mean** and **Sum** compute the birefringence once from the time-averaged +/- angle images instead of averaging each timepoint's birefringence: birefringence is a magnitude, so each frame's noise would otherwise remain as a positive floor. Both ways were tested on PPM 40x runs; the structure was the same and the background floor about 18% lower this way. **Max**, **Min** and **Std Deviation** reduce each timepoint's birefringence. |
| Order | Dropdown | Where the timepoints go relative to positions and Z planes. The dropdown shows the order's name; the line under it says what the order does. **Across the region** (default): each timepoint visits every position and takes its Z-stack there, then the next timepoint starts, which is the pattern for repeated rounds over a well plate. **Per position**: each position runs all its timepoints, each a full Z-stack, before the stage moves on; the interval counts from that position's first timepoint. **Per Z plane**: each Z plane of a position runs all its timepoints before Z moves to the next plane, so no Z move falls between the frames of a plane and short intervals are reachable; it needs the Z projection **None**, and a note under the options says so when it is not. With **Per position** and **Per Z plane**, only a position's first timepoint moves the stage and autofocuses; the rest image where it focused. The tile folders are the same for all three. |

Every timepoint is written to its own `t000/`, `t001/`, ... folder inside the angle or channel folder. Before 2026-11-11 each timepoint overwrote the same tile file, so only the last timepoint was kept.

The acquisition preview in the band at the top of the window folds the timepoint count into **Total Images** and the **Est. Time** estimate (an interval-bound run is timed as the time to start the last timepoint plus that timepoint's acquisition).

If one timepoint takes longer than the interval, **Start Acquisition** first shows a warning with both times and the run's total, and offers **Change settings** or **Start anyway**. See [Z-Stack / Time-Lapse](z-stack-timelapse.md) for details.

If a timepoint takes longer than the requested interval, the remaining timepoints start late. The first time this happens the server reports a one-time "falling behind" warning: QPSC shows a modal dialog over the progress monitor and -- if push notifications are configured -- sends an alert. The acquisition continues to completion; the warning is informational. The warning channel is best-effort and auto-disables against older servers that do not support it.

While a time-lapse runs, the progress window counts every timepoint. The positions line says which timepoint is in progress (for example "Positions acquired: 3 of 10 (timepoint 2 of 5)"), and the time left includes the waits between timepoints, not just the time per file. The wait is not counted as acquisition time. The stall check also allows for the interval, so a wait longer than the usual five-minute stall timeout does not close the window as stalled.

### Autofocus

Its own section between Acquisition Region and Modality-Specific Options, because every modality autofocuses.

| Option | Type | Description |
|--------|------|-------------|
| Autofocus | ComboBox | Autofocus strategy for this acquisition. **Default (from config)** uses the modality's binding in `autofocus_<scope>.yml`; the other choices (Dense, Sparse, Dark-field, Manual only) override it for this run only. |
| Sample is already in focus (skip initial focus search) | CheckBox | When checked, skips only the pre-acquisition autofocus search (the up-front stage movement to the first diagonal AF position, followed by a sweep to find focus). The initial search can take a minute or more and may land on the wrong optical plane. Per-tile autofocus and drift correction remain **unaffected** and continue to run normally. Tick this when you have just focused the field manually and want to preserve that Z position. This is narrower than the global "disable all autofocus" preference, which would kill both the initial search and per-tile corrections. |
| Benchmark AF methods (sweep vs streaming, per tile) | CheckBox | **Diagnostic mode.** When enabled, every tile runs both the sweep autofocus and the streaming autofocus, times each method, and applies **neither result** -- the stage stays at the pre-AF Z position. The server writes per-tile timing measurements to `af_benchmark.csv` in the acquisition output folder. The acquired images will drift out of focus since no autofocus correction is applied; use a small test grid (e.g., 3×3 tiles) and treat the images as throwaway. The CSV is the deliverable. This mode is off by default and does not persist across dialog opens. |
| Background drift correction | CheckBox + minutes | Shown for LC-PolScope; shown grayed out for fluorescence, which cannot correct it yet; hidden for every other modality. On, the server measures the retardance that builds up after the background was collected, on the glass in every tile and, every **Revisit the background spot every** minutes (0 = never), at the stage position (X, Y and Z) where the background was collected. After the last tile it writes `driftcorr_retardance`, `driftcorr_orientation` and `driftcorr_orientation_color`, which are stitched beside the original images; the originals are not changed. Needs a background collected after the latest calibration, and is skipped with a warning without one. Saved when you start a run (or save a workflow) and used by later runs until you change it; a change in a dialog you cancel is not kept. Under every section, above the buttons, the line **Background drift correction: ON, background spot every 10 min** (or **OFF**) shows what the run will use, whichever section is open. Every change is written to the QPSC log with the dialog that made it, and each stitched image records the setting (see [Troubleshooting](../TROUBLESHOOTING.md#stitch-record-how-an-image-was-produced)). It is sent on every LC-PolScope run, so it overrides the microscope YAML's `reconstruction.drift_correction` (whose glass thresholds still apply). Needs the microscope server of 2026-11-20 or later; an older server ignores it. |

### Acquisition Preview

The band at the top of the window shows **Tile Grid**, **Total Images**, **Est. Time** and **Est. Storage**; the **Summary** section shows every field:

| Field | Description |
|-------|-------------|
| Region | Calculated size in millimeters |
| Field of View | FOV dimensions for selected hardware |
| Tile Grid | Number of tiles (X x Y) and overlap percentage |
| Angles | Number of angles for the modality |
| Total Images | Total images to be acquired |
| Est. Time | Rough time estimate, marked "(based on previous acquisitions)" once this install has timed an acquisition, or "(estimate)" until then. It counts the PPM angles that are ticked, and for channel modalities the channels ticked under **Customize channel selection for this acquisition** (every configured channel when that is off). It updates as you change that selection or the Z-stack. |
| Est. Completion | Estimated completion date and time in local format (e.g., "Tue May 20, 14:30") |
| Est. Storage | Rough storage estimate |

**Stage Map visualization:** If the [Stage Map](stage-map.md) window is open, a translucent green rectangle shows the acquisition bounding-box region in real-time as you adjust the coordinates and region size. This helps you visualize the acquisition area relative to the slide and stage boundaries before starting acquisition.

## Workflow

### Step 1: Bounded Acquisition window

Go through the sections in the list on the left: fill in the sample name, select the hardware, define the acquisition region, and set any autofocus, modality, Z-stack or time-lapse options. Check the **Summary** section, then click **Start Acquisition** (bottom right). If it is grayed out, the list above the preview says what is missing.

To save the set-up instead of acquiring, click **Save Workflow**. It writes each region's set-up to `<projects folder>/<sample>/workflows/<scan type>_<region>.json`, lists the files in a **Workflow Steps Saved** window, and acquires nothing. Run saved steps later from **Acquisition controls > Workflow Chain...** (see [UTILITIES](../UTILITIES.md)). Each replayed step is stitched and added to the open project once it has acquired.

### Step 2: Acquisition Progress

After clicking **Start Acquisition**, the progress monitor appears showing:

- Current tile number / total tiles
- Progress bar
- Current stage position
- Elapsed time
- An **Autofocus** section once the microscope starts a search: what it is for ("Initial focus", "Tile 12 of 80"), its step and Z, a plot of focus score against Z with the best score marked, and the result. It needs a microscope server that answers AFTRACE (2026-10-28 or later); an older server shows nothing new.

During acquisition:

- Stage moves to each tile position
- Camera captures image(s) at each position
- For PPM: rotates through all angles at each position
- Autofocus runs periodically based on settings
- Cancel is available (partial tiles will be saved)

### Step 3: Stitching

After all tiles are captured, automatic stitching begins:

- Tiles are aligned using overlap regions
- Pyramidal image is created for efficient viewing
- Output format determined by preferences (OME-TIFF or OME-ZARR)
- Do not interact with QuPath during stitching
- Stitching time depends on tile count (typically 2-10 minutes)
- Temporary tiles may be kept, zipped, or deleted per preferences

### Step 4: Completion

- Stitched image is automatically added to the project
- Image opens in QuPath viewer
- Metadata is populated with acquisition details
- Temporary tiles are handled per preferences
- **A per-slide stage alignment is registered automatically** (see below)

![Acquisition progress dialog](../images/Docs_AcquisitionWorkflowProgress.png)

## Output

- A new QuPath project (if none was open)
- Stitched pyramidal image (OME-TIFF or OME-ZARR) added to the project
- Acquisition metadata stored in project
- Temporary tile images (handled per preference settings)
- `af_trace.ndjson`: every autofocus search the run made, as it ran (written by the microscope server beside the tiles, so it goes with them: deleted if tile handling is set to delete them, zipped with them under zip)
- Per-slide alignment JSON in `{project}/alignmentFiles/{imageName}_alignment.json`

**Project Entry Grouping:** When acquiring with a modality that uses multiple angles (e.g., PPM 10x with 4 angles) or multiple channels, the resulting entries are grouped together under a single base-image name in the QuPath project sort. For example, a PPM 10x bounded acquisition appears as `bounds_ppm_10x_1` with all 4 angle entries logically grouped together, rather than as 4 separate ungrouped rows. Subsequent acquisitions of the same region use distinct base-image names (`bounds_ppm_10x_2`, etc.) for clear separation in the project. A stage-bounds run has no parent entry: its images do not join the collection of whatever image happens to be open in the viewer, and all of its outputs share one image collection of their own.

## Automatic Stage Alignment

Because you supplied the stage bounds directly, QPSC already knows how every pixel in the stitched image maps to a physical stage position — no manual 3-point alignment is required. When the stitched file is imported, the workflow writes a pixel -> stage affine transform keyed by the stitched image's file name.

**What you can do with it immediately:**

- Open the stitched image and draw an ROI anywhere.
- Click **Go to centroid** in the Live Viewer (Navigate tab). The button is enabled as soon as the new image is opened — you do not have to run Microscope Alignment first.
- Double-click any point in the Live Viewer to center the stage there.

The alignment is scoped to the current project. If you re-open the same image in a different project you will need to either re-register it (e.g. via a new BoundingBox acquisition over the same region) or use the Microscope Alignment workflow to add a manual one.

**When auto-alignment does NOT fire:**

- Annotation-based acquisitions from the **Existing Image Acquisition** workflow — those inherit their parent macro image's alignment and do not need a standalone registration.
- Multi-channel widefield IF / BF+IF acquisitions where the channel merge fails: in the fallback path each per-channel pyramid is registered independently under its own file name, so Go-to-centroid still works when you open any one of them.

## Tips & Troubleshooting

| Issue | Cause | Solution |
|-------|-------|----------|
| "Connection refused" | Server not running | Start Python microscope server |
| Stage does not move | Hardware not initialized | Check Micro-Manager |
| Black images | Exposure too short or lamp off | Check illumination and camera settings |
| Stitching fails | Insufficient disk space | Free disk space and retry |
| Invalid sample name | Special characters or reserved names | Use only letters, numbers, underscores, and hyphens |

## See Also

- [Existing Image Acquisition](existing-image-acquisition.md) - Acquire from annotated regions on an existing image
- [Microscope Alignment](microscope-alignment.md) - Create coordinate transforms for image-to-stage mapping
- [Camera Control](camera-control.md) - Verify camera settings before acquisition
- [Background Collection](background-collection.md) - Collect flat-field correction images
- [Live Viewer](live-viewer.md) - Verify microscope communication and positioning
- [Communication Settings](server-connection.md) - Configure server connection and alerts
