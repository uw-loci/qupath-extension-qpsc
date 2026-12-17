# Live Viewer

> Menu: Extensions > QP Scope > Acquisition controls > Live Viewer
> [Back to README](../../README.md) | [All Tools](../UTILITIES.md)

## Purpose

Real-time camera feed with integrated stage control, histogram, and noise statistics. This is the primary tool for verifying microscope communication, positioning the stage, and checking camera settings before acquisition. Use this as a first test after setting up a microscope connection.

![Live Viewer window](../images/Docs_LiveViewer.png)

## Window Title

The window title dynamically displays the current imaging modality and expected objective magnification, e.g. `Live Viewer (Brightfield) (10x)`. The title updates in real time when you change the modality via the Camera tab dropdown or when the objective is re-detected. If either value is unknown, the title degrades to `Live Viewer`.

## Prerequisites

- Connected to microscope server (see [Communication Settings](server-connection.md))
- Microscope hardware initialized in Micro-Manager

## Options

### Camera Feed

| Option | Type | Description |
|--------|------|-------------|
| Fit Mode | Toggle | Scale image to fit the dialog window, with no scroll bars. Fixed display scales still scroll when the image is larger than the window. |
| Display Scale | ComboBox | Select display magnification level |
| Show Tiles | CheckBox | During acquisition, display the most recently acquired tile instead of the live feed. Updates approximately every 8 seconds as new tiles are captured. Useful for monitoring focus drift without waiting for stitching to complete. Works with multi-angle acquisitions (PPM). Shows camera tiles only: computed outputs a modality writes beside them (PPM's `.biref`/`.sum`, LC-PolScope's `retardance`, `orientation` and `orientation_color`) are skipped. |

Double-click on the camera image to center the stage at that position. Like the other movement controls, this needs Live to be ON: with Live OFF the double-click does not move the stage, and the status line reads "Movement disabled - Live View is Off". It is also ignored while a calibration or other operation has locked the viewer (the status line briefly shows "LOCKED: ...").

A **green border** is drawn around the image whenever Live is ON, as an at-a-glance indicator that the feed is streaming (it clears when Live is OFF).

### Toolbar, status line and footer

The toolbar's controls are in four groups (Live and autofocus; Show Tiles and Snap; the
XYZ, Hist: Right and Stage Control toggles; Display). When the window is too narrow for one
row, a group moves to a second row instead of its buttons being shortened.

Under the image, the status line shows messages and the field of view and pixel readouts.
Below it, a footer line shows:

- the connection, in words with an icon: **Connected (host:port)** or **Not connected**;
- the stage position as the Live Viewer last read it, or **Stage position unknown** before
  the first reading;
- the modality and the objective's magnification, for example **Brightfield | 10x**.

### Hardware status line

While the server is connected but a part of the microscope behind it is failing, a **red line** appears above the status bar naming the part and when it started, for example *Server connected; Stage not responding since 12:40*. The parts are **Micro-Manager not answering**, **Stage not responding** and **Camera snaps failing**; several can be listed at once, in that order, separated by semicolons. QPSC asks the server every 3 seconds over the auxiliary connection, and the line disappears once every part answers again. The server reports only failures it has already seen on snaps and stage reads, so a camera that failed stays listed until the next snap. If a status request has gone unanswered for 15 seconds, the line reads *this image may not be live* instead, and the **Microscope Server Errors** window says so too. When the server leaves the check unanswered three times in a row (for example a server older than the check), QPSC stops asking until QuPath is restarted. What to do for each part: [TROUBLESHOOTING](../TROUBLESHOOTING.md#q-the-live-viewer-shows-a-red-line-such-as-server-connected-stage-not-responding-since-1240).

### Position Overlay

The **XYZ** toggle button on the toolbar overlays the current stage position on a
corner of the live image: `X ... Y ... Z ...`, plus `R ...` on rotation scopes
(PPM). It reuses the shared stage-position poller (updates ~2 Hz; no extra
hardware polling) and is mouse-transparent so it never blocks clicks. The
toggle's on/off state **persists across sessions** (there is no separate
Preferences entry for it), and its text size follows
[Live Viewer: Position Overlay Text Size](../PREFERENCES.md#live-viewer-position-overlay-text-size)
(which defaults to QuPath's viewer location-text size). Use it to keep an eye on
position while the Stage Control panel is hidden.

### Snap

The **Snap** button on the toolbar captures the current live frame and writes it to disk as an OME-TIFF.

- Clicking Snap opens a file save dialog. The dialog defaults to the current QuPath project folder. Once you save to a different folder, subsequent Snaps in the same session default to that folder; the choice resets to the project folder when QuPath restarts.
- The suggested filename includes the active modality and a `yyyyMMdd-HHmmss` timestamp so successive snaps do not overwrite each other.
- The saved OME-TIFF embeds the current stage XY/Z, pixel size, modality, objective, and detector as OME-XML metadata.
- Snap is disabled while Live is OFF and before the first frame arrives -- this avoids saving a stale buffer.
- When **Show Tiles** is enabled and a tile from disk is being displayed, Snap still captures the **live feed**, not the on-disk tile. Stop the live feed and re-open if you want to defer.

#### Snap options (right-click)

Right-click the Snap button to open a context menu:

| Option | Default | Description |
|---|---|---|
| Save raw bit depth | ON | Preserve the camera's native bit depth (16-bit when supported). Uncheck to apply the current display contrast and save as 8-bit. |
| Apply background correction | OFF | Request a flat-field-corrected frame from the server via the `CORRECTFRAME` socket command. **Grayed out unless** the configured backgrounds match the live state -- same compatibility check the ACQUIRE workflow runs (modality + objective + detector + WB mode + current angle). Also grayed out for a modality whose background correction method is `none` (its tiles are saved raw; see [Background Collection](background-collection.md#acquiring-raw-tiles-on-purpose)). Exposure mismatch and WB-mode mismatch produce a status-bar warning, not a block (matches ACQUIRE: flat-field correction is exposure-independent). If the correction cannot be applied when you click Snap (the backgrounds no longer match, or the microscope refuses), the frame is saved uncorrected and a line above the status bar says **Last snap saved WITHOUT background correction** with the reason. It stays until a snap is corrected, or until you snap with this option off. |
| Open file after save | OFF | After a successful save, open the file in the OS default image viewer. |
| Reset save folder to project | -- | Forget the last-used save folder; the next snapshot defaults to the current project folder. |

The status bar reports a clickable "Show in folder" link after each successful save.

### Stop acquisition

While an acquisition holds the stage, a red **Stop acquisition** button appears on the toolbar (next to the live toggle) and disappears when the stage is released. It stops the running acquisition after the current tile, the same as **Extensions > QP Scope > Acquisition controls > Stop acquisition...**; already-acquired regions are kept and stitched. It is there for the case where the acquisition's own progress dialog is gone. Once pressed it turns gray and reads **Stopping...** until the stage is released; if the acquisition is still running 30 s later, it turns red again so you can press it once more, which sends the stop to the microscope again (the server can be busy finishing writes or a time projection and answer late).

### Focus Controls Toolbar

The toolbar contains a single autofocus button and a range selector:

| Control | Description |
|---|---|
| **Autofocus** | Single button that runs either streaming continuous-Z autofocus or Sweep Autofocus, depending on your selection in the Autofocus Configuration dialog. **Left-click** to run autofocus. While Streaming AF is running the button reads **Cancel Autofocus** and can be clicked to abort. While Sweep Autofocus is running the button reads **Sweeping...** and is disabled (server-side operation has no client-side cancel; Z is returned to the starting position on any server-side failure). **Right-click** to open the Autofocus Configuration dialog (Extensions > QP Scope > Utilities > Image Quality > Autofocus Configuration) for method selection and parameter tuning. This is useful when you want to switch autofocus methods while the button is grayed out (e.g. during acquisition or between live frames). **Any autofocus the microscope runs shows here too**, whoever started it: during an acquisition (the initial focus, a focus survey, each tile's search), a multi-slide slot jump or a script, the button reads **Autofocusing...** in orange and is disabled, and the status line follows the search ("Autofocus: Tile 12 of 80 (drift check), step 3 of 7, Z -312.40") and then gives its result ("...: focus at Z -310.90 (+1.50 um), 5.1 s", or "no focus found" with the reason). Needs a microscope server that answers AFTRACE (2026-10-28 or later). |
| **Range dropdown** | Options are dynamically populated per objective based on magnification: 4x/5x up to 200µm, 10x up to 100µm, 20x up to 50µm, 40x up to 20µm, 60x+ up to 10µm. "Config" uses `sweep_range_um` from `autofocus_<scope>.yml`. Explicit values override the YAML for Streaming AF only; Sweep Autofocus always reads from the YAML regardless of dropdown selection. Higher magnifications have shallower depth-of-field, so wider search ranges waste time and may misfocus on debris. |

> **Slow-autofocus warning.** The first time you run autofocus in a session while the current exposure is above 15 ms (e.g. a fluorescence channel at 100 ms), a confirmation dialog appears noting that the Z scan will be slow and the live image may not change noticeably during it -- this is expected, not a freeze. Choose **Autofocus** to proceed or **Cancel**. The prompt appears at most once per session.

#### Button state transitions

The Autofocus button changes appearance to communicate status:

| Button State | Appearance | What happened |
|---|---|---|
| Ready | Default styling, label "Autofocus" | Normal idle state |
| Streaming Running | Label "Cancel Autofocus", enabled | Streaming AF is running; click to cancel |
| Sweep Running | Label "Sweeping...", disabled | Sweep Autofocus is running on the server (no client-side cancel) |
| External AF Running | Label "Cancel Autofocus", red background, enabled | External autofocus started outside this window (e.g. multi-slide slot-jump AF, or the focus for the pre-slide alignment check) is running; click to cancel (ABORTAF is sent; Z restored to start position) |
| Canceled | Returns to "Autofocus" | Streaming AF or external AF canceled by the user; Z restored to the pre-scan position |
| Success | Returns to "Autofocus" | Focus found and committed |
| Failed | Dialog appears | The selected autofocus method could not find focus |

When autofocus fails, a dialog appears with the diagnostic reason (e.g., **"metric_flat"** for sparse vs. dense texture strategy mismatch, **"no peak found"** for Z starting position outside search range, **"saturation"** for overexposure, **"blur"** for exposure too long for streaming AF on this stage). The dialog offers a button to open the Autofocus Configuration dialog so you can switch autofocus methods if desired.

#### Choosing the autofocus method

The Autofocus Configuration dialog (Extensions > QP Scope > Utilities > Image Quality > Autofocus Configuration) contains radio buttons labeled "Live Viewer Autofocus button uses:" that let you select which method the Live Viewer's Autofocus button runs:

- **Streaming** -- continuous-Z scan, fast (~1 second on PPM at 0.73 ms exposure). Requires a stage capable of slow continuous motion. Streaming refuses (showing the failure dialog -- there is no automatic fallback) when exposure is too long (>~40 ms on a Prior, varies by stage), the camera is saturated, or the stage lacks a speed property. If you hit these often, switch the method to Sweep. Streaming AF can be canceled by clicking the button while running.
- **Sweep** -- server-side stepped scan over a narrow Z range, slower than Streaming (~5-10 seconds) but works on any camera and any stage. Always uses `sweep_range_um` from the autofocus YAML; the focus range dropdown does not override it for Sweep. More reliable when exposure is long or the sample has sparse signal. Sweep runs entirely on the server with no per-frame client feedback, so the button shows "Sweeping..." while running and cannot be canceled.

Your choice is stored per QuPath installation, so each microscope rig naturally tracks its own preferred method (e.g., STREAMING on PPM where the stage can crawl, SWEEP on OWS3 where the stage cannot).

#### Server feasibility gates (streaming only)

When you select Streaming in the Autofocus Configuration, the server checks three pre-flight gates before each scan. If any fail, the Autofocus button triggers the failure dialog with diagnostic details:

- **Stage speed property**: focus device must expose `MaxSpeed`, `Velocity`, `Speed`, or `MaxVelocity`. Piezo stages and demo adapters typically do not.
- **Motion blur budget**: `min_velocity * exposure` must stay under ~0.5 um (25% of a nominal 20X DOF). On a Prior at MaxSpeed=1 (~11.5 um/s), the per-stage exposure ceiling is ~43 ms. Longer exposures (dark fluorescence, low-angle PPM) will refuse.
- **Saturation**: the saturated-pixel fraction in a pre-scan snap must be below a per-modality threshold (brightfield 50%, PPM 50%, fluorescence/widefield 2%, laser-scanning/SHG 1%) or the focus metric will not discriminate. When saturation is detected, the failure dialog shows: *"Streaming autofocus could not find focus. The stage was left at its current Z."* The streaming-AF code path anchors absolutely on the full sensor as of microscope_command_server `7f40a47` (2026-05-11): every entry calls `clear_roi()` to establish a known full-sensor baseline, every exit calls `clear_roi()` to return there. Refusals through this gate (or the blur-budget gate) now unconditionally leave the camera at full sensor, regardless of entry state or which exit path the handler takes. The earlier partial fix (`44b0ab0`, 2026-05-08) closed the leak paths but did not heal a pre-existing cropped state; the absolute-anchoring follow-up does. See `claude-reports/archive/2026-05/2026-05-11_streaming-af-absolute-roi-anchoring.md`.

#### Slope without peak

If Autofocus detects a focus slope (monotonic profile) but cannot find a true peak even after edge retries, the stage is left at the best Z found rather than returning to the starting position.

Sweep Autofocus does not do this. When it finds no focus (for example, the peak is past the drift cap, at the edge of its range, or too flat to trust), Z goes back to where the sweep started, nothing is recorded as a focus measurement, and the failure reason is reported.

See [AUTOFOCUS.md](../AUTOFOCUS.md#autofocus-live-viewer) for the full design story and [developer/PROBEZ.md](../developer/PROBEZ.md) for how to characterize the envelope on a new rig.

### Histogram Panel

| Option | Type | Description |
|--------|------|-------------|
| Min/Max Sliders | Slider | Contrast adjustment range. Dragging either slider also clears the persistent Always Auto-Scale flag (and unchecks the box) so the manual range is honored. |
| Full Range | Button | Reset Min/Max to the camera's full range (2^bits - 1, e.g. 0-4095 for a 12-bit camera delivering 16-bit frames) and clear the persistent Always Auto-Scale flag. |
| Auto Scale | Button | One-shot rescale of the contrast range to the current frame. Does NOT flip the persistent Always Auto-Scale flag -- use it when you want a single rescale without committing to per-frame auto-scale. |
| Always Auto-Scale | CheckBox | When checked, every live frame and acquired tile is auto-scaled (drives the persistent `autoScale` flag). When unchecked, your manual Min/Max sliders are preserved. Replaces the previous always-on per-tile rescale, which was breaking non-fluorescence acquisitions whose contrast was already correctly set. |
| RGB Histogram | CheckBox | Shown only while the frames are RGB. When checked, the histogram draws the red, green and blue distributions as three overlaid colored curves on one count scale, instead of the single brightness histogram. Display only: Auto Scale, Always Auto-Scale and the Min/Max range still use brightness, and the same range applies to all three channels. |

Each bit depth keeps its own Min/Max. An 8-bit frame shown between 16-bit ones, such as an 8-bit tile, starts at its own full range and leaves the range you set for the camera untouched; the camera's frames return to that range.

The histogram shows a 256-bin luminance distribution (brightness = 0.299 R + 0.587 G + 0.114 B for an RGB frame) updated in real time, drawn on a linear count scale. Its range is the camera's bit depth, not the 16-bit buffer's: a 12-bit camera delivering 16-bit frames spans 0-4095, and the frame info line reads "12-bit in 16". Per-channel (R/G/B) saturation percentages are displayed below the histogram, counted at the camera's maximum value, and turn red when any channel exceeds 1% saturation.

#### Docking the histogram on the right

The **Hist: Right** toggle button on the toolbar moves the Histogram & Contrast + Noise Stats group between two layouts:

- **Off (default)** -- docked *below* the image as a horizontal strip. The strip spans only the image column; the Navigate / Saved Points / Camera tabs run down beside it to the status bar.
- **On** -- docked at the *far-right edge* of the window as a vertical column. The stage-control panel stays next to the image (controls adjacent to the image, histogram on the outside), the histogram reorients vertically and fills the full height of the image area, and the sliders run vertically while the labels and buttons stay horizontal for readability.

The choice persists via the [Live Viewer: Dock Histogram Right](../PREFERENCES.md#live-viewer-dock-histogram-right) preference. Useful on wide monitors where vertical space below the image is at a premium.

### Stage Control - Tabs

The Stage Control panel (right side, toggled by the **Stage Control** toolbar
button) is organized into tabs: **Navigate**, **Saved Points**, and **Camera**.
The tab headers stay fixed at the top of the panel; each tab's content scrolls
within its own area, so you can switch tabs at any scroll depth without losing
the headers.

### Stage Control - Navigate Tab

The Navigate tab combines movement controls and direct position entry in a single panel.

**Movement Gate:**

Stage movement is disabled while Live View is OFF. When this occurs:
- A banner with a warning icon appears at the top of the Navigate tab: "Movement disabled - Live View is Off"
- The Navigate tab header turns to the warning color, bold, with the same warning icon, so the gated state is visible from any tab
- Arrow buttons, joystick, and Z controls are grayed out
- Direct position entry fields still accept typed input but do not execute moves
- The Mark Z button remains enabled (it does not move the stage)

This safety gate ensures you can see the stage move before issuing commands.

**External autofocus lock:** While an autofocus scan started outside this window is running -- the autofocus after a stage jump, which the multi-slide slot jump and single-tile refinement both run -- the entire stage-control panel (arrows, joystick, go-to-centroid, Z controls) is disabled to prevent accidental stage bumps mid-scan, and the Live toggle is disabled. The Autofocus button stays enabled and becomes a red "Cancel Autofocus" toggle, and the Live Viewer status bar shows "Autofocus: running... (click Cancel to stop)". Clicking Cancel sends ABORTAF (Z is restored to the pre-scan position); the controls unlock automatically when the scan settles. The button keeps its Cancel while the live stream pauses and resumes around the scan. The same search also opens a small **Autofocus** window with its curve and **Cancel autofocus**, so it can be canceled with the Live Viewer closed. The two Cancels are one: pressing either stops the whole autofocus (a cancel during its tissue search keeps the focus from starting), both then read "Canceling...", and the log names which one was pressed. The refocus after an **Auto-Align** move in refinement has the same Cancel.

**Movement Controls:**

| Option | Type | Description |
|--------|------|-------------|
| Virtual Joystick | Drag Control | Click-and-drag with quadratic response curve for fine/coarse movement |
| FOV Step Size | ComboBox | Step size as fraction of field of view (1/4 FOV, 1/2 FOV, 1 FOV, etc.) |
| Arrow Buttons | Buttons | Up/Down/Left/Right buttons with one chevron, next to the joystick: one step per click |
| Double-Step Arrows | Buttons | The outer buttons, with two chevrons: two steps per click |
| Sample Movement | CheckBox | Enable "sample perspective" movement (direction inversion for intuitive control) |
| Z Focus (Vertical Bar Widget) | Visual Control | Two-bar Z navigation widget with inline focus-metric trace: |
| — Coarse Bar | Vertical Bar | Wide bar covering the full stage Z range (or a saved subset). Drag the thumb up/down to move Z across the whole accessible range. Scroll the mousewheel over either bar to stream Z by the current step size. Edit the range limits via the ellipsis (...) button. |
| — Fine Bar | Vertical Bar | Narrow bar centered on the current Z with a configurable half-width (default ±20 um). Provides precision control near the current focus plane. Scroll the mousewheel over either bar to stream Z by the current step size. Recenter the window via the ellipsis (...) button to adjust the half-width. |
| — Focus Trace | Line Graph | Semi-transparent curve drawn in the left margin of both bars, anchoring at the track's left edge and extending leftward proportionally to the Brenner gradient (focus-quality metric, orange) sampled during live streaming. Behind it, a dashed blue curve shows the P98 - P2 intensity spread of the same frames. It still peaks at focus on bright, low-texture fields where the orange curve reads flat; it is the metric the server falls back to in autofocus. Each curve is scaled to its own range, so compare where they peak, not their heights. Hover over a bar for this legend. **Max Z Focus** follows the orange curve. Each bar (coarse and fine) shows the trace scaled to its own Z range, revealing both the big-picture peak (coarse) and local focus shape (fine). The trace is location-specific; it clears automatically when you move the stage more than 1 um in XY. Higher curve extension = sharper focus. Useful for spotting slight focus drift. **While the microscope runs an autofocus search** the trace is cleared and shows that search's own scores at each Z it visits (its configured metric, not Brenner; P98 - P2 behind it when the search measured it). The curve stays for 8 s after the search ends, then the trace is cleared again and goes back to live frames, because the two metrics are on different scales. |
| — AF Tic Marks | Markers | Vertical tick marks on the right edge of each bar marking recent autofocus or Mark Z positions. Newest tics are fully opaque; older ones fade. The ring buffer holds the three most recent marks. |
| — Mark Z Button | Button | Record the current polled Z position as a new tic on both bars. Stays enabled when Live View is off. Useful for tracking Z positions during manual focus tuning. |
| — Max Z Focus Button | Button | Move Z to the position of the highest focus-metric sample in the current trace. Grayed out when no trace samples are present or when stage movement is disabled. Useful for quickly returning to the best-focus Z after exploring other positions. |
| — Z Step Control | TextField | Step size in micrometers used by every mousewheel scroll-as-focus-knob target: the Z position field, the Move Z button, the step field itself, and now the coarse and fine bars. |
| — Go to Z / Move Z | TextField + Button | Under the step field. Type an absolute Z (um) and press Enter or **Move Z** to move there. Scrolling over either one steps Z by the step size. |
| Polarizer Controls | Spinner | Rotation angle control (PPM modality only) |
| **Calibrate Directions...** | Button | Opens an interactive dialog that jogs the stage in +X and +Y, asks which way the tissue in the image appeared to move across the screen (the opposite of the view's pan), and solves for the camera orientation (optical flip/rotation) under your current stage polarity setting. Apply writes it to the microscope config for the camera in use (`hardware.camera_orientation.<detector ID>`), so each camera of a two-camera microscope keeps its own; see [PREFERENCES.md](../PREFERENCES.md#camera-orientation-in-the-microscope-config-not-a-preference). Non-blocking: saves your original position and restores it when closing. The same calibration dialog is available in the Setup Wizard as an optional step. Note: stage polarity is treated as a hardware-wiring fact and is not changed by this tool — use the MicroManager-script procedure in [PREFERENCES.md](../PREFERENCES.md#stage-polarity-in-the-microscope-config-not-a-preference) to verify polarity if needed. See that same section for the coordinate frame details. |

**Move to Position:**

| Option | Type | Description |
|--------|------|-------------|
| X / Y / R Fields | TextField | Enter absolute coordinates (um) or rotation angle to move to. Z has its own field in the Z Focus section. |
| Move Buttons | Button | Move the stage to the entered coordinate for that axis |
| Go to Centroid | Button | Move the stage to the centroid of the current QuPath annotation. Enabled when (1) the open image has alignment data (sub-image offset metadata, bounding-box stage bounds, or derived alignment) AND (2) a PathObject with a non-null ROI is selected. If no selection exists or the selection has no ROI, the button is grayed out. The status text indicates which alignment type is available. |

### Stage Control - Saved Points Tab

![Live Viewer saved points](../images/Docs_LiveViewer_SavedPoints.png)

| Option | Type | Description |
|--------|------|-------------|
| Save Current Position | Button | Save current XYZ position with a custom name |
| Saved Points List | Table | Named positions with Go To and Delete actions |

Saved points are stored in JSON preferences and persist across sessions.

### Stage Control - Camera Tab

![Live Viewer camera tab](../images/Docs_LiveViewer_Camera.png)

Shows the current hardware and provides modality-dependent camera controls.

**The first Live click applies the Camera tab.** Opening the Live Viewer only fills the Modality and Profile dropdowns; it does not send anything to the hardware. So the first time you turn Live on after opening the window, the tab's profile is applied with `APPLYPR` (the profile the Profile dropdown shows, which is the one the current objective resolves to unless you have picked another), and the tab is rebuilt so its saved exposure and lamp intensity are sent again. A modality with no acquisition profile (PPM keeps its settings under `imaging_profiles` instead) gets the rebuild only, which re-sends the saved lamp intensity and, where the tab has an exposure field, the saved exposure. The first frames therefore show the tab's settings, not whatever Micro-Manager loaded with. This happens once per opening of the window, and not while an acquisition is running. The status line reads "Profile applied: [profile]".

| Option | Type | Description |
|--------|------|-------------|
| Detector / Objective | Label | Read-only display of the current detector and objective (auto-detected from MicroManager pixel size) |
| Modality | Dropdown | Select the imaging modality (PPM, Brightfield, Fluorescence, etc.). Changing the dropdown sends `APPLYPR` to actually drive the hardware -- the cube turret moves, the light path switches, the previous source is turned off, and the new modality's source becomes active. (Previously the dropdown was UI-only and the lamp stayed on the previous modality, so any tuning values you typed were calibrated against unfiltered light.) The profile applied is the modality's profile for the **mounted** objective, identified from Micro-Manager's pixel size (or, if that matches no configured objective, the last objective selected), with the same rule acquisition uses; only when the modality has no profile for that objective is its first profile used, and the log says so (`no '<modality>' profile for objective ...`). A status label below the dropdown shows progress: "Switching to..." during the switch, "Switched to [profile]" on success, or "Switch failed: [error]" on failure. **Modality changes sync across all open dialogs** (Acquisition Wizard, Background Collection, Sample Setup, etc.), so selecting a modality here updates the other dialogs' selectors automatically. **After switching**, if both profiles have calibrated parfocality offsets for the current objective, the stage automatically shifts Z by the calibrated delta to maintain focus. If offsets are missing or the two profiles belong to different objectives, no Z shift is applied (you may need to refocus manually). See [Parfocality Calibration](parfocality-calibration.md) to calibrate offsets per profile. |
| Full Camera Control | Button | Opens the full [Camera Control](camera-control.md) dialog for detailed exposure / gain / binning / illumination adjustments |

**PPM modality content:**

| Option | Type | Description |
|--------|------|-------------|
| WB Angle Presets | Buttons | One button per calibrated angle (e.g., "Uncrossed (90 deg)"). Clicking applies the per-channel exposures, gains, and rotates the polarizer. Exposure and gain details shown below each button. The values come from the active [background profile](background-profiles.md)'s per-angle white balance when it has one, otherwise from the scope-wide calibration, whatever WB mode the last acquisition used. The buttons are rebuilt when the active profile changes. |
| Simple WB Preset | Button | Applies the Simple WB base exposures and gains at the uncrossed angle (blue text, shown only if Simple WB has been calibrated). Read from the active background profile's simple white balance when it has one, otherwise scope-wide. |

**Brightfield modality content:**

| Option | Type | Description |
|--------|------|-------------|
| Profile | Dropdown | Pick the acquisition profile (e.g. `Brightfield_10x`). The dropdown defaults to the profile matching the current objective (e.g., `Brightfield_20x` when the 20x objective is active), using the same resolution as acquisition workflows. Selection applies immediately, running `APPLYPR` to switch the light path, then rebuilds the panel so the displayed exposure/illumination fields re-pull from saved prefs and re-push to hardware. (No separate Apply button -- changing the dropdown is the apply.) A manual selection is retained across rebuilds (e.g., when switching modalities). After each apply the profile is checked against the objective and camera Micro-Manager reports: a profile named for another objective (`Brightfield_10x` with the 20x mounted), one whose `objective` or `detector` field names other hardware, or a `_60x` profile on an objective that has its own (`Brightfield_water_60x`) turns the status line orange with "Applied, but: ..." and the reason, and logs it as a warning. The profile is still applied. |
| Exposure (ms) | Text field | Sets the camera exposure. Commits on **Enter or focus-loss** (no Set button) and persists as the Camera default the next Bounded Acquisition inherits. |
| Lamp / Intensity | Slider + Text field + ON/OFF | Sets the live lamp power. The slider sends on release; the text field commits on **Enter or focus-loss** (no Set button). The tuned value is persisted per modality and restored on the next session. |
| Brightfield WB | Button | Applies the single white balance preset (no rotation). |
| Save to Profile | Button | A caption under the button states what it does in one line ("makes these the system default"), since the distinction from a preset is not obvious. Writes the live lamp intensity to `acquisition_profiles.<profile>.illumination_intensity` in the microscope YAML and persists the live exposure as the Camera default. A confirmation dialog shows **all** the values being saved (intensity + exposure) before writing. Background Collection and tiled Acquisition pull the lamp intensity from the YAML profile, so save here to make a Camera-tab tune-up drive BG and acquisition. Brightfield has no profile-level exposure field -- exposure is carried as the persisted Camera default, not under `acquisition_profiles`. After any successful save, **Collect background now...** appears beside the button and stays until you use it; it opens Background Collection on this modality. |

**LC-PolScope modality content:**

The five states share one exposure and one lamp, so this tab has one exposure field for all of them rather than per-state controls. Details and the rules behind them are in [CHANNELS.md](../CHANNELS.md) (LC-PolScope section).

| Option | Type | Description |
|--------|------|-------------|
| Profile | Dropdown | Pick the LC-PolScope acquisition profile, as for Brightfield. |
| Exposure, all states (ms) | Text field | The one exposure for all five states. Commits on **Enter or focus-loss** and applies it live to the camera. It starts from the longest exposure configured for the states. A warning appears if the configured states disagree. |
| View state | Radio buttons | Show any one state live at the shared exposure. Focus and judge brightness on a swing state; State0 (ext.) is near black by design. |
| Target, % of full scale | Text field | Where the brightest swing state's 99.9th percentile should land when suggesting an exposure. Default 75; must be under 100. |
| Measure all states | Button | Applies each state at the current exposure, snaps it, and shows a table of mean, 99.9th percentile and percent of full scale per state, with a verdict. Clipped states are flagged. Live mode is paused during the measurement (up to 60 s). |
| Use suggested | Button | Enabled after a measurement that yields a suggestion. Puts the suggested exposure in the field and applies it live. Measure again to check. |
| Save to Profile | Button | Writes the exposure to every state under `modalities.<name>.channels`, for every objective, after a confirmation. Backgrounds collected at another exposure are flagged at acquisition, so collect again afterwards. After a save that changed anything, **Collect background now...** appears beside the button and stays until you use it; it opens Background Collection on this modality. |

**Fluorescence / widefield IF modality content (per-channel preview):**

When a fluorescence-style modality has a channel library declared in YAML (`modalities.<name>.channels`), the panel renders one row per channel:

| Option | Type | Description |
|--------|------|-------------|
| Profile | Dropdown | Pick the acquisition profile (e.g. `Fluorescence_10x`) whose channel library to use. Selection applies immediately, running `APPLYPR` to switch the cube + epi shutter + light source, then rebuilds the panel: the displayed exposure/illumination fields re-pull from saved prefs and re-push them to hardware so the numbers you see match what the camera is actually using. (Without that step `APPLYPR` would reset hardware to the YAML defaults while the UI still showed your previous tunings, leading to a dim image and stale displayed values until you nudged a slider.) The dropdown selection itself is preserved across rebuilds. |
| (None -- deactivate all) | Radio | Selecting this sends `APPLYCH` with an empty channel id, which calls `_disable_all_modality_illuminations` to turn off every source declared in the modality. Default-selected on dialog open. |
| Radio state vs. hardware | -- | The radios **and the status line above the channel grid** follow the instrument, not your last click. Anything that changes the light path elsewhere -- an acquisition, or a channel/focus test in the acquisition dialog -- updates them. After an acquisition the selection returns to **(None)** with "Light path changed elsewhere -- pick a channel to resume preview", because the run ends on its own last channel and the server switches channel illumination off during teardown (so a fluorescent sample is not left bleaching under a channel nobody is viewing). Selecting a radio programmatically does not touch hardware. The status line is rewritten on every state change, so a green "Applied: DAPI" cannot outlive the state it described. |
| Per-channel rows | Radio + Spinner + Spinner | One row per channel. Labels show the excitation wavelength first to match MicroManager's LED naming (e.g., "385 nm (DAPI)", "475 nm (FITC)"), since biologists key off the wavelength rather than the dye id. The wavelength is parsed from the channel's YAML `display_name`; channels without a wavelength (e.g. the Brightfield entry of a `bf_if` library) fall back to the bare id. The radio button drives hardware via `APPLYCH`: the cube/shutter presets run, the per-channel light source switches, the per-channel intensity property is written, and the per-channel exposure is applied -- all on the server in `apply_channel_hardware_state`, the same helper the acquisition workflow uses. The exposure spinner round-trips to the live camera; the intensity spinner persists to PersistentPreferences for the next acquisition (independent live tuning of the channel's intensity property requires SETILLMD on the channel's intensity device, scheduled if friction surfaces). |
| Intensity spinner range | -- | When the microscope is connected, the spinner is limited to the range Micro-Manager reports for that channel's `intensity_property` (GETPROPL), so a 0-100 LED will not accept 105. A value already outside the reported range is clamped and the status line says so. Offline, or for a property with no numeric limits, the spinner keeps its default wide range. |
| Channel Preset Bar | ComboBox + Save / Delete | Named presets capturing per-channel exposure and intensity spinner state. **Save** snapshots every channel's current spinner values and marks the currently-active preview channel as "selected" in the preset. **Selecting** a preset in the dropdown restores those spinner values across all channels and, if exactly one channel was selected, fires its radio (APPLYCH switches the cube/light path to it). **Delete** removes the preset. Presets are shared with the [Bounded Acquisition](bounded-acquisition.md) dialog's Fluorescence panel, so saving here makes the preset available there and vice versa; the dropdown re-reads the list when opened, so a preset saved in the other dialog appears without reopening this tab. The dropdown starts empty each session -- a preset name is shown only once you apply one, because the spinners themselves are seeded from hardware and profile values, not from a preset. |
| Save / Load Preset | Buttons | (Legacy, and **not shown for modalities with a channel library** -- those use the Channel Preset Bar above. It stores a single unified exposure plus gains, which cannot describe a multi-channel tab, and the gain read fails outright on a camera without gain.) Save: stores `profile\|exp\|gain\|illum` keyed by modality + objective + detector; on a camera that reports no gain the gain field is left empty and only exposure + illumination are restored. Load: runs `APPLYPR` for the saved profile *before* writing `SETCAM` and `SETILLM`, so the right cube + light path are in place when the preset's illumination power lands. |

**Other modalities:** Show a placeholder message indicating presets are not yet configured.

When a preset or channel is applied, the live feed pauses briefly while the camera settings update, then resumes automatically (`withLiveModeHandling`).

### Noise Stats Panel

| Option | Type | Description |
|--------|------|-------------|
| Measure | Button | Capture multiple frames for temporal noise analysis |

Displays a per-channel (R/G/B) grid showing Mean, StdDev, and SNR values.

### RGB Readouts

Displays current R, G, B mean intensity values from the live feed. Useful for calibration diagnostics and verifying white balance.

## Workflow

1. Open Live Viewer from the menu
2. Verify the camera feed is displaying (confirms microscope communication)
3. Use stage controls to navigate to the area of interest
4. Use the Camera tab to apply WB presets for the desired polarizer angle
5. Check histogram and saturation indicators for proper exposure
6. Use noise stats to verify camera performance
7. Save important positions using the Saved Points tab

## Output

The Live Viewer does not produce persistent output files. It provides real-time visual feedback for:

- Camera feed verification
- Stage positioning
- Histogram-based exposure assessment
- Noise characterization measurements
- Saved stage positions (persisted in preferences)

## Tips & Troubleshooting

- **No image displayed**: Verify server connection and that Micro-Manager has initialized the camera
- **Image is black**: Check illumination source, lamp power, and exposure settings
- **Image is saturated**: Reduce exposure time or lamp intensity; check the per-channel saturation indicators
- **Stage does not move**: Check hardware initialization in Micro-Manager, and look for the red [hardware status line](#hardware-status-line) above the status bar
- The dialog is a singleton -- opening it again brings the existing window to front
- Live streaming pauses automatically during acquisition, camera operations, and WB preset application, then resumes afterward
- During an acquisition the stage controls (Z and XY) are locked, so a stray click cannot move the stage off the tile being acquired. The exception is a manual-focus pause, when the server is waiting for you to focus by hand: then Z and XY are both unlocked, and the server returns the stage to the tile afterwards and finds Z for it. See [Autofocus](../AUTOFOCUS.md#manual-focus-fallback)
- If frames stop arriving, the viewer will automatically attempt to restart the camera up to twice before turning off
- Stage control settings (step size, sample movement mode) are persisted between sessions

## See Also

- [Camera Control](camera-control.md) - View and test camera exposure and gain settings
- [Communication Settings](server-connection.md) - Configure the microscope server connection
- [Stage Map](stage-map.md) - Visual reference for stage insert layout
- [Bounded Acquisition](bounded-acquisition.md) - Acquire after verifying position in Live Viewer
- [Microscope Alignment](microscope-alignment.md) - Use Live Viewer to navigate during alignment
