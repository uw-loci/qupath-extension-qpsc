# Acquisition Wizard
> Menu: Extensions > QP Scope > Acquisition Wizard...
> [Back to README](../../README.md) | [All Tools](../UTILITIES.md)

## Purpose

The Acquisition Wizard is a checklist-style dashboard that guides users through
the full setup-to-acquisition pipeline. It provides a single persistent window
where you can verify hardware configuration, check calibration status, run
prerequisite steps, and launch acquisition workflows.

Use this tool when you want a guided, step-by-step approach to setting up and
starting a microscope acquisition. It is especially helpful for new users or
when switching between hardware configurations.

![Acquisition Wizard dashboard](../images/Docs_AcquisitionWizard.png)

## Prerequisites

- A valid microscope configuration YAML file must be set in QP Scope preferences.
- The microscope control server (microscope_command_server) must be running on
  the microscope computer for the "Connect" step to succeed.

## Wizard Layout

The wizard's header is a band in the current modality's color, with the modality's icon and its name beside the title, so you can see at a glance which modality the wizard is set up for; it changes when the modality changes. (The colors are set in **Preferences > QuPath SCope > Modality colors...**; the name is always shown as well, so the color is never the only cue.) Below the header are two panels, Hardware Configuration and Checklist (with the autofocus status at its foot), then the Start Acquisition buttons.

### 1. Hardware Configuration

Dropdown selectors for the current hardware setup:

| Selector | Description |
|----------|-------------|
| Modality | The imaging modality (e.g., "ppm" for polarized light microscopy). Populated from the YAML config. **Modality changes sync across all open dialogs** (Live Viewer Camera tab, Background Collection, Sample Setup, etc.), so selecting a modality here updates all other open dialogs' selectors automatically and drives the hardware via APPLYPR (filter cube, lamp, condenser, etc.). |
| Objective | The objective lens to use (e.g., "20x"). Filtered by the selected modality. The initial selection auto-detects the currently mounted optics by querying Micro-Manager's reported pixel size and matching it against the active config (via the shared `ObjectiveSelector` component). Falls back to the last-used objective preference, then the first entry in the list. Catches operators who swap objectives between sessions without going through the wizard. **Objective changes sync across all open dialogs** (Live Viewer Camera Control, Background Collection, Existing-Image Acquisition, etc.), so selecting a new objective here updates all other open dialogs' selectors automatically. |
| Detector | The camera/detector to use. Filtered by the selected modality and objective. |
| Background profile | The [background profile](background-profiles.md) for the sample setup on the stage now (carrier, slide source, medium). Shows the QuPath-wide active profile and sets it for every acquisition dialog; (none) runs without background correction. |
| Flat-field correction | Monochrome detectors only. **None**, **Background images**, or, for laser-scanning and widefield modalities (not BF+IF), **BaSiC profile**, with its profile folder. Use one or the other, not both; see [Background Profiles](background-profiles.md#basic-profiles-when-there-is-no-background-image). |

Changing any selector automatically refreshes the calibration status indicators
for white balance and background correction.

### 2. Checklist

Four prerequisite steps, each with a status indicator, description, and action button:

| Step | Status | Action Button | Description |
|------|-----------|---------------|-------------|
| Server Connection | Green/Red | Connect | Connects to the microscope control server. Required before any acquisition. |
| White Balance | Green/Orange (per mode) | Calibrate... | Launches the white balance calibration workflow. On a JAI camera each calibratable WB mode gets **its own status line**: Green when that mode is calibrated, Orange when it is not. Camera AWB is not listed — the camera does it itself and there is nothing on our side to check. Gray on a non-JAI camera, where white balance is configured through MicroManager instead. This row reports only whether each mode is **calibrated**; whether its *backgrounds* are still valid is the Background Correction row below. |
| Background Correction | Green/Orange (per mode) | Collect... | Launches the background/flat-field image collection workflow. On a JAI camera each white-balance mode that needs backgrounds gets **its own status line**: Green when that mode's backgrounds are valid, Orange when they are stale (collected before the last WB calibration, by the set's `collected_at` time) or absent. Backgrounds are checked in the active background profile. So per-angle can read green while simple reads orange — which is the point: it tells you the mode you are about to acquire with is fine. A monochrome camera or a per-channel fluorescence profile shows a single status instead, since neither splits by WB mode. |
| Microscope Alignment | Green/Orange/Red | Align... | Launches the microscope alignment workflow. Checks for a saved alignment transform and reports how many days ago the newest one for the active microscope was made (a transform saved for another microscope, such as the other camera's configuration, does not count); amber from 14 days. Required for the Existing Image workflow. |

**Status lines.** Each status is a line under the step's description: an icon, then the status in words, colored to match. The icon's shape tells the state on its own, so it reads without the colors:
- **Check mark, green** -- Step is satisfied and ready.
- **Exclamation mark, orange** -- Step has a result but it may be stale or incomplete (warning).
- **Cross, red** -- Step has not been completed or is missing.
- **Dash, gray** -- Step is not applicable for the current hardware configuration (the action button is then unavailable).

### 3. Autofocus Override

A small row below the checklist for ad-hoc autofocus control before starting an acquisition:

| Control | Behavior |
|---------|---------|
| **Disable Autofocus** (checkbox) | Skips all autofocus during the next acquisition. Bound to the `Disable All Autofocus` preference, so the choice persists across sessions. Use only when the sample is known to be flat and pre-focused; focus drift will NOT be corrected. The checkbox changes style when active so the warning is visible at a glance. |
| **Validate AF** (button) | Runs a two-phase test against the currently-focused position: (1) sweep autofocus from your focused position, (2) defocus 80% and run full autofocus recovery. Reports pass/fail per phase. Workflow: navigate to tissue in Live Viewer, manually focus, then click Validate AF. A blinking warning ("Do not interact with the microscope stage position") appears during the test, with a **Cancel** button beside **Testing...**. Cancel stops the test at its next Z step, Z goes back to where the test started, and a notification confirms it. Cancel needs a microscope server from 2026-10-16 or later; an older server ignores it and the test runs to the end. To change AF settings (search range, step count, score metric), use [Autofocus Configuration Editor](autofocus-editor.md). |

### 4. Start Acquisition

Two large buttons to launch the main acquisition workflows. Each shows an icon of what it acquires: a dashed rectangle cut into tiles for Bounded Acquisition, and tissue with an annotation drawn on it for Existing Image Acquisition. Hover over a button for its description.

| Button | Requirements | Description |
|--------|-------------|-------------|
| Bounded Acquisition | Server connection (green) | Define a rectangular acquisition region using stage coordinates. Does not require an open image. |
| Existing Image Acquisition | Server connection (green) + open image in QuPath | Acquire annotated regions from an already-open image. Also requires microscope alignment. |

**Warnings at launch.** Starting Existing Image Acquisition without a saved microscope alignment asks whether to proceed. White balance and backgrounds are not checked at launch: they depend on the white balance mode, which you choose in the next dialog. Once the mode is chosen, the acquisition checks that mode alone, its white balance calibration and its backgrounds, and asks before acquiring if it is not ready. A mode you are not using never triggers a warning. In an automatic multi-slide batch the problem is logged and the acquisition goes ahead.

## Workflow

1. Open the wizard from the menu.
2. Select the correct modality, objective, and detector from the dropdowns.
3. Work through the checklist from top to bottom:
   - Click "Connect" to establish a server connection.
   - Click "Calibrate..." to run white balance (if needed for your camera).
   - Click "Collect..." to acquire background correction images.
   - Click "Align..." to run microscope alignment (needed for Existing Image only).
4. Once prerequisites are satisfied, click one of the acquisition buttons.

## Behavior

- When the wizard opens, it **automatically opens the Live Viewer and Stage Map**
  if they are not already open. This ensures you have the camera feed and stage
  overview available during setup.
- The wizard is **non-modal** and **always-on-top**, so you can interact with
  QuPath and other dialogs while it remains visible.
- When the wizard **loses focus** (you click elsewhere), it automatically
  **collapses** to a small floating pill in the modality's color: "Wizard", the
  modality's name, and four status icons, one per checklist step (each shows the
  step's most urgent status). Click the pill or bring it back into focus to expand.
- When the wizard **regains focus**, it automatically **refreshes all statuses**
  and expands.
- The pill and the wizard header are both **draggable** -- drag them anywhere
  on screen.
- Click "Refresh All" in the bottom bar to manually refresh all status checks.
- The wizard opens near the **top-right** of the QuPath window by default.

## Tips & Troubleshooting

- **"Not connected" after clicking Connect**: Verify the microscope control
  server is running and the host/port are configured correctly in preferences.
- **White Balance shows "Not Applicable"**: This is normal for non-JAI cameras.
  White balance for standard cameras is managed through MicroManager's device
  property browser.
- **Alignment row is amber**: The newest saved alignment is 14 days old or more.
  Re-run the alignment workflow to refresh it, especially if the sample or
  stage has been moved.
- **Existing Image button is disabled**: Either the server is not connected, or
  no image is currently open in QuPath. Open an image first.
- **Collapsed pill icons are all gray dashes**: The wizard has not yet checked statuses.
  Click the pill to expand and trigger a refresh.

## See Also

- [White Balance Comparison Test](wb-comparison-test.md) -- Compare WB modes
- [PREFERENCES.md](../PREFERENCES.md) -- Microscope configuration file settings
