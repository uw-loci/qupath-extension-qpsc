# QPSC Extension Architecture

Developer reference for the `qupath-extension-qpsc` Java codebase. This document covers the package structure, key abstractions, and how the major subsystems connect.

## Package Overview

```mermaid
graph TB
    subgraph "Entry Point"
        SS[QpscExtension<br/>QuPathExtension]
        QC[QPScopeController<br/>Singleton, routes menu actions]
    end

    subgraph "controller/"
        BAW[BoundedAcquisitionWorkflow]
        EIW[ExistingImageWorkflowV2]
        MAW[MicroscopeAlignmentWorkflow]
        BCW[BackgroundCollectionWorkflow]
        WBW[WhiteBalanceWorkflow]
        STW[StackTimeLapseWorkflow]
    end

    subgraph "controller/workflow/"
        AM[AcquisitionManager]
        TH[TileHelper]
        SH[StitchingHelper]
        STR[SingleTileRefinement]
    end

    subgraph "service/"
        ACB[AcquisitionCommandBuilder]
        ARS[AngleResolutionService]
        MSC[MicroscopeSocketClient]
    end

    subgraph "modality/"
        MR[ModalityRegistry]
        MH[ModalityHandler<br/>interface]
        PPM[PPMModalityHandler]
        LSM[LaserScanningModalityHandler]
        BFM[BrightfieldModalityHandler]
        LCPS[LCPolScopeModalityHandler]
    end

    subgraph "config/, geometry/, acquisition/, utilities/"
        MCM[MicroscopeConfigManager]
        TF[TransformationFunctions]
        TU[TilingUtilities]
        IMM[ImageMetadataManager]
        IFH[ImageFlipHelper]
        ATM[AffineTransformManager]
    end

    subgraph "ui/"
        UAC[UnifiedAcquisitionController]
        LVW[LiveViewerWindow]
        DPD[DualProgressDialog]
        SMW[StageMapWindow]
    end

    SS --> QC
    QC --> BAW & EIW & MAW & BCW & WBW & STW
    BAW --> AM
    EIW --> AM
    AM --> ARS --> MR --> MH
    MH -.-> PPM & LSM & BFM & LCPS
    AM --> ACB --> MSC
    AM --> TH --> TU
    AM --> SH
    AM --> STR --> MSC
    AM --> DPD
    BAW --> UAC
    EIW --> UAC
    MCM --> ACB
    TF --> AM
    IMM --> AM & SH
```

## Package Details

### controller/ -- Workflow Orchestration

Each workflow is a self-contained class that orchestrates a complete user operation from dialog to completion. They follow a common pattern:

1. Show a dialog to collect parameters
2. Validate hardware state and configuration
3. Execute the operation (often async via `CompletableFuture`)
4. Report results and clean up

| Workflow | Purpose |
|----------|---------|
| `BoundedAcquisitionWorkflow` | Draw bounding box -> create project -> tile -> acquire -> stitch |
| `ExistingImageWorkflowV2` | Select annotations on existing image -> transform coords -> acquire -> stitch |
| `MicroscopeAlignmentWorkflow` | Calibrate QuPath-to-stage coordinate mapping |
| `BackgroundCollectionWorkflow` | Acquire flat-field correction images |
| `WhiteBalanceWorkflow` | Acquire white balance calibration coefficients |
| `StackTimeLapseWorkflow` | Z-stack or time-lapse at current position |

### controller/workflow/ -- Acquisition Pipeline Helpers

These are called by the workflow classes above during the acquisition phase:

```mermaid
sequenceDiagram
    participant W as Workflow
    participant AM as AcquisitionManager
    participant ARS as AngleResolutionService
    participant TH as TileHelper
    participant ACB as CommandBuilder
    participant MSC as SocketClient
    participant SH as StitchingHelper
    participant DPD as DualProgressDialog

    W->>AM: acquireAnnotations(annotations)
    loop For each annotation
        AM->>ARS: resolve(modality, objective, detector)
        ARS-->>AM: List of AngleExposure
        AM->>TH: createTiles(annotation, fov, overlap)
        TH-->>AM: TileConfiguration
        AM->>ACB: build socket command
        ACB-->>AM: command string
        AM->>MSC: startAcquisition(command)
        AM->>DPD: update progress
        MSC-->>AM: acquisition complete
        AM->>SH: stitch(tiles, metadata)
        SH-->>AM: stitched image entry
    end
```

**AcquisitionManager** is the central orchestrator. For each annotation it:
1. Resolves rotation angles via `AngleResolutionService`
2. Creates tile grid via `TileHelper` -> `TilingUtilities`
3. Builds the acquisition command via `AcquisitionCommandBuilder`
4. Consults the `CancelGate` (progress dialog, `stopActiveAcquisition()`, batch token) before the idle wait and again before the send
5. Sends to Python server via `MicroscopeSocketClient`
6. Monitors progress and updates `DualProgressDialog`
7. Triggers stitching via `StitchingHelper`
8. Writes metadata via `ImageMetadataManager`

Before the first region it also runs two pre-flight checks: `StageLimitCheck` (pure: every tile of each region's `TileConfiguration.txt` against `stage.limits`, asked through `ui/acquisition/StageLimitPrompt`) and the background profile's white balance (`ui/background/ProfileWhiteBalanceGate`). When a run fails or is canceled, `TileCleanupHelper.cleanupAfterFailedRun` keeps the unfinished regions that hold tile images and `ExistingImageWorkflowV2` hands them to `ui/acquisition/HeldTilesWindow`, which stitches them through `StitchingRecoveryWorkflow` or deletes them on the operator's word. While a region is acquired, `acquisition/StageFrameWatchdog` watches the polled stage position against the region's stage box (plus 2 mm, and plus the spot where the run's background was collected, which LC-PolScope drift correction visits) and cancels the run if the stage sits outside it, the sign of a controller re-zero; `AcquisitionManager` reports that cancel as a failure with the watchdog's reason, not as the operator's Cancel.

The manager anchors the run to the entry `ExistingImageWorkflowV2` pinned at routing time (`WorkflowState.sourceEntry` / `sourceImageData`), not to the viewer: annotations, the tile hierarchy and the pre- and post-region `saveImageData` all go through that entry. The one active manager registers itself in a static so `AcquisitionManager.stopActiveAcquisition()` (QP Scope > Stop acquisition, the Live Viewer button) can reach it without the dialog; the dialog's Cancel no longer closes the dialog, `acknowledgeCancelled` from the chain's completion does.

**Stitching runs detached.** Every stitch import (`TileProcessingUtilities.stitchImagesAndUpdateProject`, `StitchingHelper.importMergedImageOnly`, the per-channel fallback) adds the entry, stamps metadata and calls `gui.refreshProject()`, and nothing else: no `openImageEntry`, no save of the viewer's image data, no `setProject`. The entries it adds are appended to `WorkflowState.importedEntries` through `StitchingHelper.ImportContext`, which the run reports when it finishes. The only remaining mode flag is the pipelined multi-slide pass, which also suppresses the browser refresh and the toast. Before a job runs, `StitchingHelper.reserveOutputs` asks the pure `StitchOutputPlanner` which entries the job will produce (keyed by the stitch target token the import site will see: angle sub-folder, derived folder, channel id, `merged`, or the annotation name) and `ProjectEntryReservation.reserve` adds them to the project on the FX thread, pointed at `StitchPlaceholderImage` (`<project>/qpsc/stitching-pending.tif`, a Bio-Formats-readable baseline TIFF) with full metadata and `qpsc_stitch_status=pending`. The reservation rides in `stitchParams` under `reservation`; an import site that finds a reservation for its key calls `fill` (`updateURIs` to the real file, image type, channel names, display ranges, `saveImageData`, thumbnail) instead of adding an entry, and the job's completion calls `dropUnfilled` (prediction wrong or output absent) or `failUnfilled` (job failed; entries kept with the reason). Each job is enqueued in `StitchingQueueWindow` from `AcquisitionManager.launchStitching` (so it is visible as QUEUED while the single `stitching-queue` thread is busy with an earlier region), started, updated and completed by `StitchingHelper`, and its outputs are recorded from the import sites by operation id.

**One owner of the globals.** `WorkflowRegistry` hands out an active-run id in `ExistingImageWorkflowV2.execute()` after the prerequisites pass; a run whose acquisition is over but whose stitching is not yields the slot to the next run, and `cleanup()` clears `MicroscopeController`'s current transform and acquisition flag only while it still holds the slot. A run cannot start while an acquisition holds the stage: `validatePrerequisites` refuses and offers Stop acquisition.

On the Python server side, the workflow calls `apply_mode_setup()` at the start of each acquisition. This function applies Micro-Manager ConfigGroup presets for the active modality, switches the illumination source and camera, and enforces PMT safety interlocks (e.g., shutting down PMTs before switching to brightfield illumination). The mode setup is driven by the `mode_setup` section in the microscope YAML config.

### service/ -- External System Integration

```mermaid
graph LR
    subgraph "Java (QuPath)"
        ACB[AcquisitionCommandBuilder<br/>Fluent builder]
        MSC[MicroscopeSocketClient<br/>Binary TCP protocol]
        ARS[AngleResolutionService]
    end

    subgraph "Python (Microscope Server)"
        QPS[qp_server.py<br/>Command dispatch]
        WF[workflow.py<br/>Tile acquisition]
        MIP[microscope_imageprocessing<br/>Background correction, TIFF I/O,<br/>Z-stack projections, debayering]
        HC[microscope_control<br/>Hardware abstraction<br/>via Pycromanager]
        PPM[ppm_library OPTIONAL<br/>PPM calibration,<br/>birefringence, hue]
    end

    ACB -->|"--yaml --sample<br/>--angles --exposures<br/>--detector ..."| MSC
    MSC -->|"8-byte command +<br/>ENDOFSTR message"| QPS
    QPS --> WF --> MIP --> HC
    HC -.-> PPM
    MSC <-->|"STARTED / PROGRESS /<br/>SUCCESS / FAILED"| QPS
```

**MicroscopeSocketClient** uses a dual-socket architecture:
- **Primary socket**: Long-running operations (acquisitions, calibrations)
- **Auxiliary socket**: Concurrent live viewer + stage control during acquisitions

The protocol is binary: 8-byte padded ASCII commands (e.g., `acquire_`, `getxy___`) with big-endian length-prefixed payloads.

**AcquisitionCommandBuilder** constructs flag-based string messages:
```
--yaml /path/config.yml --projects /data --sample S1 --scan-type ppm_20x_1
--region R1 --angles "(-7.0,0.0,7.0,90.0)" --exposures "(500,800,500,10)"
--objective LOCI_OBJECTIVE_20X --detector LOCI_DETECTOR_JAI_001
--pixel-size 0.1725 --wb-mode per_angle --af-tiles 9 ENDOFSTR
```

### modality/ -- Pluggable Imaging Mode System

```mermaid
graph TB
    subgraph "Registration (startup)"
        SS[QpscExtension] -->|"registerHandler('ppm', ...)"| MR[ModalityRegistry]
        SS -->|"registerHandler('shg', ...)"| MR
        SS -->|"registerHandler('bf', ...)"| MR
    end

    subgraph "Runtime Lookup"
        MR -->|"prefix match<br/>'ppm_20x' -> 'ppm'"| MH[ModalityHandler]
        MH -.->|"PPM"| PPM[PPMModalityHandler]
        MH -.->|"SHG"| LSM[LaserScanningModalityHandler]
        MH -.->|"Brightfield"| BFM[BrightfieldModalityHandler]
        MH -.->|"fallback"| NOP[NoOpModalityHandler]
    end

    subgraph "PPMModalityHandler"
        PPM --> RM[RotationManager]
        RM --> RS[PPMRotationStrategy]
        RS --> PP[PPMPreferences<br/>exposure defaults]
        PPM --> ER[PPMExposureResolver<br/>background/config/prefs]
    end
```

**ModalityHandler** interface defines the plugin contract:

```java
public interface ModalityHandler {   // acquisition logic, lower layer
    CompletableFuture<List<AngleExposure>> getRotationAngles(modality, objective, detector, wbMode);
    List<AngleExposure> applyAngleOverrides(angles, overrides);
    Optional<ImageType> getImageType();
    BackgroundValidationResult validateBackgroundSettings(...);
}

public interface ModalityUi {        // panels, confirmations, menu items, in the modality's ui package
    Optional<BoundingBoxUI> createBoundingBoxUI(modality);
    boolean buildLiveCameraControls(modality, host);
    boolean confirmBeforeAcquiring(modality);
    List<ModalityMenuItem> getMenuContributions();
}
```

New modalities are added by:
1. Implementing `ModalityHandler`
2. Registering with a prefix in `ModalityRegistry`
3. If the modality has a panel or menu items, implementing `ModalityUi` in its `ui` package and
   registering it in `ModalityUis.registerAll()`
4. Defining `rotation_angles` in the YAML config

See [PPM_MODALITY.md](PPM_MODALITY.md) for the full PPM implementation.

### Non-UI packages by topic

| Package | Holds |
|---|---|
| `config/` | `MicroscopeConfigManager`, YAML editing and writing, bundled configs, objective and hardware keys, `MmStageDevices` (Micro-Manager XY and Z stage device names), `YamlMaps` (loads a YAML file into nested maps and reads values by key path) |
| `geometry/` | Transforms between image, macro and stage, flips and polarity, the light path model, macro image analysis |
| `acquisition/` | Acquisition settings built from config, tiling, time and disk estimates, stage position tracking, cancellation (`CancellationToken`, `CancelGate`, `CancelAckState`), stage travel checks (`StageLimitCheck`), tile configuration files |
| `stitching/` | Stitch output naming, the stitch queue model, tile registration, post-stitch processing |
| `background/` | Background profiles and settings, flat-field profiles and method, illumination checks; `ProfileWhiteBalance` (the PPM white balance each profile keeps as `white_balance.yml` beside its backgrounds, read in place of the scope-wide calibration) |
| `focus/` | Focus metrics and profiles, focus approach records, Z prediction, safe-Z monitoring |
| `project/` | Image naming, project entries and their reservation, the project log, NGFF scene export |
| `model/` | Plain data and estimates shared by controllers and dialogs, e.g. `TimeLapseEstimate` (time left in a time-lapse, counting the waits between timepoints, for the progress windows); the modality value types `Channel`, `ChannelExposure`, `AngleExposure`, `PresetRef`, `PropertyRef`, `PropertyWrite`, `BackgroundValidationResult`, `WbMode` (white-balance mode) and `FlatfieldMethod` |
| `utilities/` | `AffineTransformManager`, `ImageMetadataManager`, `DocumentationHelper`, `MinorFunctions`, `ImageProcessing` |

`utilities/` keeps the classes that `qupath-extension-ppm` imports, so that extension builds
unchanged. Check its imports before moving anything else out of it.

### Layering

Lower packages (`config`, `geometry`, `acquisition`, `stitching`, `background`, `focus`,
`project`, `service`, `modality`, `preferences`, `state`, `utilities`) do not depend on
`controller` or on any `ui` subpackage. They may use the `ui` package root, which depends on no
other QPSC package. Where a lower class needs something from above, the upper side registers
it at startup instead:

- `MicroscopeController.registerLiveStream`: the Live Viewer's streaming, paused around camera
  operations. `MicroscopeController` lives in `service/microscope`, beside the socket client.
- `MicroscopeSocketClient.addConfiguredListener`: work to run once the server has loaded the
  config, such as the objective preset check.

Each modality is split the same way. Its `ModalityHandler` (acquisition logic) is in the lower
layer; its `ModalityUi` (the acquisition-dialog panel, Live Viewer camera controls, the
confirmation before a run and the menu items that open its calibration workflows) is in the
modality's `ui` package: `PPMModalityUi`, `LCPolScopeModalityUi`, `WidefieldModalityUi` (BF+IF
uses it through the handler class it extends) and `modality/ui/BrightfieldModalityUi`.
`ModalityUis.registerAll()`, at the top of the package tree, registers them with
`ModalityRegistry.registerUi` when the extension starts, and callers ask
`ModalityRegistry.getUi(modality)`. A modality without one gets `ModalityUi.NONE`: no panel, no
confirmation, no menu. Saved LC-PolScope display settings, which the handler sends to the
server, are in `modality/lcpolscope/LCDisplaySettings`; `LCColormapPane` only edits them.

No lower package imports an upper one. Packages inside a layer still import each other both
ways, so the package graph has one cycle in each layer, but none between them.

### Coordinate, configuration and tiling details

#### Coordinate Transformation Pipeline

```mermaid
graph LR
    QP["QuPath Full-Res<br/>(pixels, origin top-left)"]
    MF["Macro Flipped<br/>(if flip_x/flip_y)"]
    MO["Macro Original<br/>(unflipped pixels)"]
    ST["Stage Position<br/>(micrometers)"]

    QP <-->|"downsample<br/>+ flip transform"| MF
    MF <-->|"flip transform<br/>(scale -1, translate)"| MO
    MO <-->|"affine transform<br/>(from alignment)"| ST
```

**TransformationFunctions** provides the complete chain:
- `transformQuPathFullResToStage(coords, transform)` -- annotation to stage
- `transformStageToQuPathFullRes(coords, transform)` -- stage back to annotation
- `createFlipTransform(flipX, flipY, width, height)` -- optical flip matrix

**AffineTransformManager** persists transforms as JSON with metadata (microscope name, mounting method, Z scale/offset).

#### Configuration System

```mermaid
graph TB
    YAML["config_PPM.yml<br/>(microscope-specific)"] --> MCM[MicroscopeConfigManager<br/>Singleton]
    YAML2["config_OWS3.yml<br/>(multi-modal system)"] --> MCM
    RES["resources_LOCI.yml<br/>(shared hardware catalog)"] --> MCM
    AF["autofocus_PPM.yml<br/>(AF parameters)"] --> MCM
    IP["imageprocessing_PPM.yml<br/>(exposure/WB profiles)"] --> MCM

    MCM -->|"getString, getDouble,<br/>getSection, getList"| Callers["Workflows, Handlers,<br/>CommandBuilder, UI"]
    MCM -->|"getDetectorFlipX/Y<br/>getDetectorDimensions<br/>getModalityPixelSize"| Callers
```

`MicroscopeConfigManager` merges the microscope config with the shared resources file. Hardware IDs (e.g., `LOCI_DETECTOR_JAI_001`) are resolved against `resources_LOCI.yml` for dimensions, flip state, debayering requirements, etc.

Multiple microscope-specific configs exist: `config_PPM.yml` for the PPM-only system, and `config_OWS3.yml` for the OWS3 multi-modal system (supporting brightfield, PPM, and laser-scanning modalities on a single microscope). The active config is selected via the QPSC preferences and determines which modalities, detectors, and objectives are available.

**Offline / Analysis placeholder.** On a fresh install (the `microscopeConfigFileProperty` preference is empty), `QpscExtension.installExtension` calls `BundledScopeInstaller.ensureInstalled(Bundle.OFFLINE)` to extract a bundled, self-contained placeholder config (`config_Offline.yml` + sidecars) to `<QuPath user dir>/qpsc-offline-microscope/` and selects it. The placeholder is marked `microscope.placeholder: true`; `MicroscopeConfigManager.isOfflineScope()` reads that flag. When true, `QpscExtension.addMenuItem` runs **analysis-only mode** -- every hardware/acquisition menu gate (`!configValid`) is widened to `!configValid || offlineScope`, so acquisition/calibration workflows are disabled while analysis and project utilities (PPM analysis, Propagation Manager, Stitching Recovery, Stage Map, Live Viewer, Setup Wizard) stay enabled. This replaces the old "settings missing -- everything disabled" warning on first run with a clean install plus a one-time info notification. Selecting any real config (or running the Setup Wizard) clears the flag and re-enables acquisition. The bundled config is the authoritative copy; a headless test (`BundledScopeConfigTest`) asserts it validates clean.

**Demo microscope.** The same installer ships a second bundle, `Bundle.DEMO` (`config_Demo.yml` + autofocus, imageprocessing and resources sidecars, extracted to `<QuPath user dir>/qpsc-demo-microscope/`, marked `microscope.demo: true`, read by `MicroscopeConfigManager.isDemoScope()`). `controller/DemoMicroscope` (menu item *Connect to a Demo Microscope...*) ensures that bundle exists, finds or starts `microscope-command-server --demo` (the *Server launcher* preference, then the PATH; the launcher's input is closed so a batch file's `pause` cannot hang it, and on JVM exit the launched process and all its descendants are destroyed, because with `start_server.bat` the server is a child of `cmd.exe`). A server already listening is adopted only if `GETCAM`, sent before any `CONFIG`, reports the demo camera `DCam`; anything else is refused, so the demo configuration never reaches real hardware, then hands over to `MicroscopeSwitcher.switchTo(path, confirm, connectAfter=true, onSuccess)`, which reconnects and then runs `DemoMicroscope`'s `onSuccess`: adopt the demo profile's default exposure into the Live Viewer's remembered value, then open the Live Viewer. When the demo config is already active the switcher is skipped and QPSC only reconnects.

Server side, `--demo` replaces the Pycro-Manager `Core`/`Studio` with `microscope_command_server.demo.virtual_microscope.DemoCore`/`DemoStudio`; every class above the core is the production one. The demo's hardware is defined only in its own `resources/resources_LOCI.yml` because the server's config loader replaces a config's `id_*` sections with the resources file's.

#### Tiling

`TilingUtilities` computes tile grids from annotations or bounding boxes:
- Calculates grid dimensions from camera FOV and configured overlap
- Applies serpentine (snake) traversal pattern for efficient stage movement
- Handles axis inversion for stage coordinate mapping
- Writes `TileConfiguration.txt` for the stitching pipeline

#### Image Metadata

`ImageMetadataManager` stores per-image metadata in QuPath project entries:

| Key | Example | Purpose |
|-----|---------|---------|
| `lp_*` (light-path set) | e.g., `lp_scope_type`, `lp_slide_insertion` | Orientation stack (camera, scope polarity, slide placement) — see [ORIENTATION_STACK.md](ORIENTATION_STACK.md) |
| `camera_view` | `"true"` | Marks this entry as a "(Camera View)" companion (optical flip baked in) |
| `detector_id` | `"LOCI_DETECTOR_JAI_001"` | Which detector captured this image |
| `image_collection` | `"3"` | Groups related images from same slide; a sub-image takes its parent's, and the outputs of one stage-bounds run share a new one |
| `xy_offset_x/y_microns` | `"12500.0"` | Physical position for coordinate transforms |
| `modality` | `"ppm"` | Imaging modality |
| `objective` | `"LOCI_OBJECTIVE_20X"` | Objective used |
| `base_image` | `"slide_macro"` | Root image in the parent chain |

### ui/ -- User Interface

The UI layer uses JavaFX exclusively. The `ui/` package itself holds shared pieces such as
`DialogOwner`, `UserErrors`, `ThemeColors`, `UIFunctions` and `QpscWindows`. Dialogs live in
subpackages by topic: `acquisition/`, `alignment/`, `background/`, `calibration/`, `focus/`,
`connection/`, `liveviewer/`, `stagemap/`, `setupwizard/`, `components/`.

`ui/style/` holds the look of every window: `qpsc.css`, the UI kit (`ModalityBand`,
`ModalityStripe`, `ModalityChip`, `Card`, `SectionRail`, `StatusFooter`), the modality color
rule (`ModalityColors`, `ModalityPalette`) and `QpscWindowStyler`, a listener on
`Window.getWindows()` installed at startup that gives each window QPSC shows the stylesheet and
the modality cue and leaves QuPath's and other extensions' windows alone. `QpscStyle` is its one
public API (marks for neutral or own-cue windows, `registerFamilyPackage` for PPM). Design and
the rules it follows: `claude-reports/design/2026-12-12_qpsc-window-styling.md` in the monorepo.

Key components:

| Component | Purpose |
|-----------|---------|
| `UnifiedAcquisitionController` | Single consolidated dialog for all acquisition parameters |
| `AcquisitionWizardDialog` | Multi-step guided acquisition setup |
| `LiveViewerWindow` | Floating live camera feed with focus controls |
| `DualProgressDialog` | Progress bars for the acquisition; closes when the acquisition ends |
| `HeldTilesWindow` | Non-modal window listing regions whose run stopped part way: stitch their kept tiles like a normal acquisition, or delete them |
| `StageLimitPrompt` | Continue/Cancel dialog (or unattended notification) for tiles past `stage.limits` |
| `ProfileWhiteBalanceGate` | Asks before a run whose background profile has no white balance of its own: use the scope-wide one, or cancel |
| `StitchingQueueWindow` | Non-modal table of the session's stitch jobs (`StitchingQueueModel`), with Open on finished rows; replaced the window-modal always-on-top blocking dialog |
| `StageMapWindow` | Top-down stage position visualization |
| `StageControlPanel` | XYZ joystick/button controls |
| `CameraControlController` | Exposure/gain settings |

**LiveViewerWindow** runs concurrent with acquisitions using the auxiliary socket:

```mermaid
graph TB
    subgraph "LiveViewerWindow Threads"
        FP["Frame Poller<br/>ScheduledExecutor ~10 FPS"]
        HC["Histogram Computer<br/>ExecutorService ~5 Hz"]
        FX["FX Application Thread<br/>Rendering"]
    end

    subgraph "Socket Layer"
        AUX["Auxiliary Socket<br/>(independent from primary)"]
    end

    FP -->|"GETFRAME"| AUX
    FP -->|"Platform.runLater"| FX
    HC -->|"compute histogram"| FX
```

### state/ -- Cross-controller observable state

The `state/` package holds singletons that own observable state shared across
multiple UI surfaces. They expose JavaFX `ReadOnly*Property` for one-way binding
(combos / labels listen) and `set*()` mutators (combo change handlers call).

| Component | Owns | Bound by |
|-----------|------|----------|
| `ModalityState` | currently-selected modality (string) | The 8 modality combos (Acquisition Wizard, Background Collection, Sample Setup, Unified Acquisition, Existing Image, Single Point, Stack/Time-Lapse, Live Viewer Camera tab) + `LiveViewerWindow` title |

`ModalityState` is paired with a process-lifetime service
`ModalityActuator` (in `service/`) that listens to the state property and
drives the hardware (APPLYPR + parfocality Z delta) on every effective
change. This means changing modality in any of the 8 linked combos updates
all the others, persists to `PersistentPreferences`, and applies the
hardware change -- the user's "selected modality" always equals the
hardware state. The profile it applies is the modality's profile for the
mounted objective: `MountedHardware.detect()` (`service/microscope`, the one resolver, with a 1.5 s limit and a 2 s cache) identifies
the objective and camera from Micro-Manager's pixel size (falling back to
`ObjectiveState`), and `MicroscopeConfigManager.resolveProfileKey` picks the
profile, as acquisition does; only when none fits is the first profile of the
modality used, with a warning. Profiles applied from the Live Viewer's Camera
tab are reported back with `noteApplied` so the parfocality delta starts from
the profile really on the hardware, and the tab checks each applied profile
against the hardware with `MicroscopeConfigManager.profileHardwareMismatch`.
Two combos are intentionally NOT linked: Camera Control's
profile-filter (a display filter, not a selector) and the Setup Wizard's
config-time combo (runs before the scope is configured).

The pattern (singleton owning a `ReadOnlyProperty` + a paired actuator that
turns property changes into hardware actions) is reusable. When a future
piece of shared UI state appears -- active objective, detector, exposure
profile -- a sibling class can follow the same shape: bootstrap from
`PersistentPreferences`, expose a read-only property, validate on read
against the active config, and let an actuator subscribe for any
hardware-driving side effects.

## Design Patterns

| Pattern | Usage | Benefit |
|---------|-------|---------|
| **Strategy + Registry** | `ModalityHandler` + `ModalityRegistry` | New modalities without core changes |
| **Fluent Builder** | `AcquisitionCommandBuilder` | Readable command construction |
| **Singleton** | Controller, ConfigManager, LiveViewer | Shared state with controlled init |
| **Observable State** | `ModalityState` + `ModalityActuator` | Cross-controller broadcast without bus framework |
| **Async/Future** | `CompletableFuture` throughout | Non-blocking UI |
| **Observer** | `NotificationService` | Decoupled event handling |
| **Command** | Socket protocol | Decouples QuPath from server implementation |
| **Config-driven Factory** | `CAMERA_TYPES`/`ROTATION_TYPES` dicts in Python server | Camera, rotation, and detector subclass selection driven by YAML config strings rather than hard-coded conditionals |

## Thread Safety

- `ModalityRegistry` uses `ConcurrentHashMap`
- All UI updates use `Platform.runLater()`
- `MicroscopeSocketClient` uses `synchronized` locks per socket
- Acquisition runs on `ForkJoinPool.commonPool` threads
- Stitching uses a single-threaded executor to prevent resource exhaustion
