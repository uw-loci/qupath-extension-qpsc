# QPSC Utilities Reference

This document provides an overview of all utilities available in the QPSC extension. Click any tool name for full documentation including all options, workflow details, and troubleshooting.

The menu is nested three levels deep in places, so it is documented as three
figures -- one per branch you are likely to be hunting in:

![Extensions > QP Scope > Acquisition controls](images/Docs_menu_acquisition_controls.png)

![Extensions > QP Scope > Utilities > Image Quality](images/Docs_menu_image_quality.png)

![Extensions > QP Scope > Utilities > Microscope Configuration](images/Docs_menu_microscope_configuration.png)

> These three are **representations of the menu, not screenshots**. The item
> text and the structure are accurate and are checked against the source; the
> spacing, shading and the non-QPSC entries around them are approximations.
> They are generated from short text specs in
> [`images/menus/`](images/menus/) by `tools/render_menu_mock.py`, so when a
> menu item moves, the fix is a one-line edit and a re-run rather than four
> re-captured nested screenshots.

The **QP Scope** entry in the menu bar shows a colored dot so it stands out when multiple QuPath extensions are installed. The dot color and visibility are configured in `Preferences > QuPath Scope > Show menu colour dot` and `Menu dot colour`.

---

## Quick Reference

| Utility | Purpose | Menu Location |
|---------|---------|---------------|
| **Top-Level Menu** | | |
| [Acquisition Wizard](tools/acquisition-wizard.md) | Guided setup for new acquisitions | Extensions > QP Scope > Acquisition Wizard... |
| [Multi-Slide Acquisition](tools/multi-slide-acquisition.md) | Batch-acquire several slides in one holder (setup pass + walk-away acquire); appears when config has a multi-slide holder | Extensions > QP Scope > Multi-Slide Acquisition... |
| [Report a Bug...](#report-a-bug) | Submit a bug report directly to the issue tracker | Extensions > QP Scope > Report a Bug... |
| **Acquisition controls** | | |
| [Bounded Acquisition](tools/bounded-acquisition.md) | Direct bounding-box acquisition from stage coordinates | Extensions > QP Scope > Acquisition controls > Bounded Acquisition |
| [Existing Image Acquisition](tools/existing-image-acquisition.md) | Targeted acquisition from annotations on existing images | Extensions > QP Scope > Acquisition controls > Acquire from Existing Image |
| Workflow Chain | Lists saved workflow steps (`<sample>/workflows/<scan type>_<region>.json`; chains are saved to and loaded from the same `workflows` folder of the open project; steps are written by Bounded Acquisition's **Save Workflow** and Existing Image Acquisition's **Align and Save Workflow...**) and runs them one after another, each into a new scan-type folder. Checks every step against the microscope before sending anything. Each completed step is stitched and added to the open project in the background, by the same stitching a normal acquisition uses (LC-PolScope states merged into one image, retardance and orientation separately), while the next one acquires; a replayed Existing Image step's image is not linked to the image it was planned on. After a step stitches, its tiles are deleted, zipped or kept as the tile handling preference says; a step that does not stitch keeps them. With **Show Tiles** ticked in the Live Viewer, the newest tile is shown during each step. The window shows a bar for the whole chain, one for the running step's tiles with the time left, and each step's acquire and stitch state. A step that does not stitch shows "not stitched" with the reason, and its folder can be re-stitched with Re-stitch. Stop does not cancel stitching of steps already acquired | Extensions > QP Scope > Acquisition controls > Workflow Chain... |
| [Live Camera Viewer](tools/live-viewer.md) | Real-time camera feed with integrated stage control | Extensions > QP Scope > Acquisition controls > Live Viewer |
| [Camera Control](tools/camera-control.md) | View/test camera exposure and gain settings | Extensions > QP Scope > Acquisition controls > Camera Control... |
| [Stage Map](tools/stage-map.md) | Visual map with slide positions and macro overlay | Extensions > QP Scope > Acquisition controls > Stage Map |
| Stitching queue | The session's background stitch jobs (queued / stitching / done / failed) with time left and Open on finished rows | Extensions > QP Scope > Acquisition controls > Stitching queue |
| Stop acquisition | Stop the running acquisition after the current tile, for when its progress dialog is gone (asks first) | Extensions > QP Scope > Acquisition controls > Stop acquisition... |
| **Utilities Submenu** -- standalone tools | | |
| Microscope Alignment | Semi-automated alignment between QuPath and microscope | Extensions > QP Scope > Utilities > Microscope Alignment... |
| [Z-Stack / Time-Lapse](tools/z-stack-timelapse.md) | Single-tile Z-stack or time-lapse acquisition | Extensions > QP Scope > Utilities > Z-Stack / Time-Lapse... |
| **Utilities > Image Quality** | | |
| [Background Collection](tools/background-collection.md) | Capture flat-field correction images | Extensions > QP Scope > Utilities > Image Quality > Collect Background Images |
| [Background Profiles](tools/background-profiles.md) | One set of backgrounds per sample setup (carrier, slide source, orientation, medium); choose the active one | Extensions > QP Scope > Utilities > Image Quality > Background Profiles... |
| Estimate Flat-Field from Tiles (BaSiC)... | Fits the uneven brightness of a PMT or laser scanner from a folder of tiles, for detectors with no background image, and saves a profile for [an acquisition](tools/background-profiles.md#basic-profiles-when-there-is-no-background-image) or for Tiles to Pyramid's **Correct uneven brightness with a flat-field profile** option. Use at least 40 tissue tiles, raw or averaged, not max projections. A profile fits one detector, objective, zoom and channel; for QPSC tiles it records the objective and detector, and an acquisition on other hardware warns. Needs the microscope server, and the folder must be visible from that machine. | Extensions > QP Scope > Utilities > Image Quality > Estimate Flat-Field from Tiles (BaSiC)... |
| [WB Comparison Test](tools/wb-comparison-test.md) | Compare white balance modes side-by-side (JAI cameras only) | Extensions > QP Scope > Utilities > Image Quality > WB Comparison Test... |
| [Autofocus Editor](tools/autofocus-editor.md) | Configure per-objective autofocus parameters | Extensions > QP Scope > Utilities > Image Quality > Autofocus Configuration Editor... |
| [Autofocus Benchmark](tools/autofocus-benchmark.md) | Find optimal autofocus settings systematically | Extensions > QP Scope > Utilities > Image Quality > Autofocus Parameter Benchmark... |
| Re-probe Stage AF | Re-run the streaming-AF stage probe and rewrite `stage.streaming_af.*` | Extensions > QP Scope > Utilities > Image Quality > Re-probe Stage AF... |
| **Utilities > Image Quality > JAI Camera** (conditional -- only when JAI detected) | | |
| [White Balance Calibration](tools/white-balance-calibration.md) | Calibrate JAI 3-CCD camera white balance | Extensions > QP Scope > Utilities > Image Quality > JAI Camera > White Balance... |
| [JAI Noise Characterization](tools/noise-characterization.md) | Measure camera noise statistics | Extensions > QP Scope > Utilities > Image Quality > JAI Camera > Noise Characterization... |
| **Utilities > Project Tools** | | |
| [Propagation Manager](tools/propagation-manager.md) | Transfer objects between base and sub-images | Extensions > QP Scope > Utilities > Project Tools > Propagation Manager... |
| Re-stitch Tiles | Re-stitch tiles from a failed or incomplete acquisition | Extensions > QP Scope > Utilities > Project Tools > Re-stitch Tiles... |
| [Orientation Color View](#orientation-color-view) | Color an LC-PolScope orientation image live, brightness from its retardance image; export it as an RGB OME-TIFF on request | Extensions > QP Scope > Utilities > Project Tools > Orientation Color View... |
| Make Project Portable | Convert or zip ZARR-backed images and clean up raw tile folders for portability | Extensions > QP Scope > Utilities > Project Tools > Make Project Portable... |
| [Export Spatial Relationships](#export-spatial-relationships-ome-ngff-06) | Write how the project's images relate to each other and to the stage as OME-NGFF 0.6 scene metadata | Extensions > QP Scope > Utilities > Project Tools > Export Spatial Relationships (OME-NGFF 0.6)... |
| **Utilities > Microscope Configuration** | | |
| [Setup Wizard](tools/setup-wizard.md) | Create microscope config files (first-time setup) | Extensions > QP Scope > Utilities > Microscope Configuration > Setup Wizard... |
| [Communication Settings](tools/server-connection.md) | Configure server connection and notification alerts | Extensions > QP Scope > Utilities > Microscope Configuration > Communication Settings... |
| Switch Microscope | Apply the Microscope Config File preference without restarting: reconnect the server, rebuild the menu, reopen the Live Viewer and Stage Map, close other QP Scope windows (refused during an acquisition; invalid files roll back) | Extensions > QP Scope > Utilities > Microscope Configuration > Switch Microscope... |
| [Connect to a Demo Microscope](#connect-to-a-demo-microscope) | Try QPSC with no hardware: start the microscope server in demo mode, switch to the bundled demo config, connect, open the Live Viewer | Extensions > QP Scope > Utilities > Microscope Configuration > Connect to a Demo Microscope... |
| Register Current Objective | Add the objective in the light path to the config (reads MM pixel size) | Extensions > QP Scope > Utilities > Microscope Configuration > Register Current Objective... |
| Light Path Orientation | Set the microscope's fixed orientation: scope type (upright/inverted), optical flip (drives the Stage Map Camera View) and Stage View mirror (drives the Stage Map Stage View) | Extensions > QP Scope > Utilities > Microscope Configuration > Light Path Orientation... |
| [Parfocality Calibration](tools/parfocality-calibration.md) | Capture per-profile Z offsets so the stage refocuses when switching modality | Extensions > QP Scope > Utilities > Microscope Configuration > Calibrate Parfocality... |
| **PPM Modality Submenu** (conditional -- only with PPM modality) | | |
| [Polarizer Calibration](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/polarizer-calibration.md) | Calibrate polarizer rotation stage | Scope > PPM > Polarizer Calibration (PPM)... |
| [PPM Reference Slide](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/ppm-reference-slide.md) | Hue-to-angle calibration from sunburst slide | Scope > PPM > PPM Reference Slide... |
| [PPM Sensitivity Test](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/ppm-sensitivity-test.md) | Test rotation stage precision | Scope > PPM > PPM Rotation Sensitivity Test... |
| [PPM Birefringence Optimization](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/ppm-birefringence-optimization.md) | Find optimal polarizer angle for maximum contrast | Scope > PPM > PPM Birefringence Optimization... |
| **LC-PolScope Modality Submenu** (conditional -- only with LC-PolScope modality) | | |
| LC-PolScope Setup | Get the LC-PolScope ready in order: camera settings, calibration, background, with a live status of what is still missing | Scope > LC-PolScope > LC-PolScope Setup... |
| LC-PolScope Calibration | Calibrate the universal compensator: find the extinction point and swing states | Scope > LC-PolScope > Calibrate Liquid Crystals... |
| Repeat LC Calibration | Calibrate again and again at one field and log each palette, to measure liquid-crystal drift; never applied | Scope > LC-PolScope > Repeat LC Calibration (drift test)... |
| Take Dark Frame | Block the light by hand, then save the mean of N frames and their statistics | Scope > LC-PolScope > Take Dark Frame... |
| **PPM Analysis Extension** (separate extension) | | |
| [PPM Hue Range Filter](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/ppm-hue-range-filter.md) | Interactive HSV filtering for PPM images | Extensions > PPM Analysis > PPM Hue Range Filter... |
| [PPM Polarity Plot](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/ppm-polarity-plot.md) | Polar histogram visualization of fiber orientations | Extensions > PPM Analysis > PPM Polarity Plot... |
| [Surface Perpendicularity](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/surface-perpendicularity.md) | Fiber orientation relative to annotation boundaries | Extensions > PPM Analysis > Surface Perpendicularity... |
| [Batch PPM Analysis](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/batch-ppm-analysis.md) | Batch processing of PPM image sets | Extensions > PPM Analysis > Batch PPM Analysis... |

---

## Imaging & Stage Control

### [Live Camera Viewer](tools/live-viewer.md)

Real-time camera feed with integrated stage control, histogram, noise statistics, and **snapshot capture** (save frames as OME-TIFF with optional flat-field correction). The primary tool for verifying microscope communication, positioning the stage, and checking camera settings before acquisition. Includes a virtual joystick, saved stage positions, and per-channel saturation monitoring.

### [Camera Control](tools/camera-control.md)

View and test camera exposure and gain settings loaded from calibration profiles. Particularly useful for JAI 3-CCD camera white balance troubleshooting. Displays per-angle cards with exposure, gain, and an Apply button that sets camera settings and rotates the polarizer. The cards show the per-angle calibration of the active background profile when it has one, otherwise the scope-wide one.

### [Stage Map](tools/stage-map.md)

Visual representation of the microscope stage insert showing slide positions and current stage location. Supports configurable macro image overlay for navigation context. Includes a scanner preset selector for choosing which scanner-to-stage alignment to use for the overlay (e.g., "Ocus40 to PPM").

If the microscope config has no `stage.inserts` block, the Stage Map synthesizes a single-slide insert at the center of `stage.limits` using `slide_size_um` for the slide footprint. This lets scopes with only basic stage-limits calibration get a working Stage Map without an explicit per-instrument insert block.

---

## Connection & Configuration

### [Setup Wizard](tools/setup-wizard.md)

Step-by-step wizard that creates all required microscope YAML configuration files. Appears automatically as the first menu item when no valid configuration is found. Guides users through hardware selection (objectives, detectors, stage), pixel size calibration, modality setup, and server connection. Uses a bundled catalog of known LOCI hardware for quick selection.

### Register Current Objective

Adds the objective currently in the light path to the microscope configuration without re-running the full Setup Wizard -- handy when objectives are swapped on the scope frequently. Reads the pixel size from MicroManager (the only optical fact MM exposes; it does not know magnification, NA, or a human name), then prompts for that missing metadata (id, display name, magnification, NA, working distance, detector). It writes skeleton entries to `hardware.objectives`, `autofocus_settings` (`calibrated: false`), `imaging_profiles` (placeholder per modality), and `id_objective_lens`, then reloads so the objective is immediately selectable with the correct pixel size. The calibration data itself (autofocus, white balance, exposures, background) stays a placeholder -- run the corresponding calibration utilities afterwards to make the objective acquisition-ready. Requires a live microscope connection; comment-preserving and idempotent.

### Connect to a Demo Microscope

QPSC driving a simulated microscope, the way Micro-Manager's demo configuration lets you try
that program with no hardware. Always enabled, even with no configuration. Find it under
**Extensions > QP Scope > Utilities > Microscope Configuration**.

**Needs:** QuPath, the Python packages and the two JARs. No Micro-Manager, no configuration.

**Does:** extracts the demo configuration
(`<QuPath user directory>/qpsc-demo-microscope/config_Demo.yml`) if it is missing, or
replaces it when this QPSC ships a newer demo bundle (the old files move to a
`previous-<date>` folder beside it, and the demo is reloaded); asks to
point the server host at this computer (**Use localhost**) if it names another machine, and
Cancel aborts; uses a demo server already listening on the configured port (one whose
camera is `DCam` or `DMonoCam`; a server with any other camera is refused with an error), or starts
`microscope-command-server --demo` (the *Server launcher* preference first, then the PATH);
switches to the demo configuration through Switch Microscope, or just reconnects if the demo
is already active; sets the Live Viewer's remembered exposure to the demo's 10 ms; applies
the profile of the modality the Live Viewer remembers, so the simulated camera and lights
match what it shows (the demo's config carries its own camera orientation and stage polarity,
both `NORMAL`); opens the Live Viewer. On success a notification reads *Started the demo server and connected.* or
*Connected to the server already running on port 5000.*; the second means QPSC reused a
demo server that was already running.

**Simulated:** a virtual H&E slide on an XYZ stage with a focal surface (a 40 x 20 mm
slide, 10x), seen three ways. Pick the modality in the Live Viewer's Camera tab; the
profile switches camera the way a two-camera scope does. The Stage Map draws the same
virtual slide as an overview image under the slide outline.

| Modality (profile) | Camera | What it shows |
|---|---|---|
| Brightfield (`Brightfield_10x`) | color `DCam`, 512 x 512 px at 0.65 um/px, 8-bit RGB | the H&E slide |
| Fluorescence (`Fluorescence_10x`) | mono `DMonoCam`, 640 x 512 px at 0.586 um/px, 12-bit | four channels from a four-line LED: DAPI (nuclei), FITC (weak autofluorescence), TRITC (eosin), Cy5 (sparse puncta in part of the tissue) |
| lcpolscope (`lcpolscope_10x`) | the same mono camera | five LC-PolScope states through a simulated Meadowlark compensator; collagen fibers are birefringent (up to 18 nm, slow axis along each fiber), vessel walls weakly so, nuclei, lumens and glass not at all |

The LC-PolScope optics are imperfect in the ways a real instrument is, so its tools have
something to do: the shipped palette is the demo compensator's calibrated one, which
**Calibrate Liquid Crystals** finds again; the optics add a field-fixed residual retardance
of about 0.6 to 2.7 nm, so tiles reconstructed without a background disagree at their seams
and a background collected on bare glass (x = 22 mm is off the slide) removes it. The Live
Viewer, Stage Map, autofocus, acquisition, reconstruction and stitching run the real
server's code. No
command-line flag or YAML key changes the slide, the stage speeds or the seed; only the
ordinary QPSC settings apply.

**If the server cannot start:** a dialog shows the command to run yourself and offers
**Locate server program...**, which stores the executable (for example
`C:\Users\<you>\venv_qpsc\Scripts\microscope-command-server.exe`) in the *Server launcher*
preference (**Edit > Preferences > QuPath SCope > Server Launcher**, editable there too).

**Leaving:** a server QPSC started stops when QuPath exits, along with anything its launcher
started, so a server run through `start_server.bat` stops too. Return to a real microscope with
Switch Microscope. See [Try It Without a Microscope](INSTALLATION.md#try-it-without-a-microscope-optional)
and [Troubleshooting: Demo microscope](TROUBLESHOOTING.md#demo-microscope).

### [Communication Settings](tools/server-connection.md)

Configure and test the connection between QuPath and the microscope control server, and manage notification alerts. Includes connection, advanced timeout, status, and alerts tabs with push notification support via ntfy.sh.

### [Acquisition Wizard](tools/acquisition-wizard.md)

Guided setup wizard that walks new users through the complete first-time configuration process. Checks prerequisites (server connection, configuration files, calibrations) and launches the appropriate setup tools.

---

## Calibration Tools

### [White Balance Calibration](tools/white-balance-calibration.md)

Calibrate per-channel (R, G, B) exposure times for JAI 3-CCD prism cameras. Supports Simple (single angle) and PPM (4 angles) modes. Results are saved to YAML and used automatically by background collection and acquisition. The dialog has a **Background profile** row: a PPM calibration is also stored with that profile, and the dialog and the results say which profile, or that it is stored scope-wide only.

### [WB Comparison Test](tools/wb-comparison-test.md)

Acquire and display side-by-side images using different white balance modes. Helps users visually compare Off, Camera AWB, Simple, and Per-angle WB modes to select the best option for their sample.

### [Background Collection](tools/background-collection.md)

Acquire flat-field correction images with adaptive exposure control. Automatically adjusts exposure to reach target intensity at each angle. Supports per-channel white balance for JAI cameras.

### [Polarizer Calibration](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/polarizer-calibration.md)

Two-stage calibration (coarse sweep + fine sweep) to find the exact hardware offset for the PPM rotation stage. Determines the encoder position corresponding to crossed polarizers. Only needed after hardware installation or repositioning.

### [PPM Reference Slide (Sunburst Calibration)](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/ppm-reference-slide.md)

Create a hue-to-angle calibration from a reference slide with a sunburst pattern. Samples hue values along radial spokes and creates a linear regression for PPM image processing. Includes manual center selection and debug mask visualization.

### [Autofocus Configuration Editor](tools/autofocus-editor.md)

Configure per-objective autofocus parameters (n_steps, search_range_um, n_tiles) in an intuitive GUI. Supports editing multiple objectives before saving to YAML.

### [Autofocus Parameter Benchmark](tools/autofocus-benchmark.md)

Systematically find optimal autofocus settings by testing multiple parameter combinations at various defocus distances. Generates CSV results and performance recommendations.

### [JAI Noise Characterization](tools/noise-characterization.md)

Measure camera noise statistics (mean, standard deviation, SNR) with Quick, Full, or Custom presets. Useful for characterizing camera performance and detecting hardware issues.

---

## PPM Tools

> **New to PPM?** Start with the end-to-end **[PPM: Setup and Use guide](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/ppm-setup-and-use.md)** (hosted in the PPM extension) -- it walks calibration -> camera/WB/background -> acquisition -> analysis and links each step.

PPM functionality is split across two extensions:
- **QPSC** (this extension): Hardware calibration and acquisition workflows under **Scope > PPM**
- **[qupath-extension-ppm](https://github.com/uw-loci/qupath-extension-ppm)**: Image analysis workflows under **Extensions > PPM Analysis** (no microscope needed)

PPM computations use the [ppm_library](https://github.com/uw-loci/ppm_library) Python package.

### Calibration & Hardware Validation (QPSC, Scope > PPM)

| Tool | Purpose | Requires | Full Docs |
|------|---------|----------|-----------|
| Polarizer Calibration | Calibrate rotation stage to find crossed polarizer positions | Connected microscope | [Guide](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/polarizer-calibration.md) |
| PPM Reference Slide | Hue-to-angle calibration from sunburst reference slide | Connected microscope | [Guide](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/ppm-reference-slide.md) |
| PPM Sensitivity Test | Test rotation stage precision and repeatability | Connected microscope | [Guide](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/ppm-sensitivity-test.md) |
| PPM Birefringence Optimization | Find optimal polarizer angle for maximum contrast | Connected microscope, sample slide | [Guide](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/ppm-birefringence-optimization.md) |

### Analysis Tools (PPM extension, Extensions > PPM Analysis)

**All analysis tools below require a completed [Sunburst Calibration](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/ppm-reference-slide.md)** (.npz file) and operate on PPM birefringence or sum images.

#### Interactive Analysis

| Tool | Purpose | Requires | Full Docs |
|------|---------|----------|-----------|
| PPM Hue Range Filter | Real-time overlay highlighting pixels whose fiber angle falls within a user-specified range | Sunburst calibration, open PPM image | [Guide](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/ppm-hue-range-filter.md) |
| PPM Polarity Plot | Rose diagram of fiber orientation distribution with circular statistics (mean, std, resultant length) | Sunburst calibration, open PPM image, selected annotation | [Guide](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/ppm-polarity-plot.md) |

### Boundary & Perpendicularity Analysis

| Tool | Purpose | Requires | Full Docs |
|------|---------|----------|-----------|
| Surface Perpendicularity (PS-TACS) | Score fiber orientation relative to annotation boundaries using the PS-TACS method | Sunburst calibration, open PPM birefringence image, boundary annotation (tissue interface) + region annotation (analysis zone), pixel classifier or thresholder for foreground segmentation | [Guide](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/surface-perpendicularity.md) |

### Batch & Project-Wide

| Tool | Purpose | Requires | Full Docs |
|------|---------|----------|-----------|
| Batch PPM Analysis | Run polarity and/or perpendicularity analysis across all annotations in a project; exports CSV | Sunburst calibration, project with annotated PPM images | [Guide](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/batch-ppm-analysis.md) |
| [Propagation Manager](tools/propagation-manager.md) | Bidirectional transfer of annotations/detections between base images and sub-images | Multi-sample project with sub-images, alignment transform | [Guide](tools/propagation-manager.md) |
| [Z-Stack / Time-Lapse](tools/z-stack-timelapse.md) | Single-tile Z-stack or time-lapse at current position | Microscope connection, positioned at area of interest | [Guide](tools/z-stack-timelapse.md) |

---

## LC-PolScope Tools

LC-PolScope functionality includes a liquid-crystal calibration workflow:

### LC-PolScope Setup

**Extensions > QP Scope > LC-PolScope > LC-PolScope Setup...** opens one window with the steps in the order they have to happen, under the same **Ready to acquire?** status the acquisition panel shows:

1. **Camera**: in Micro-Manager's **Devices > Device Property Browser**, Gain Auto and Exposure Auto Off, gamma off, a 12- or 16-bit pixel format, so the camera does not adjust itself between the five frames. The window is not modal, and the status rechecks whenever you return to it.
2. **Calibrate** on a clear, specimen-free field, on every new slide. This finds the darkest setting of the crystals (the extinction state) and the four settings just off it (the swing states), measures the black level, and Apply writes these five settings (the palette) and offers the measured black level and an exposure from the usable range. **Apply a saved calibration...** beside it applies an earlier run's `lc_calibration_*.json` to the current config instead (see [LC-PolScope Calibration](#lc-polscope-calibration)).
3. **Background**, after every calibration: specimen-free, defocused as needed, for each LC-PolScope profile you acquire with (one per objective).
4. **Optional diagnostic: each crystal's voltage curve.** Not needed before acquiring, and the calibration does not use it, so it comes last: it marks the applied calibration on each crystal's measured curve. Run it after calibrating if one crystal's swing states sit unevenly around extinction; see [Measure LC voltage curves](#measure-lc-voltage-curves).

### LC-PolScope Calibration

Calibrate the two variable retarders of the universal compensator by finding the extinction point (where the crystals transmit the least light) and the swing states either side of it. The calibration measures the palette; **Apply to acquisition** on the result makes it the one the acquisition uses.

**When You Need It:**
- After initial system setup or when optical alignment changes
- Whenever the extinction ratio falls: it is the health figure the calibration reports, so a
  declining value is the signal. How often that happens on this instrument is not yet established.

**Key Points:**
- Run on a **clear, specimen-free field** — anything birefringent in the field makes the result worse
- Measures extinction ratio as a quality figure (100 or above is good; this instrument has reached 267)
- **Displays the reconstruction settings** (swing, scheme, wavelength, LC control mode) read from the microscope configuration before calibration starts, so you can verify them. To change them, edit the microscope YAML file -- the **Show config file...** button reveals it in your file browser -- not in this dialog
- The calibration sets the Meadowlark adapter's **Wavelength** to the reconstruction wavelength before it measures, and fails if the adapter will not take it. The adapter converts waves to volts at that value, and Micro-Manager restarts and OpenPolScope both reset it
- The calibration **measures the black level**: with the crystals at extinction it snaps at 25, 50, 75 and 100% of the exposure, and the intercept of counts against exposure is the camera offset (light scales with exposure; the offset does not). The same fit checks the camera is linear. The result shows the measured value next to the one in use
- **Apply to acquisition** first offers, as tick boxes, the measured black level (when it differs from the one in use and the camera tested linear) and one exposure for all states, prefilled from the calibration's usable range at the current illumination (the current exposure if it is inside the range, otherwise the nearer end pulled 10 percent inside). Untick either to keep the current value. It then writes the palette, and finishes by asking whether to collect the background here, now: the stage is still on the clear glass the calibration used. **Collect background here** opens Background Collection directly (defocus as needed before **Acquire Backgrounds**); **Later** closes the summary. A background from the previous calibration is refused by the acquisition. Apply writes the palette into the microscope YAML so acquisition reproduces it: each state's `device_properties` becomes the adapter Wavelength the palette was measured at, then two retardance writes in waves (the Meadowlark adapter converts to volts), the state's Micro-Manager `Channel` preset is dropped (it holds the previous calibration as volts and would be applied first), `reconstruction.state_order` is reset to the palette's own order, and the calibration file, time and extinction ratio are recorded under `reconstruction`. Until you apply, acquisition keeps using whatever calibrated the presets -- the server logs which at the start of every LC-PolScope run, and reads the crystals back on the first tile so the derived tiles record `polscope.lc_readback_agrees`
- **LC control mode must be `MM-Retardance`.** `MM-Voltage` is refused by the microscope server because no retardance/voltage curve is wired up yet; the dialog marks it NOT SUPPORTED when the YAML asks for it
- Produces a human-readable assessment (Good / Acceptable / Poor) based on extinction ratio
- Supports single-pass or iterative search (iterative refines at ~3x the exposures)
- Output folder, prefilled with `calibrations/lcpolscope` inside the open project (the server
  creates it), or the projects folder preference when no project is open. The first rig runs
  defaulted to the projects folder, one level above the project
- The camera's settings are checked before the first frame. Auto gain or auto exposure is
  **refused**: the camera steers every state to its own brightness target and the search settles
  wherever that is (on the LC-PolScope, five states at the same 173 counts with `Gain Auto:
  Continuous`). A gamma curve or an 8-bit pixel format is warned about and marks the result
  **unreliable**. Set `Gain Auto` and `Exposure Auto` to Off, `Gamma Enabled` to 0 and a 12- or
  16-bit pixel format in Micro-Manager's Device Property Browser, then re-measure the black level
- The headline is **unreliable**, whatever the extinction ratio, when the frames cannot support it:
  a clipped state, a swing contrast under 1 percent of range, a black level above the darkest
  state, gamma, 8-bit. Apply asks for confirmation first. The ratio's own band is still shown
- Exposure in milliseconds, prefilled with the acquisition's exposure for the LC-PolScope
  states (the first channel under `modalities.lcpolscope.channels`). The server sets it on the
  camera for the calibration and restores the previous value afterwards. Leave it blank to
  calibrate at whatever Micro-Manager is set to. The palette does not depend on exposure, so
  this never changes the acquisition's exposure; it only has to be long enough for the field to
  register
- The result records the camera as the frames were taken (device, exposure and where it came
  from, bit depth, pixel format, frame size, binning, gain) and what the frames held in raw
  counts (the extinction state, the brightest swing state, the brightest frame of the
  extinction search and that peak as a fraction of the camera's range). A field whose brightest
  frame averages less than a tenth of the camera's range is **refused as too dark** after about
  25 exposures, with the counts and the camera state in the message. A search on a dark field
  does not fail; it converges on noise and returns a palette that looks like any other, which
  is what the first two runs on the LC-PolScope did (frame means of 1 to 17 counts)
- Three checks on the result, each a warning with the number to change: the **swing contrast**
  (brightest swing state minus extinction, what the palette was resolved from) must be over
  1 percent of the camera's range; no state may have more than 0.1 percent of its pixels at the
  top of the range; and the measured counts are scaled to the **acquisition exposure** from the
  YAML's channels, with a warning naming the exposure to set when the acquisition would be dark
  or would clip. The result also gives the usable exposure range at this illumination. A PNG of
  per-state pixel histograms is written beside the calibration file, for the check a frame mean
  cannot make: a dim lamp, a closed diaphragm and a slide in the beam look alike as a mean
- Black level in counts, prefilled from `reconstruction.black_level` in the microscope YAML;
  override it in the dialog, or leave it blank to measure a dark frame (which needs lamp
  control; without it the calibration assumes 0 and overstates the extinction ratio). It must
  be in the counts of the camera's **current** pixel format: a black level above the darkest
  state measured is reported as a warning and makes the ratio unmeasurable
- Measure on: the central part of the field (10 to 100%, each axis) the intensities are
  averaged over, remembered across sessions. Below 100 the camera's own ROI is set for the run
  and cleared afterwards, so frames read out faster (the iterative search takes several
  hundred); a camera the core cannot give an ROI has every frame cropped in software instead,
  which the result says. Use it to keep dust or other junk at the edges of the sensor out of
  the measurement

The result dialog has three tabs:

- **Summary**: the text above, which is also written to the QuPath log.
- **Palette**: each swing state's offset from extinction, LC-A across and LC-B up, against the ideal point at the swing on its own axis (gray). A good calibration puts each state on or near its gray point; one short of it needed less retardance than the swing to reach the same brightness. The lines under the plot give each offset and its share of the swing, the same deviation the Poincare-sphere warning reports.
- **Search curves**: the mean intensity the search measured along each crystal through extinction (LC-A with LC-B held at its extinction value, and the reverse), with the target every swing state was matched to as a dashed line. The swing states are where the curves cross it. Both curves should be V-shaped and symmetric about 0; a curve that rises faster on one side shows a crystal whose response is lopsided about extinction, which no amount of searching changes. On the LC-PolScope Flash4 (2026-10-26) LC-B crosses the target at +0.014 and -0.025 waves while LC-A crosses at +/-0.030.

Both tabs are drawn from the calibration file alone, so a result predating the search trace shows the palette but no curves.

**Waves or volts.** The palette is set in the Meadowlark adapter's waves, which it converts to volts through its own table (`mmgr_dal_MeadowlarkLC.csv`). Calibrations from microscope server 1.5.x on also record the volts each crystal was driven at, on every search point and for every final state. Then the Search curves tab offers **x axis: Commanded waves | Drive volts**, and the Palette lines add each state's volts offset, e.g. `State2 LC-B +0.0142 waves (-179 mV)`. A curve that is lopsided in waves but symmetric in volts is a crystal behaving normally under a table that does not fit it. On the 10-26 LC-PolScope calibration, LC-B's swing states sit at +0.014 / -0.025 waves but about -180 / +200 mV.

### Measure LC voltage curves

**LC-PolScope Setup > Measure LC voltage curves...** measures what each liquid crystal really does. On a clear, specimen-free field (as for a calibration), the server holds one crystal still and sweeps the other's drive voltage across its whole range (about a thousand frames per crystal: roughly 20 minutes per crystal at full frame on the LC-PolScope, where a frame takes about 1 s; a smaller **Measure on** area is faster, and one crystal at a time halves it). The fringes this makes sit at retardances known from the physics, so no reference sample is needed. LC-B is swept with LC-A at a quarter wave, because at a half wave its sweep is flat. The exposure is chosen for the sweep: it passes maximum transmission, several times the camera's range at a calibration exposure. Choose both crystals or one; the field is measured over the same central part as the calibration's **Measure on**.

The result has a **Summary** and one tab per crystal:

- **Summary**: for each crystal, its number of fringes, the exposure, and the largest gap between the adapter's table and the measured curve, judged around the voltages the palette uses. Then each swing state's offset from extinction, commanded, measured and in volts, e.g. `State2: LC-B +0.0140 commanded = +0.0xxx measured (-179 mV)`.
- **LC-A / LC-B**: retardance against drive voltage. Blue is the crystal, from its fringes; gray is the adapter's table, read from the adapter itself by writing retardances and reading back the volts it chooses. Orange dots are the applied palette's states. **Around the palette** (default) or **Full range**. Where blue and gray part, every palette number in waves is off by that gap.

Nothing changes: the server puts the crystals, the exposure and the camera ROI back afterwards. It writes `lc_sweep_<stamp>.json` and a plain CSV of the measured curves (millivolts against nm at the reconstruction wavelength) to the chosen folder. **That CSV is not in the adapter's file format and is not installed.** Replacing the adapter's table, or driving the crystals by voltage, is a separate decision. Needs microscope server 1.5.x or later and a matching `polscope_library`; an older server is reported within 30 s.

**Apply a saved calibration** (LC-PolScope Setup, step 2) applies an `lc_calibration_*.json` from an earlier run to the config QPSC is set to, through the same Apply step a fresh result gets. Use it when a calibration was applied to the other LC-PolScope config file (the two share one instrument), instead of running the nine-minute search again. Its confirmation has the same Palette and Search curves tabs, so it doubles as a way to look at an old calibration: press Cancel after looking. Collect the background again afterwards.

**Before acquiring**, the LC-PolScope acquisition panel opens with a **Ready to acquire?** box: whether the microscope server is running the same config file QPSC is set to (a switch of the preference without a reconnect leaves them on different files, and then the calibration, the backgrounds and the profiles are read from different places), calibration applied and its age and extinction ratio, black level set, a background for each LC-PolScope profile that matches the current calibration, the live camera settings (auto gain or exposure must be off; gamma and 8-bit are flagged), and the LC wavelength set in Micro-Manager against the reconstruction's. Lines marked **Fix** produce wrong or uncorrected results if left; **Check** lines are worth a look. **Recheck** after changing something in Micro-Manager.

**One slide, one calibration.** The calibration and the background both describe the slide they were measured on: its glass, coverslip and mountant add retardance of their own, and a background from another slide gives wrong retardance and orientation while the tiles still join cleanly. The OpenPolScope manual advises recalibrating whenever the slide changes, on a clear area near the region, with the background collected straight after. Until the acquisition does this itself, every LC-PolScope acquisition (Bounded, Existing Image, or one multi-slide slot) stops just before the stage locks with a reminder that lists the calibration and backgrounds in use: **Acquire**, **Open LC-PolScope Setup** (cancels the acquisition and opens Setup) or **Cancel**. Enter cancels. A multi-slide **Acquire All** asks once before the batch, since a batch uses one calibration and one background for every slide; for quantitative work acquire LC-PolScope slides one at a time.

**Background correction**, after calibrating and applying: on clear glass (where the calibration ran),
defocus as needed and run Background Collection for the LC-PolScope profile. Each state is
averaged over 10 frames (`reconstruction.background_frames`) and the set is recorded against the
calibration it was taken with. The acquisition applies it per tile inside the reconstruction, the
way OpenPolScope does, and **refuses a background from a different calibration**: the run then
reconstructs uncorrected and the server log says why. Collect a new background after every
calibration. The **Ready to acquire?** box also checks the background's swing states, which on a
clear field agree within a few percent once a QPSC calibration is applied. With a calibration
applied, a spread above 10% above black usually means the background was taken on specimen, and
the box warns; collect it again on an empty area. Without a calibration, the palette is not
balanced for the light path, so a spread is reported as expected (the background correction
removes it), and the box asks for a new background after Calibrate + Apply. A balance that changes
across the field (the server's `swing_field_variation` above 0.25) still warns about specimen.

**Access:** Extensions > QP Scope > [Modality Name] > Calibrate Liquid Crystals... (only visible when using an LC-PolScope microscope)

### Repeat LC Calibration (drift test)

Runs **Calibrate Liquid Crystals** again and again at the current stage position and logs each
result, to measure how the two liquid crystals drift over hours (for example after the lamp is
switched on). Nothing is applied: the active calibration, the microscope configuration and the
backgrounds stay as they are.

1. Move to a clear, specimen-free field and leave the stage, slide and lamp alone.
2. Open **Repeat LC Calibration (drift test)...**. Set **Interval (min)** (from one run's start to
   the next; default 20) and **Runs** (default 18, about 6 h). **Folder** defaults to
   `calibrations/lcpolscope/repeat_<date>_<time>` in the open project. **Note** is saved with the
   settings; use it for the lamp-on time and the room temperature, which the software cannot read.
3. Press **Start**. The **LC Calibration Repeats** window shows when the next run starts and one
   line per run: extinction ratio, the extinction state's LC-A and LC-B in waves, and their change
   since the first run in nm. **Stop after this run** ends the series once the run in progress
   finishes.

Each run uses the exposure and black level from the microscope configuration, as Calibrate Liquid
Crystals does, takes about 2.5 minutes, and pauses Live. Runs keep to the schedule: a run that
starts late does not move the later ones. Two failed runs in a row stop the series. The Flash4 has
failed just after 12:00 and 00:00, so a run across those times may fail.

Files in the folder:
- `lc_calibration_<time>.json`: each run's full result, as Calibrate Liquid Crystals writes it.
- `repeat_calibration.csv`: one row per run, with the start time, minutes since the first run,
  result, extinction ratio, wavelength, every state's LC-A and LC-B in waves,
  `extinction_lc_a_change_nm` and `extinction_lc_b_change_nm` (State0 minus the first successful
  run's, times the wavelength), black level used and measured, extinction and swing-contrast
  counts, run time, the run's JSON file, and the error of a failed run.
- `repeat_calibration_settings.txt`: interval, runs, exposure, black level, field fraction, the
  configuration file and the note.

**Access:** Extensions > QP Scope > [Modality Name] > Repeat LC Calibration (drift test)... (only visible when using an LC-PolScope microscope)

### Take Dark Frame

The LC-PolScope has no lamp or shutter the software can switch, so a dark frame is taken with the
light blocked by hand.

1. Block the light. Choose how in the dialog:
   - **Lamp off**: removes the lamp's light. Room light that reaches the camera stays in the frame.
   - **Light path covered** (camera port capped, or an opaque card in the path): no light at all;
     the frame is the camera's own offset.
2. **Exposure (ms)** defaults to the acquisition's exposure from the microscope configuration
   (0 = the camera's current one). **Frames** defaults to 20. **Folder** defaults to
   `calibrations/lcpolscope/dark` in the open project. **Note** is saved with the statistics.
3. Press **Take dark frame**, then unblock the light when the result appears.

The server writes `dark_<lamp_off|covered>_<time>.tif` (the mean frame, 32-bit float) and a `.json`
with the mean, median, spread across the field, frame-to-frame noise and each frame's mean. The
result window compares the median with `reconstruction.black_level` from the configuration.
Nothing is applied. Needs the command server from 2026-12-11 or later.

**Access:** Extensions > QP Scope > [Modality Name] > Take Dark Frame... (only visible when using an LC-PolScope microscope)

---

## Internal Utilities

### MacroImageAnalyzer (Tissue Detection)

`MacroImageAnalyzer` provides automatic tissue detection on macro/overview images. It is called internally by the Existing Image workflow when no annotations are present and the user chooses "Run tissue detection."

**Available Threshold Methods:**

| Method | Description |
|--------|-------------|
| Otsu | Standard Otsu thresholding on grayscale |
| Mean | Mean intensity threshold |
| Percentile | Percentile-based threshold |
| Fixed | User-specified fixed threshold value |
| H&E Eosin / H&E Dual / Color Deconvolution | Color-space methods for stained tissue |
| **Artifact-aware (ARTIFACT_FILTER)** | **Otsu with artifact masking and morphological cleanup** |

**ARTIFACT_FILTER Method (default):**

The artifact-aware method combines artifact masking with Otsu thresholding to handle slides that have pen marks, dust, or other non-tissue debris. The algorithm is inspired by LazySlide (Zheng et al. 2026, Nature Methods).

**How it works:**
1. For each pixel, compute an artifact score: `max(R-G, 0) * max(B-G, 0)`. Tissue is typically green-dominant (in grayscale terms), so pixels where both red and blue significantly exceed green are flagged as potential artifacts.
2. Apply Otsu thresholding to the artifact score image to classify artifact vs. non-artifact pixels.
3. Apply standard Otsu thresholding on the grayscale image for tissue vs. background segmentation.
4. Combine: a pixel is classified as tissue only if it passes the grayscale threshold AND is not flagged as an artifact.
5. Apply morphological cleanup (median filter + morphological closing) to remove noise and fill gaps.

**Configuration:** The artifact filter parameters (median kernel size, closing kernel size, closing iterations) are configurable via Preferences. See [Tissue Detection Parameters](PREFERENCES.md#tissue-detection-parameters) for details.

**No additional dependencies:** The artifact filter uses QuPath's bundled OpenCV -- no external libraries are required.

---

## Exporting to Micro-Manager MDA

Every QPSC acquisition writes a Micro-Manager 2.0 compatible Multi-Dimensional Acquisition (MDA) plan alongside the tiles. This lets you re-acquire the same geometry (positions, channels, Z-stack) directly from Micro-Manager's MDA window -- useful for cross-checking, repeat runs after a hardware change, or handing the plan to a collaborator who acquires through MM rather than QPSC.

**File locations** (per region, in the per-region folder beside `TileConfiguration.txt`):

- `<projects>/<sample>/<modality folder>/<region>/MDA_<region>.txt` -- MM `SequenceSettings` JSON. MM's MDA "Load..." filter shows `.txt` by default.
- `<projects>/<sample>/<modality folder>/<region>/MDA_<region>.pos` -- MM `PositionList`, written in MM 2.0's
  "Micro-Manager Property Map" v2 encoding (the same format the Stage Position List window itself saves).
- `<projects>/<sample>/<modality folder>/<region>/MDA_NOTES.txt` -- plaintext provenance, the autofocus caveat, and any dropped multi-group presets or fallback device names.

**How to load in Micro-Manager 2.0:**

1. Open the **Multi-Dimensional Acquisition** window. Click **Load...** and select `MDA_<region>.txt`.
2. Open the **Stage Position List** window. Click **Load...** and select `MDA_<region>.pos`.
3. Review channels, Z range and step, and positions in the MM dialogs -- they should match the QPSC plan.

**Triggers.** The MDA files are written automatically at the start of every acquisition (auto-save). They can also be exported without acquiring via the **Save as MicroManager MDA...** button on the widefield, PPM, and Existing Image Acquisition setup dialogs; the button opens a confirmation alert with the saved path so you can jump straight to the folder. **Note:** To export MDA files, alignment must be run first (either manually or by acquiring once) — without alignment, the export button will show an error message asking you to run alignment first.

**Focus (Z) in the position list.** MDA files are written at the *start* of an acquisition, before autofocus has run, so the focal plane is not known yet. Those up-front exports carry XY only -- no Z device position and an empty `DefaultZStage` -- which is deliberate: a position list with a placeholder Z of 0 would drive the objective to absolute zero the moment the list is run in MM. Focus the sample yourself in MM before running an XY-only list. Once QPSC finishes acquiring the region it rewrites the `.pos` with the achieved plane, one Z per region (the server reports a single `final_z` per acquisition, not per tile). `MDA_NOTES.txt` states which of the two you are holding.

**Autofocus.** QPSC runs per-tile, server-side streaming autofocus. MM 2.0 uses its own per-position `AutofocusManager`, which is a different mechanism. To keep MM from fighting our AF after the fact, the exported MDA sets `useAutofocus: false`. If you want MM to autofocus when re-running the plan, re-enable the "Autofocus" checkbox in the MDA window and pick an MM AF method.

**PPM caveat.** PPM rotation angles do not map to MM `ConfigGroup` channels. PPM MDA files are written positions-only (`useChannels: false`); the angle list and rationale are recorded in `MDA_NOTES.txt`.

**Multi-group channels caveat.** A QPSC channel can carry presets across more than one MM `ConfigGroup`. MM's `SequenceSettings` allows only one channel group per channels list, so the writer keeps the first preset's group and lists the dropped presets in `MDA_NOTES.txt`. If you need the dropped presets active in MM, apply them manually (or future-edit the MDA file) before running.

**Live progress panel.** During acquisition the existing per-annotation progress bar gains a small dimension panel beneath it: a static summary line (tiles, channels or angles, Z, T, total images, estimated duration) plus live counters (`Channel: FITC`, `Z step 3/9`, `Tile 47/84`). A time-lapse progress bar slot is reserved and lights up when `timepoints > 1`. The MDA auto-save path is shown as an `MDA: <path>` label so you can find the saved files without leaving the dialog. If the counters ever drift from server reality, the per-axis labels collapse to a single "Dimension counters out of sync; showing aggregate only" note and the aggregate bar continues unaffected.

---

## Re-stitch Tiles

Re-run stitching on previously acquired tiles when the initial stitching failed or you want to change output format/compression. Tiles are preserved after a stitching failure, so this tool recovers them with optional parallel processing.

**When You Need It:**

- Stitching failed but tiles were successfully acquired (they're in TempTiles/)
- You want to change the output format (OME_TIFF vs OME_ZARR) or compression method
- You want to stitch a subset of angles/channels (use the Matching String filter)

**Key Features:**

- **Parallel stitching:** Angles (PPM) and channels (fluorescence) stitch simultaneously on SSDs for speed, or sequentially on spinning-disk drives to avoid I/O thrashing
- **Matching string filter:** Leave it empty (the default) or enter `.` to stitch every tile folder, meaning every sub-folder that holds a `TileConfiguration.txt`. Or enter part of a folder name to stitch only the folders that contain it: `0.0` for the PPM 0-degree angle, `DAPI` for the DAPI channel, `retardance` for an LC-PolScope `retardance` folder and its `driftcorr_retardance` copy. With an empty filter or `.`, an LC-PolScope region also stitches its five raw state folders, each as an image of its own (a normal acquisition merges them into one).
- **Pixel size:** filled in when you choose the folder, from the first record that has it: `pixel_size` in `acquisition_info.txt`, the objective and camera in that file looked up in the microscope config, `acquisition.pixel_size_um` in the `acquisition_metadata.json` the server writes beside the tile folders, then the tiles' own TIFF resolution. The gray text beside the field names the source. With none of these the field is empty and **Stitch & Import** stays disabled until you enter it; no value is carried over from an earlier re-stitch.
- **Output format selection:** OME_TIFF (single file) or OME_ZARR (directory format)
- **Compression tuning:** Options filtered by format (TIFF: LZW, JPEG, J2K, zstd; ZARR: LZW, ZLIB, Uncompressed)
- **Automatic project import:** Stitched images are added to the project using your configured naming conventions
- **Fills an unfilled placeholder:** when the failed run left a pending or failed project entry for an output (same sample, region, angle and objective), the stitched image fills that entry under its name instead of being added as a second entry. When more than one entry could match, it is added as a new entry.

**Access:** Extensions > QP Scope > Utilities > Project Tools > Re-stitch Tiles...

**Held tiles:** when an Existing Image Acquisition run (or a multi-slide slide) stops part way, its tiles are kept, and the **Held tiles** window offers **Stitch as a normal acquisition...** (this tool, opened on that folder) or **Delete tiles...**. See [TROUBLESHOOTING](TROUBLESHOOTING.md#tiles-held-after-a-run-stopped).

**Tile Recovery After Crashes:**

When parallel stitching exits unexpectedly, angles/channels are temporarily isolated into `_temp_<angle>_<hash>` folders. If stitching crashes before cleanup, tiles remain stuck there. To recover:
- Point the tool at the `_temp_*` folder and leave the matching string empty to re-stitch that angle/channel
- Or manually move the subdirectory back to the annotation folder and delete the empty `_temp_*` folder

---

## Stitching a Micro-Manager folder

QP Scope no longer stitches Micro-Manager tile folders itself. Use the Tiles to Pyramid extension: **Extensions > Tiles to Pyramid > Tiles-to-pyramid**, with **Stitching Method** set to **MicroManager metadata (MMStack or TIFF series)**. It reads tile positions and pixel size from the Micro-Manager metadata and handles axis inversion, per-channel stitching with a merge, time-point averaging and Z projection.

---

## Orientation Color View

Colors an LC-PolScope orientation image on screen, with the retardance image from the same acquisition setting the brightness. Change the color map or the brightness ceiling and the view updates at once. Nothing is re-stitched, re-acquired or written unless you export. It reads the stitched images' tiles for what is on screen, at the current zoom level, so a whole slide costs no more than one screen.

**Use:** open an LC-PolScope `..._orientation` or `..._retardance` image from the project, open the tool, and press **Show on viewer**. The other half is found by name: the two names differ only in `orientation` / `retardance`, as one acquisition writes them. While the view is on, every LC-PolScope retardance or orientation image you open is colored; other images show nothing.

| Control | What it does |
|---|---|
| Color map | **Uniform lightness** (every orientation equally light at equal retardance), **PPM colors** (listed only when the microscope config has a PPM hue calibration) or **HSV rainbow (OpenPolScope)**. See [CHANNELS.md](CHANNELS.md#5-the-lcpolscope-modality-type-liquid-crystal-polarization). |
| Full brightness at | The retardance, in nm, shown at full brightness; anything above it is at full brightness. Starts at the value set in the LC-PolScope acquisition panel's **Full brightness at** field if one was set, else the config's `display_retardance_ceiling_nm` (20 nm when there is none). |
| Color only | Ignore retardance: every pixel at full brightness. Empty background then shows as noisy color. Also the mode used when no retardance image is found. |
| Show on viewer / Hide | Turns the view on or off. Closing the window leaves it on. |
| Export color image... | Writes the colored image with the settings above as a pyramidal RGB OME-TIFF, `<name>_orientation_colour_<map>_<ceiling>nm.ome.tif` (or `_hueonly`), beside the stitched images, and adds it to the project. The entry carries the source image's metadata plus `orientation_colour.*` keys (map, brightness, calibration, registration, source images). The file is written tile by tile, so a whole slide takes minutes and little memory; a progress window shows it. A second export with the same settings gets a numbered name. |

The angle registration (`display_orientation_sign`, `display_orientation_offset_deg`) is read from the microscope config and stated in the window. Settings are remembered across sessions. The view uses QuPath's overlay opacity slider, and it shares the viewer's pixel-overlay slot with a pixel classifier preview: turning one on replaces the other. It is display only. Measure on the retardance and orientation images.

**Access:** Extensions > QP Scope > Utilities > Project Tools > Orientation Color View...

---

## Make Project Portable

Cleans up a project's ZARR-backed images and raw tile folders so the project is easy to copy off the acquisition workstation. ZARR images arise when stitching uses the **OME_ZARR** output format (either as the acquisition preference or via **Re-stitch Tiles** recovery run in OME_ZARR mode).

The tool works in two scenarios:

- **With ZARR entries:** Lists every ZARR-backed image with its OME-TIFF status (`READY`, `CONVERTING...`, or `MISSING`), offers ZARR conversion/archival options, and allows tile cleanup.
- **Without ZARR entries (tiles only):** If a project has already been fully converted to OME-TIFF, the tool still surfaces any remaining raw tile folders for cleanup. The dialog simplifies to show only the tile-cleanup option.

**ZARR handling** (when ZARR entries are present; choose one):

| Choice | What it does |
|---|---|
| **Convert ZARR to OME-TIFF** (recommended) | Swaps each project entry from ZARR to a sibling single-file `.ome.tif` via the QuPath `updateURIs()` mechanism, then deletes the ZARR. ZARR files with **no `.ome.tif` yet** (status `MISSING`) are converted on the spot -- no need to re-stitch. Conversion can take several minutes per file depending on size. Images still mid background-conversion (`CONVERTING...`) are skipped; click **Refresh** later. |
| **Zip ZARR to .ome.zarr.zip archive** | Zips each `.ome.zarr` directory into a sibling `.ome.zarr.zip` and deletes the directory. Use this when conversion is too slow or you want a lossless single-file archive. **Important:** QuPath's image reader cannot open a zipped ZARR -- you must extract each `.ome.zarr.zip` back to a `.ome.zarr` directory before reopening the project. The archive expands in place, so the project entry works again once extracted. |
| **Leave ZARR untouched** | Does not touch the ZARR files at all. Combine with tile deletion to *only* clean up raw tiles. |

**Tile images:** A **Keep individual tile images** checkbox (unchecked by default) controls whether the raw, un-stitched per-mode acquisition tile folders are deleted. This is independent of the ZARR choice -- e.g. *Leave ZARR untouched* + delete tiles cleans up only the raw tiles, or run the tool on a fully-converted project to delete tiles with no ZARR conversion involved. The dialog shows the tile count and total size.

**What Gets Preserved:**

- For the Convert path, all annotations, detections, image metadata, and thumbnails remain unchanged (`updateURIs()` only repoints the backing file).
- Acquisition metadata files inside the tile folders are preserved -- only raw tile images are removed.
- Anything in a `_protected` folder inside an acquisition folder (for example the background images a run used) is preserved, and the tile count the dialog shows leaves those files out.

Individual tiles are only needed if you plan to **re-stitch** the acquisition. The dialog shows a permanent-deletion warning that changes with the selected options and requires confirmation before deleting anything.

**When You Need It:**

- You've acquired images using the OME_ZARR output format and want single-file OME-TIFFs instead
- You want to archive or share a project with minimal file size (only single-file OME-TIFFs, no ZARR directories or raw tiles)
- Your project has already been fully converted to OME-TIFF but raw tile folders remain (the tool can clean those up independently)
- You're copying the project from the acquisition workstation to storage or a shared server

---

## Export Spatial Relationships (OME-NGFF 0.6)

Writes where every image in the project sits relative to the others and to the microscope stage, in the standard [OME-NGFF 0.6](https://ngff.openmicroscopy.org/specifications/0.6/index.html) `scene` format. Use it to hand a project's spatial layout to other software (napari, BigStitcher, ome-zarr-py and other 0.6 readers), or to keep a plain-text record of it next to the data.

It reads the project's saved alignments and image metadata, and **changes nothing** in the project. No microscope connection is needed.

**Output:** one or more `qpsc_scene_<stage>.json` files in `<project folder>/ngff/`. Running it again replaces them.

- One file per group of linked images. Images anchored to one microscope's stage share a file (`qpsc_scene_PPM.json`). A slide aligned on two microscopes links both stages, giving one combined file (`qpsc_scene_OWS3+PPM.json`).
- Stage coordinates are in micrometres. Image coordinates are full-resolution QuPath pixels.

**What it records:**

| Image | Placed by |
|---|---|
| Overview (macro) image with a saved slide alignment | the alignment, including any optical flip and the holder rotation of the slide's working image |
| "(Camera View)" companion | a mirror (and rotation, for a rotated companion) to its overview image |
| Annotation-driven acquisition | its recorded stage offset and field of view -- the same calculation Propagation Manager uses |
| Bounding-box acquisition | its saved alignment, or its recorded stage bounds |

**Images it skips** are listed in the completion dialog (expand **Details**) and in the file under `attributes.qpsc.skipped`, each with the reason. The common ones:

- **Slides with working images in more than one orientation, one of them rotated** (for example a slide used on the 4-slide vertical holder and also on a flat holder). An alignment saved by a current QPSC records which image it was made on, and the slide is exported. An alignment file saved before that was recorded does not say, so the slide is left out, and the reason tells you to save the alignment again (re-run the alignment for that slide). A slide with one rotated working image is exported either way.
- Acquisitions with no recorded microscope, or whose field of view cannot be found.
- Images with no alignment or stage position at all.

> **These are sidecar files, not OME-Zarr images.** They follow the 0.6 `scene` schema, but name each image instead of pointing at a Zarr folder; `attributes.qpsc.images` maps each name to its project image. QPSC's stitched images are still OME-TIFF, because QuPath cannot yet read the Zarr v3 files that NGFF 0.6 requires.

---

## Report a Bug

Easily submit bug reports directly from QuPath without needing a GitHub account or manually creating an issue.

**How to use:**
1. Go to **Extensions > QP Scope > Report a Bug...**
2. Fill in how to reach you first (the contact fields are at the top of the dialog):
   - **GitHub username** (e.g., "alice" or "@alice") — will mention you on the issue so GitHub notifies you of replies
   - **image.sc forum username** (e.g., "alice") — will link to your forum profile in the issue
   - Both fields are optional and displayed publicly in the issue. Without a GitHub username nobody can reply to you about the report, so add one if you want to hear back. Leave both blank to report anonymously.
3. Enter a one-line **Summary** (8–80 characters, required) — this becomes the GitHub issue title
4. Write a **Description** of what went wrong (minimum 20 characters)
5. Optionally include:
   - **System info** (OS version, Java version, QuPath version)
   - **QPSC session log** (activity from the current session)
   - **Microscope server log** (the Python command server's session log, fetched over the socket; only available when connected to the server)
   - **QuPath log** (QuPath's own application log — the same messages shown in **View > Show log**)
   - **Screenshot** (of the QuPath window; you will be shown a preview before sending)
6. Check **"Open the issue in my browser after submitting"** (enabled by default) to automatically open your submitted issue
7. Click **Submit**

**Important: reports are anonymous by default.** You do not need a GitHub account to file one -- the issue is created by the reporting service, not from your GitHub account, so GitHub does not automatically notify you of replies. To receive notifications, either add your GitHub username (which will @-mention you on the issue) or manually comment on the issue on GitHub after it is created. If you submit without a GitHub username, the confirmation shows how to follow the issue: open it on GitHub and click **Subscribe** (this needs a GitHub account).

The QuPath log is captured live in memory while QuPath runs, so it attaches even though QuPath does not write a log file by default. For a more complete log that also includes QuPath's startup (before the extension loaded), enable **Edit > Preferences > General > "Create log files"** (set a user directory if prompted) and restart QuPath; the reporter then attaches that on-disk log instead.

Large logs are trimmed to fit GitHub's issue size limit: the version/startup banner is always kept (for provenance) along with the most recent lines (where errors usually appear), with an `[N chars omitted]` note in between.

Your report will be filed as a GitHub Issue in the QPSC issue tracker with all the information you provided, and the issue URL will be shown once submission completes.

**What is redacted, and what is not.** Text attachments -- the logs and the system-info block --
have your home directory replaced with `~`, so the report does not carry your Windows or Linux
username. Paths outside your home directory are left as they are: a lab share or a data drive
(`K:\...`) is usually the most useful part of a log, so it is kept. Note that logs record image
and project *names*, which are not redacted. Your contact fields (GitHub and image.sc usernames) are user-provided and not redacted.

**Screenshot note:** The screenshot is not automatically redacted. You will see a mandatory preview dialog before anything is sent — close any sensitive windows first (passwords, personal info, etc.).

**What happens to your data:**
- Reports are submitted to a Cloudflare Worker that holds a GitHub authentication token server-side (your JAR never contains a token)
- The Worker files the issue in the public QPSC GitHub repository
- No data is stored on Cloudflare or any third party beyond GitHub

---

## See Also

- [Workflows Guide](WORKFLOWS.md) - Step-by-step workflow documentation
- [Preferences Reference](PREFERENCES.md) - All settings explained
- [Troubleshooting Guide](TROUBLESHOOTING.md) - Common issues and solutions
