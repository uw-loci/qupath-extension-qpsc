# QPSC Preferences Reference

This document provides comprehensive documentation for all QPSC preferences available in QuPath's Preferences panel.

**Location:** Edit > Preferences > QuPath SCope

---

## Quick Reference Table

| Preference | Type | Default | Description |
|------------|------|---------|-------------|
| [Flip macro image X](#flip-macro-image-x) | Boolean | OFF | Flip image horizontally |
| [Flip macro image Y](#flip-macro-image-y) | Boolean | OFF | Flip image vertically |
| [Microscope Config File](#microscope-config-file) | File | - | Path to microscope YAML config |
| [Server launcher](#server-launcher) | File | (empty) | Program QPSC runs to start the microscope server for the demo microscope |
| [Macro image pixel size in microns](#macro-image-pixel-size-in-microns) | String | (empty) | (Deprecated — auto-resolved from image calibration) |
| [Projects Folder](#projects-folder) | Directory | - | Root folder for slide projects |
| [Tissue Detection Script](#tissue-detection-script) | File | - | Optional Groovy script for tissue detection |
| [Data Bounds Classifier](#data-bounds-classifier) | File (.json) | - | Pixel classifier that finds the data region on acquired images (alignment workflow) |
| [Tissue Artifact Filter Enabled](#tissue-artifact-filter-enabled) | Boolean | ON | Use artifact-aware tissue detection |
| [Tissue Two-Pass Refine](#tissue-two-pass-refine) | Boolean | OFF | Apply second refinement pass |
| [Tissue Median Kernel](#tissue-median-kernel) | Integer | 17 | Median filter kernel size |
| [Tissue Morph Close Kernel](#tissue-morph-close-kernel) | Integer | 7 | Morphological closing kernel size |
| [Tissue Morph Close Iterations](#tissue-morph-close-iterations) | Integer | 3 | Morphological closing iterations |
| [High Bit Depth PPM Capture](#high-bit-depth-ppm-capture) | Boolean | OFF | Acquire PPM frames at higher camera bit depth |
| [Birefringence Minimum Intensity](#birefringence-minimum-intensity) | Integer | 10 | Dark region noise suppression threshold for PPM |
| [Enable time-lapse acquisition](#time-lapse-options) | Boolean | OFF | Repeat acquisition over multiple timepoints at fixed interval |
| [Timepoints](#time-lapse-options) | Integer | 2 | Number of times full acquisition is repeated (at least 2) |
| [Interval (s)](#time-lapse-options) | Double | 60.0 | Seconds between start of consecutive timepoints |
| [Timepoint projection](#time-lapse-options) | Choice | None | How timepoints are combined: None keeps every timepoint, or Mean, Max/Min Intensity, Sum, Std Deviation |
| [Order](#time-lapse-options) | Choice | Across the region | Where the timepoints go: across the region, per position, or per Z plane |
| [Tile Handling Method](#tile-handling-method) | Choice | None | How to handle intermediate tiles |
| [Tile Overlap Percent](#tile-overlap-percent) | Double | 10.0 | Overlap between adjacent tiles |
| [Compression type](#compression-type) | Choice | LZW | OME pyramid compression |
| [Stitching output format](#stitching-output-format) | Choice | OME_TIFF | Output format for stitched images |
| [Stitching concurrency](#stitching-concurrency) | Integer | 4 | Max angles/channels stitched at once per annotation |
| [Stitch derived outputs concurrently](#stitch-derived-outputs-concurrently) | Boolean | ON | Derived outputs (retardance, orientation, `.biref`, `.sum`) stitch beside the angles/channels and the merge; off = after the merge |
| [Register tiles on image content](#register-tiles-on-image-content) | Boolean | false | Correct tile positions by matching overlap content instead of trusting the stage |
| [EDF Sharpness Metric](#edf-sharpness-metric) | Enum | tenengrad | EDF sharpness measurement method. **Not in the Preferences pane** -- edited via the "EDF settings..." button in the acquisition dialog |
| [EDF Averaging Window](#edf-averaging-window) | Integer | 9 | EDF local averaging window, in pixels. **Dialog only**, as above |
| [EDF Focal-Surface Smoothing](#edf-focal-surface-smoothing) | Integer | 5 | EDF median-filter size for the plane-selection map; 0 disables. **Dialog only**, as above |
| [Microscope Server Host](#microscope-server-host) | String | 127.0.0.1 | Server IP address |
| [Microscope Server Port](#microscope-server-port) | Integer | 5000 | Server port number |
| [Auto-connect to Server](#auto-connect-to-server) | Boolean | ON | Connect on QuPath startup |
| [No Manual Autofocus (Danger)](#no-manual-autofocus-danger) | Boolean | OFF | Skip manual focus dialogs |
| [Disable All Autofocus (Danger)](#disable-all-autofocus-danger) | Boolean | OFF | Send `--af-disabled` on the wire so server runs zero AF |
| [Focus surface (experimental)](#focus-surface-experimental) | Choice | off | Fit a plane (or a curved surface) through an acquisition's AF results and judge each new result against it |
| [Focus survey points (experimental)](#focus-survey-points-experimental) | Integer | 0 | Measure the focus surface at N spread-out tiles before the tile loop |
| [Inherit focus tilt within a holder (experimental)](#inherit-focus-tilt-within-a-holder-experimental) | Boolean | OFF | Let a slide take its focus tilt from agreeing slides in the same loading |
| Save Raw Tiles | Boolean | OFF | Save unprocessed tiles alongside corrected |
| Warn On Low Disk Space | Boolean | ON | Alert when disk space is low before acquisition |
| [Setup-pass automation](#setup-pass-automation) | Choice | MANUAL | How much of the multi-slide setup pass runs without a human |
| [Reuse saved alignment (TESTING ONLY)](#reuse-saved-alignment-testing-only) | Boolean | OFF | Multi-slide batch alignment reuse (UNSAFE, testing only) |
| [Autofocus on slot jump](#autofocus-on-slot-jump) | Boolean | ON | Auto-focus after stage reaches each slot during multi-slide batch |
| [Zoom Stage Map to tissue on alignment start](#zoom-stage-map-to-tissue-on-alignment-start) | Boolean | ON | Auto-zoom Stage Map to green tissue box at alignment start |
| [Image name includes: Objective](#image-name-includes-objective) | Boolean | OFF | Add objective to filename |
| [Image name includes: Modality](#image-name-includes-modality) | Boolean | OFF | Add modality to filename |
| [Image name includes: Annotation](#image-name-includes-annotation) | Boolean | OFF | Add annotation name to filename |
| [Image name includes: Angle](#image-name-includes-angle) | Boolean | ON | Add angle to filename |
| [Metadata Propagation Prefix](#metadata-propagation-prefix) | String | OCR | Prefix for inherited metadata |
| [Live Viewer: Position Overlay Text Size](#live-viewer-position-overlay-text-size) | Choice | (QuPath location size) | Text size for the position overlay |
| [Live Viewer: Dock Histogram Right](#live-viewer-dock-histogram-right) | Boolean | OFF | Dock the histogram + noise stats on the right (vertical) instead of below the image |
| [Modality colors](#modality-colors) | Button | (suggested per modality) | Opens the window that sets each modality's window color |

---

## Image Flipping & Stage Direction

These settings control the coordinate transformation between QuPath and the microscope.

### Flip macro image X

| Property | Value |
|----------|-------|
| Type | Boolean |
| Default | OFF |
| Requires Restart | No |

**Description:**
Flips the image horizontally for coordinate alignment. Enable when the optical light path creates a horizontally mirrored image relative to stage coordinates.

**When to Enable:**
- Stage moves right but feature moves left in image
- Scanned images appear horizontally mirrored
- After verifying with alignment workflow

---

### Flip macro image Y

| Property | Value |
|----------|-------|
| Type | Boolean |
| Default | OFF |
| Requires Restart | No |

**Description:**
Flips the image vertically for coordinate alignment. Enable when the optical light path creates a vertically mirrored image.

**When to Enable:**
- Stage moves up but feature moves down in image
- Scanned images appear vertically mirrored
- After verifying with alignment workflow

---

### Stage polarity (in the microscope config, not a preference)

Until 2026-10-27 this was two preferences, **Inverted X stage** and **Inverted Y stage**. They were one pair per QuPath install, so a QuPath that switched between microscopes carried one stage's values to the next. It is now `stage.polarity` in each microscope's config file:

```yaml
stage:
  polarity: INVERT_XY   # NORMAL | INVERT_X | INVERT_Y | INVERT_XY
```

| Microscope | `stage.polarity` |
|---|---|
| PPM | `NORMAL` |
| OWS3 | `INVERT_XY` |
| LC-PolScope (both cameras) | `INVERT_Y` |

**Description:**
Hardware stage wiring polarity. `INVERT_X` means MicroManager's `+X` command moves the physical stage in the lab `-X` direction (the encoder or device adapter is wired backwards relative to the lab frame); likewise for Y. It drives tile order, the alignment's directions, the Live Viewer arrows, joystick and double-click, the stitcher's flip flags and the Stage Map (including Stage View, which shows the stage as seen from the front). A config without it reads as `NORMAL`, with a warning in the QuPath log.

This is a pure hardware property. It does NOT describe how the image appears on screen; for that, see [Camera orientation](#camera-orientation-in-the-microscope-config-not-a-preference).

**How to diagnose:**
Verify it by direct observation of the stage carrier, not by looking at the image. Issue `core.setXYPosition(core.getXPosition() + 100, core.getYPosition())` from a MicroManager script and watch which way the physical stage moves; repeat for Y.

**How to change it:**
Edit the config file, or use **Calibrate Directions** (Live Viewer > Navigate tab > `Calibrate Directions...`) > **Manual override**, which writes `stage.polarity` to the active microscope's config. The calibration itself does **not** change polarity: it solves `Camera orientation` under the polarity in the config. If it reports "no camera orientation matches," the polarity may be wrong; re-run the MicroManager-script check above.

Do NOT change polarity as a workaround for arrow buttons or stitched tiles looking flipped; that is a camera orientation issue.

---

### Camera orientation (in the microscope config, not a preference)

Camera orientation is a fact about how each camera sits on its microscope, so it is kept in the microscope config, one value per camera, under `hardware`:

```yaml
hardware:
  detectors:
    - LCPS_DETECTOR_HAMAMATSU_FLASH_001
    - LCPS_DETECTOR_FLIR_ORYX_001
  camera_orientation:
    LCPS_DETECTOR_HAMAMATSU_FLASH_001: FLIP_V
    LCPS_DETECTOR_FLIR_ORYX_001: NORMAL
```

The key is the detector ID listed under `hardware.detectors` (for example `LCPS_DETECTOR_FLIR_ORYX_001`), not the Micro-Manager camera name. The values above are only an example. QPSC reads the value for the camera in use (on a two-camera microscope, the camera Micro-Manager has loaded when QPSC connects). **Calibrate Directions** writes it for the camera in use; you can also edit the file. There is no Camera orientation entry in the Preferences panel.

- **First start with a config that has no value:** QPSC copies the value of the old QuPath preference (`NORMAL` if it was never set) into the config for the camera in use, once per config file, and logs `Camera orientation ... copied from the QuPath preference`. On a microscope with two cameras, the other camera gets no copy: it reads `NORMAL`, with a warning in the log, until you run Calibrate Directions with that camera in use. To put the other camera in use, start Micro-Manager with that camera's configuration and reconnect QPSC; the QuPath log line `Camera in use: <detector>` confirms the change.
- **No value for the camera in use** (after that first copy): `NORMAL`, with the warning `hardware.camera_orientation.<detector ID> is not set ... Run Live Viewer > Calibrate Directions to set it.`
- **Demo and offline microscopes:** their bundled configs declare `NORMAL` for their cameras, and nothing is copied into them.

**Description:**

`Camera orientation` describes the **net optical relationship** between your sample and your displayed image. It composes with the [stage polarity](#stage-polarity-in-the-microscope-config-not-a-preference) (`stage.polarity` in the microscope config) via `StageImageTransform` to form the complete stage ⇔ image relationship used by arrow buttons, the virtual joystick, double-click-to-center, and the stitcher's tile placement.

**⚠️ IMPORTANT — what this setting is NOT:**

- It is **not** a command to rotate or flip your displayed image.
- It does **not** change anything about what the Live Viewer shows. The Live Viewer keeps displaying exactly the same pixels regardless of this setting.
- It is **not** about whether you physically rotated your camera hardware.

**What it IS:**

A label describing how the displayed image is *already* related to the sample frame, so the software can do correct sign math for stage commands and tile placement. Your scope may have an image flip inherent to its optics (a dichroic, a mirror, a prism in the adapter, or just the way the sensor is wired) that you never installed — and this setting tells the software about that existing flip so it can compensate.

**Concrete example (OWS3, 2026-04-09):** The Nikon Ti2 body on OWS3 produces a horizontally-flipped image path even though the camera itself is mounted normally and nothing was physically rotated. The correct setting on OWS3 is `FLIP_H`. Changing from `NORMAL` to `FLIP_H` does not alter the Live Viewer image at all — but it fixes the X axis of the stitched output, which was previously mirrored.

**Values:**

Axis-aligned (fully supported by all subsystems including the stitcher):
- `NORMAL` — the simplest case. Sample `+X` appears at display right; sample `+Y` appears at display down. Start here for any new scope.
- `FLIP_H` — there's a *net* horizontal flip somewhere in the optical path. Sample `+X` appears at display **left**. This is the setting OWS3 turned out to need.
- `FLIP_V` — net vertical flip in the optical path. Sample `+Y` appears at display **up**.
- `ROT_180` — the image is upside-down relative to the stage frame. Equivalent to `FLIP_H` composed with `FLIP_V`.

Rotation / transpose cases (supported by Live Viewer controls but **not** by the stitcher — acquisitions will log an error and the stitched output will be mis-oriented until full rotation support lands):
- `ROT_90_CW` — image is rotated 90° clockwise relative to stage frame.
- `ROT_90_CCW` — image is rotated 90° counter-clockwise (= 270° CW).
- `TRANSPOSE` — diagonal transpose (swap X and Y axes).
- `ANTI_TRANSPOSE` — anti-diagonal transpose.

**How to Configure:**

**Recommended:** connect to the microscope first; until QPSC knows which camera is in use, **Apply** refuses with an error. Then open Live Viewer → Navigate tab → `Calibrate Directions...` (also a step in the Setup Wizard). The dialog jogs the stage in `+X` and `+Y`, asks which way the tissue in the image moved across the screen (the opposite of the view's pan), and solves for the `Camera orientation` that matches under the stage polarity in the config (`stage.polarity`). **Apply** writes only the camera orientation, to `hardware.camera_orientation.<detector ID>` in the active microscope config for the camera in use -- polarity is treated as a hardware-wiring fact (see the [stage polarity](#stage-polarity-in-the-microscope-config-not-a-preference) sections above) and must be verified separately by direct stage observation. If the tool reports "no camera orientation matches," that is a signal your polarity may be wrong; verify via the MicroManager-script check before retrying. Manual override is available for users who need to edit both at once.

**Manual procedure (fallback):**

The goal is to pick whichever combination of `stage.polarity` (in the microscope config) + `Camera orientation` makes **all four of these** produce the correct visual result on your scope:

1. Arrow buttons (Sample Movement checked) — direction matches the button you press
2. Virtual joystick — direction matches the drag
3. Double-click-to-center — the clicked feature jumps to the center of the view
4. A small stitched 2×2 acquisition — the corners are laid out as expected

To try a value, use Calibrate Directions > **Manual override**, which writes it to the config at once for the camera in use, or edit `hardware.camera_orientation.<detector ID>` in the config and restart QuPath.

Procedure:
1. Start with the `stage.polarity` your config already has, and `Camera orientation = NORMAL`.
2. Test the four live gestures. If all four work, you may still need to verify stitching (step 4) — it's possible for gestures to appear correct but stitching to be wrong, as we found on OWS3.
3. Run a small 2×2 stitched acquisition.
4. If only the stitched X axis is wrong, try `FLIP_H`.
5. If only the stitched Y axis is wrong, try `FLIP_V`.
6. If both stitched axes are wrong, try `ROT_180`.
7. Only if none of the axis-aligned values work, and you genuinely have a physically rotated camera sensor, pick one of the rotation values — but be aware the stitcher won't fully support it yet.

Remember: changing `Camera orientation` will **not** make your Live Viewer image appear flipped or rotated. It only changes the software's interpretation of direction signs. If the Live Viewer looks correct with `NORMAL` but stitching is wrong, that's a legitimate reason to try `FLIP_H` or `FLIP_V` even though "nothing looks flipped".

**Debugging:** When QuPath starts, QPSC logs a `Live-view coordinate transform at startup` block to the log file (Help → Show Log). It shows the current stage/camera settings and the resulting mmDelta signs for each canonical gesture. If anything looks wrong, paste that block into a bug report.

---

## Server Connection

Settings for communicating with the microscope control server.

### Microscope Server Host

| Property | Value |
|----------|-------|
| Type | String |
| Default | 127.0.0.1 |
| Requires Restart | No |

**Description:**
IP address or hostname of the computer running the microscope control server.

**Common Values:**
- `127.0.0.1` - Local machine (same computer)
- `localhost` - Same as 127.0.0.1
- `192.168.x.x` - Remote machine on local network

---

### Microscope Server Port

| Property | Value |
|----------|-------|
| Type | Integer |
| Default | 5000 |
| Range | 1024-65535 |
| Requires Restart | No |

**Description:**
Port number the microscope server listens on. Must match the port configured in the Python server.

**Note:** If port 5000 is in use, choose another port and update both QuPath preferences and server configuration.

---

### Auto-connect to Server

| Property | Value |
|----------|-------|
| Type | Boolean |
| Default | ON |
| Requires Restart | Yes |

**Description:**
When enabled, QuPath automatically attempts to connect to the microscope server on startup.

**Recommendations:**
- **ON** if you always use microscope with QuPath
- **OFF** if you sometimes use QuPath without microscope access

---

### Server launcher

| Property | Value |
|----------|-------|
| Type | File path |
| Default | (empty) |
| Requires Restart | No |

**Description:**
The program QPSC runs, with `--demo`, when **Connect to a Demo Microscope...** finds no
microscope server listening on the configured port: the `microscope-command-server`
executable from the Python environment that holds the QPSC packages (its `Scripts`
folder on Windows, `bin` elsewhere), or the repository's `start_server.bat` (batch files
run through `cmd.exe /c`). Empty means "whatever `microscope-command-server` is on the
PATH"; a virtual environment's programs are found only while it is activated, see
[Troubleshooting: Demo microscope](TROUBLESHOOTING.md#demo-microscope). A server already
listening is used instead of starting one, provided it is the demo server (its camera is
`DCam` or `DMonoCam`); a server with a real camera is refused, see
[Troubleshooting](TROUBLESHOOTING.md#q-connect-to-a-demo-microscope-says-a-microscope-server-is-already-running-with-a-real-camera).

**Changing it:** edit or clear the **Server Launcher** entry under **Edit > Preferences >
QuPath SCope**, or click **Locate server program...** in the dialog that appears when the
server could not be started. Cleared, QPSC goes back to the PATH.

**Example:** `C:\Users\<you>\venv_qpsc\Scripts\microscope-command-server.exe` (the
Windows virtual environment from Installation step 3) or
`/home/<you>/venv_qpsc/bin/microscope-command-server` (Linux).

---

## File & Path Configuration

Settings for file locations and paths.

### Microscope Config File

| Property | Value |
|----------|-------|
| Type | File |
| Default | Offline placeholder (auto-installed on first launch) |
| Requires Restart | No -- changing it offers a **Switch Microscope** (see below) |
| **REQUIRED** | Yes |

**Description:**
Path to the YAML configuration file describing your microscope setup. This file defines available modalities, objectives, detectors, stage limits, and other hardware parameters.

**Changing it while QuPath is open:**
About a second and a half after you finish editing this field (or pick a file), if the new path
is a different, existing file, QPSC offers to switch to it. The same action is available any time
from **Extensions > QP Scope > Utilities > Microscope Configuration > Switch Microscope...**.
A switch disconnects from the command server and reconnects with the new config, rebuilds the
QP Scope menu (modality submenus, Multi-Slide, JAI tools), closes and reopens the Live Viewer
and Stage Map if they were open, and closes every other QP Scope window (camera control,
calibration and progress windows), since they describe a microscope that is no longer
connected. It is refused while an acquisition is running, and a file that fails validation is
rolled back -- the previous configuration and preference value are restored. Declining the
offer puts the preference back to the config still in use, so it always names the file QPSC is
running; to use the other file later, choose it with **Utilities > Switch Microscope**.

**Offline / Analysis default:**
If this preference is empty on launch (a fresh install), QPSC auto-installs and
selects a bundled **Offline / Analysis** placeholder microscope at
`<QuPath user directory>/qpsc-offline-microscope/config_Offline.yml`. This lets
the extension load cleanly with no microscope and no command server: PPM analysis
and project utilities are available while hardware/acquisition workflows are
disabled. Point this preference at a real `config_<scope>.yml` (or run the Setup
Wizard) to enable acquisition. The placeholder is created once and never
overwritten.

**Demo microscope:** **Extensions > QP Scope > Utilities > Microscope Configuration > Connect to a Demo Microscope...**
extracts a second bundled config, `<QuPath user directory>/qpsc-demo-microscope/config_Demo.yml`
(marked `microscope.demo: true`), and switches this preference to it; on Windows the value
becomes `C:\Users\<you>\QuPath\v0.7\qpsc-demo-microscope\config_Demo.yml`. Unlike the
placeholder it is a complete, acquisition-capable configuration, driven by the microscope
server started with `--demo`. The connect also sets the Live Viewer's remembered exposure
to the demo's 10 ms. The camera orientation and the stage polarity come with the demo's
config (`camera_orientation: NORMAL` for both simulated cameras, `stage.polarity: NORMAL`),
like every other microscope's, so switching back to your microscope needs nothing restored. Switch back with **Extensions > QP Scope > Utilities > Microscope
Configuration > Switch Microscope...**, or change this preference and accept the offer.

**CRITICAL WARNING:**
Using the wrong configuration file could damage the microscope! Ensure this points to the correct configuration for your specific microscope system.

**Example:** `F:/QPScopeExtension/smartpath_configurations/microscopes/config_PPM.yml`

---

### Macro image pixel size in microns

| Property | Value |
|----------|-------|
| Type | String |
| Default | (empty — not set) |
| Requires Restart | No |
| **REQUIRED** | No (legacy; automatically resolved from image) |

**Description:**
Deprecated: This preference is no longer required. The Existing Image Acquisition and Multi-Slide Acquisition workflows now automatically resolve pixel size from the open image's calibration instead of reading this preference.

**Why this preference was needed (legacy):**
Previously, when acquiring from an existing macro image, QPSC required this preference to be set to transform QuPath image coordinates (in pixels) to physical stage coordinates (in microns). If left unset, the workflow would crash with "Macro image pixel size is not set." That crash is now fixed: pixel size is read from the image metadata, making this preference optional.

**If you have set this preference:**
It is safe to leave it in place — it will not interfere with acquisition. You do not need to remove it.

**Current usage:**
- **Existing Image Acquisition:** No longer required. The workflow automatically resolves pixel size from the open image's calibration.
- **Multi-Slide Acquisition:** Same as above; the preference is not read.

The Microscope Alignment workflow reads `macro: pixel_size_um` directly from the selected scanner's configuration file instead (which is the preferred pattern), and has never used this preference.

**Legacy error message (no longer shown):**
In prior versions, if this preference was unset, the workflow displayed:
```
Macro image pixel size is not set.

This is the macro image's pixel size in microns, a measured property of the slide 
scanner that produced it. It cannot be guessed: every stage coordinate derived 
from the macro image scales directly with it.

Set it in Preferences -> QPSC -> 'Macro image pixel size in microns'. The value 
is on the scanner's configuration under 'macro: pixel_size_um' (for example, 81.0 
for the Ocus40).
```
This error no longer occurs.

---

### Projects Folder

| Property | Value |
|----------|-------|
| Type | Directory |
| Default | (none) |
| Requires Restart | No |

**Description:**
Root folder where slide projects and acquisition data are stored. New projects are created as subdirectories within this folder. When no project is open, the acquisition dialogs require a folder (a full path) before they will start, and Bounded Acquisition uses the folder shown in its dialog.

**Structure:**
```
ProjectsFolder/
  +-- Sample001/
  |     +-- project.qpproj
  |     +-- SlideImages/
  +-- Sample002/
        +-- project.qpproj
        +-- SlideImages/
```

---

### Tissue Detection Script

| Property | Value |
|----------|-------|
| Type | File |
| Default | (none) |
| Requires Restart | No |

**Description:**
Optional Groovy script for automatic tissue detection before imaging. If specified, this script runs to identify tissue regions.

---

### Data Bounds Classifier

| Property | Value |
|----------|-------|
| Type | File (.json pixel classifier) |
| Default | (none) |
| Requires Restart | No |

**Description:**
A QuPath pixel classifier (`.json`) that segments the full-resolution acquired-slide image into "background/padding" vs "data" regions. The Microscope Alignment workflow uses this to compute the **bounding box of the actual data area** on the SVS/OME-TIFF; that box is paired with the green-box center detected on the macro image to build a safe macro-to-stage transform.

**Why this matters:** without an accurate data bounding box, the alignment math falls back to "use the entire image" -- which on a typical SVS includes the slide label and would let the stage drive into the label area. The workflow therefore refuses to save a transform when this preference is unset. It checks up front: if the preference is unset, or names a file that does not exist, Microscope Alignment stops before its first dialog and says which file is missing and where to set it.

**Choosing a classifier per scanner / modality:** different sample classes have different "background" appearances. One classifier per sample class is fine; swap the preference when you switch sample classes. Examples:

| Sample class | Background appearance | Classifier intent |
|---|---|---|
| Ocus40 brightfield | White pyramid padding around tissue | Detect white -> inverse = tissue |
| Aperio SVS brightfield | White slide regions outside tissue | Same: white -> inverse = tissue |
| Hamamatsu mrxs brightfield | Black border around tissue | Detect black -> inverse = tissue |
| Widefield fluorescence | Dark/zero pixels outside lit area | Detect dark -> inverse = signal |
| Laser-scanning multi-channel | Dark zero-signal pixels | Same as widefield fluorescence |

**Building one:** in QuPath, train a 2-class pixel classifier (e.g. "Other" = background, anything else = data) on a representative full-resolution image, save as JSON, and point this preference at it. The alignment workflow runs `createAnnotationsFromPixelClassifier` then `makeInverseAnnotation()` -- so the classifier only needs to identify the background class accurately; the data class falls out by inversion.

**Behavior when the image has no padding:** if the classifier finds no background, the workflow uses the full image bounds (correct for already-cropped images).

**Note:** previously this functionality was hard-coded to `WhiteBackground.json` and inferred from the Tissue Detection Script's directory. As of 2026-04-29 it is a first-class preference. Existing rigs with `WhiteBackground.json` should point this preference directly at that file.

---

## Tissue Detection Parameters

These settings control the built-in artifact-aware tissue detection algorithm used by `MacroImageAnalyzer`. The algorithm identifies tissue regions on macro/overview images while filtering out non-tissue artifacts such as pen marks, dust, and slide edge debris. Algorithm inspired by LazySlide (Zheng et al. 2026, Nature Methods).

### Tissue Artifact Filter Enabled

| Property | Value |
|----------|-------|
| Type | Boolean |
| Default | ON |
| Requires Restart | No |

**Description:**
When enabled, tissue detection uses the ARTIFACT_FILTER method which computes `max(R-G, 0) * max(B-G, 0)` per pixel to identify non-tissue artifacts (pen marks, dust, colored debris). Pixels with high artifact scores are excluded before applying Otsu thresholding on grayscale intensity for tissue segmentation.

When disabled, tissue detection falls back to standard Otsu thresholding without artifact masking.

**When to Enable:**
- Slides with pen marks or colored labels near tissue
- Samples with dust or debris on the coverslip
- Any case where standard thresholding incorrectly includes non-tissue regions

**When to Disable:**
- Clean slides without artifacts
- Samples where the artifact filter incorrectly masks tissue (e.g., tissue with unusual color properties)

---

### Tissue Two-Pass Refine

| Property | Value |
|----------|-------|
| Type | Boolean |
| Default | OFF |
| Requires Restart | No |

**Description:**
When enabled, runs a second refinement pass after the initial tissue detection. The refinement pass can improve boundary accuracy for tissue regions with ambiguous edges.

**When to Enable:**
- Tissue regions have irregular or poorly defined boundaries
- Initial detection includes too much background at tissue edges
- High-precision region selection is required

---

### Tissue Median Kernel

| Property | Value |
|----------|-------|
| Type | Integer |
| Default | 17 |
| Range | 3-51 (must be odd) |
| Requires Restart | No |

**Description:**
Size of the median filter kernel applied to the binary tissue mask. The median filter removes salt-and-pepper noise (small isolated pixels) from the detection result. Larger values produce smoother masks but may lose fine tissue detail.

**Recommended Ranges:**
- **3-9**: Minimal smoothing, preserves small tissue fragments
- **11-21**: Moderate smoothing (default range), good balance
- **23-51**: Heavy smoothing, only large tissue regions retained

**Note:** The value must be odd. If an even number is provided, it will be rounded to the nearest odd value internally.

---

### Tissue Morph Close Kernel

| Property | Value |
|----------|-------|
| Type | Integer |
| Default | 7 |
| Range | 3-31 (must be odd) |
| Requires Restart | No |

**Description:**
Size of the structuring element for morphological closing (dilation followed by erosion). Closing fills small gaps and holes within detected tissue regions. Larger kernels bridge larger gaps but may merge separate tissue fragments.

**Recommended Ranges:**
- **3-5**: Fills tiny holes only
- **7-11**: Fills moderate gaps (default range), suitable for most tissue types
- **13-31**: Fills large holes, may merge nearby tissue regions

---

### Tissue Morph Close Iterations

| Property | Value |
|----------|-------|
| Type | Integer |
| Default | 3 |
| Range | 1-10 |
| Requires Restart | No |

**Description:**
Number of times the morphological closing operation is repeated. More iterations progressively fill larger gaps and smooth tissue region boundaries.

**Recommended Ranges:**
- **1-2**: Light cleanup, preserves tissue boundaries closely
- **3-5**: Moderate cleanup (default range), fills most internal holes
- **6-10**: Aggressive cleanup, produces very smooth regions

**Tip:** Increasing iterations has a similar effect to increasing the kernel size, but with finer control. Start with the default (3) and adjust if tissue regions appear fragmented.

---

## PPM Preferences

Settings specific to PPM (Polarization-Resolved Microscopy) acquisitions and image processing.

### High Bit Depth PPM Capture

| Property | Value |
|----------|-------|
| Type | Boolean |
| Default | OFF |
| Requires Restart | No |

**Description:**
When enabled, PPM angle frames are acquired at the camera's higher-bit PixelFormat (typically 12-bit or 16-bit instead of 8-bit) so the birefringence image is computed from genuinely high-precision inputs. This reduces quantization noise, especially visible in the dark crossed-polarizer regions where the denominator `I+ + I-` is small.

**Technical Detail:**
The `.biref` (birefringence) file has always been written as 16-bit, but was historically fed by 8-bit camera output, carrying only ~8 bits of real information. The normalized birefringence formula `|(I+ - I-)/(I+ + I-)|` is scale-invariant, so higher-bit inputs do **not** change the result's shape — they reduce quantization steps and noise. Autofocus remains 8-bit for speed; only the PPM angle-snap frames switch to the higher bit depth.

**Requirements:**
- The camera must have a `high_bit_depth` block configured in the detector entry of your microscope's YAML configuration (e.g., `resources_LOCI.yml`).
- If not configured, the preference is a safe no-op and the acquisition stays 8-bit.
- Existing white balance calibrations stay valid at high bit depth (WB is a set of ratios plus target level).

**When to Enable:**
- PPM acquisitions on thicker tissue where dark crossed-polarizer regions carry signal
- When birefringence images show excessive quantization noise
- When re-running PPM after commissioning the camera's high-bit-depth capability

**When to Keep OFF:**
- If your camera lacks the `high_bit_depth` YAML configuration (safe but pointless)
- During initial setup; switch on only after verifying high-bit frames are genuine higher precision (not left-shifted 8-bit)
- When bit-depth is not a limiting factor in your sample (thin tissue, bright birefringence)

---

### Birefringence Minimum Intensity

| Property | Value |
|----------|-------|
| Type | Integer |
| Default | 10 |
| Range | 0+ |
| Requires Restart | No |

**Description:**
Dark-region noise suppression threshold for birefringence computation on the server side. Pixels in the sum image `I+ + I-` below this threshold are zeroed during birefringence calculation (`(I+ - I-) / (I+ + I-)`), preventing division-by-small-number noise amplification.

The threshold is applied on the **bit-depth of the acquisition**:
- When **High Bit Depth PPM Capture** is OFF: threshold is on 8-bit scale (0-255)
- When **High Bit Depth PPM Capture** is ON: threshold is scaled to the camera's actual bit depth (typically 0-4095 for 12-bit)

**When to Adjust:**
- **Increase** (e.g., 20-30) if birefringence images show speckle noise in dark regions
- **Decrease** (e.g., 5-10) if tissue signal is being masked out in dim areas
- Start with the default (10) and adjust if image quality is poor

**Effect on Output:**
Thresholded pixels appear as zero (black) in the final birefringence image. The `.sum` (intensity) file is unaffected.

---

## Acquisition & Stitching

Settings that control image acquisition and stitching behavior.

### Z-Stack Options

Z-stack settings (enable, center and distance or top and bottom, step, projection, and "Autofocus off for Z-stacks") are configured per-acquisition in the acquisition dialog under **Z-Stack Options**. These settings persist between sessions, so the section's item in the list on the left says **On** while a Z-stack is enabled, whichever section is shown. See [Z-Stack / Time-Lapse](tools/z-stack-timelapse.md) for details.

---

## Extended Depth of Field (EDF)

Settings that control Extended Depth of Field (EDF) Z-stack projection. EDF is used only when the Z-Stack Projection is set to **"Extended Depth of Field"** in an acquisition dialog. EDF parameters are exposed through an **"EDF settings..."** button next to the projection dropdown in the Bounded Acquisition and Existing Image Acquisition dialogs.

### EDF Sharpness Metric

| Property | Value |
|----------|-------|
| Type | Enum (choice) |
| Default | tenengrad |
| Values | "tenengrad", "modified_laplacian", "variance" |
| Requires Restart | No |

**Description:**
Method used to measure sharpness at each pixel to select which Z-plane is sharpest for that pixel.

| Metric | When to use | Trade-offs |
|--------|-------------|-----------|
| **tenengrad** (default) | Most use cases, especially stained tissue | Gradient strength; matches the autofocus metric of the same name, so fused output agrees with what autofocus was optimizing. Good default for H&E and other histology. |
| **modified_laplacian** | Fibers, filaments, elongated structures | Second differences per axis; peaks more sharply in Z than tenengrad. More sensitive to noise; good when the sample has elongated features and you want crisp selection. |
| **variance** | Noisy samples or high-bit-depth data | Local contrast; cheapest to compute and most forgiving of camera noise. Responds to any blob regardless of edge sharpness; try this when the others chase noise. |

---

### EDF Averaging Window

| Property | Value |
|----------|-------|
| Type | Integer |
| Default | 9 |
| Range | 1-99 (pixels) |
| Requires Restart | No |

**Description:**
Size of the local averaging window applied to the sharpness measurement before plane selection. Raw per-pixel sharpness is too noisy to choose a plane from, so it is smoothed over this window. **This is the most impactful setting.**

**When to adjust** — judge from the output, not from a table:
- **Fused output looks blocky or speckled**, with flat areas stitched from several planes at random: the window is too small. Raise it.
- **Boundaries between in-focus regions look smeared:** the window is too large. Lower it.
- **It scales with pixel size.** The window is in pixels, so covering the same physical area takes *more* pixels at a finer pixel size. Halving the pixel size roughly doubles the window you want.

The default 9 was chosen for roughly 0.65 µm/px. No sweep has been run against real stacks at any magnification, so there are deliberately no per-objective recommendations here — measure on your own sample rather than trusting a number someone guessed.

---

### EDF Focal-Surface Smoothing

| Property | Value |
|----------|-------|
| Type | Integer |
| Default | 5 |
| Range | 0-99 (pixels) |
| Requires Restart | No |

**Description:**
Size of the median filter applied to the map of which Z-plane each pixel chose. Filters out pixels that picked an odd plane for no physical reason. Set to 0 to disable smoothing.

**When to adjust** — the question is whether the sample's focal surface is *smooth*, not whether it is tilted:
- **Raise it** for a smooth focal surface, including a tilted but flat sample. A tilt is still a plane, so heavier smoothing is safe and removes spurious plane-selection noise.
- **Lower it, or set 0,** where focus genuinely *steps* — a fold, a torn section, a detached region. A large median bridges the step and picks a plane that is in focus on neither side of it.

Tilt alone is not a reason to lower this. Like the window, the default has not been swept against real stacks.

---

### Time-Lapse Options

| Property | Type | Default |
|----------|------|---------|
| Enable time-lapse acquisition | Boolean | OFF |
| Timepoints | Integer | 2 |
| Interval (s) | Double | 60.0 |
| Timepoint projection | Choice | None |
| Order | Choice | Across the region |

**Description:**
Time-lapse settings are configured per-acquisition in the acquisition dialog under **Time-Lapse Options**. When enabled, the full region acquisition repeats over multiple timepoints at a fixed interval. The setting persists between sessions, and the section's item in the list on the left says **On** while it is enabled. If one timepoint takes longer than the interval, the start button asks first (see [Z-Stack / Time-Lapse](tools/z-stack-timelapse.md)).

| Setting | Range | Purpose |
|---------|-------|---------|
| **Enable** | ON / OFF | Turns time-lapse loop on/off. When OFF, acquisition runs once (backward-compatible). |
| **Timepoints** | 2-10000 | Number of times the full acquisition is repeated. At least 2, since one timepoint repeats nothing; a saved 1 is raised to 2 when the dialog opens. Digits only. |
| **Interval (s)** | 0.0+ | Seconds between the *start* of consecutive timepoints. |
| **Timepoint projection** | None, Mean, Max Intensity, Min Intensity, Sum, Std Deviation | How the timepoints are combined. **None** keeps every timepoint as a time series; the others reduce each tile to one image after the last timepoint. Disabled while time-lapse is off. |
| **Order** | Across the region, Per position, Per Z plane | Where the timepoint loop sits. **Across the region** repeats every position at each timepoint; **Per position** runs each position's timepoints back to back; **Per Z plane** runs each Z plane's timepoints back to back and needs the Z projection **None**. Saved as `qpscTimeLapseOrder` (`region`, `position`, `plane`). |

**Behavior:**
- If a timepoint takes longer than the requested interval, remaining timepoints start late and the acquisition continues.
- The first time a timepoint exceeds the interval, QPSC shows a one-time "falling behind" warning (modal dialog + push notification if configured).
- The warning is informational; the acquisition runs to completion regardless.
- The feature is backward-compatible: omitting time-lapse settings produces single-timepoint acquisitions identical to pre-time-lapse builds.

**Persistence:**
These settings persist globally across sessions and are restored when you open the acquisition dialog. See [Bounded Acquisition](tools/bounded-acquisition.md#time-lapse-options) for UI details and how the preview folds timepoints into total-images and time estimates.

---

### Tile Handling Method

| Property | Value |
|----------|-------|
| Type | Choice |
| Default | None |
| Options | None, Zip, Delete |
| Requires Restart | No |

**Description:**
Controls what happens to intermediate tile images after stitching completes.

| Option | Behavior |
|--------|----------|
| **None** | Keep all tile images in the TempTiles folder |
| **Zip** | Compress tiles into a zip archive after stitching |
| **Delete** | Remove tile images after successful stitching |

**Important:** On acquisition or refinement failure, the temporary tiles of regions that did not finish are always deleted regardless of this preference. The preference applies only to successful runs. This prevents incomplete or corrupt tile sets from accumulating on disk. Regions that finished earlier in the same run keep their tiles, because they may still be stitching when a later region is canceled.

**Failed stitches:** a stitch that fails, or leaves any angle, channel or derived output unstitched, keeps its tiles whatever this preference says, so **Re-stitch Tiles** can try again. Its row in the stitching queue gives the reason.

**Points regions:** a run that includes a Points annotation keeps all its tiles whatever this preference says. Points regions are not stitched, so their tiles are the only images they produce. See [Acquire from Existing Image](tools/existing-image-acquisition.md).

**Protected files:** Cleanup never deletes anything in a `_protected` folder inside an acquisition folder, such as the backgrounds a run used. Only the raw tile images outside that folder are removed.

**Derived images not computed:** With **Delete**, if the microscope server could not compute an LC-PolScope run's retardance and orientation images, it leaves a `RECONSTRUCTION_NOT_RUN.txt` note in the tile folder. QPSC then asks whether to **Keep tiles** or **Delete tiles** before cleanup, and gives the server's reason. The tiles are the only raw data those images can be computed from. This question needs a microscope server from 2026-12-08 or later.

**Recommendations:**
- **None**: During debugging or when you might need to re-stitch
- **Zip**: For archival purposes with disk space management
- **Delete**: For production use to save disk space

---

### Tile Overlap Percent

| Property | Value |
|----------|-------|
| Type | Double |
| Default | 10.0 |
| Range | 0-50 |
| Requires Restart | No |

**Description:**
Percentage overlap between adjacent tiles during acquisition. Higher overlap improves stitching quality but increases acquisition time and storage.

| Overlap | Pros | Cons |
|---------|------|------|
| 0% | Fastest acquisition | May show seams at tile boundaries |
| 5% | Good balance | Slight seams possible |
| 10% | Recommended | Smooth stitching for most samples |
| 15%+ | Best quality | Longer acquisition time |

---

### Compression type

| Property | Value |
|----------|-------|
| Type | Choice |
| Default | DEFAULT |
| Requires Restart | No |
| **Visibility** | **Only shown when tiles-to-pyramid extension is installed** |

**Description:**
Compression algorithm for OME pyramid output files. This preference is only relevant when stitching is enabled.

| Option | Description |
|--------|-------------|
| **DEFAULT** | Platform default (usually LZW) |
| **UNCOMPRESSED** | No compression (fastest write, largest files) |
| **LZW** | Lossless compression (good balance) |
| **JPEG** | Lossy compression (smaller files, some quality loss) |
| **J2K** | JPEG2000 compression |
| **J2K_LOSSY** | Lossy JPEG2000 |
| **ZLIB** | Zlib compression |

**Dependencies:**
Like [Stitching output format](#stitching-output-format), this preference requires the `qupath-extension-tiles-to-pyramid` extension. If tiles-to-pyramid is not installed, this preference is hidden.

---

### Stitching output format

| Property | Value |
|----------|-------|
| Type | Choice |
| Default | OME_TIFF |
| Options | OME_TIFF, OME_ZARR |
| Requires Restart | No |
| **Visibility** | **Only shown when tiles-to-pyramid extension is installed** |

**Description:**
Output format for stitched images.

| Format | Pros | Cons |
|--------|------|------|
| **OME_TIFF** | Widely compatible, single file, standard format | Slower to write, larger files |
| **OME_ZARR** | 2-3x faster writing, 20-30% smaller, cloud-native | Directory format, less commonly used |

**Dependencies:**
This preference requires the `qupath-extension-tiles-to-pyramid` extension. If tiles-to-pyramid is not installed, this preference is hidden and stitching workflows are disabled. You can still use QPSC for analysis, utilities, and other non-stitching features. To enable stitching, install the tiles-to-pyramid extension JAR in your QuPath extensions folder and restart QuPath. See [Installation Guide](INSTALLATION.md) and [Troubleshooting](TROUBLESHOOTING.md) for more details.

**Note:** OME-ZARR is an emerging standard that offers significant performance benefits. To get a single-file OME-TIFF from a ZARR-backed project, use **Make Project Portable** (Extensions > QPSC > Utilities).

**Pyramid correctness:** OME-TIFF stitching uses a direct tiled-pyramidal writer that handles partial edge tiles correctly, so stitched mosaics whose dimensions are not a clean multiple of the tile size no longer produce corrupt (black) pyramid levels. The earlier `OME_TIFF_VIA_ZARR` format and its automatic retry/escalation were workarounds for that writer bug and have been removed.

---

### Stitching concurrency

| Property | Value |
|----------|-------|
| Type | Integer |
| Default | 4 |
| Minimum | 1 |
| Requires Restart | No |

**Description:**
Maximum number of angles (PPM) or channels (fluorescence, LC-PolScope states) stitched **simultaneously within a single annotation**. Each angle/channel is an independent stitch writing its own output file, so they run concurrently up to this limit. A modality's derived outputs (LC-PolScope retardance, orientation and orientation color; PPM `.biref` and `.sum`) share the same limit: they are queued behind the angles/channels and take a slot as one frees. A channel merge is not counted: it can run while derived outputs are still stitching, so during that phase up to this many stitches plus the merge write at once.

- Higher values stitch multi-angle and multi-channel acquisitions faster, at the cost of more memory and more concurrent writers running at once.
- `1` makes stitching fully sequential (one angle/channel at a time) -- useful if you hit memory pressure or want to isolate a stitching problem.
- This bounds parallelism **within** an annotation only. Different annotations still stitch one at a time (their acquisition is inherently sequential because the stage moves between them), so stitching of one annotation overlaps acquisition of the next without piling up unbounded work.

Applies to both OME-TIFF and OME-ZARR output. The default of 4 is a balance that speeds up the common 4-angle PPM and ~4-channel IF cases while keeping peak memory bounded.

Note: when **Register tiles on image content** is enabled, the tile positions of each annotation are solved once, on one angle or the chosen channel(s), before anything is stitched. Every angle/channel and the derived outputs then stitch concurrently up to this limit, all applying that solve. On PPM the solve runs on the 90-degree (open) angle; on other modalities, the first target is used.

Before each annotation's stitches start, QPSC estimates their memory and warns when it looks short; see [Stitching memory warning](#stitching-memory-warning) below.

---

### Stitch derived outputs concurrently

| Property | Value |
|----------|-------|
| Type | Boolean |
| Default | ON |
| Requires Restart | No (applies to the next annotation that starts stitching) |

**Description:**
Whether a modality's derived outputs -- LC-PolScope `retardance`, `orientation` and `orientation_color` (and their `driftcorr_` copies when the server's drift correction is on); PPM `.biref` and `.sum` -- stitch **alongside** the angles or channels, or **after** them.

- **ON (default):** derived outputs go on the same pool as the angles/channels, queued behind them, and take a slot as one frees. They can still be stitching while the channel merge runs. Fastest.
- **OFF:** derived outputs wait until the channel merge is done (for PPM angles: until the last angle is done) and only then use the stitching slots, up to **Stitching concurrency** at once. The merge runs alone, as it did before 2026-11-03. Use this when the computer's memory or processors are needed for other work while QPSC stitches.

Either way the images, file names, registration, flips and project entries are the same; only the order changes. The stitching queue window says `waiting for the merge: retardance, ...` (or `waiting for the last angle: ...`) while they are held.

---

### Stitching memory warning

Not a preference: a check that runs once per annotation, just before its stitches start. It estimates the heap the planned stitches need at their busiest moment and compares that with what this QuPath has:

- **Detected:** QuPath's maximum heap (`Runtime.maxMemory()`, set by **Edit > Preferences > General > Set max memory %**), the heap in use now (which includes garbage not yet collected) and the heap committed; on Windows and macOS the physical RAM total and available from the Java management bean, on Linux from `/proc/meminfo` (`MemAvailable`). If physical RAM cannot be read, the warning says so and uses the heap rule alone.
- **Estimated:** see the formula below. It is an estimate built from measurements, not a reading. QuPath's tile cache (by default 25% of the heap) is not counted, because it gives its memory back when the heap runs short.

The warning appears when the estimate is above **80% of the maximum heap**, or above **the heap committed now plus the physical RAM available now** (the heap would have to grow into memory other programs are using). It opens a non-modal window titled **QPSC Stitching - Memory Warning** with all the numbers, adds a `memory warning: ...` note to the job's row in the stitching queue window and writes the same text to the log. It never stops or changes the job. To use less memory turn off **Stitch derived outputs concurrently**, lower **Stitching concurrency**, or give QuPath more memory. Every job logs its estimate and the detected values at INFO (`Stitching memory for ...`), warning or not.

**The estimate.** The largest of these phases, where *S* is one grayscale stitch, *M* the channel merge and *P* the mosaic's full-resolution pixel count:

| Phase | Heap |
|---|---|
| Registration solve (when **Register tiles on image content** is on) | 145 MB |
| Angles/channels stitching | `min(concurrency, targets [+ derived when concurrent])` stitches, each *S*, or 155 MB for an RGB one (orientation_color) |
| Channel merge | *M*, plus `min(concurrency, derived)` derived stitches when concurrent |
| After the merge (concurrent off) | `min(concurrency, derived)` derived stitches |

with *S* = 47 MB + 0.0095 bytes x *P* and *M* = 26 MB + 0.0104 bytes x *P*. These come from live heap measured in a hidden QuPath (harness `harness/StitchMemoryScenario.java`) after a full garbage collection with soft references cleared, sampled every 0.25-1 s, for five 16-bit channels plus three derived outputs with tiles-to-pyramid 0.8.3 and 0.8.4, 1024 and 2048 px tiles and mosaics from 3,790 to 37,065 px square. Each line lies on or above every measurement of both versions; 0.8.4, which stages its pyramid levels on disk, measured 15-25 MB per grayscale stitch against 47-51 MB for 0.8.3, so the estimate is high for 0.8.4. The largest measured mosaic is 1.4 gigapixels; a bigger region is extrapolated along these lines. Larger tiles, more channels or another tiles-to-pyramid can need more.

For a 5-state LC-PolScope region of 1810 tiles (101,864 x 87,085 px) with concurrency 4: *S* = 127 MB, *M* = 114 MB; the peak is four stitches at once (three grayscale and, at worst, orientation_color), about **537 MB**; the merge beside three derived stitches is about 524 MB; with **Stitch derived outputs concurrently** off the peak is about 509 MB (four channels at once). The warning therefore appears only with a small heap or when the computer has almost no RAM left; the memory QuPath's monitor shows during stitching is mostly the tile cache and garbage the collector has not yet needed to reclaim.

The 80% margin covers what the estimate leaves out: QuPath's own objects (about 45 MB for an idle QuPath with a project, more with images and detections open), short peaks between the samples, and the free space the garbage collector needs to work.

---

### Register tiles on image content

| Property | Value |
|----------|-------|
| Type | Boolean |
| Default | false |
| Requires Restart | No |

**Description:**
Correct tile positions by matching the image content in the overlap between neighboring tiles, rather than placing tiles purely where the stage said it was.

Stage coordinates are *nominal*. Real stages have backlash, finite encoder resolution, and thermal drift over a long acquisition, so tiles placed from reported coordinates alone can leave thin seams or soft double images along every tile boundary. With this enabled, the stitcher measures where adjacent tiles actually line up and adjusts them before compositing.

**Requires a non-zero [Tile Overlap Percent](#tile-overlap-percent).** Tiles placed edge to edge share no content, so there is nothing to match: registration will warn and change nothing. Around 10% is a good starting point. (A 0% overlap is also the most common cause of visible seams in the first place, so setting an overlap is worth doing regardless.)

**It is slower.** The tile positions are solved once per annotation, and every angle/channel then reuses that solve. The solve runs before any angle or channel is stitched (about 12 minutes for a 2,381-tile PPM region at 20x), and then all of them stitch in parallel.

**Which target is solved on matters.** Registration matches the *image* content in each overlap, so it is only as good as the contrast in that image -- and sibling angles of the very same tissue can differ enormously. PPM's crossed angles sit near extinction: dark and low-contrast pictures of tissue that is perfectly well textured. QPSC therefore solves on the **90-degree (open) angle** whenever it was acquired, and falls back to the first target otherwise. Fluorescence solves on the channel(s) ticked in the channel picker's **Align** column. With none ticked it uses the focus channel, and with no usable focus channel a normalized merge of every acquired channel. See [Tile alignment channel](CHANNELS.md#tile-alignment-channel).

**All angles/channels receive the same correction.** PPM angles and fluorescence channels are captured at the same stage position for a given tile, so they are solved once and share the result. That keeps them registered to each other -- solving each independently would misalign the channels of a single field, which is worse than leaving everything on the nominal grid. Derived `.biref` / `.sum` outputs get the same correction.

**Failure is safe.** Featureless or blown-out overlaps, dust specks, and repeating texture are all detected and refused rather than guessed at, and no tile may move further than the overlap band. The worst case is that a tile keeps its nominal position, never that it is thrown across the mosaic. `TileConfiguration.txt` is never modified.

The solve is written to `TileRegistration.txt` beside the tile subdirectories, so it can be inspected if a mosaic looks wrong. A region of one tile has no neighbor to register against, so it is not solved, no file is written, and the tile stitches at its nominal position.

Off by default: it changes where every tile lands, and is worth confirming on your scope before relying on it. Translation only -- rotation and scale are not corrected.

**Needs `qupath-extension-tiles-to-pyramid` 0.6.0 or newer.** That extension installs separately from QPSC, so the two versions can drift. On an older one this preference has no effect: QPSC logs a warning and stitches at nominal stage positions (exactly as it did before this feature existed) rather than failing.

---


### Autofocus on slot jump

| Property | Value |
|----------|-------|
| Type | Boolean |
| Default | ON |
| Requires Restart | No |

**Description:**
When enabled during multi-slide batch acquisition, the microscope automatically focuses after the stage reaches each slot, before the operator aligns. This ensures tissue is in focus at the start of alignment, reducing manual refocus work.

The autofocus-on-slot-jump system reuses the existing Live Viewer autofocus, reading the **Live Viewer: Autofocus Method** preference. When the method is **STREAMING** and a Live Viewer stream is open, slot-jump autofocus runs the **streaming focus scan** (STRMAFZ) — a full focus **search** while the stream stays running, which is what a slot jump needs since each slide can be at a very different Z. When the method is **SWEEP**, or when **STREAMING** is selected but no stream is open, it runs the stepped **wide search** (TESTADAF `--wide-search`), the search an acquisition runs at its first tissue tile: `search_range_um`, widening toward the peak by `edge_retries`. It stops live viewing while it runs and takes about a minute. It is never a drift check, because a drift check cannot move further than `sweep_range_um`. During the batch, the AF status displays in the **Alignment** section: "Moving to slot..." → "Focusing..." → "Ready" on success, or amber "Focus failed -- align manually" on failure. To ensure reliable slot-jump autofocus, keep a Live Viewer stream open during multi-slide alignment.

**Approach-from-safe-Z (when validation is available).** If a [Focus Approach Validation](AUTOFOCUS.md#focus-approach-validation) run has been completed and is still valid for the modality/objective combination, slot-jump autofocus uses the safer **approach-from-safe-Z** strategy instead of the edge-retry walk. The objective retracts to the measured safe Z and scans in once, bounded by the measured approach distance. This is the more dangerous option, not the safer one: it traverses the whole distance toward the sample rather than creeping near the last focus, from a hand-entered starting position. It buys bounded, auditable travel, and only pays off with a physically verified safe Z for the insert in use and a passing validation run. Accuracy relative to the walk is untested on hardware so far.

**Extended attempt budget (when validation is unavailable).** Because a fresh slide's true focus depends on its mounting-media thickness and can sit well beyond one narrow sweep from the previous slide's Z, the slot-jump streaming search uses an **extended attempt budget** (6 edge-retry attempts, versus the default 3) so its narrow-step focus march can reach a far focus without widening the per-sweep range. This is specific to the slide-change case and does not change the global autofocus sweep/search ranges. Extra attempts cost time only when focus is actually far; a near-seed scan still commits on the first attempt. Once focus is already known on the slide (a later refinement point, whether its autofocus found focus or the operator focused and accepted it by hand), the budget drops back to the default 3, because that focus is microns away. When approach-from-safe-Z is available, the extended attempt budget is not used.

**When to Enable:**
- Running unattended multi-slide batches where automatic focusing saves time
- Tissue is generally well-focused at the slot center
- Your autofocus configuration (search range, method) is reliable on your scope

**When to Disable:**
- Samples where autofocus consistently fails or overshoots
- When you prefer manual focus control for critical acquisitions

**Note:** Failure to autofocus does not block alignment — the panel displays the error on the status line and proceeds to tile selection so the operator can focus manually if needed.

---

### Zoom Stage Map to tissue on alignment start

| Property | Value |
|----------|-------|
| Type | Boolean |
| Default | ON |
| Requires Restart | No |

**Description:**
When enabled during multi-slide batch acquisition, the Stage Map automatically zooms to the green tissue bounding-box preview when each slot's alignment step begins. This brings the tissue region into close view, reducing the need to manually zoom and navigate the Stage Map.

The zoom is best-effort: if no bounding-box preview is currently set on the Stage Map, or if the Stage Map window is closed, the zoom is silently skipped without blocking the alignment workflow.

**When to Enable:**
- Your slots typically have green bounding-box previews set (from tissue detection or Stage Map calibration)
- You want to start each alignment zoomed to tissue so you can see the alignment region clearly
- You are running an unattended batch and want minimal manual navigation

**When to Disable:**
- You prefer a full-insert view for alignment navigation
- Your Stage Map previews are inaccurate for some slots

---

### Setup-pass automation

| Property | Value |
|----------|-------|
| Type | Choice (`MANUAL`, `FULLY_AUTOMATIC`, `AUTOMATIC_WITH_OVERRIDE`) |
| Default | `MANUAL` |
| Requires Restart | No |
| Category | QuPath SCope Multi-Slide |

**Description:**

A multi-slide batch runs in two passes: an interactive **SETUP** pass (align, refine, and
configure each slide) followed by an **ACQUIRE** pass that is already unattended. This
preference governs the setup pass only — the acquire pass shows no dialogs in any mode.

| Value | Behavior |
|-------|----------|
| `MANUAL` | Today's flow. Every setup dialog waits for you. |
| `FULLY_AUTOMATIC` | Each setup dialog confirms its primary action after 1 second. Interacting with a dialog does **not** pause it. |
| `AUTOMATIC_WITH_OVERRIDE` | Each setup dialog counts down (the button it will press gets an orange outline, and the window title shows the seconds left), then confirms its primary action. Clicking or typing in a dialog cancels that countdown and hands the **rest of that slide** back to you; automation resumes at the next slide. |

The countdown length comes from the microscope YAML, not from this dialog — see
`acquisition > multislide > auto_advance_seconds` below. The mode is read once when a batch
driver starts ("Set Up All Remaining" / "Acquire All Set-Up"), so changing it mid-batch has
no effect until the next driver run. Per-row single-slot buttons always stay manual.

**Which button gets confirmed:** only the primary/confirm control — "Collect Regions",
"Set Up This Slide..." (or "Align and Acquire..."), "Current Position is Accurate", "Continue". Never Cancel, never Back,
and never a secondary action such as "Save MDA...". If the primary button is *disabled*
(for example "Collect Regions" with no annotations matching the selected classes), the
countdown stops instead of firing, and that slide is handed back to you.

**Configuring the countdown** (optional; defaults to 10 seconds when absent):

```yaml
acquisition:
  multislide:
    auto_advance_seconds: 10   # 0 = confirm at once; clamped to 300
```

**Tiles are picked for you** in the automatic modes — the first landmark of each slide,
the single-tile refinement pick, and every multi-tile reference point. Only interior tiles
qualify (full ring of 8 neighbors, center inside the annotation), ranked by texture and
spread apart. The "Alignment - Select tile" dialog does not appear at all. This is what removes the
stop: that dialog's Confirm button is created disabled and only enables on a viewer
selection, so a countdown could never have driven it. Multi-tile refinement also drives its
own **Select tile** and **Solve & Save**.

**Three things hand a slide back**, all because accepting them unwatched would mis-align it:
no tile qualifying (tissue thinner than three tiles across), a SIFT match below the
confidence threshold, and any advisory about a saved alignment that does not add up (built
at a different objective, unknown flip frame, unreachable source scanner). Advisories are
refused rather than counted down to "Continue" — auto-confirming one would accept an
unverified alignment with nobody looking.

All three send a push notification — as does a setup slot with no progress for 20 minutes.
Set up notifications, or an unattended run waits in silence. What follows differs: an
**advisory** refuses the slide and the batch **moves on** to the next slot, while **no
qualifying tile** or a **low-confidence SIFT** leaves that slide's dialog waiting for you and
the batch does not advance past it. In `AUTOMATIC_WITH_OVERRIDE` that wait is the point of
the mode; in `FULLY_AUTOMATIC` nobody is coming, so the run stops there until you return. Starting **Set Up All Remaining**
in an automatic mode also lists any pending slot that has no annotations, since each would
otherwise stop the pass.

**The first measured point of each slide searches for tissue before focusing** — refinement
point 1 on the usual green-box route, or landmark 1 when a slide falls back to 3-point
manual alignment. The base transform lands it a median 600 um out (worst 1.5 mm), often on
blank glass where a focus scan finds coverslip contrast rather than the sample. The
microscope now checks whether it is on tissue and, if not, steps outward toward the tile
grid in FOV-sized hops. Only that first point does this — the second lands within 26 um. If nothing is found the stage returns to where it
started and focusing proceeds anyway — the search is an optimization on a step that
already worked without it, so a failed search does **not** hand the slide back or stop
an automatic batch. The steps that can actually tell — autofocus and the SIFT
confidence gate — hand the slide back themselves if they fail.

> **WARNING — not validated for real acquisition.** An auto-confirmed alignment accepts
> whatever position the base transform predicted, with no human comparing it against the
> live view, and the tissue search above has **not yet been run on a microscope** — only
> its geometry is unit-tested. It also needs a command server new enough to know the
> `FINDTISS` command — update the server alongside the extension. Against an older server
> the extension notices the missing reply, stops asking, reconnects its socket, and focuses
> from the predicted position as before, at the cost of one timeout on the first slide. Leave this on `MANUAL` for real acquisition, and prove a batch in
> `AUTOMATIC_WITH_OVERRIDE` before trusting `FULLY_AUTOMATIC`.

---

### Reuse saved alignment (TESTING ONLY)

| Property | Value |
|----------|-------|
| Type | Boolean |
| Default | OFF |
| Requires Restart | No |

**Description:**
**TESTING ONLY — UNSAFE for real acquisition.** When enabled, the multi-slide batch workflow reuses each slot's saved per-slide alignment JSON instead of re-aligning, skipping SIFT/manual alignment and single-tile refinement. A confirmation dialog appears at the start of each batch asking you to confirm the reuse decision; the same decision is cached so you are not prompted for every slot.

**Critical assumption:** This feature assumes every slide is **still physically mounted exactly as it was when its alignment was captured**. Any remount (removing and replacing a slide) invalidates the reused alignment, causing mis-positioned acquisitions.

**Behavior when enabled:**
1. A confirmation dialog appears at the start of each multi-slide batch run
2. Clicking "OK" reuses saved per-slide alignment (skips alignment / refinement)
3. Clicking "Cancel" runs fresh alignment on all slots (safe)
4. Slots with no valid saved alignment always align fresh (per-slot fallback)
5. A saved alignment that puts the slide's center in a different slot (nearer another slot of the holder than its own) is ignored, and that slot aligns fresh; the log says `Saved alignment for '...' puts the slide's center at stage (...), outside its slot`
6. The confirmation choice is cached for the batch, so you are not re-prompted per slot

**When to Enable:**
- Iterative on-scope testing where you know the holder has not been touched
- Debugging or validation runs on the same pre-aligned slides
- Speeding up repeated test acquisitions on a frozen holder configuration

**When to Keep OFF:**
- **Always OFF for real acquisition** — any slide remount invalidates the transforms
- Default production setting; only toggle ON for specific test scenarios

**See Also:** [Multi-Slide Acquisition](WORKFLOWS.md#multi-slide-acquisition) workflow documentation.

---

### Stitched output organization (multi-channel acquisitions)

| Property | Value |
|----------|-------|
| Type | Choice |
| Default | Single combined file |
| Options | Single combined file, Separate file per channel |
| Requires Restart | No |

**Description:**
Controls how stitched channels are grouped into files during multi-channel acquisitions (widefield fluorescence and BF+IF). This is a global per-acquisition preference and is selected via a dropdown in the acquisition dialog.

| Option | Behavior |
|--------|----------|
| **Single combined file** | All channels (except those marked "Split" in the channel picker) are merged into one multichannel OME-TIFF, imported to the project as a single entry. Channels marked "Split" are imported as separate entries. |
| **Separate file per channel** | Every channel is written as its own stitched OME-TIFF, imported as separate project entries. Per-channel "Split" checkboxes in the picker are ignored. |

**Per-channel override:** Individual channels can be marked "Split" in the channel picker (when the master "Customize" checkbox is enabled) to override this global setting — a split channel will be written as its own file even when "Single combined file" is selected.

**Merged vs split filenames:**
- **Merged files** use a modality prefix: `<sample>_<short-modality>_NNN.ome.tif` (e.g. `PollenIF_fl_001.ome.tif`)
- **Split files** use the channel id: one per-channel stitched pyramid, imported under its own entry

**Project import behavior:**
- When "Single combined file" is used with no split channels, only the merged file is imported. After a successful merge, the per-channel files it consumed (and their `.stitch-info.txt` records) are deleted, since the merged file holds every channel. A failed merge keeps them as recovery artifacts.
- When "Separate file per channel" is used, or when channels are split individually, all stitched files are imported as separate entries.

---

## Filename Configuration

Settings that control what information appears in image filenames.

**Important:** ALL acquisition metadata is always stored in QuPath regardless of filename settings. These preferences only affect the visible filename.

### Image name includes: Objective

| Property | Value |
|----------|-------|
| Type | Boolean |
| Default | OFF |
| Requires Restart | No |

**Description:**
Adds objective/magnification to image filenames.

**Examples:**
- OFF: `SampleName_001.ome.tif`
- ON: `SampleName_20x_001.ome.tif`

---

### Image name includes: Modality

| Property | Value |
|----------|-------|
| Type | Boolean |
| Default | OFF |
| Requires Restart | No |

**Description:**
Adds imaging modality to image filenames.

**Examples:**
- OFF: `SampleName_001.ome.tif`
- ON: `SampleName_ppm_001.ome.tif`

---

### Image name includes: Annotation

| Property | Value |
|----------|-------|
| Type | Boolean |
| Default | OFF |
| Requires Restart | No |

**Description:**
Adds annotation name to filenames when acquiring specific regions.

**Examples:**
- OFF: `SampleName_001.ome.tif`
- ON: `SampleName_Tissue_001.ome.tif`

---

### Image name includes: Angle

| Property | Value |
|----------|-------|
| Type | Boolean |
| Default | ON |
| Requires Restart | No |

**Description:**
Adds polarization angle to filenames for multi-angle acquisitions. **Critical for PPM modality** to distinguish images at different angles.

**Examples:**
- OFF: `SampleName_001.ome.zarr` (ambiguous for multi-angle)
- ON: `SampleName_001_7.0.ome.zarr`, `SampleName_001_-7.0.ome.zarr`

**Warning:** Disabling this for PPM acquisitions makes it difficult to distinguish between angle images.

---

## Metadata Configuration

Settings for metadata handling across images.

### Metadata Propagation Prefix

| Property | Value |
|----------|-------|
| Type | String |
| Default | OCR |
| Requires Restart | No |

**Description:**
Prefix for metadata keys that should be automatically copied from parent images to acquired child images. Any metadata key starting with this prefix will be propagated.

**Use Case:**
If parent image has OCR-extracted text like:
- `OCR_PatientID`: "12345"
- `OCR_SlideLabel`: "H&E Stain"

These will be automatically copied to child images acquired from that parent.

**Examples:**
- `OCR` - Copies OCR_PatientID, OCR_SlideLabel, OCR_Date, etc.
- `LIMS_` - Copies LIMS_CaseNumber, LIMS_Accession, etc.
- `custom_` - Copies any custom_ prefixed metadata

---

## Safe Z (Retraction Point)

The safe Z is the declared retracted position where the objective clears the sample, and the position autofocus approaches from. On scopes with interchangeable inserts (dishes, plates, slide holders), the sample plane sits at different heights depending on which insert is loaded, so a single safe Z cannot safely clear all combinations. QPSC now resolves safe Z per insert and per imaging modality, with fallback levels when per-insert/modality values are absent.

### Retraction Direction (stage.focus.retract_sign)

**Optional but recommended.** Declares which direction of Z increases the objective-sample separation, so the system can validate that a safe Z is on the retracted side of focus before attempting to move there.

```yaml
stage:
  focus:
    retract_sign: positive  # OR: negative
```

**Values:**
- `positive` — increasing Z retracts (moves the objective away from the sample)
- `negative` — decreasing Z retracts

**What it does:**
When this value is declared, the Focus Approach Validation workflow performs a mechanical direction check: before moving to the safe Z, it verifies that the safe Z is indeed on the retracted side of the focused position. If the safe Z is on the wrong side (would drive the objective toward the sample), the workflow refuses to move and displays an error message directing you to fix the safe Z value in the YAML. This check runs **before** the first motion and is the strongest guard against objective collisions.

If the direction is **not declared**, the Focus Approach Validation workflow still runs but skips the mechanical check, relying on the human confirmation dialog as the only guard against wrong-side values.

**Why this matters:** The stage Z limits (`stage.limits.z_um`) cannot distinguish a wrong-side safe Z from a valid one — a value like -500 can sit comfortably inside the limit range [-720, 1000] while still pointing at the objective. Only a direction, plus one known focus position, can prove whether a safe Z is truly retracted.

**How to determine your scope's retraction direction:**
Declare a test value (try `positive`), run Focus Approach Validation with exposure/illumination set to your acquisition defaults, and watch whether the stage moves away or toward the sample when it retracts. The mechanical check will refuse a wrong direction immediately; fix the YAML and re-run. Once confirmed on your scope, stamp the value permanently.

### Configuration (YAML)

Safe Z values are stored in your microscope configuration file under `stage.inserts.configurations`. The resolution hierarchy is most-specific-first:

```yaml
stage:
  # Scope-level fallback (applied to all inserts and modalities)
  safe_z_um: -500.0

  inserts:
    configurations:
      quad_v:
        # Per-insert, scope-level (applies to this insert, all modalities)
        safe_z_um: -480.0
        
        # Per-insert, per-modality (most specific)
        safe_z_um_by_modality:
          ppm_20x: -450.0        # Specific to 20x PPM on this insert
          ppm: -440.0            # Family fallback: any ppm_* on this insert
          bf_10x: -470.0         # Specific to 10x brightfield

        # The other bound: the closest the stage may come to the sample with THIS
        # insert mounted. No scope-wide fallback and no default.
        z_limit_um: -300.0
```

**Resolution order (first-match wins):**
1. `stage.inserts.configurations.<insert>.safe_z_um_by_modality.<modality>` — e.g., `ppm_20x`
2. `stage.inserts.configurations.<insert>.safe_z_um_by_modality.<family>` — e.g., `ppm` for `ppm_20x`
3. `stage.inserts.configurations.<insert>.safe_z_um` — per-insert fallback
4. `stage.safe_z_um` — scope-level fallback (applied to all inserts)

Returns null when nothing matches. There is no safe default: a guessed retraction could be on the wrong side of the sample.

**Why per-insert and per-modality:**
- **Per insert:** A 35 mm dish, a 96-well plate, and a slide put the sample plane at quite different heights, so one retraction cannot safely clear all of them.
- **Per modality:** On OWS3, fluorescence and brightfield were measured sitting at consistent offsets from each other.

### Per-insert Z limit (`z_limit_um`)

`stage.inserts.configurations.<insert>.z_limit_um` is the sample-side bound: the closest the stage may come to the sample while that insert is mounted. `stage.limits.z_um` only describes the hardware's travel, which on PPM is about seven times wider than any focus range. Which side of the limit is "past" comes from `stage.focus.retract_sign` (increasing Z retracts: the limit is a floor; decreasing: a ceiling), so a limit on a scope that has not declared its retract direction is logged and not enforced.

While the insert is selected in the Stage Map, QPSC refuses any Z move past the limit and sends it with every streaming autofocus request and every acquisition (`--z-limit`), where it narrows the stage limits for that scan: the standard walk, the approach from safe Z and the profiling traverse all stay inside it. Capture it from **Stage Map > Calibrate...** with the thickest sample the insert carries in focus and the objective slightly closer than any focus will need. There is no scope-wide fallback and no default; an insert without one has no sample-side limit.

### Runtime Clearance Check

At the end of a run -- a multi-slide batch, or a single Existing Image acquisition -- QPSC compares the focus positions achieved during the run against the declared safe Z and issues a warning if the clearance has shrunk or the focus positions straddle the retraction point. This is a continuous safety monitor: the declared safe Z is measured once, but the sample plane drifts with slide thickness, re-seated inserts, and coverslip variations.

- **Warning 1:** Focus positions landed on both sides of the safe Z. The retraction point is inside the range of sample planes — re-measurement is critical.
- **Warning 2:** The closest focus came within 50 um of the safe Z. Clearance has shrunk below the recommended margin — re-measure before running unattended.

If you see either warning, use the Parfocality Calibration tool or manual stage/autofocus to re-measure the safe Z for that insert/modality, then update the YAML configuration. See [AUTOFOCUS.md > Safe-Z Clearance Monitoring](AUTOFOCUS.md#safe-z-clearance-monitoring) for full details and troubleshooting steps.

---

## Safety Options

Settings that affect acquisition safety and reliability.

### No Manual Autofocus (Danger)

| Property | Value |
|----------|-------|
| Type | Boolean |
| Default | OFF |
| Requires Restart | No |

**Description:**
**WARNING:** Enabling this may result in out-of-focus imaging regions!

When enabled, the manual autofocus dialog never appears. If autofocus fails, the system automatically retries once and then continues with whatever focus level results.

**Only enable for:**
- Unattended overnight acquisitions
- Samples where some out-of-focus regions are acceptable
- Testing or debugging scenarios

**Risks:**
- Entire regions may be out of focus
- No user intervention possible during acquisition
- Quality control must be performed after acquisition

---

### Disable All Autofocus (Danger)

| Property | Value |
|----------|-------|
| Type | Boolean |
| Default | OFF |
| Requires Restart | No |

**Description:**
**WARNING:** Enabling this means *no* autofocus will run on the acquisition. Z drift will not be corrected. Use only when you've manually staged a known-good Z (or when running a fast scan over a sample whose drift over the acquisition window is negligible).

When enabled, the Java side emits `--af-disabled` on the ACQUIRE wire payload (in place of the `--af-tiles`/`--af-steps`/`--af-range` triplet). The server's `_configure_autofocus` short-circuits on this flag: no autofocus YAML load required, no AF positions scheduled, no pre-acquisition AF, no per-tile sweep autofocus, no manual-focus prompts. Server log shows a single `Autofocus DISABLED for this acquisition` line at workflow start. The acquisition progress dialogs show an "Off: Disable All Autofocus is on in Preferences..." line in place of the focus curve, rather than replaying an earlier search.

This is broader than [No Manual Autofocus](#no-manual-autofocus-danger): No-Manual still runs AF and only suppresses the user prompt on failure; Disable-All-Autofocus skips AF entirely.

This preference does not cover Z-stacks alone: a Z-stack also runs without autofocus while **Autofocus off for Z-stacks** is checked under Z-Stack Options in the acquisition dialog (on by default). Clear that box to let a Z-stack autofocus as configured here. The same holds for a time-lapse with **Autofocus off for time-lapse** checked under Time-Lapse Options (on by default).

**This preference is the single on/off switch.** The Acquisition Wizard shows a read-only `Autofocus: enabled / DISABLED` status that reflects this preference and links you back here -- there is no separate wizard toggle. (A former wizard "Disable Autofocus" checkbox wrote this very preference; it was removed because it made operators think there were two independent settings.)

**Only enable for:**
- Test runs with a manually-set Z
- Samples where Z drift over the acquisition is known-small
- Diagnostic runs (debugging acquisition timing without AF noise)

**Risks:**
- No drift correction at all
- Sample drift over a long acquisition will gradually defocus
- No way for the system to recover from a Z mistake

---

### Check alignment against the sample before acquiring

**Location:** Edit > Preferences > QuPath SCope Multi-Slide
**Default: `halt`.** Values: `off`, `warn`, `halt`.

Before each slide of an **unattended batch** (the two-pass multi-slide acquire), the stage
moves to a point inside the first region and matches the live camera against the macro
image, to confirm the slide is still where its stored alignment says.

This is the only check that can catch the stage not traveling as far as it was told. The
Prior controller reports the step count it was given, so a commanded position and the
position read back agree whether or not the stage followed, and a slip during a move leaves
no discontinuity to find. On the four-slide run of 2026-10-02 the Micro-Manager log showed
293,227 position reads across 34 hours with no unexplained change, no device
re-initialization and no serial fault -- a provably clean counter -- while three of the four
slides came out offset in Y, the last imaging its own label for 1,714 tiles. Nothing that
asks the controller where it is can see that; only matching against the sample can.

Three outcomes, because a failure to match and a measured disagreement are different facts:

| outcome | meaning | `halt` behavior |
|---|---|---|
| confirmed | matched within one camera field diagonal | acquire |
| misaligned | matched, but further than that | stop the batch, reporting the distance |
| unconfirmed | nothing could be matched at up to three points | stop the batch |

**The tolerance is not a setting, it is the camera field.** One field diagonal, computed
from the FOV the microscope config already declares for the modality, objective and
detector in use -- about 446 um at 20x on PPM (357.5 x 267.4 um). The criterion is physical
rather than numeric: beyond one diagonal, the field the acquisition would image does not
overlap the field the alignment intended, so the tissue is not there at all. It also scales
with the objective, where a fixed number tuned at 20x would be wrong at 10x. For scale, the
refined alignments on that run sat 20-40 um out and the failure being caught was
millimetres.

**Unconfirmed stops the run too, and that is deliberate.** A slide displaced by more than a
field lands on its label or on bare glass, where there is nothing to match -- so the gross
case can only ever present as "no match". But a blank or badly defocused field looks
identical, which is why up to three points are tried before concluding it, and why the
dialog tells you which outcome you got. If the live image is in focus and on tissue when it
stops, the stage is not where it reports.

`warn` measures and reports but acquires anyway. Use it for the first few runs on a rig if
you would rather see the numbers before letting the check stop anything.

**It sets up the camera before the first snap.** The check starts the Live Viewer stream and
puts the camera into the same alignment state the refinement dialogs use. On PPM that is
the uncrossed angle with its white-balanced exposures and gains. Without this step the
check matched against whatever angle and exposure the previous step had left. A
near-extinction angle leaves too little in the frame to match, so every point came back
unconfirmed. If the camera cannot be set up, `halt` stops the batch and says why, and
`warn` acquires without checking. The log line with the check result names the camera
state the snaps used.

**It refocuses before matching, and the acquisition inherits that focus.** The stored focus
Z is measured during setup and would otherwise be used up to thirty hours later; drift over
that interval leaves the field blurred, and a blurred field yields few features -- which
this check would read as "nothing could be matched" and stop the run on. So it focuses
first: a narrow search at the `sweep_range_um` already declared in
`autofocus_<scope>.yml` (30 um on PPM -- the same value every other narrow drift check on
the rig uses, and the one you tune when the stage changes), escalating to the
retract-and-approach scan only if that fails, only where a Focus Approach Validation
licenses it on that objective, and only when the slide's focus from setup is not known. When
the slide's focus is known and the narrow search finds nothing, the point is taken as empty
glass: the check matches at that focus Z and does not scan over the glass. A focus failure
never decides the verdict on its own; the match is attempted anyway, because a failed
autofocus is not evidence about the alignment.

Whatever Z it ends up focusing at becomes the seed for the acquisition's first tile,
replacing the setup-pass value. Having just measured focus at a point inside the region,
handing the tile loop the older number would be passing on a value we know to be worse.

Costs roughly a minute per slide, against acquisitions of several hours. Only the first
region of each slide is checked, not every region.

A stopped batch does not resume: every remaining slide was aligned in the same frame, so
they are suspect for the same reason. Set the slides up again.

### Focus surface (experimental)

| Property | Value |
|----------|-------|
| Type | Choice (`off`, `observe`, `enforce`) |
| Default | `off` |
| Requires Restart | No |

**Description:**

Fits a tilted plane through the autofocus results an acquisition has already produced, and uses it to judge each new result. When a region has at least 20 points spread at least 3 mm both ways and a curved (quadratic) surface explains them clearly better, the server uses that instead; beyond the measured area it continues in a straight line. The two PPM 20x regions of 2026-11-06 and 2026-11-07 were twisted: the plane was about 5 µm off at the row ends, where `enforce` replaced correct results, and the curved surface fits them to 0.7 µm.

After each region the server writes the fitted surface to `focus_surface.json` beside the tiles. When it is licensed, QPSC keeps it as the slide's focus surface. With this preference set to `observe` or `enforce`, the next region on the slide (and a later run on the same mount) starts from it instead of from the two or three points measured at alignment.

Why it exists. Today each tile that does not autofocus holds the Z of the spatially nearest tile that did — a focus map with no fitting and no outlier rejection, so a wrong measurement is indistinguishable from a right one. Measured over ten regions on PPM and OWS3 slides, a single plane describes focus to 0.27–1.11 µm RMS across a whole region while focus itself travels 4–150 µm; the narrow drift sweep agrees with that plane 98.8% of the time, and the wide standard search disagrees by more than 5 µm **25%** of the time (more than 15 µm, 21% of the time; worst case 73 µm). The wide search is what runs at the first tissue tile of every region and after every jump, so one bad result could put a whole region out of focus with nothing in the log. Full measurement: `claude-reports/design/autofocus-empirical/summaries/focus_surface.md`.

| Mode | Behavior |
|---|---|
| `off` | Today's behavior, unchanged. |
| `observe` | Fits the surface and logs every disagreement, changing nothing. One run tells you what enforcing would have done. |
| `enforce` | Predicts Z for tiles that do not autofocus, and replaces an autofocus result that disagrees with the surface beyond the gate. |

**Start with `observe`.** It cannot affect a run, and it measures the premise on your sample before anything acts on it.

The surface declines to act unless four conditions hold, so an unsuitable sample falls back to the `off` behavior by itself: at least 6 mutually agreeing points, a fit residual under 3 µm, at least 60% of points agreeing with it, and enough spread in the weaker direction to constrain the second tilt (0.5 mm, or 60% of the region's own narrow dimension for a region too thin to provide that). The spread condition matters because scan order produces a *column* of points first, which fixes one tilt and says nothing about the other. The rejection gate is `max(5 µm, 4 × fit RMS)`, so a noisier fit is less willing to overrule a measurement.

Replayed over all 34 available server logs, the surface becomes licensed after a median of 8 measurements (p90 12), is licensed for a median 93% of a region's measurements, and would have overruled 21% of wide standard searches against 2.9% of narrow drift sweeps. Six of 51 regions never licensed: three had almost no usable autofocus results at all, and three were correct refusals where under half the measurements agreed with any plane.

If three consecutive rejected results agree with *each other* and not with the surface, the surface treats the sample as having moved and rebuilds from them. Scattered rejections, which are failed autofocus attempts, do not trigger that.

A surface built from faint peaks does not get to overrule clear ones: when two rejected standard autofocus results at different places each have a clearer peak (higher prominence) than any point the surface rests on, and agree within the gate on how far it is off, the surface is rebuilt from those two. The server log says `FOCUS SURFACE RESET: two autofocus results found clearer peaks`, and the region's summary counts `clearer_peak_resets`. Drift sweeps and manual focus carry no prominence and are not weighed this way.

Sent to the server as `--focus-surface <mode>`. Not sent when [Disable All Autofocus](#disable-all-autofocus-danger) is on, since there would be no measurements to fit.

**This preference also governs the per-slide surface** saved by multi-tile refinement (see [AUTOFOCUS.md](AUTOFOCUS.md#focus-surface-measurement-experimental)). While it is `off`, a saved surface is not read, so an update is inert even on a slide that already carries one. Measurement is separate and unconditional: once a slide has three or more focus points (refinement's, plus the point the alignment check focuses and confirms before an unattended acquire), its surface is always recorded, because writing the record costs nothing and acting on it is the part worth gating.

---

### Focus survey points (experimental)

| Property | Value |
|----------|-------|
| Type | Integer |
| Default | 0 (no survey) |
| Requires Restart | No |

**Description:**

Measures the focus surface at this many spread-out, tissue-bearing tiles **before** the tile loop, instead of discovering it tile by tile.

Requires **Focus surface** set to `observe` or `enforce`. With the surface off there is nothing to fit the points to, so the survey is skipped rather than run for nothing.

**Sizing, measured by replaying 45 real regions** (surface built from N survey points, error scored at *every* autofocus result in the region):

| N | licenses a surface | median RMS | p90 RMS |
|---|---|---|---|
| 5 | **never** | — | — |
| 9 | 91% of regions | 1.24 µm | 5.8 µm |
| 12 | 91% of regions | 1.05 µm | 5.9 µm |
| 16 | 89% of regions | 1.03 µm | 6.1 µm |

**5 is not a valid setting** — the surface needs six mutually agreeing points, so a five-point survey cannot produce one however good the points are. The practical minimum is 9, and 12 is a sensible default. Past 12 the differences are within noise. Three points is a trap in a different way: three parameters, three points, residual zero by construction.

Note the p90. The plane describes a region's *agreeing* measurements to 0.3–1.1 µm, but predicts *all* of them to a median 1.05 µm with a p90 near 6 µm. The gap is the autofocus outliers — which are what the surface exists to catch, so they do not belong inside its accuracy claim.

**Cost:** one wide autofocus per point, roughly 10 s each. For comparison, a 1,332-tile PPM region spent 5.7 hours on per-tile autofocus, and the 2026-09-24 session spent 8.95 hours in total with 21% of its sweeps returning no measurement at all.

**What the survey does not do:** it does not change how often the tile loop autofocuses. That is still `n_tiles` in `autofocus_<scope>.yml`. What the survey buys is a licensed surface from the first tile instead of after a median 8 measurements — which is what would make raising `n_tiles` safe, and what lets the surface vet the wide search at the *start* of a region rather than only the ones after a jump.

Tiles are chosen from the macro image: scored for tissue (autofocus on blank glass still finds a peak, and that peak is the coverslip), kept one camera frame clear of the region's edge, then selected for spread by farthest-point sampling (a plane needs points spread in both axes). Only a strided subset of up to 150 tiles is scored, since a 1,300-tile annotation would otherwise cost 1,300 macro reads to pick a dozen points.

The edge inset exists because spread and trustworthiness pull in opposite directions: farthest-point sampling fills the region's extremes first, and a boundary tile is the one most likely to be half off the tissue. Measured on real regions, the inset improves the p90 prediction error from 7.1 to 5.8 µm at N=9.

Nothing in the survey is load-bearing. A point that will not move, will not focus, or has no tissue is skipped and the next candidate tried; it never prompts for manual focus, because it runs unattended. If too few points survive, the surface stays unlicensed and the acquisition chooses each tile's Z exactly as it does today.

Sent as `--focus-survey <n>` plus `--focus-survey-tiles <i,j,k,...>`.

---

### Inherit focus tilt within a holder (experimental)

| Property | Value |
|----------|-------|
| Type | Boolean |
| Default | OFF |
| Requires Restart | No (measurements are forgotten on restart) |

**Description:**

Lets a slide take its focus **tilt** from the other slides in the same holder loading, so it only has to measure its own **height**.

The evidence is thin and the preference is off because of it: within one loading, two slides tilted (−7.67, −4.78) and (−7.65, −5.59) µm/mm while their heights differed by 95 µm, which suggests tilt belongs to the holder and height to the slide. Across sessions, tilt ranged from −10.4 to +2.9 µm/mm, so it certainly cannot be calibrated once and reused.

Rather than assume the premise, it tests it on every use: nothing is inherited until at least two slides in the current loading have measured tilts agreeing within 2 µm/mm, and if they disagree it logs that and inherits nothing. An unchecked three-point surface is not accepted as evidence at all, since three points fit a plane exactly and so its tilt could be anything.

An inherited tilt is only ever used to approach a region at roughly the right height. It never replaces a measurement.

Measurements live in memory for the session. **Clear them by restarting QuPath after changing the insert or re-zeroing the stage** — a re-zero translates the stage frame the tilts were measured in.

---

## Live Viewer

Display options for the Live Viewer window. Both are also reachable from the Live
Viewer itself (the **XYZ** toolbar button toggles the overlay).

### Live Viewer: Show Position Overlay

**Not a Preferences-pane entry -- controlled from the Live Viewer toolbar.**
The overlay is toggled with the **XYZ** button on the Live Viewer toolbar, and
its on/off state **persists across sessions** (stored as a persistent
preference the button binds to). There is intentionally no separate Preferences
row for it.

Overlays the current stage position on a corner of the live image as a monospace
readout: `X ... Y ... Z ...`, and `R ...` on rotation scopes (PPM). The value
updates ~2 Hz from the shared stage-position poller (no extra hardware polling).
The **Position Overlay Text Size** preference below still controls its font.

### Live Viewer: Position Overlay Text Size

| Property | Value |
|----------|-------|
| Type | Choice (Tiny / Small / Medium / Large / Huge) |
| Default | QuPath's viewer location-text size |
| Requires Restart | No |

**Description:**
Text size for the position overlay above. The default mirrors QuPath's own viewer
location-text size (Edit > Preferences > Viewer > "Location font size"), so the
readout matches the rest of the application; change it here to make the overlay
larger or smaller independently.

### Live Viewer: Dock Histogram Right

| Property | Value |
|----------|-------|
| Type | Boolean |
| Default | OFF |
| Requires Restart | No |

**Description:**
Controls where the Histogram & Contrast + Noise Stats group sits in the Live
Viewer. When OFF (default) the group is docked **below** the image as a horizontal
strip. When ON the group moves to the **far-right edge** of the window as a vertical
column -- the stage-control panel stays next to the image, and the histogram
reorients vertically and fills the full column height (the sliders run vertically;
labels and buttons stay horizontal for readability). This preference is bound to the
**Hist: Right** toggle button on the Live Viewer toolbar, so toggling either one
updates the other. Useful on wide monitors where vertical space below the image is
scarce.

---

## Modality Colors

Every QuPath SCope window shows which modality it belongs to: a thin colored line at the top
and a chip with the modality's name and icon (for example **PPM**) beside the title. Windows
that belong to no modality (connection, Stage Map, setup wizard, bug report) show a gray line and
a **No modality** chip. The name and icon are always there, so the color is a second cue, never
the only one. QuPath's own windows are not changed.

### Modality colors

| Property | Value |
|----------|-------|
| Type | Button (**Modality colors...**), opens "QPSC Preferences - Modality Colors" |
| Default | Each modality gets a suggested color the first time it is used |
| Requires Restart | No |

**Description:**
One row per modality in the microscope configuration, with a sample of its color on QuPath's
light and dark themes, a color picker and **Suggest**.

- **You choose the hue.** The picker keeps only the hue of the color you pick (and whether it is
  a deep or a base tone); the lightness is set for each theme so the color stays at least 3:1
  against the window in both the light and the dark theme. So the color you see in the picker
  can differ a little from the one the windows use.
- **Suggest** picks the hue most distinct from every color already in use, judged for normal
  vision and the three kinds of color blindness, in both themes. The gray of "No modality" and
  the blue of the buttons count as in use.
- When two colors are too close to tell apart reliably, the window says which pair and by how
  much. Up to three modalities can all be told apart by color for every viewer; with more, some
  pair is close for someone, and the name and icon on each window carry the difference.
- **Reset to Suggested** replaces every color with the suggested sequence. **Apply** stores the
  colors; open windows change at once. **Cancel** keeps the stored ones.

Colors are stored per modality name in QuPath's preferences (`qpscModalityColors`), so they
follow you across projects and microscopes that use the same modality names.

---

## Active Background Profile

| Key | Type | Default | Description |
|---|---|---|---|
| `activeBackgroundProfile` | String | `""` | The id of the active [background profile](tools/background-profiles.md): the set of flat-field backgrounds for the sample setup on the stage now. QuPath-wide, because it describes the stage, not a project. Set from the **Background profile** combo in the Bounded, Existing Image and Background Collection dialogs and the Acquisition Wizard, the White Balance Calibration dialog, or in Utilities > Image Quality > Background Profiles.... Empty means none: backgrounds are neither collected nor applied, with the usual "no background" warnings. A PPM white balance calibration is also stored with this profile, and the Live Viewer's white balance presets are rebuilt when it changes. |

---

## Flat-Field Correction (Persistent Preferences)

These keys hold the **Flat-field correction** choice for monochrome detectors in Bounded Acquisition, Acquire from Existing Image and the Acquisition Wizard. The Z-Stack / Time-Lapse dialog follows the saved choice. They replace the older "Use background correction" checkbox, which is no longer read.

| Key | Type | Default | Description |
|---|---|---|---|
| `flatfieldMethod` | String | `BACKGROUND` | `NONE` (no correction), `BACKGROUND` (divide by background images) or `BASIC` (apply a BaSiC profile). `BASIC` is offered only for laser-scanning and widefield modalities, not BF+IF; other modalities fall back to `BACKGROUND`. JAI cameras and LC-PolScope do not use this choice. |
| `flatfieldProfileFolder` | String | `""` | The folder of BaSiC profiles used when `flatfieldMethod` is `BASIC`. See [Background Profiles](tools/background-profiles.md#basic-profiles-when-there-is-no-background-image). |

---

## White Balance Mode

White balance mode is no longer a global preference. Instead, WB mode is selected per-acquisition from a dropdown in the acquisition dialog:

| WB Mode | Description |
|---------|-------------|
| **Off** | No white balance applied |
| **Camera AWB** | Camera auto white balance (one-shot at 90 degrees) |
| **Simple** | Uniform exposure adjustment across all angles |
| **Per-angle** | Per-angle calibrated exposures from WB calibration |

This dropdown appears in the Bounding Box acquisition dialog, Existing Image acquisition dialog, and Background Collection dialog. In the two acquisition dialogs, **Simple** and **Per-angle** are offered only for PPM. The selected mode flows through to the `--wb-mode` command parameter.

**Note:** The previous `JAI White Balance Mode` preference (SIMPLE/PPM) has been removed in v0.3.0.

---

## Loop Order (Persistent Preferences)

The per-tile snap-loop inner-axis preference stores the user's choice of loop nesting (Z-inner vs channel-inner for widefield, or angle-inner vs z-inner for PPM) on a per-modality-family basis. These keys are backed by QuPath's standard `PathPrefs` persistent-preference mechanism (the same store as `qpscZStackEnabled` and the rest of the Z-stack block) and are written whenever the user picks the alternative radio in the loop-order toggle of the Z-stack acquisition dialog.

| Key | Type | Default | Description |
|-----|------|---------|-------------|
| `qpscAcqLoopOrder.widefield` | String | `"z"` | Loop nesting choice for widefield / fluorescence multi-channel acquisitions. Values: `"z"` (Z per channel, default -- channel-outer / z-inner nesting, fewer filter changes) or `"channel"` (channels per Z -- z-outer / channel-inner, slower but tightly z-registered). |
| `qpscAcqLoopOrder.ppm` | String | `"angle"` | Loop nesting choice for PPM multi-angle acquisitions. Values: `"angle"` (angle per Z, default -- z-outer / angle-inner, the historical PPM ordering) or `"z"` (z per angle -- angle-outer / z-inner, fewer rotation moves on thicker z-stacks). |

The loop-order toggle appears in both the Bounded Acquisition and Existing Image Acquisition dialogs whenever Z-stack is enabled AND the active modality is widefield (2+ channels selected) or PPM. The user's choice for each family is stored in these preferences and restored when that family is selected again, even across sessions. See [Z-Stack / Time-Lapse > Loop-order toggle](tools/z-stack-timelapse.md#loop-order-toggle-added-2026-05-14) for the user-facing rationale.

### Resetting

There is no in-app reset button specific to these keys. They live in QuPath's standard user-preferences XML alongside every other `PathPrefs`-backed preference (path varies per OS / QuPath version -- on Linux / WSL typically under `~/.java/.userPrefs/qupath/`). Deleting the `qpscAcqLoopOrder.widefield` and `qpscAcqLoopOrder.ppm` entries there resets both families to their per-modality defaults. Restart QuPath after editing the XML.

---

## Background Collection Exposure Mode (Persistent Preferences)

The Background Collection dialog's three-radio "Exposure mode" selector (visible for brightfield and PPM on monochrome cameras) stores the user's pick per modality family so the next opening of the dialog restores it. These keys are backed by the same `PathPrefs` mechanism as the loop-order block above.

| Key | Type | Default | Description |
|-----|------|---------|-------------|
| `qpscBgExposureMode.brightfield` | String | `"PROFILE"` | Exposure mode for monochrome BF. Values: `"PROFILE"` (use the selected profile's exposure, no adaptive adjustment), `"TARGET"` (adaptive: server iterates from starting exposure to hit the target intensity; no profile binding), `"OVERRIDE"` (profile bound, but adaptive target overwrites the profile's nominal exposure -- confirmation required at Start). |
| `qpscBgExposureMode.ppm` | String | `"TARGET"` | Exposure mode for monochrome PPM. Same values as the brightfield key. PPM defaults to adaptive to preserve the existing behavior PPM monochrome relied on before this selector existed. |

The selector is hidden for RGB cameras (where WB mode drives exposure semantics), for PPM with WB Simple / Per-angle (where exposures live in the WB calibration), and for fluorescence modalities (where per-channel exposures come from the selected profile's channel table). On those paths the keys are not read.

### Resetting

No in-app reset; delete the `qpscBgExposureMode.brightfield` and `qpscBgExposureMode.ppm` entries from QuPath's user-preferences XML (same path as the loop-order keys above) and restart QuPath. Both families fall back to their per-modality defaults.

## Background Collection Positions (Persistent Preferences)

The Background Collection dialog's **Positions** (1, 5 or 9) and **Spacing** (um, blank = one field of view) are stored per modality, so the next opening restores them. See [Several positions (dirty slides)](tools/background-collection.md#several-positions-dirty-slides).

| Key | Type | Default | Description |
|-----|------|---------|-------------|
| `qpsc.backgroundPositions.<modality>` | Integer | `1` | Number of positions the background is combined from: `1` (this spot only), `5` or `9`. |
| `qpsc.backgroundSpacingUm.<modality>` | String | `""` | Spacing between neighboring positions in micrometers. Blank means one field of view. |

### Resetting

Delete the `qpsc.backgroundPositions.<modality>` and `qpsc.backgroundSpacingUm.<modality>` entries from QuPath's user-preferences XML and restart QuPath. The modality then falls back to 1 position and a blank spacing.

---

## Channel Picker (Persistent Preferences)

Preferences persisted by the multi-channel acquisition UI (`WidefieldChannelBoundingBoxUI`). These keys do **not** appear in QuPath's Preferences panel -- they are stored as dynamic string preferences under the QPSC extension's `dynamic` Java Preferences node and are written whenever the user ticks a checkbox or edits an exposure spinner in the channel picker. They are listed here for developers, for debugging, and for users who want to reset the picker to a clean state.

See [CHANNELS.md](CHANNELS.md) for how channels are configured in YAML, and [WORKFLOWS.md](WORKFLOWS.md#multi-channel-acquisition-widefield-if-bfif) for what the picker looks like.

### Key layout

All keys live under the prefix `widefield.channel.`:

| Key | Type | Default | Description |
|-----|------|---------|-------------|
| `widefield.channel.master_override_enabled` | String ("true" / "false") | `false` | State of the master **"Customize channel selection for this acquisition"** checkbox. When `false`, every library channel is acquired at its YAML default exposure and the per-channel rows below are ignored. When `true`, only checked channel rows are acquired and their per-channel spinner values are used. |
| `widefield.channel.<id>.selected` | String ("true" / "false") | `false` | Whether channel `<id>` is checked in the picker. Only consulted when `master_override_enabled` is `true`. |
| `widefield.channel.<id>.exposure_ms` | String (double) | Channel's library `exposure_ms` (from YAML, with profile overrides applied) | Per-channel exposure in milliseconds, as edited in the picker spinner. Only consulted when `master_override_enabled` is `true` and the channel is selected. |
| `widefield.channel.<id>.intensity` | String (double) | Channel's library `intensity_property` value | Per-channel intensity, as edited in the picker spinner (only present if the channel declares `intensity_property` in YAML). Only consulted when `master_override_enabled` is `true`. |
| `widefield.channel.<id>.split` | String ("true" / "false") | `false` | Whether channel `<id>` is marked for split output (written as its own stitched file instead of merging into the multichannel file). Only consulted when `master_override_enabled` is `true` and the channel is selected. Ignored when the "Stitched output" dropdown (persisted as `qpscStitchOrganization`) is set to "Separate file per channel" (all channels are split in that mode). |
| `widefield.channel.focus_channel` | String | (empty) | The channel id selected as the autofocus reference channel. Persisted across sessions and dialogs. |
| `widefield.channel.af_channel.<modality>.enabled`, `.id`, `.exposure_ms`, `.intensity` | String | `false`, first channel, modality default, modality default | The **Focus on a dedicated channel** settings. Kept separately for each modality (`<modality>` is the lowercased modality name, e.g. `lcpolscope`), so a fluorescence setting is not the starting value for LC-PolScope. Settings written by an earlier version are not read. |
| `widefield.channel.preset.names` | String (TAB-separated list) | (empty) | List of saved preset names, delimited by TAB characters. Used internally to populate the Preset dropdown. |
| `widefield.channel.preset.<safeKey>` | String (pipe-delimited blob) | (none) | Preset data for the preset named `<safeKey>`. Format: `v1\|focus=<id>\|<chId>=<sel>:<exp>:<int>\|...` where `sel` is true/false, `exp` and `int` are doubles. `<safeKey>` is the preset name lowercased and with non-alphanumerics replaced by underscores. |
| `widefield.channel.preset.last` | String | (empty) | The name of the last-applied preset. Recorded for reference; it is deliberately NOT pre-selected when a dialog reopens, because the per-channel spinners are seeded from their own persisted values, not from a preset. |

`<id>` is the channel id declared in the YAML library (e.g. `DAPI`, `FITC`, `BF`).

### Resetting

There is currently no in-app "reset channel picker" button. To wipe channel picker state cleanly, delete the `widefield.channel.*` entries from the QPSC extension's Java Preferences store:

- **Windows:** `HKEY_CURRENT_USER\Software\JavaSoft\Prefs\qupath\ext\qpsc\preferences\dynamic`
- **Linux / WSL:** `~/.java/.userPrefs/qupath/ext/qpsc/preferences/dynamic/prefs.xml`
- **macOS:** `~/Library/Preferences/qupath.ext.qpsc.preferences.plist`

Delete the entries whose names start with `widefield.channel.` (or delete the whole `dynamic` node to reset every dynamic QPSC preference at once). Restart QuPath afterwards.

Alternatively, simply un-tick the master "Customize channel selection" checkbox before running an acquisition -- the per-channel keys stay on disk but are ignored, and the acquisition uses library defaults as if the picker had never been touched.

---

## SIFT Auto-Alignment

Preferences controlling the SIFT feature matching used for automated alignment refinement in single-tile and multi-tile refinement modes.

| Preference | Type | Default | Description |
|------------|------|---------|-------------|
| Trust SIFT alignment | Boolean | OFF | When enabled, SIFT runs automatically during single-tile or multi-tile refinement without showing the manual dialog. If confidence exceeds the threshold, the refined position is accepted automatically. Falls back to manual if SIFT fails or confidence is too low. |
| SIFT confidence threshold | Double | 0.5 | Minimum inlier ratio (0.0-1.0) required to auto-accept alignment when Trust SIFT is enabled. Higher values are stricter. 0.5 means at least 50% of matched features must be RANSAC inliers. |
| SIFT min pixel size (um) | Double | 1.0 | Minimum resolution for SIFT matching. Both images are downsampled to at least this pixel size before feature detection. Suppresses JPEG compression artifacts and speeds up matching. Lower values for high-magnification objectives (e.g., 63x oil where 1 um/px is a large fraction of the FOV). |
| SIFT coarse-to-fine enabled | Boolean | ON | When enabled, SIFT auto-align runs a two-pass search: a heavily downsampled coarse pass over the whole search region to find a rough offset, then a full-resolution fine pass over a small crop around the coarse result. Allows larger search margins without paying the cost of full-resolution matching over the whole region. Applies to all SIFT auto-align scopes. |
| SIFT coarse pixel size (um) | Double | 4.0 | Target resolution (um/pixel) for the coarse pass. Coarser than the fine target (SIFT min pixel size above) so the whole region matches quickly. Only used when coarse-to-fine is enabled and this value is coarser than the fine target. |

**Cross-modality preprocessing (16-bit camera vs 8-bit WSI):** Five additional knobs handle the case where the microscope camera produces 16-bit data (typically using only the lower 12-14 bits) and the reference is an 8-bit H&E or PPM scan. The legacy `/256` bit-shift would compress the useful camera range to a sliver of 8-bit and collapse SIFT matching against the brighter WSI. These prefs are surfaced in the SIFT Settings dialog (accessible from the refinement step's Auto-Align panel).

| Preference | Type | Default | Description |
|------------|------|---------|-------------|
| SIFT mono normalization | Enum | `PERCENTILE` | Mode used when converting >8-bit grayscale to 8-bit before SIFT. `PERCENTILE` stretches between the configured low/high percentiles (recommended). `MIN_MAX` stretches across the full per-image min/max range. `BIT_SHIFT` reproduces the legacy `>>8` behavior for back-compat. |
| SIFT percentile low | Double | 2.0 | Lower clip percentile (0-100) used by `PERCENTILE` mode. Pixels below this map to 0. |
| SIFT percentile high | Double | 98.0 | Upper clip percentile (0-100) used by `PERCENTILE` mode. Pixels above this map to 255. |
| SIFT CLAHE enabled | Boolean | ON | Apply Contrast-Limited Adaptive Histogram Equalization to both microscope and WSI grayscale images before SIFT. Standard cross-modality robustness trick; dramatically improves matching of monochrome brightfield against H&E references. |
| SIFT CLAHE clip limit | Double | 2.0 | CLAHE `clipLimit`. Higher values produce more aggressive equalization. |
| SIFT RGB conversion | Enum | `GREEN` | How a color (RGB, e.g. H&E) reference image is collapsed to one channel before SIFT. Only affects color images -- the monochrome camera snapshot is untouched. `GREEN` takes the green channel: both H&E stains absorb green, so it carries the most tissue structure and keeps the tissue-dark intensity polarity of a brightfield mono camera. `LUMINANCE` is the legacy `BGR2GRAY` weighting, whose red term brightens eosin and washes out cytoplasm contrast (worse against a mono camera). |

**When to adjust these:**
- **Trust SIFT**: Enable when alignment is reliable and you want fully unattended acquisition
- **Confidence threshold**: Lower (e.g., 0.3) if tissue has few features; raise (e.g., 0.7) for critical alignment
- **Min pixel size**: Lower (e.g., 0.3) for 40x+ objectives; raise (e.g., 2.0) for 4x objectives or heavily compressed WSIs
- **Coarse-to-fine enabled**: Keep enabled for large WSI regions or wide search margins. Disable if you have a fast computer and want a single-pass search (marginally simpler debugging).
- **Coarse pixel size**: Raise (e.g., 8.0) to search faster and further, at the cost of a coarser initial estimate. Lower (e.g., 2.0) for more precision on smaller regions. The Stage Map shows the search range as a bright-orange dashed rectangle while the refinement dialog is open, updating live as you change the search margin.
- **Search margin**: Raise to enlarge the area SIFT searches around the predicted position (how far off the stage can be and still match). Coarse-to-fine keeps large margins fast. The bright-orange box on the Stage Map shows the resulting area; range 50-5000 um. Whatever the margin, Auto-Align first tries a fast search over a region twice the field of view (half a field around the tile), at the fine resolution only, and accepts it when the match reaches the confidence threshold; the configured search runs only when that finds nothing. The fast search is skipped when the configured margin is not clearly larger than half a field (below 4/3 of it).
- **RGB conversion**: Leave on `GREEN` for H&E (and color brightfield) references -- it is the lever that makes an H&E scan match against a monochrome brightfield camera. Switch to `LUMINANCE` only to reproduce legacy alignment runs. Do not expect an absorbance/optical-density option: it would invert tissue polarity and fight the intensity microscope image.
- **Mono normalization**: Leave on `PERCENTILE` unless you have a specific calibrated reason. Switch to `BIT_SHIFT` only when reproducing legacy alignment runs.
- **Percentile low/high**: Tighten (e.g., 5/95) to suppress speckle/noise; widen (e.g., 0.5/99.5) when matching very faint features against a bright reference.
- **CLAHE clip limit**: Raise (e.g., 3.0-4.0) for very low-contrast samples; lower (e.g., 1.0) when CLAHE is amplifying noise into spurious feature matches.

---

## Alerts (QuPath SCope Alerts)

Notification settings are in a separate preference category: **QuPath SCope Alerts**.

| Preference | Type | Default | Description |
|------------|------|---------|-------------|
| Play beep on completion | Boolean | ON | System beep when workflow finishes |
| Enable ntfy.sh notifications | Boolean | OFF | Push notifications to phone via ntfy.sh |
| ntfy.sh topic | String | (empty) | Topic name (must match phone app subscription) |
| ntfy.sh server | String | https://ntfy.sh | Server URL (change for self-hosted) |
| Notify on: Acquisition complete | Boolean | ON | Send notification on acquisition success |
| Notify on: Stitching complete | Boolean | ON | Send notification on stitching success |
| Notify on: Errors | Boolean | ON | Send notification on workflow errors, when a multi-slide run stops early, and when the microscope server stops answering |

### Setting Up Phone Notifications

1. Install the **ntfy** app on your phone ([Android](https://play.google.com/store/apps/details?id=io.heckel.ntfy) / [iOS](https://apps.apple.com/us/app/ntfy/id1625396347))
2. In the app, subscribe to a topic (e.g., `loci-ppm-a7f3x`)
3. In QuPath Preferences > QuPath SCope Alerts:
   - Enable ntfy.sh notifications
   - Enter the same topic name
4. Notifications arrive on your phone when workflows complete or fail

**Privacy note:** Use a random/unique topic name -- ntfy.sh topics are public by default. Only sample name, tile count, and error type are sent (never file paths or patient data).

---

## Configuration Files Reference

QPSC uses several YAML configuration files:

| File | Purpose | Location |
|------|---------|----------|
| `config_PPM.yml` | Main microscope configuration | Set in Microscope Config File preference |
| `resources_LOCI.yml` | Shared hardware definitions | Same folder as config file |
| `autofocus_PPM.yml` | Per-objective autofocus settings | Same folder as config file |
| `imageprocessing_PPM.yml` | White balance calibrations | Same folder as config file |

---

## Recommended Initial Setup

**Easiest path:** Use the **[Setup Wizard](tools/setup-wizard.md)** (Extensions > QP Scope > Setup Wizard). It creates all YAML configuration files and sets the Microscope Config File, Server Host, and Server Port preferences automatically.

**Manual setup:** Configure these preferences in order:

1. **Microscope Config File** - Point to your microscope's YAML config
2. **Projects Folder** - Set your preferred data storage location
3. **Microscope Server Host/Port** - Configure to match your server
4. **Tile Overlap Percent** - Start with 10% default
5. **Stage polarity** - `stage.polarity` in the microscope config (not a preference)

Then verify settings using:
- Extensions > QP Scope > Communication Settings > Test Connection
- Extensions > QP Scope > Live Viewer (test camera feed and stage movement)
- Extensions > QP Scope > Microscope Alignment (verify coordinates)

---

## See Also

- [Utilities Reference](UTILITIES.md) - All utilities with options explained
- [Workflows Guide](WORKFLOWS.md) - Step-by-step workflow documentation
- [Troubleshooting Guide](TROUBLESHOOTING.md) - Common issues and solutions
