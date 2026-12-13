# Z-Stack / Time-Lapse

> Menu: Extensions > QP Scope > Utilities > Z-Stack / Time-Lapse...
> [Back to README](../../README.md) | [All Tools](../UTILITIES.md)

![Z-Stack / Time-Lapse dialog](../images/Docs_ZStackTimelapse.png)

## Purpose

Acquire single-tile Z-stacks or time-lapse sequences at the current stage position. These are basic acquisition modes for capturing 3D depth information or temporal dynamics without the complexity of multi-tile stitching.

## Prerequisites

- Connected to the microscope server
- Stage positioned at the area of interest (use the Live Viewer to navigate)
- For Z-stacks: focus set to the approximate center of the desired Z range
- Microscope YAML configuration file with `acquisition_profiles` entries

## Setup Section

At the top of the dialog, a **Setup** panel configures the microscope hardware state before acquisition:

| Control | Description |
|---------|-------------|
| **Modality** | Select the imaging modality (e.g., Brightfield, PPM, Widefield IF) based on your microscope configuration. **Modality changes sync across all open dialogs** (Acquisition Wizard, Live Viewer Camera tab, Background Collection, Sample Setup, etc.), so selecting a modality here updates all other open dialogs' selectors automatically and drives the hardware via APPLYPR (filter cube, lamp, condenser, etc.). |
| **Profile** | Select the acquisition profile, which sets objective, detector, illumination, exposure, and filters for the selected modality |
| **Channel** (when applicable) | If the modality supports multiple channels, select which channel to acquire. Channel row is hidden for single-channel modalities |

**Important:** Before clicking **Start Z-Stack** or **Start Time-Lapse**, you must select a modality and profile. If channels are shown, you must also select a channel. The system will apply these settings to the microscope hardware via `APPLYPR` and `APPLYCH` commands, ensuring consistent exposure and illumination.

**Error state:** If required controls are not set, the status label will display "Pick a modality, profile, and channel (if shown) in Setup first." Configure the Setup row and try again.

**Flat-field correction:** the dialog uses the flat-field correction last chosen in an acquisition dialog. When that is a **BaSiC profile** on a monochrome detector, a line under Setup names the profile's coverage (for example "BaSiC profile covers every image"), and the Z-stack or time-lapse is corrected per plane with it. It needs a profile covering every image: a profile split into one subfolder per channel is not applied here, and the line under Setup says so. See [Background Profiles](background-profiles.md#basic-profiles-when-there-is-no-background-image). When the profile records a different objective or detector from the session's, the line says so.

**Hardware sent to the server:** the run sends the mounted objective (from MicroManager's pixel size) and the active detector, so the saved images carry the real pixel size. **White balance:** on a JAI camera with a modality that uses white balance (PPM), the run applies the **Per-angle** calibration when Per-angle is the mode last chosen in an acquisition dialog, or PPM's default when none is saved: the active background profile's calibration when it has one, else the scope-wide one. Z-stack and time-lapse apply only Per-angle white balance, so when the last chosen mode is Simple or Camera AWB, or on any other camera, the run uses no white balance calibration and the camera keeps the settings it has; the log says so.

## Z-Stack

Acquires images at multiple Z positions centered on the current focus, using the modality and profile selected in the Setup section.

| Parameter | Description | Default |
|-----------|-------------|---------|
| Total range (um) | Full Z range to sweep (centered on current Z). At most the stage's Z travel, `stage.limits.z_um.high` minus `low` in the microscope configuration | 20 |
| Step size (um) | Distance between Z planes | 1.0 |
| Output folder | Directory for saved images | `<project>/zstack/` |

The info label shows the computed Z range and number of planes. For example, 20 um range with 1 um step = 21 planes centered on current Z.

**Note:** This dialog acquires a single channel per run -- the one picked in Setup. For widefield IF, run the dialog once per channel; for brightfield / PPM, the Channel control is hidden and the profile's settings drive the capture.

### Output

Individual TIFF files named `z0000_Z<position>.tif` with metadata including Z position and plane index.

## Time-Lapse

Acquires images at the current position at regular intervals, using the modality and profile selected in the Setup section.

| Parameter | Description | Default |
|-----------|-------------|---------|
| Timepoints | Number of acquisitions | 10 |
| Interval (sec) | Seconds between time points (0 = as fast as possible) | 5.0 |
| Output folder | Directory for saved images | `<project>/timelapse/` |

The info label shows total acquisition duration.

**Note:** This dialog acquires a single channel per run -- the one picked in Setup. For widefield IF, run the dialog once per channel; for brightfield / PPM, the Channel control is hidden and the profile's settings drive the capture.

### Pre-flight Interval Check

Before acquisition starts, a validation step checks whether the configured per-timepoint interval can accommodate a single timepoint's acquisition. If the interval is shorter than the estimated duration, a blocking dialog appears with two options:

| Button | Action |
|--------|--------|
| **Adjust settings** | Cancel and return to the dialog to modify interval, planes, timepoints, or modality |
| **Proceed anyway** | Acquire despite the warning (choice is remembered for this session) |

**When this triggers:**

The estimate is conservative and intended to catch order-of-magnitude misconfigurations:
- **Brightfield (single-plane, single-angle):** ~0.5 sec per timepoint
- **PPM (single-plane, multi-angle):** ~1.2 sec per timepoint
- **Z-stack (multiple planes):** (planes) × (angles × 0.25 sec/frame + 0.2 sec/plane overhead)

For example, a 21-plane PPM Z-stack with 4 angles requires ~25 seconds per timepoint, so an interval of 10 seconds would trigger the warning.

**Region acquisitions (Bounded and Existing Image).** The acquisition dialogs run the same kind of check when you press the start button, using the dialog's own time estimate for one timepoint (every tile of the region, at the per-image time measured on earlier runs). If one timepoint takes longer than the interval, a warning gives both times and the run's total, and offers **Change settings** or **Start anyway**. A typical cause is a time-lapse left on from an earlier run; the **Time-Lapse Options** item in the dialog's section list says **On** whenever it is on. In a multi-slide batch the check runs in the set-up dialog, before any slide is acquired.

**What happens if you proceed:**

The time-lapse will run, but each timepoint will overlap the next—the system cannot keep pace with the interval and will log a warning on the server. After acquisition completes, a post-acquisition dialog shows details of how far behind the run fell.

### Output

Individual TIFF files named `t00000_T<elapsed>s.tif` with metadata including timepoint index and elapsed time.

## Modality Support

Both Z-stack and time-lapse support every modality configured in the microscope YAML. The Setup section's **Modality** dropdown lists all modalities that have acquisition profiles defined. Selecting a modality populates the **Profile** dropdown with compatible profiles for that modality.

When you start acquisition, the selected profile's objective, detector, and illumination settings are applied to the microscope hardware before image capture.

Behavior depends on the selected modality:

- **PPM / multi-angle:** all configured rotation angles are acquired at each Z plane or time point. Files suffixed with the angle: `z0000_Z10.0_angle90.tif`. Channel control is hidden for this modality.
- **Brightfield (single-angle, single-channel):** standard Z-stack per Z plane. Channel control is hidden for this modality.
- **Widefield IF / fluorescence (multi-channel):** the **Channel** dropdown appears in Setup. Pick one channel per run; the dialog applies that channel's profile (filter wheel, exposure, intensity, illumination) before snapping. To capture multiple channels, run the dialog once per channel. The multi-channel loop-order toggle described below applies to the **Bounded** and **Existing Image** acquisition dialogs, not to this single-tile dialog.

### Loop-order toggle (added 2026-05-14)

Both the **Bounded Acquisition** and **Existing Image Acquisition** dialogs grow a "Loop order:" row inside the Z-stack section when:

- Z-stack is enabled, AND
- the active modality is widefield (channel-based) and 2+ channels are selected, OR the active modality is PPM (the toggle always applies if z-stack is on -- angle count comes from the config).

The toggle is hidden for modalities that don't participate (brightfield, LSM single-channel, etc.).

| Modality | Default | Alternative | Trade-off |
|---|---|---|---|
| Widefield IF | **Z per channel** (channel-outer / z-inner). One channel sweeps the full z-stack, then switch channels. | **Channels per Z** (z-outer / channel-inner). Every channel re-images at each z plane. | Default: fewer filter-cube switches, fast for fixed slides. Alternative: slower (channels x z_planes switches per tile), but tightly z-registered for live samples or drifting workflows. |
| PPM | **Angle per Z** (z-outer / angle-inner). Each angle re-images at every z plane. | **Z per angle** (angle-outer / z-inner). Each angle sweeps the full z-stack before rotation. | Default: the historical PPM ordering. Alternative: fewer rotation-stage moves per tile (angles instead of angles x z_planes) -- faster when z-stacking thicker tissue slides on a 40x objective. |

The choice persists per-modality-family via PersistentPreferences (`qpscAcqLoopOrder.widefield` / `qpscAcqLoopOrder.ppm`). The wire format adds one optional `--inner-axis {z|channel|angle}` flag on the `acquire_` command (see `documentation/developer/SOCKET_PROTOCOL.md`); the flag is omitted when the user keeps the default, so callers that don't care produce byte-identical command lines.

Future extension: when time-lapse / multi-position support adds a third axis, `--inner-axis` either grows new values (`time`) or pairs with a `--axis-order` flag for full N-axis nesting -- the named-axis vocabulary is intentionally additive.

## Per-Tile Z-Stacks (Multi-Tile Acquisition)

The main QPSC acquisition workflow supports Z-stacks at every tile position. This is essential for SHG and multiphoton imaging where tissue extends through multiple focal planes, and for thick-section fluorescence where the signal is distributed across Z.

When Z-stack parameters are included in an acquisition command (`--z-stack --z-start --z-end --z-step`), the system:

1. Performs autofocus at each tile position to find the optimal Z (or skips when `--af-disabled`). Z-stacks skip autofocus by default ("Autofocus off for Z-stacks" in the acquisition dialog's Z-Stack Options); clear that box to autofocus as configured.
2. Acquires multiple Z-planes centered on the autofocus result, or on the Z set in the dialog (center or top and bottom) when autofocus is off -- per channel for IF, per angle for PPM, single-pass for BF. See [Existing Image Acquisition](existing-image-acquisition.md) for the Z-Stack Options controls.
3. Computes a projection (e.g., max intensity) to produce a single 2D tile (per channel / angle when applicable).
4. Saves the projected tile for stitching (same pipeline as 2D acquisition).

### Projection Types

| Projection | Flag | Description | Use case |
|-----------|------|-------------|----------|
| **Max intensity** | `--z-projection max` | Brightest value at each pixel across Z | SHG, fluorescence (default) |
| **Min intensity** | `--z-projection min` | Darkest value at each pixel across Z | Absorption / transmitted light |
| **Sum** | `--z-projection sum` | Total signal across Z (overflow-safe) | Thick-section fluorescence |
| **Mean** | `--z-projection mean` | Average across Z (noise reduction) | General denoising |
| **Std deviation** | `--z-projection std` | Variability across Z | Highlighting Z-localized structures |
| **Extended Depth of Field** | `--z-projection edf` | Each pixel is taken from the Z-plane where that pixel is sharpest. A focus-aware fusion that preserves fine detail across the entire field when the sample spans more Z than the microscope's depth of field. | Brightfield, tilted samples, thick or uneven tissue |
| **None** | `--z-projection none` | *Preserve every Z-plane* — produces a multi-dimensional mosaic instead of projecting to 2D | 3D imaging, volumetric analysis, preserving depth information |

#### Choosing between Max and Extended Depth of Field

**Max is wrong for brightfield.** It selects the brightest pixel across Z, and in transmitted light the brightest pixels are the empty background and the *most defocused* tissue — so it preferentially discards the in-focus signal. Use EDF for any transmitted-light modality. Max remains correct for fluorescence and SHG, where the wanted signal genuinely is the brightest.

**EDF addresses something autofocus cannot.** Autofocus picks a single Z for an entire field. When one field spans more than a depth of field — a tilted sample or stage, thick or uneven tissue — part of that field is defocused whichever Z is chosen, and running autofocus more often does not change that. EDF acquires a few planes and takes each pixel from the one where it is sharpest.

A worked case (OWS3, 2026-08-05): a 0.5 NA air 10x objective gives a 1337 µm field with roughly 3 µm depth of field. Every tile came out blurred at the left edge and sharp at the right — about 0.13° of tilt. The acquisition was running a 15-step autofocus sweep on *every* tile and could not fix it; three Z-planes plus EDF costs less than that sweep and does.

If the tilt is mechanical, correcting it is still the better fix — EDF is mitigation. The per-pixel focal surface (`focus_height_map` in `microscope_imageprocessing.zstack`) shows the tilt's magnitude and direction, which helps diagnose it: a smooth ramp means tilt, a flat map means the field is genuinely within one depth of field, and a noisy map means there is too little contrast for the measurement to mean anything.

### Output Layout

Per-tile output structure depends on the modality and projection choice:

**Projected output (Max, Min, Sum, Mean, Std — default):**

Each Z-stack is reduced to a single 2D tile, yielding a standard 2D mosaic:

| Modality | Output path |
|---|---|
| Brightfield (single-shot) | `<output>/<tile>.tif` |
| PPM (multi-angle) | `<output>/<angle>/<tile>.tif` |
| Widefield IF (channels) | `<output>/<channel>/<tile>.tif` |

**Non-projected output (projection = "None"):**

Every Z-plane is preserved as a separate file, yielding a multi-dimensional mosaic:

| Modality | Output path |
|---|---|
| Single timepoint | `<output>/z{zz}/<tile>.tif` |
| Multi-timepoint | `<output>/t{tt}/z{zz}/<tile>.tif` |

For PPM and channel-based modalities the angle/channel layer appears between the output root and z/t:
- PPM: `<output>/<angle>/[t{tt}/]z{zz}/<tile>.tif`
- Widefield IF: `<output>/<channel>/[t{tt}/]z{zz}/<tile>.tif`

The stitcher (`qupath-extension-tiles-to-pyramid`) automatically detects the multi-plane layout and assembles a 5D mosaic (x, y, z, channel/angle, t).

### Raw Z-Plane Storage

**For projected acquisitions** (Max, Min, Sum, Mean, Std), you can optionally save individual Z-planes alongside the projected tiles by enabling `--save-raw` in advanced options. Planes land in `z000/`, `z001/`, etc. subdirectories under the appropriate per-angle / per-channel / output directory (see Output Layout section above).

**For non-projected acquisitions** (projection = "None"), all Z-planes are automatically preserved in the directory structure shown above — no `--save-raw` flag is needed or applicable.

## Future Expansion

- Per-tile time-lapse (conditional): trigger time-lapse at specific positions based on image content
- Combined multi-tile Z-stack + time-lapse

## See Also

- [Live Viewer](live-viewer.md) -- Navigate to the position of interest
- [Camera Control](camera-control.md) -- Adjust exposure and gain before acquisition
