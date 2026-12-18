# Existing Image Acquisition

> Menu: Extensions > QP Scope > Acquisition controls > Acquire from Existing Image
> [Back to README](../../README.md) | [All Tools](../UTILITIES.md) | [All Workflows](../WORKFLOWS.md)

## Purpose

Acquire high-resolution images of specific regions annotated on an existing macro/overview image. Annotations drawn in QuPath define the regions to scan, and a coordinate transform maps image positions to physical stage positions. Use this when you have a macro image of your slide and want to acquire targeted regions of interest.

![QuPath project with an existing overview image open: a red annotation around one specimen marks a region selected for high-resolution acquisition, with the project image list at left](../images/Docs_ExistingImage_FluorescenceProject.png)

The acquisition window works like [Bounded Acquisition](bounded-acquisition.md#the-window): a list of sections on the left (**Project & Sample**, **Hardware Configuration**, **Alignment**, **Refinement**, **Autofocus**, **Modality-Specific Options**, **Z-Stack Options**, **Time-Lapse Options**, **Summary**), one section shown at a time, with a check mark on each complete section, a warning and **Fix** on a section with a missing or invalid value, and **On** or **Off** on Z-Stack and Time-Lapse. **Refinement** says **Not used** with manual alignment. The acquisition preview (annotations, images, estimated time and storage) sits in the colored band at the top, two figures per row. Under every section stay the list of what still needs fixing (each line opens its section) and the **Next:** line. **Summary** lists the key value of every section. The bottom line shows the microscope connection, the stage position and the modality and objective.

The dialog does not block the rest of QuPath. Only one copy can be open at a time; choosing the menu item again brings the open one to the front. The dialog is built for the image that was open when it appeared: if you open another image or project while it is up, the start button is disabled with a message saying so. Cancel, open the image to acquire from, and start again.

The start button is named for what follows, because acquisition is the last step, not the first: **Align and Acquire...** on a single slide, and **Set Up This Slide...** in a multi-slide batch's set-up pass, which aligns and refines the slide but acquires nothing until **Step 2: Acquire All Set-Up**. A line under the preview spells the steps out from the choices in the dialog, for example *Next: place the slide with the preset 'Ocus40_to_PPM', refine on one tile, then acquire 3 regions.* It changes as you change the alignment or refinement choice.

![Existing Image Acquisition dialog -- top section](../images/Docs_ExistingImage_ConsolidatedDialog.png)

![Annotation class selection dialog](../images/Docs_AnnotationAcquisition.png)

## Prerequisites

- QuPath project open with an image entry and annotations defining regions to acquire
- Valid coordinate alignment between image and stage (see [Microscope Alignment](microscope-alignment.md))
- Python microscope server running

### Macro Image Requirement for Scanner-Preset Alignment

The **"Use existing alignment"** option with saved scanner presets requires a macro image to be reachable from the current entry. The scanner-preset path runs green-box detection on the macro to localize the whole-slide image on the microscope slide. Sub-images acquired by prior QPSC workflows (Bounded Acquisition, etc.) typically do not have a reachable macro, so in those cases the scanner-preset combo is disabled.

When a macro is not available, you can still use:
- **Slide-specific alignment** (if available) — QPSC-acquired images automatically carry alignment metadata from their acquisition stage coordinates. Even without an explicit saved JSON alignment file, QPSC stitches are recognized and can be used directly. For other images, manual alignment creates a JSON file that remains available for future acquisitions on the same slide.
- **Manual alignment** — create a new alignment or re-run the Microscope Alignment tool on the current image.

### Sub-Image Requirements

When acquiring from a sub-image (an image created by a prior Bounded Acquisition or Acquire from Existing Image workflow), the sub-image entry must have **objective metadata**. This records which microscope objective was used when the sub-image was originally acquired, and is critical for accurate coordinate transformation on subsequent acquisitions.

If you see a dialog titled "Sub-image Missing Objective -- Workflow Canceled," the opened sub-image lacks this metadata. To fix, either:
1. **Re-acquire the sub-image** using the current workflow, which will stamp the objective on import.
2. **Hand-edit the project entry metadata** to add the correct objective name (advanced; not recommended unless you know the original objective).

If you see a dialog titled "Sub-image Objective Mismatch," the sub-image was acquired at a different objective than the wizard's current setting. The mismatch shifts every tile by half the field-of-view difference between the two objectives. Recommended: cancel, switch the wizard to the entry's objective, or re-acquire the sub-image at the desired objective.

## Options

### Sample Setup

| Option | Type | Required | Description |
|--------|------|----------|-------------|
| Sample Name | TextField | Yes | Name for acquired images. Defaults to current image name. |
| Projects Folder | Directory Picker | Yes* | Root folder for new projects, as in Bounded Acquisition. Must be a full path. Only required if no project is currently open; with no project open, the start button stays disabled until the folder is valid. |
| Use Existing Project | Auto | - | If a project is open, images are added to the current project. If no project is open, you will be prompted to create or select one. |

### Alignment Selection

The workflow offers three paths to align the image with the microscope stage:

| Option | Type | Description |
|--------|------|-------------|
| Use Existing Alignment | RadioButton | Select from previously saved scanner-preset transforms. **Requires a macro image** — if unavailable, slide-specific alignments (below) are used instead. If neither scanner presets nor slide-specific alignment is available, you must choose manual alignment. |
| Manual Alignment | RadioButton | Create a new alignment using the Microscope Alignment workflow. Does not require a macro image. |
| Refinement Options | - | After selecting an alignment method, choose whether to refine it with zero, one, or multiple reference tiles before acquiring the full region. |

When scanning from a sub-image that lacks a macro, the "Use Existing Alignment" option may display available scanner transforms but the combo will be disabled (grayed out). Slide-specific alignments saved during prior QPSC acquisitions remain available as alternatives to manual alignment.

Selected transforms are validated before use. Invalid transforms show a warning and allow reselection.

**Preset Selection and Age Display**

When multiple saved scanner presets are available, the dialog preselects the **newest one by creation date**. This ensures that after you save a fresh alignment, the next acquisition step uses that new preset by default rather than one saved months ago that might sort first alphabetically.

Below the combo, a line shows when the selected preset was saved, for example "Saved transform: saved 2026-10-21 (today)". It is green under 14 days, amber under 90 days and red after that, the same 14 days at which the Acquisition Wizard's alignment row turns amber.
- The line reports age only. A preset stores no fit quality, so there is no score to show, and a just-saved preset reads "(today)" in green.
- Age does not tell you whether the transform still matches the stage. After a stage re-zero, a preset of any age is wrong: re-align, or verify with Single-Tile Refinement.

**Cross-Scope Alignment:** If no per-slide alignment exists for the active microscope but one was built for another microscope on the same sample, the system can compose an alignment through the shared macro frame. When successful, a modal dialog appears explaining that cross-scope alignment is approximate and asking you to confirm before proceeding. The refinement options are automatically disabled for cross-scope acquisitions (see Refinement Options below). After acquisition, run Microscope Alignment on this microscope to build a native target-scope alignment that future acquisitions can reuse without composition.

If alignment records from other microscopes exist but *cannot* be composed through a shared scanner preset to the active scope, a non-modal info dialog appears listing how many records were considered. This typically means the microscopes use incompatible scanner-preset bridges, or the macro-frame alignment was built on a scope whose presets do not overlap with the active scope. In this case, run Microscope Alignment on the active microscope to build a native alignment for this slide.

### Refinement Options

| Option | Description |
|--------|-------------|
| No Refinement | Use saved transform directly (fastest). Best when transform is known to be accurate. Default when a prior QPSC acquisition has auto-registered alignment on the current slide. |
| Single-Tile Refinement | Refine alignment using one reference tile. Corrects only the offset (translation). Quick adjustment for minor drift or when a slide has been removed and re-seated since the last acquisition. The corrected alignment is saved for subsequent acquisitions. Also the default whenever a saved scanner preset is used — verifies it on this slide in 2–3 minutes before full acquisition. |
| Multi-Tile Refinement | Refine alignment using 2 or more reference tiles spread across the slide. Solves for a rotation + scale correction (not just offset), essential when a slide sits rotated in its holder slot. Faster than full manual alignment because it starts from your existing alignment. The dialog displays the recovered rotation and scale as diagnostics (non-zero rotation confirms slide play; scale far from 1.0 suggests a pixel-size/objective mismatch). **If the correction appears implausibly large** (rotation > 10° or scale < 0.9 / > 1.1), a red warning appears: the base alignment does not match the stage (e.g., axis swap or wrong orientation). Re-check the alignment before saving; you can still proceed if you are confident. Time: 4–6 minutes. |
| Click the Stage Position | Center the stage on a spot you can find on the slide image, such as a tissue corner, a scratch or an edge, then **Shift+click** that same spot on the slide image in QuPath or on the Stage Map's slide overview, and press **Use this**. Corrects only the offset (translation), like Single-Tile Refinement; rotation, scale and flip stay those of the alignment it starts from (the scanner preset and green box, or the slide's own saved alignment). A click on the slide image is as accurate as your click and how well the spot is centered; a Stage Map click is only as accurate as the macro image (tens of micrometers) and the map's placement of it. The corrected alignment is saved for this slide. No tile to pick and no SIFT. Time: about 1 minute. |
| Full Manual Alignment | Create new transform with multiple points. Use the first time or after hardware changes. Always available as an explicit choice, even for aged alignments. |

**Automatic Recommendation by Alignment Age or Insert Change:** The dialog shows an automatic recommendation based on the saved alignment's last-refinement date and whether it was built for the current stage insert. The recommendation pre-selects its option only until you click a refinement option; after that it updates the text only, and the option you clicked is the one that runs at Start, even if you change the transform combo afterwards:
- **"Proceed without refinement"** — The open slide already has an alignment auto-registered by a prior QPSC acquisition on this microscope.
- **"Single-tile refinement"** — A saved scanner preset is in use. For a preset 90 days old or more, the message adds that it is that many days old and suggests Full manual to re-align from scratch.
- **"Single-tile refinement"** — During multi-slide batch acquisition (Multi-Slide Acquisition workflow), when a saved alignment was created on a *different* stage insert than the one currently in use (e.g., an alignment from a single-slide layout but the microscope now has a multi-slide holder). The dialog explains that the previous alignment cannot be trusted because the slide's position in the holder has changed, and single-tile refinement will establish a fresh alignment for the current mount.
- **Click the stage position** is never auto-recommended, and neither is Full manual. The recommendation suggests No Refinement (the slide has its own alignment), Single-tile (a scanner preset, or a fresh alignment for the holder) or Multi-tile (a fresh alignment in a multi-slot vertical holder, where slides have play in their slots). Otherwise choose Multi-tile yourself when the holder lets slides shift or rotate in their slot. Multi-tile refinement captures 2+ spread reference points and solves a rotation + scale correction, eliminating the "perfect at one tile, drifting elsewhere" problem that single-tile cannot fix. Much faster than full manual re-alignment because it starts from the existing alignment.

**Saved Alignment Objective Mismatch Advisory:** If you load a saved alignment that was created at a different objective than your wizard's current setting, the system checks whether the mismatch poses a real risk. Going to a coarser objective (lower magnification, e.g., 40x alignment → 10x acquisition) is safe: the linear transform is preserved and any refinement translation shrinks to a fraction of the new tile. Going to a finer objective (higher magnification, e.g., 10x alignment → 40x acquisition) extrapolates the refinement translation across multiple tiles and risks misalignment. A modal dialog appears only in the risky case (finer objective), explaining that refinement translations are tied to the objective's tile geometry. You can continue with the loaded alignment or cancel to adjust the wizard's objective or re-align. (Note: this is distinct from a sub-image entry's objective mismatch, which is checked separately and has its own advisory.)

**Legacy Alignment Flip-Frame Advisory:** If you load an alignment JSON that was saved before flip-frame tracking was introduced (no `flipMacroX` / `flipMacroY` fields in the JSON file), and the active microscope has any saved preset requiring a flipped sibling (meaning flip matters for some scanner-on-this-scope pairing), a modal dialog appears. The dialog explains that we cannot determine whether the saved transform was built in a flipped or unflipped frame, and reusing it risks applying the wrong frame to your coordinates. Recommended: cancel and re-run Microscope Alignment for this slide to rebuild the JSON with flip-frame metadata. You can continue with the legacy alignment at your own risk if you are confident the frame is correct.

**Cross-Scope Alignment Refinement:** When a cross-scope alignment is composed (see Alignment Selection above), refinement options are automatically disabled. Single-tile and full manual refinement on the target scope would mis-frame the composed transform that was built in the source scope's coordinate system. If you need refinement after a cross-scope acquisition, the recommended approach is to run Microscope Alignment on the target microscope to build a native alignment that is properly framed in that scope's coordinates. Future acquisitions using that native alignment can then use refinement normally.

### Annotation Class Selection

| Column | Type | Description |
|--------|------|-------------|
| Select | CheckBox | Include/exclude this annotation class |
| Class Name | Label | Annotation classification name |
| Count | Label | Number of annotations with this class |
| Preview | Color Swatch | Color of the annotation class |

Select All / Deselect All buttons are available for convenience.

### Points annotations: a list of positions, not stitched

An annotation drawn with QuPath's **Points** tool is a list of positions rather than an area. Each
point gets one tile centered on it, visited in the order the points were placed, and all the points
of one Points annotation form one region. With a time-lapse in the default order (across the
region), every point is imaged at each timepoint before the next timepoint starts, which suits
revisiting a few spots on a slide for hours. A Points region is never stitched: its tiles stay in
`<sample>/<scan type>/<annotation name>/` and a notification names the folder. A run that includes
a Points region keeps all its tiles, whatever **Tile Handling Method** says (Delete or Zip would
otherwise remove its only images). Like any annotation, a Points annotation is acquired only when
its class is ticked under Annotation Class Selection: an unclassified one is skipped, so give it a
class (for example Tissue) first. The preview counts one tile per point. Use several Points annotations
for separate groups of positions; each is acquired as its own region, one after another. A Points step saved with **Align and Save Workflow...** is
still stitched when it is replayed in a Workflow Chain.

### Hardware Configuration

| Option | Type | Default | Description |
|--------|------|---------|-------------|
| Modality | ComboBox | From config | Imaging modality (e.g., ppm_20x, bf_10x). **Modality changes sync across all open dialogs** (Acquisition Wizard, Live Viewer Camera tab, Background Collection, Sample Setup, etc.), so selecting a modality here updates all other open dialogs' selectors automatically and drives the hardware via APPLYPR (filter cube, lamp, condenser, etc.). |
| Quick Start (link, next to Modality) | Hyperlink | - | Opens the Acquisition Wizard pre-focused on the current modality so prerequisite checklists (server, white balance, background, alignment, AF) can be run without leaving the dialog. |
| Objective | ComboBox | From config | Objective lens for this modality. **Objective changes sync across all open dialogs** (Acquisition Wizard, Live Viewer Camera Control, Background Collection, etc.), so selecting a new objective here updates all other open dialogs' selectors automatically. |
| Detector | ComboBox | From config | Camera/detector combination |
| WB Mode | ComboBox | From preference | White balance mode (JAI cameras only): Off, Camera AWB, Simple, or Per-angle calibrated exposures (Simple and Per-angle appear only for PPM). Applies immediately on selection. Listed under hardware (rather than under acquisition options) because the choice is camera-specific and matches the underlying calibration set. |
| Background profile | ComboBox + Manage... | Active profile | The [background profile](background-profiles.md) for the sample setup on the stage now (carrier, slide source, medium). Shows the QuPath-wide active profile and sets it for every acquisition dialog. (none) runs without background correction. When the profile keeps no white balance for the chosen PPM WB mode, the run asks first: **Use scope-wide white balance** or **Cancel**. |
| Flat-field correction | ComboBox + folder | Background images | Monochrome detectors only. **None**, **Background images**, or, for laser-scanning and widefield modalities (not BF+IF), **BaSiC profile**, with its folder. Use one or the other, not both; see [Background Profiles](background-profiles.md#basic-profiles-when-there-is-no-background-image). |
| Save raw tiles (no flat-field correction) | CheckBox | Unticked | For this run only: every tile is saved as the camera delivers it, with no background image and no flat-field profile applied. Corrected tiles are the recommended output; tick this only when you need the raw data. You are asked to confirm before the run starts (Cancel is the default). The box is unticked every time the window opens and is never remembered. Not shown for LC-PolScope. See [Acquiring raw tiles on purpose](background-collection.md#acquiring-raw-tiles-on-purpose). |
| Angle Overrides | Various | - | Modality-specific angle controls (if applicable) |

**Brightfield Exposure Readout:**

When using a brightfield modality, a live readout appears showing the resolved acquisition values — the profile name, the exposure that will be used (with its source: Background Collection, last used, or override), and the illumination intensity. These values update live as you change the objective or detector, so you can verify what the acquisition will actually use before starting. A red warning appears in the readout if background correction is ON but not calibrated — in that case, acquisition will fail until Background Collection is run.

**PPM Angle Selection & Exposure:**

When using a PPM modality, the Modality-Specific Options section includes angle selection checkboxes and a **live readout** showing the resolved acquisition values — the exposure (in milliseconds) that will be used for each selected angle. These values update live as you change the objective, detector, white-balance mode, or angle selections, so you can verify what the acquisition will actually use before starting.

**Focus on a dedicated channel:** on a channel modality, the channel picker offers the same option as Bounded Acquisition. Ticking it runs every autofocus attempt on the chosen channel at its own focus exposure (and intensity, where the channel has one), so a slow camera setting does not make each focus step slow. It is enabled once **Customize channel selection** is ticked; the LC-PolScope state picker always has it, and its Intensity field is hidden because the states have no intensity control. See [CHANNELS.md](../CHANNELS.md#dedicated-focus-channel-optional).

**Orientation color image (LC-PolScope):** the LC-PolScope panel has an **Orientation color image** dropdown, the same as in Bounded Acquisition: **As in the config**, **Uniform lightness**, **PPM colors** (only when the config has a PPM hue calibration) or **HSV rainbow (OpenPolScope)**. It is remembered across sessions and affects only tiles reconstructed from then on.

Next to it, **Full brightness at [nm] nm retardance** sets the retardance shown at full brightness in the orientation color image and the top of the display range a stitched retardance image opens with. It starts at the config's `reconstruction.display_retardance_ceiling_nm` (20 nm by default), is remembered across sessions, and **Config (N nm)** returns to the config's value. See [CHANNELS.md](../CHANNELS.md#5-the-lcpolscope-modality-type-liquid-crystal-polarization).

**Autofocus**, **Modality-Specific Options** and **Z-Stack Options** are sections of their own. Autofocus holds the autofocus profile, which applies to every modality, and, for LC-PolScope, the **Background drift correction** checkbox and its revisit interval (the same control as in [Bounded Acquisition](bounded-acquisition.md#autofocus); grayed out for fluorescence, hidden for other modalities). For LC-PolScope the line **Background drift correction: ON ...** or **OFF** under every section shows what the run will use; the choice is saved when you press **Align and Acquire...** or **Align and Save Workflow...**, not when you cancel. Modality-Specific Options holds the modality's own controls. The figure, taken on the demo microscope, shows brightfield, which has a single exposure and an override. With PPM the same section shows the polarization angle checkboxes and their per-angle exposures, and Z-Stack Options adds a loop-order choice, since there are angles to order:

![The AUTOFOCUS pane with the autofocus profile selector, the Modality-Specific Options pane with the brightfield exposure readout and override, and the Z-Stack Options pane with Z range, Z step, projection and stitched output](../images/Docs_ExistingImage_Modality_Zstack.png)

### Acquisition & Stitching Options

| Option | Type | Default | Description |
|--------|------|---------|-------------|
| Stack given as | Radio buttons | Center and distance | **Center and distance**: the Z of the middle of the stack and how far it reaches each way. **Top and bottom**: the Z of the two ends, in either order. Shared with Bounded Acquisition. |
| Center Z (um) / Use current Z | Text field, Button | The stage's Z when the dialog opens | Stage Z of the middle of the stack. **Use current Z** reads the stage again. Left empty, the stack is centered on the Z the stage is at when the run starts. Not saved between sessions. Used only when autofocus is off for the run; with autofocus on, each stack is centered on the focus found at its tile. If the stage has moved more than half a step (and at least 0.2 um) from this value when you press Start, QPSC asks which Z to use. |
| Distance each way (um) | Spinner | From preference (10) | How far the stack reaches below and above its center. The largest value it accepts is half the stage's Z travel, `stage.limits.z_um.high` minus `low` in the microscope configuration. |
| Top Z / Bottom Z (um) / Set to current Z | Text fields, Buttons | Empty | The stage Z of each end of the stack, for **Top and bottom**. Focus on one end in the Live Viewer and press **Set to current Z**, then do the same for the other. Start is refused until both are set. Not saved between sessions. |
| (stack summary) | Text | - | The number of planes and, when autofocus is off and the center is known, the first and last Z and the Z the stack starts at, for example "6 planes from Z = -26.50 to -25.50 um (center -26.00), starting at -26.50". |
| Autofocus off for Z-stacks | CheckBox | On | A Z-stack runs without autofocus, whatever the autofocus settings and preferences say, so an autofocus cannot move the stack away from the Z set here. Clear it to autofocus as configured and center each stack on the focus found. Has no effect when Z-stack is off. |
| Z step (um) | Spinner | From preference (2) | Distance between Z planes, 0.1 to 50 um. |
| Z-Stack Projection | ComboBox | From preference | When acquiring Z-stacks, how to reduce the slices: Max, Min, Sum, Mean, Std, Extended Depth of Field, or **None** (preserve the full Z-stack as a multi-dimensional stitched image instead of projecting to 2D). Projection is applied on the microscope server during acquisition. See [Z-Stack / Time-Lapse](z-stack-timelapse.md) for full Z-stack configuration. |
| EDF settings... | Button | - | **Enabled only when Extended Depth of Field projection is selected** (the button is always visible, grayed out otherwise). Opens a dialog to configure EDF parameters: sharpness metric (tenengrad, modified_laplacian, or variance), averaging window size (pixels), and focal-surface smoothing (median filter; 0 disables). Defaults are reasoned starting points, not measured optima — the right values depend on pixel size, camera noise, and sample focal structure. See [PREFERENCES > Extended Depth of Field](../PREFERENCES.md#extended-depth-of-field-edf) for full parameter descriptions. |
| Time-lapse (Time-Lapse Options section) | CheckBox, Spinners, ComboBox | From preference (off) | Repeat every region over a number of timepoints, a set interval apart, and choose a **Timepoint projection** (None keeps a time series; Mean, Max Intensity, Min Intensity, Sum or Std Deviation give one image per tile). The same options and preferences as [Bounded Acquisition](bounded-acquisition.md#time-lapse-options); the preview's image count and time include the timepoints. The **Order** choice (across the region, per position, per Z plane) and **Autofocus off for time-lapse** (on by default: every timepoint at the same Z, no autofocus) are described there too. Each annotation is acquired as its own region, one after another, so with one annotation per well each well runs all its timepoints before the next well starts; to revisit every well at each timepoint, the wells have to be one region. |
| Stitched output | ComboBox | Single combined file | How to group stitched channels into files for multi-channel acquisitions. **Single combined file** merges all channels (except those marked "Split" in the channel picker) into one multichannel OME-TIFF, imported as a single entry. **Separate file per channel** writes every channel as its own stitched file, each imported as a separate entry. Per-channel "Split" checkboxes (when "Customize" is enabled in the channel picker) can override this global setting, writing individual channels as separate files even when "Single combined file" is selected. See [Preferences > Stitched output organization](../PREFERENCES.md#stitched-output-organization-multi-channel-acquisitions) for more details. |

### MDA Export

After configuring modality, objective, and detector, you may export the planned acquisition as a set of MicroManager MDA files instead of starting acquisition immediately. This is useful when you want to hand off the acquisition plan to Micro-Manager for execution outside of QuPath.

**Prerequisites:**

- **Alignment must be run first.** The stage coordinates in the exported `.pos` file require the full-resolution → stage transform established by the Alignment Selection step (either manually or via "Acquire once"). Without alignment, the button will show an error: "No stage alignment is available yet, so stage coordinates cannot be computed. Run the alignment step (or acquire once) first." This ensures the exported MDA positions match the coordinates that the acquisition workflow itself would write.

**To export MDA files:**

Click the **"Save MDA..."** button in the dialog footer. Before writing, a small **tile field-of-view prompt** appears, pre-filled with the camera field of view for the selected objective/detector:

- **Width / Height (um):** the tile size the positions are generated for. Accept the default to reproduce the acquisition's own tiling exactly, or enter a different field size to tile the annotations for another device — for example, handing the position list to the **MicroManager laser scanner**, whose scan field differs from the camera. This affects the exported `.pos` positions only; it never changes the real camera acquisition.
- **Apply tile overlap:** when ticked, the current tile-overlap preference is applied between tiles; when unticked, tiles abut with 0% overlap.

On **Export**, the button writes one MDA file set per selected annotation:
- `MDA_<region>.txt` — acquisition parameters
- `MDA_<region>.pos` — stage positions (at the chosen field of view)
- `MDA_<region>.NOTES` — metadata

The exported `.pos` file uses the same stage-coordinate transform used by the acquisition workflow itself, so hand-off execution in MicroManager will place tiles at the same stage positions.

The dialog remains open after export, so you can still start the run or Cancel as needed.

### Save as a Workflow Step

**Align and Save Workflow...** goes through the same alignment, refinement and tiling as **Align and Acquire...**, then writes each region's set-up to `<projects folder>/<sample>/workflows/<scan type>_<region>.json` instead of acquiring, and lists the files in a **Workflow Steps Saved** window. Run saved steps later from **Extensions -> QP Scope -> Acquisition controls -> Workflow Chain...**, which runs them in order with no dialogs. The button is not offered in a multi-slide set-up pass. Each replayed step is stitched and added to the open project once it has acquired.

The same MDA export action is also available in the per-modality hardware configuration panels (in the modality TitledPane), but the footer button provides a more discoverable entry point.

## Behavior

When acquiring from a multi-slide project, the progress panel displays the active plan and per-axis counters. During the interactive Setup phase (alignment and refinement), the panel automatically **collapses** when you click into another window (such as an alignment dialog or the Stage Map), keeping it out of your way. When collapsed, the panel floats on top as a thin bar so it can never be buried behind other windows — the **Expand** button is always reachable with one click. During the unattended Acquire phase, auto-collapse is disabled so the progress panel stays visible so you can watch the acquisition progress. You can also manually click the **Collapse** button to collapse or expand the panel at any time.

## Workflow

### Startup Check: Source Microscope Mismatch

When you start this workflow, QPSC checks whether the opened image's `source_microscope` metadata matches the active microscope. If they disagree, the system uses the `acquired_on_microscope` metadata (when present) to decide what to do:

**Silent auto-resolution:** The system can resolve many mismatches without user intervention:

- **Wrong tag detected:** If `acquired_on_microscope` matches the active microscope, the image was acquired on this scope — the `source_microscope` tag is stale from a prior operation. The system silently corrects the tag in place and proceeds without showing a dialog.
- **Genuine cross-scope detected:** If `acquired_on_microscope` is present but differs from the active microscope, the image truly was acquired on a different scanner. The system silently proceeds using that source scanner's preset for coordinate transformation, no dialog needed.

**Manual decision required:** If `acquired_on_microscope` is missing (typical for entries imported before that metadata existed), the system cannot tell whether the mismatch is a wrong tag or genuine cross-scope. In this ambiguous case, a dialog appears asking you to choose:

| Option | Behavior | When to Use |
|--------|----------|------------|
| **Fix source to `<active>`** | Update the image's `source_microscope` tag to the active microscope and treat it as a same-scope, native image (no flip). | The image was actually acquired on this microscope but carries an incorrect external-scanner tag — the most common case. |
| **Proceed (cross-scope)** | Keep the existing `source_microscope` tag and apply any saved cross-scope alignment (e.g., `Ocus40 -> PPM`). | The image truly was acquired on a different microscope and you want to use the saved cross-scope preset to transform its coordinates. |
| **Cancel** | Abort the workflow. | You need to investigate or correct the metadata first. |

**When the dialog does NOT appear:** The dialog is skipped if: (a) the image has no `source_microscope` tag, (b) its tag already matches the active microscope, or (c) the `acquired_on_microscope` tag is present and unambiguous (either matching active or differing from it).

### Startup Check: Orphaned Camera View Companion

When you start this workflow, QPSC checks whether the opened image is an orphaned "(Camera View)" companion entry whose base image is already in the active microscope's frame.

**What orphaned companions are:** The "(Camera View)" companion is automatically created during alignment workflows on scopes where optical flip matters (e.g., PPM). It is a companion to the unflipped base entry. In rare cases, a previous workflow run under an incorrect source tag created a companion, then a later fix corrected the base's source metadata. When the base is now in the active scope's frame, the orphaned companion is no longer needed — and it lacks the stage-bounds metadata it would need to guide alignment on this scope.

**If the dialog appears:**

| Option | Behavior | When to Use |
|--------|----------|------------|
| **OK** | Acknowledges the message and cancels the workflow. | You need to open the base image instead. |

**Why this matters:** An orphaned companion has no stage-bounds metadata of its own. If you tried to run the workflow on it, manual alignment would fall back to the scanner's macro pixel size (e.g., 81 µm/px) instead of the image's actual calibration (e.g., 0.65 µm/px on a 10x stitch). The coordinate transform would be wrong by ~125x, and the first refinement tile would land hundreds of thousands of microns outside the stage limits.

**When the dialog is skipped:** If a per-slide alignment JSON already exists for this image's lookup key (e.g., from a prior Microscope Alignment run on this companion), the check is bypassed and the workflow proceeds. The per-slide JSON contains the correct calibration and prevents the ~125x error case entirely. This means you can now run Microscope Alignment on a "(Camera View)" companion, and immediately use that companion in Existing Image Acquisition without hitting the orphaned-companion dialog.

**To fix (when dialog appears):**

1. Click **OK** to close the dialog and cancel the workflow.
2. Open the base image (the one without a "(... Camera View)" ending, such as "(PPM Camera View)") from the project pane.
3. Re-run the Existing Image Acquisition workflow on the base.
4. When convenient, you can delete the orphaned companion from the project — it is no longer needed.

**When the dialog does NOT appear:** If the image is not a "(Camera View)" companion, or if its base's source microscope differs from the active microscope (e.g., a genuine cross-scope companion like a PPM acquisition on an Ocus40 macro), the workflow proceeds to Step 1 without prompting. The dialog is also skipped if a per-slide alignment JSON already exists for the image.

### Step 1: Sample Setup

Enter a sample name and confirm the project location. If a project is already open, images will be added to it automatically.

### Step 2: Alignment Selection

Choose how to align QuPath image coordinates with physical stage positions. You can use a previously saved transform, create a new one, or reuse the last transform.

### Step 3: Refinement Options

Select the level of alignment refinement needed. The dialog shows an automatic recommendation. When the slide has its own alignment, No Refinement is the default and fastest. With a saved scanner preset, the dialog recommends Single-Tile Refinement whatever its age, a quick 2–3 minute verification before full acquisition; for an old preset the recommendation also suggests Full manual. A slide aligned fresh in a multi-slot vertical holder gets Multi-Tile Refinement. For other multi-slide holders where slides may shift or rotate in their slots, select Multi-Tile Refinement yourself to solve for rotation + scale, keeping accuracy consistent across the whole slide. Choose Single-Tile Refinement manually to correct for minor drift or when a slide has been physically removed and re-seated since the last acquisition; the corrected alignment is saved for future acquisitions. Use Multi-Tile Refinement when you suspect slide play in the holder — one tile perfectly aligned but acquisition drifts further away indicates the need for a rotation + scale correction. Use Full Manual Alignment explicitly when you want a complete re-alignment from scratch, or for the first time on a new scope or after significant hardware changes. Full manual remains always available, even when not recommended. **Click the Stage Position** corrects the offset from one Shift+click at the current stage position, with no tile to pick and no SIFT (see below).

If you choose Single-Tile or Multi-Tile Refinement, the workflow first generates tile detections from the **annotation classes you selected for collection** (not from every annotation in the image). The **Alignment - Select tile** dialog then lets you pick one tile (single-tile) or sequentially add 2+ tiles (multi-tile) as references. Double-click a tile in the image to select it, then click **Confirm Selection**. This avoids the noisy/overlapping tile grids that used to appear when unrelated annotations got tiled alongside the ones you actually wanted to acquire. The dialog reports the count and class names so you can confirm the right set was tiled.

For **Single-Tile Refinement,** an embedded capture pane appears in the refinement panel after the stage moves. It encourages you to click **Auto-Align (SIFT)** to refine the position automatically. The **Capture position** button is disabled until SIFT has run successfully, preventing accidental skipping of refinement. If SIFT finds no match, the pane says how far around the tile it searched and offers **Search wider (3 mm)**, which reruns SIFT once with a 3 mm margin; a slide whose alignment is off by more than the search margin can only be found that way. Otherwise use the microscope controls (joystick or Stage Control dialog) to nudge the stage closer, then try SIFT again. To keep the predicted position without refining, click **Skip point** instead of Capture.

**What each way out of the refinement dialog does.** Only an explicit skip goes on to acquire. **Skip point** (single-tile) and **Skip refinement** (multi-tile) acquire with the prior alignment, unchanged. Closing the dialog with the window's **X**, **Cancel workflow** (multi-tile), and canceling the tile pick all stop the workflow: nothing is acquired and the prior alignment is kept. **Create New Alignment** (single-tile) runs the full manual alignment on this image and then acquires. The log line `Refinement outcome <OUTCOME> -> <DECISION>` records which it was. If the viewer is switched to another image while the dialog is open, the refinement is canceled too, since the tile it refers to is no longer on screen.

For **Click the Stage Position,** a small **Click the stage position** window opens with the steps and *Waiting for a Shift+click...*. To click on the Stage Map, open it before this step starts.

1. Move the stage with the Live Viewer or the Stage Map until a feature you can also find on the slide image (a tissue corner, a scratch, an edge) is in view, and center the stage on it: double-click it in the Live Viewer image. The stage position QPSC reads is the center of the field of view, so a feature off center puts that error into the alignment.
2. **Shift+click** the same feature on the slide image in QuPath (zoom in first; this is the more accurate picture), or on the Stage Map's slide overview. Only a Shift+click counts: ordinary clicks and double-clicks, including a double-click on the Stage Map to move the stage, work as usual. A Shift+click on any image other than the slide being aligned is refused.
3. The window reads the stage and shows the shift, for example *From the slide image click, the slide is 120 um in X and -45 um in Y from where the alignment had it (stage now at 14250, 8120 um). Use this, or Shift+click another spot.* The log records the pixel, the stage position and the shift.
4. Press **Use this**. The notification *Alignment corrected and saved for this slide.* confirms it, and acquisition goes on. To try another feature first, Shift+click again; only the last shift is used.

Nothing is saved before **Use this**. **Skip (keep the current alignment)** acquires with the alignment unchanged; **Cancel** or closing the window stops the workflow and acquires nothing. If the stage position cannot be read, the window says *Could not read the stage position (...); Shift+click again.* and waits for another Shift+click on either picture.

For **Multi-Tile Refinement,** the refinement panel guides you through adding reference points: for each tile you select, the stage automatically moves to its predicted position, and an embedded capture pane appears where you can run SIFT automatically (or nudge manually and refine). The measured stage position is captured when you click **Capture position**. The panel displays the recovered rotation and scale live as you add points. After 2+ points, you can interpret the values:
- **Non-zero rotation** (a few degrees) confirms the slide has play in the holder — this is normal and the correction handles it.
- **Scale far from 1.0** suggests a residual pixel-size or objective mismatch — also correctable.
- **Implausibly large rotation** (> 10°) or **scale far outside [0.9, 1.1]** indicates the base alignment does NOT match the stage (e.g., axis swap or wrong orientation). In this case, a red warning appears and a log line is written. This suggests you should cancel refinement and re-check the base alignment (or run Microscope Alignment again) before proceeding. You can still click "Solve & Save" if you are confident, but the warning flag should be investigated first.

**SIFT result feedback:** Each refinement point shows the Auto-Align (SIFT) result persistently in the dialog:
- **SIFT: not run for this point yet.** — Initial state before running Auto-Align.
- **SIFT: running...** — SIFT is executing; wait for completion.
- **SIFT: confidence XX%, N inliers, moved (X.X, Y.Y) µm.** — Successful match. Confidence ≥50% (green) is recommended; lower confidence (orange) suggests marginal features. The inlier count and movement offsets help you assess whether the stage moved as expected. Capture if the live view matches the tile.
- **SIFT: no confident match.** — Insufficient features or stage too far from the target. Nudge manually and try Auto-Align again, or use the joystick to position and click Capture.
- **SIFT: <error message>** — SIFT encountered an error; see the message for details.

To tune SIFT behavior (search margin, confidence threshold, bit-depth normalization), see [Preferences > SIFT Auto-Alignment](../PREFERENCES.md#sift-auto-alignment).

Once you have 2+ points and are satisfied with the diagnostics, click "Solve & Save" to compute the correction and apply it to the alignment. Spread the reference tiles far apart (not in a line) for the best rotation estimate.

SIFT works best on tissue with visible features and only succeeds when the live view already overlaps the selected tile by at least a few hundred microns. See [Microscope Alignment > Step 4](microscope-alignment.md#step-4-refinement-manual-or-automatic) for the full SIFT walkthrough.

### Step 4: Annotation Class Selection

Choose which annotation classes to include in the acquisition. The dialog shows all classes present on the current image with their counts and color previews. The same selection drives tiling for the Single-Tile Refinement step (Step 3).

**Automatic annotation inheritance on rotated/flipped entries:** If you are acquiring from a rotated or flipped sub-image that has no annotations of its own, but the source macro image does, QPSC automatically transforms the source annotations through the same rotation and flip operations that produced this entry, writes them to the sub-image entry, and uses them for acquisition. This avoids having to manually re-draw annotations when working with intermediate processing steps. If both the sub-image and its source are empty, the normal "No annotations found" dialog appears.

### Step 5: Hardware Configuration

Select the modality, objective, and detector combination. Only valid hardware combinations are shown.

### Step 6: Acquisition Progress

The progress monitor shows:

- Current region / total regions
- Tile progress within current region
- Overall progress bar
- An **Autofocus** section once the microscope starts a search: what it is for ("Initial focus", "Tile 12 of 80"), its step and Z, a plot of focus score against Z with the best score marked, and the result. It needs a microscope server that answers AFTRACE (2026-10-28 or later); an older server shows nothing new.

**Stopping a run.** **Cancel Workflow** in the progress dialog stops after the current tile; the dialog then says it is waiting for the microscope to stop and closes once the run confirms the stage is released (after 60 s without confirmation it closes and points you at the menu item below). Closing the dialog with its **X** asks the same question. If the dialog is gone, **Extensions > QP Scope > Acquisition controls > Stop acquisition...** or the red **Stop acquisition** button the Live Viewer shows while an acquisition is running does the same thing. A cancel is honored wherever it lands, including between the dialog opening and the first command being sent. Already-acquired regions are kept and stitched.

The acquisition reads the image the workflow was started on, whatever the viewer shows later: switching images in the project browser mid-run does not redirect it, and the workflow re-opens its own image before refinement and before acquisition if you have moved away.

For each annotation, the system:

1. Navigates to the annotation location
2. Runs autofocus
3. Acquires all tiles covering the annotation
4. Stitches tiles for this annotation
5. Moves to the next annotation

### Step 7: Completion

Each annotation's acquisition is stitched in the background. Its project entries appear as soon as the region is handed to stitching, one per expected output (for PPM each angle plus biref and sum; for LC-PolScope the merged states plus retardance, orientation and orientation color; for IF the merge plus any split channel), each showing a four-piece puzzle picture and described "Stitching in progress" until its file lands, when the same entry is pointed at the stitched image. An output whose stitch fails keeps its entry with the reason in its description. The new image is **not opened**: stitching may finish while you are already aligning the next slide, and the viewer stays where you are. The **Stitching queue** window (opens on its own; also under **Extensions > QP Scope > Acquisition controls**) lists each job with its status, elapsed time and time left (and the title, when the whole queue should be done), and its **Open** button opens a finished image when you want it. The completion toast says how many images were added and names the first few. Metadata includes:

- Parent image reference
- Annotation name
- XY offset from parent image
- All hardware settings used

![Acquisition progress dialog](../images/Docs_AcquisitionWorkflowProgress.png)

## Output

- One stitched image per annotation, added to the QuPath project
- Acquisition metadata linking each image to its parent and annotation
- XY offset information for coordinate mapping back to the macro image

## Tips & Troubleshooting

| Issue | Cause | Solution |
|-------|-------|----------|
| "Source microscope mismatch" dialog appears on startup | The image's `source_microscope` metadata differs from the active microscope | See the **Startup Check: Source Microscope Mismatch** section above. The most common fix: click **Fix source to `<active>`** to update the tag. |
| "No annotations found" | No annotations on image | When opening a rotated or flipped sub-image that has no annotations, QPSC automatically copies annotations from the source macro image (after transforming them through the rotation+flip), if available. Only if both the sub-image and its source are empty does this dialog appear. **Draw annotations on the macro image and re-run the workflow.** **Note:** If annotations exist but do not match the pre-selected annotation classes, the workflow skips this dialog and goes directly to the Annotation Class Selection step so you can choose the classes that actually exist. |
| "Region '...' reaches stage X/Y ... the stage limit is ..." | The region, plus half a field of view around it, goes past the `stage.limits` in the microscope config, or the alignment is off | Check where the region falls on the slide. If it should be reachable, run refinement or create a new transform |
| Closing the refinement dialog ended the workflow | The window's X and Cancel mean "no acquisition" | Use **Skip point** / **Skip refinement** to acquire with the prior alignment. See Step 3. |
| The progress dialog is gone but the microscope is still acquiring | The dialog closed (or was never shown) | **Extensions > QP Scope > Acquisition controls > Stop acquisition...**, or the Live Viewer's red **Stop acquisition** button. |
| Scanner-preset combo is grayed out / unavailable | Image has no reachable macro (common for sub-images from prior QPSC acquisitions) | Use manual alignment, or if a slide-specific alignment was created during a prior acquisition, select "Use Existing Alignment" to access it directly without the scanner-preset combo. |
| Images appear shifted | Coordinate mismatch | Check flip/invert settings in Preferences |
| "Pixel size not set" | Missing calibration | Set image pixel size in QuPath image properties |
| Poor alignment at edges | Too few alignment points | Add more calibration points spread across the image |
| Auto-Align (SIFT) fails near correct tile | Bit-depth mismatch (16-bit camera vs 8-bit H&E WSI) or color-to-grayscale conversion | SIFT Settings should default to `GREEN` RGB conversion, `PERCENTILE` 2/98 + CLAHE on. If matching a color (H&E) reference against a monochrome camera, check that RGB conversion is set to `GREEN` (not `LUMINANCE`). If still failing, raise CLAHE clip to 4.0 or widen percentile to 0.5/99.5. See [Preferences > SIFT Auto-Alignment](../PREFERENCES.md#sift-auto-alignment). |
| Auto-Align (SIFT) fails far from tile | Stage too far from target | Drive the stage roughly close (live view should partially overlap the tile) before clicking SIFT. SIFT is a refinement, not a search. |
| "Sub-image Acquired on a Different Microscope -- Workflow Canceled" | Sub-image opened on a different scope than the one that acquired it | See [TROUBLESHOOTING.md: Sub-image Cross-Scope Mismatch](../TROUBLESHOOTING.md#q-sub-image-acquired-on-a-different-microscope--workflow-canceled) for two ways to resolve this. |
| Images appear misaligned after a slide is removed and re-seated | Slide position changed, alignment from prior acquisition is no longer valid | Use Single-Tile Refinement in the Refinement Options step to correct for the new position; the corrected alignment is saved for subsequent acquisitions. |

## See Also

- [Bounded Acquisition](bounded-acquisition.md) - Acquire by defining stage coordinates directly
- [Microscope Alignment](microscope-alignment.md) - Create the coordinate transform needed for this workflow
- [Camera Control](camera-control.md) - Verify camera settings before acquisition
- [Background Collection](background-collection.md) - Collect flat-field correction images
- [Live Viewer](live-viewer.md) - Verify positioning and focus before acquisition
- [Communication Settings](server-connection.md) - Configure server connection and alerts
