# QuPath Scope Control (QPSC) Extension

[![QuPath Version](https://img.shields.io/badge/qupath-0.7.0+-blue)](https://qupath.github.io/)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](#license)
[![Status](https://img.shields.io/badge/status-active%20development-orange)](#)

> **Part of the QPSC (QuPath Scope Control) system**
> For complete installation instructions and system overview, see: https://github.com/uw-loci/QPSC

## Overview

**QPSC** is an extension for [QuPath](https://qupath.github.io/) that lets you **control your microscope directly from QuPath** to automatically acquire high-resolution images of regions you select.

**In plain terms:** Draw a box around a region in QuPath, and QPSC will move your microscope stage, capture all the tiles needed to cover that region, stitch them together, and add the resulting image back to your QuPath project.

The extension connects QuPath to your microscope via [Pycro-Manager](https://pycro-manager.readthedocs.io/) and [Micro-Manager](https://micro-manager.org/), enabling reproducible, high-throughput imaging workflows for digital pathology research.

![System overview: QuPath drives a Pycro-Manager Python server that talks to Micro-Manager, with project metadata, microscope metadata, image tile positions, and stitched images flowing between the layers](documentation/images/Docs_SystemArchitecture.png)

### What you actually install

This repository holds only the **QuPath (Java) half** of QPSC. A working acquisition setup is
**two halves plus Micro-Manager**:

| Half | What it is | Where it comes from |
|---|---|---|
| **QuPath extension** | The "QP Scope" menu, dialogs, and workflows | This repository (the JARs) |
| **Python command server** | Talks to the hardware over Pycro-Manager; QuPath sends it commands over a socket | Four `pip`-installed packages, led by [microscope_command_server](https://github.com/uw-loci/microscope_command_server) |
| **Micro-Manager** | Device adapters for your stage, camera, and peripherals | [micro-manager.org](https://micro-manager.org/) |

The extension loads and runs without the Python server -- analysis, utilities, and offline mode all
work -- but **nothing can move the stage or capture an image until the server is installed and
running**. See the [Installation Guide](documentation/INSTALLATION.md) for the full setup.

---

## Contents

- [Features](#features)
  - [Core Capabilities](#core-capabilities)
  - [Live Imaging & Stage Control](#live-imaging--stage-control)
  - [Calibration & Camera Tools](#calibration--camera-tools)
  - [PPM Analysis Tools](#ppm-analysis-tools)
- [Getting Started](#getting-started)
  - [Prerequisites](#prerequisites)
  - [Installation](#installation)
  - [First-Time Setup Checklist](#first-time-setup-checklist)
  - [Usage](#usage)
- [Multi-Sample Project Support](#multi-sample-project-support)
- [Image Naming and Metadata System](#image-naming-and-metadata-system)
- [Calibration Workflows](#calibration-workflows)
  - [White Balance Calibration (JAI/Prism Cameras)](#white-balance-calibration-jaiprism-cameras)
  - [Background Collection](#background-collection)
  - [Polarizer Calibration (PPM)](#polarizer-calibration-ppm)
  - [Autofocus Configuration Editor](#autofocus-settings-editor)
- [Building from Source](#building-from-source)
- [File Structure (For Developers)](#file-structure-for-developers)
- [YAML Configuration](#yaml-configuration)
- [Future Plans](#future-plans)
- [Troubleshooting](#troubleshooting)
- [Detailed Documentation](#detailed-documentation)
- [Getting Help](#getting-help)

---

<details>
<summary><h2>Features</h2></summary>

### Core Capabilities

| Feature | Description |
|---------|-------------|
| **Bounding Box Acquisition** | Draw a region in QuPath, automatically tile and acquire at high resolution |
| **Existing Image Acquisition** | Target specific annotations on a previously scanned slide |
| **Setup Wizard** | Step-by-step wizard that creates microscope YAML configuration files for first-time setup |
| **Acquisition Wizard** | Guided setup wizard that checks prerequisites and walks new users through first-time configuration |
| **Automated Stage Control** | Move XY, Z, and rotation stages with safety bounds checking |
| **Multi-angle Imaging (PPM)** | Polarized light microscopy with automatic rotation sequences |
| **[Multi-channel widefield immunofluorescence](documentation/CHANNELS.md)** | Vendor-agnostic channel library: driven entirely by YAML presets and device property writes, works with any Micro-Manager-driven illuminator |
| **[LC-PolScope](documentation/CHANNELS.md#5-the-lcpolscope-modality-type-liquid-crystal-polarization)** | Liquid-crystal polarization microscopy: electrical state control (no rotation stage), acquired through the channel library at a single shared exposure |
| **[BF + IF](documentation/WORKFLOWS.md#multi-channel-acquisition-widefield-if-bfif)** | Combined brightfield + immunofluorescence in a single acquisition pass on single-camera scopes |
| **[Micro-Manager MDA Export](documentation/UTILITIES.md#exporting-to-micro-manager-mda)** | Auto-exports MicroManager-compatible MDA files (`.txt` settings + `.pos` positions) alongside every acquisition, with manual export via "Save as MicroManager MDA..." on the setup dialogs |

### Live Imaging & Stage Control

| Feature | Description |
|---------|-------------|
| **Live Camera Viewer** | Real-time camera feed with a dockable histogram (below the image or vertical on the right), per-channel saturation %, RGB readouts, an optional on-image XYZ(R) position overlay, a green Live indicator, display scale controls, and **snapshot capture with optional background correction** |
| **Integrated Stage Control** | Virtual joystick, FOV-based step sizes, saved stage positions, and double-step arrows -- all built into the Live Viewer |
| **Stage Map** | Visual map of the stage insert with configurable macro image overlay and real-time position tracking |

### Calibration & Camera Tools

- **Calibrate Directions**: Interactive stage direction calibration by jogging and observing the Live Viewer. Available in the Setup Wizard (optional step) and as a button in the Live Viewer Navigate tab. Jogs the stage in +X and +Y, asks which way the tissue in the image appeared to move (the opposite of the view's pan), and back-solves the camera orientation, which it writes to the microscope config for the camera in use (`hardware.camera_orientation.<detector ID>`; stage polarity is left as set).
- **White Balance Calibration**: Per-channel R/G/B exposure calibration for JAI 3-CCD prism cameras with 4 WB modes (Off, Camera AWB, Simple, Per-angle)
- **WB Comparison Test**: Side-by-side comparison of white balance modes to select the best option for your sample
- **Camera Control**: Card-based dialog for viewing and testing camera exposure/gain settings per angle
- **Background Collection**: Acquire flat-field correction images (removes uneven illumination)
- **Polarizer Calibration**: Find optimal rotation angles for crossed polarizers
- **Sunburst Calibration (PPM Reference Slide)**: Hue-to-angle mapping from a reference slide with radial spoke detection
- **LC-PolScope Setup**: One window that takes the camera settings, the calibration and the background in order, with a live "Ready to acquire?" status (available only on LC-PolScope microscopes)
- **LC-PolScope Calibration**: Find the liquid-crystal compensator's extinction point and swing states to calibrate the polarization palette (available only on LC-PolScope microscopes)
- **Repeat LC Calibration (drift test)**: Run the calibration at one field on a fixed schedule and log each palette to measure liquid-crystal drift; nothing is applied (available only on LC-PolScope microscopes)
- **Take Dark Frame**: Block the light by hand (lamp off, or light path covered), then save the mean of several frames at the acquisition exposure with their statistics; nothing is applied (available only on LC-PolScope microscopes)
- **JAI Noise Characterization**: Measure camera noise statistics with Quick/Full/Custom presets
- **Autofocus Editor**: Configure focus parameters per objective
- **Autofocus Benchmark**: Systematically find optimal autofocus settings by testing parameter combinations

### PPM and Polarization Microscopy

**PPM (Polarized Light Microscopy):** QPSC includes PPM hardware support in its `modality/ppm/` package for **rotation stage-based** polarization control. Features include calibration workflows (Polarizer Calibration, Birefringence Optimization, Sensitivity Test, Reference Slide), angle selection, and exposure management. These appear under **Scope > PPM** when a PPM microscope is configured.

**LC-PolScope (Liquid-Crystal Polarization):** For microscopes with a **liquid-crystal universal compensator** (e.g., Meadowlark D5020), QPSC provides the `lcpolscope` modality for electrical polarization control. The polarization states are acquired per tile through the channel library, at one shared exposure, and reconstructed downstream. Configuration follows the same channel schema as widefield and BF+IF.

> **PPM image analysis** (hue range filtering, polarity plots, surface perpendicularity, batch analysis) is provided by the separate [qupath-extension-ppm](https://github.com/uw-loci/qupath-extension-ppm) extension under **Extensions > PPM Analysis**. Analysis tools work on any PPM images and do not require microscope hardware. See the [PPM extension documentation](https://github.com/uw-loci/qupath-extension-ppm/tree/master/documentation) for workflow guides. PPM computations use the [ppm_library](https://github.com/uw-loci/ppm_library) Python package.

### Technical Features

- **Artifact-Aware Tissue Detection**: Automatic tissue detection with artifact filtering that masks out pen marks, dust, and debris using a color-based scoring algorithm (inspired by LazySlide, Zheng et al. 2026, Nature Methods). Configurable morphological cleanup parameters.
- **Automatic Stitching**: Tiles are automatically stitched into pyramidal OME-TIFF/OME-ZARR images
- **Project Integration**: Acquired images automatically added to your QuPath project
- **Real-time Progress**: Live feedback during acquisition via socket communication with CONFIG handshake validation
- **Push Notifications**: Get alerts on your phone via [ntfy.sh](https://ntfy.sh) when acquisitions complete or fail (configurable in Preferences)
- **Modality System**: Pluggable imaging modes (PPM, brightfield, widefield immunofluorescence, BF+IF, laser scanning / SHG) with extensible plugin architecture

> **Note:** Polarized (PPM) acquisitions use the `ppm_` prefix (e.g., `ppm_20x`). Modalities without this prefix perform single-pass acquisitions.

</details>

---

## Getting Started

> **New user?** Choose your quick start guide:
> - **[Brightfield / PPM Quick Start](documentation/QUICKSTART-BF.md)** -- transmitted light imaging in 15 minutes
> - **[Laser Scanning / SHG Quick Start](documentation/QUICKSTART-LSM.md)** -- multiphoton / second harmonic generation setup
>
> **No microscope yet?** Do Steps 1, 3 and 4 of the [Installation Guide](documentation/INSTALLATION.md)
> (QuPath, the Python packages, the QPSC and tiles-to-pyramid JARs), then choose
> **Extensions > QP Scope > Utilities > Microscope Configuration > Connect to a Demo Microscope...** QPSC starts the microscope server in demo
> mode (a simulated slide on an XYZ stage, no Micro-Manager needed) and opens the Live Viewer. Click
> **Live: OFF** to see the simulated slide. See
> [Try It Without a Microscope](documentation/INSTALLATION.md#try-it-without-a-microscope-optional).

### Prerequisites

**Hardware Requirements:**

| Component | Status | Purpose |
|-----------|--------|---------|
| Motorized XY stage | **Required** | Tile-based acquisition -- stage moves between tile positions |
| Motorized Z stage | **Required** | Autofocus during acquisition (sweep drift check + standard AF) |
| Digital camera | **Required** | Image capture (must be Micro-Manager compatible) |
| Rotation stage (PSG) | Recommended (PPM) | Polarizer rotation for multi-angle PPM acquisition |
| Motorized objective turret | Optional | Automated objective switching between modalities (not yet supported -- manual switching required) |
| Motorized filter wheel | Optional | Automated filter changes for fluorescence (future modality support) |
| Slide scanner with macro camera | Optional | Provides overview image for Existing Image workflow and Stage Map overlay |

All motorized components must be controllable through [Micro-Manager](https://micro-manager.org/) device adapters.

**Software Requirements:**
- **Operating System**: **Windows 10+** (required -- microscope hardware drivers and Micro-Manager device adapters are Windows-only)
- [QuPath 0.7.0+](https://qupath.github.io/) with Java 25+
- [qupath-extension-tiles-to-pyramid](https://github.com/uw-loci/qupath-extension-tiles-to-pyramid) - Separate extension, required to create final stitched images. **Not bundled** in the QPSC JAR; install it alongside QPSC (the QPSC extension catalog offers it). QPSC still loads without it (analysis, utilities and offline mode work) but warns at startup and cannot produce stitched output.
- [Micro-Manager 2.0](https://micro-manager.org/) configured for your microscope
- Python 3.10+ and the **four QPSC Python packages** (`microscope_command_server`, `microscope_control`,
  `microscope_imageprocessing`, and optionally `ppm_library` for PPM). These pull in
  [Pycro-Manager](https://pycro-manager.readthedocs.io/) and provide the command server that drives the
  hardware -- QPSC cannot acquire without them. See [Installation](#installation).

### Installation

QPSC has **two halves, and acquisition needs both**: the **QuPath extension** (the JARs) and the
**Python microscope command server** that actually drives your hardware. Installing only the JARs
gives you a "QP Scope" menu that cannot move the stage or capture an image.

> **Full step-by-step instructions, with verification commands and per-step troubleshooting, are in
> the [QPSC Installation Guide](documentation/INSTALLATION.md).** The outline below summarizes it.

**1. Install [QuPath](https://qupath.github.io/) and [Micro-Manager](https://micro-manager.org/),**
and confirm Micro-Manager can drive your stage and camera before going further.

**2. Install the four Python packages.** Order matters -- each depends on the ones above it. In a
virtual environment:

```bash
python -m venv venv_qpsc
venv_qpsc\Scripts\activate.bat          # Windows (Command Prompt)

pip install git+https://github.com/uw-loci/ppm_library.git               # optional, PPM only
pip install git+https://github.com/uw-loci/microscope_control.git
pip install git+https://github.com/uw-loci/microscope_imageprocessing.git
pip install git+https://github.com/uw-loci/microscope_command_server.git
```

**3. Install the extension JARs:**
   - `qupath-extension-qpsc-[version].jar` - This extension
   - `qupath-extension-tiles-to-pyramid-[version].jar` - [Required for stitching](https://github.com/uw-loci/qupath-extension-tiles-to-pyramid)

   Drag both JAR files into an open QuPath window, or copy them to your QuPath `extensions/` folder.
   (Both are part of the QPSC extension catalog, so installing via the catalog keeps them together
   and offers updates.)

**4. Restart QuPath** and verify the "QP Scope" menu appears.

**5. Create your configuration files** with the
[Setup Wizard](documentation/tools/setup-wizard.md) -- it launches automatically when no valid
microscope configuration is found, and writes the microscope YAML plus the shared hardware resource
file (`resources/resources_LOCI.yml`). Configure by hand (see the `config_PPM.yml` sample) only if
the wizard does not cover your hardware.

**6. Set preferences** in QuPath: Edit -> Preferences -> QPSC Extension (Python controller path,
server settings).

**7. Start the Python server, then connect.** See [startup order](#first-time-setup-checklist)
below, and use the Live Viewer to confirm QuPath can move the stage.

### First-Time Setup Checklist

**New to QPSC?** Use the **[Setup Wizard](documentation/tools/setup-wizard.md)** -- it appears automatically when no valid microscope configuration is found and walks you through creating all required YAML config files step by step.

If configuring manually, verify each component:

- [ ] **QuPath**: "QP Scope" menu visible in menu bar
- [ ] **Configuration**: YAML files created (use Setup Wizard or configure manually)
- [ ] **Micro-Manager**: Can control stage manually (test XY movement)
- [ ] **Python Server**: Server script starts without errors
- [ ] **Connection**: Use the "Live Viewer" to test QuPath can move the stage

**Startup order (every session):** Launch in this order: **Micro-Manager** (load hardware config)
-> **Python Server** -> **QuPath**. Start the server by running `microscope-command-server` in your
activated virtual environment, or by double-clicking `start_server.bat` if you cloned the
[microscope_command_server](https://github.com/uw-loci/microscope_command_server) repository -- that
script activates the environment for you, but it ships in the repository and is **not** created by
`pip install`. Create desktop shortcuts for all three arranged left-to-right for convenience. See the
[Workflows Guide](documentation/WORKFLOWS.md#startup-order-every-session) for details.

**Recommended first test:** Use the "Live Viewer" from the QP Scope menu to verify camera feed and stage movement before attempting a full acquisition.

### Usage

Open the **QP Scope** menu in QuPath to access all features:

**Main Workflows:**
| Menu Item | When to Use |
|-----------|-------------|
| [Acquisition Wizard](documentation/tools/acquisition-wizard.md) | First-time setup - guided prerequisite checks and configuration |
| [Bounding Box Acquisition](documentation/tools/bounded-acquisition.md) | New acquisition - draw region, acquire tiles |
| [Existing Image Acquisition](documentation/tools/existing-image-acquisition.md) | Re-acquire regions from a previously scanned slide |
| [Microscope Alignment](documentation/tools/microscope-alignment.md) | Initial setup - align QuPath coordinates to stage |

> **Not sure which workflow to use?** See the [Workflows Guide](documentation/WORKFLOWS.md) for a decision guide, prerequisites checklist, and typical session walkthrough.

**Calibration (run as needed):**
| Menu Item | When to Use |
|-----------|-------------|
| [White Balance Calibration](documentation/tools/white-balance-calibration.md) | Per-channel exposure calibration for JAI cameras |
| [WB Comparison Test](documentation/tools/wb-comparison-test.md) | Compare WB modes to select the best option |
| [Collect Background Images](documentation/tools/background-collection.md) | After lamp changes, for flat-field correction |
| [Polarizer Calibration](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/polarizer-calibration.md) | After hardware changes (PPM only) |
| [PPM Reference Slide](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/ppm-reference-slide.md) | Hue-to-angle calibration from sunburst slide |
| [Autofocus Configuration Editor](documentation/tools/autofocus-editor.md) | Tune focus quality per objective |
| [Autofocus Benchmark](documentation/tools/autofocus-benchmark.md) | Systematically find optimal autofocus settings |
| [PPM Sensitivity Test](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/ppm-sensitivity-test.md) | Test rotation stage precision |
| [PPM Birefringence Optimization](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/ppm-birefringence-optimization.md) | Find optimal polarizer angle for contrast |

**Utilities:**
| Menu Item | Purpose |
|-----------|---------|
| [Live Viewer](documentation/tools/live-viewer.md) | Real-time camera feed with integrated stage control |
| [Camera Control](documentation/tools/camera-control.md) | View/test camera exposure and gain settings |
| [Stage Map](documentation/tools/stage-map.md) | Visual stage insert map with macro image overlay |
| [Setup Wizard](documentation/tools/setup-wizard.md) | Create microscope config files for first-time setup |
| [Communication Settings](documentation/tools/server-connection.md) | Configure server connection and notification alerts |
| [Noise Characterization](documentation/tools/noise-characterization.md) | Measure camera noise statistics |

**PPM Analysis** (provided by [qupath-extension-ppm](https://github.com/uw-loci/qupath-extension-ppm)):
| Menu Item | Purpose |
|-----------|---------|
| [PPM Hue Range Filter](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/ppm-hue-range-filter.md) | Interactive HSV filtering for PPM images |
| [PPM Polarity Plot](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/ppm-polarity-plot.md) | Polar histogram of fiber orientations |
| [Surface Perpendicularity](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/surface-perpendicularity.md) | Verify surface alignment to optical axis |
| [Batch PPM Analysis](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/batch-ppm-analysis.md) | Batch processing of PPM image sets |
| [Back-Propagate Annotations](https://github.com/uw-loci/qupath-extension-ppm/blob/master/documentation/back-propagate-annotations.md) | Copy annotations from child to parent images |

---

<details>
<summary><h2>Multi-Sample Project Support</h2></summary>

QPSC supports managing multiple samples within a single QuPath project through an automatic metadata tracking system. This enables complex multi-slide studies while maintaining proper data organization and acquisition validation.

### How Metadata Works

Each image in a project is automatically tagged with metadata to track:

- **Image Collection**: Groups related images (e.g., all acquisitions from the same physical slide)
- **XY Offsets**: Physical position on the slide in micrometers for precise re-acquisition
- **Flip Status**: Whether the image has been flipped (critical for microscope alignment)
- **Sample Name**: Identifies which physical sample the image represents
- **Parent Relationships**: Links sub-images to their source images

### Key Behaviors

**Automatic Collection Assignment:**
- First image in a project gets `image_collection=1`
- New unrelated images increment the collection number
- Sub-images inherit their parent's collection number
- A stage-bounds run (Bounded Acquisition, a workflow-chain step) has no parent: all of its outputs share one new collection number, whatever image is open in the viewer

**Flip Validation:**
- When X/Y flips are enabled in preferences, only flipped images can be used for acquisition
- Prevents acquisition errors due to coordinate system mismatches
- Original (unflipped) images are preserved with all annotations

**Position Tracking:**
- Each image stores its offset from the slide corner
- Sub-images calculate their position relative to the parent
- Enables accurate stage positioning for multi-region acquisition

### Multi-Sample Workflow Example

1. **Import multiple slides into one project**
   - Each gets a unique `image_collection` number
   - Metadata tracks which images belong together

2. **Create flipped versions if needed**
   - Use the "Create Flipped Duplicate" function
   - Annotations and hierarchy are automatically transformed
   - Both versions exist in the project with proper metadata

3. **Acquire sub-regions from any image**
   - Extension validates flip status before acquisition
   - Sub-images inherit the parent's collection
   - All related images stay grouped by metadata

### Best Practices

- Let the system manage metadata automatically - manual editing may break workflows
- When working with flipped images, always use the flipped version for acquisition
- Use descriptive sample names when setting up projects for easier identification
- Sub-images from the same parent will share the same collection number for easy filtering

> This metadata system operates transparently in the background, ensuring data integrity while supporting complex multi-sample workflows.

</details>

---

<details>
<summary><h2>Image Naming and Metadata System</h2></summary>

QPSC uses a flexible, user-configurable image naming system that balances human readability with comprehensive metadata storage.

### Default Naming Pattern

Images are named using a clean, minimal format by default:
```
SampleName_001.ome.tif
SampleName_002.ome.zarr
```

For multi-angle acquisitions (e.g., PPM):
```
SampleName_001_7.0.ome.zarr
SampleName_001_-7.0.ome.zarr
SampleName_002_7.0.ome.zarr
```

**Key Points:**
- Index increments per acquisition/annotation, **NOT per angle**
- Angles distinguish images within the same acquisition
- All acquisition information is stored in QuPath metadata

### Customizable Filename Components

Users can configure which information appears in filenames via **QuPath Preferences -> QPSC Extension**:

**Image name includes:**
- [ ] **Objective** - Add magnification (e.g., `SampleName_20x_001.ome.tif`)
- [ ] **Modality** - Add imaging mode (e.g., `SampleName_ppm_001.ome.tif`)
- [ ] **Annotation** - Add region name (e.g., `SampleName_Tissue_001.ome.tif`)
- [x] **Angle** - Add polarization angle (defaults to **ON** for PPM - critical for distinguishing images!)

**Combining preferences:**
```
With Modality + Objective + Angle:
SampleName_ppm_20x_001_7.0.ome.zarr
```

### Complete Metadata Storage

**Important:** Regardless of filename configuration, **ALL** acquisition information is stored in QuPath metadata:
- Sample name
- Modality (ppm, bf, etc.)
- Objective/magnification
- Polarization angle (for multi-angle)
- Annotation name
- Image index
- Image collection number
- XY offsets (microns)
- Flip status
- Parent image relationships

Metadata can be viewed in QuPath's **Image -> Image Properties** panel.

### Sample Name Validation

Sample names are validated for cross-platform filename safety:
- **Allowed**: Letters, numbers, spaces, underscores, hyphens
- **Blocked**: `/ \ : * ? " < > | newlines`
- **Protected**: Windows reserved names (CON, PRN, AUX, NUL, COM1-9, LPT1-9)
- **Automatic sanitization**: Invalid characters replaced with underscores

**Workflows:**
- **Bounded Acquisition**: User specifies sample name (editable, validated)
- **Acquire from Existing Image**: Defaults to current image name without extension (editable)

### Multi-Sample Projects

Projects can now contain multiple samples with distinct names:
- Each sample can have its own name (no longer tied to project name)
- Metadata tracks which images belong to which sample
- Essential for collaborative studies with multiple specimens

</details>

---

<details>
<summary><h2>Calibration Workflows</h2></summary>

### White Balance Calibration (JAI/Prism Cameras)

**Purpose**: Determine per-channel (R,G,B) exposure times needed to achieve neutral white balance at each polarization angle. This calibration is **critical** for prism-based color cameras like JAI.

#### Why Prism-Based Cameras Are Different

**Standard Bayer cameras** capture all color channels with a single exposure time. White balance is achieved through digital gain adjustments after capture.

**Prism-based cameras (JAI, etc.)** use a prism to split light into separate R, G, B sensors. Each channel can have its own exposure time, enabling hardware-level white balance without digital gain artifacts. However, this means:

- Each color channel may need a **different exposure time** to achieve white balance
- Different polarization angles require **different per-channel exposure ratios**
- **Backgrounds must be captured with the same per-channel exposures as acquisitions**, or flat-field correction will be incorrect

#### The Critical Relationship: WB Calibration -> Backgrounds -> Acquisition

For JAI and similar prism-based cameras, these three steps **must use matching exposure settings**:

```
1. WB Calibration  -->  Determines per-channel exposures, saves to YAML
         |
         v
2. Background Collection  -->  Uses same per-channel exposures from YAML
         |                      Captures white/neutral background images
         v
3. Acquisition  -->  Uses same per-channel exposures from YAML
         |           Flat-field correction works correctly
         v
   Properly corrected images
```

**If any step uses different exposures, flat-field correction will over- or under-correct your images.**

#### When to Run White Balance Calibration

- **Required before first use** with a JAI or prism-based camera
- After changing objectives (each objective/detector combination needs its own calibration)
- After hardware changes affecting light path (filters, lamp replacement)
- When images show color cast or uneven color balance across the field

#### Workflow

1. **Position the stage** at a clean, blank area (white reference or empty slide area)
2. In QuPath, go to **Extensions > QP Scope > White Balance Calibration**
3. Select:
   - **Modality**: ppm (or other modality)
   - **Objective**: Your current objective
4. Click **Calibrate**

**What happens:**
- Server iteratively adjusts R, G, B exposures at each polarization angle
- Finds exposure ratios that produce neutral gray (equal R, G, B values)
- Saves calibration to `imageprocessing_{microscope}.yml`:

```yaml
imaging_profiles:
  ppm:
    LOCI_OBJECTIVE_OLYMPUS_20X_POL_001:
      LOCI_DETECTOR_JAI_001:
        angles:
          crossed:
            exposures_ms: {r: 45.2, g: 38.1, b: 52.3}
            gains: {r: 1.0, g: 1.0, b: 1.0}
          uncrossed:
            exposures_ms: {r: 1.2, g: 1.0, b: 1.4}
            gains: {r: 1.0, g: 1.0, b: 1.0}
          positive:
            exposures_ms: {r: 28.5, g: 24.2, b: 31.1}
          negative:
            exposures_ms: {r: 28.3, g: 24.1, b: 30.9}
```

#### After Calibration

Once WB calibration is complete:

1. **Run Background Collection** (see next section) - backgrounds will automatically use the calibrated exposures
2. **Run acquisitions** - the same calibrated exposures will be applied
3. Flat-field correction will work correctly because all three steps use matching exposures

#### White Balance Mode Selection

During acquisition, select a WB mode from the dropdown in the acquisition dialog:

| WB Mode | Description | Use Case |
|---------|-------------|----------|
| **Off** | No white balance applied | Non-JAI cameras, raw imaging |
| **Camera AWB** | Camera auto white balance (one-shot at 90 degrees) | Quick setup, less critical color accuracy |
| **Simple** | Uniform exposure adjustment across all angles | Fast calibration, acceptable for most samples |
| **Per-angle** | Per-angle calibrated exposures from WB calibration | Best color accuracy for PPM, strong birefringence |

#### Automatic JAI Detection

The system automatically detects JAI cameras and:
- **Loads calibration automatically** during background collection
- **Warns you** if no calibration exists for the current objective/detector
- **Enforces explicit WB mode selection** -- no silent defaults

#### Troubleshooting

| Symptom | Cause | Solution |
|---------|-------|----------|
| Color cast in acquired images | WB calibration not run | Run White Balance Calibration for this objective |
| Backgrounds not white | Background collection used wrong exposures | Re-run background collection after WB calibration |
| Over/under-corrected tiles | Background/acquisition exposure mismatch | Ensure all steps use same objective and have calibration |
| "No calibration found" warning | Missing calibration for objective | Run WB calibration for this objective/detector |

### Background Collection

**Purpose**: Acquire flat-field correction images for improved image quality and quantitative analysis.

**Key Features**:
- **Adaptive Exposure Control**: Automatically adjusts exposure times to reach target grayscale intensities (e.g., 245 for PPM 90°, 125 for PPM 0°)
- **Fast Convergence**: Typically achieves target intensity in 2-5 iterations using proportional control algorithm
- **Accurate Metadata**: Records actual exposure times used (not requested values) for reproducibility
- **Modality Support**: Works with all imaging modes (PPM, brightfield, etc.)
- **JAI/Prism Camera Support**: Automatically uses per-channel calibration when available (see below)

**When to Use**:
- Initial microscope setup
- After light source changes or bulb replacement
- When image quality degrades
- For quantitative imaging requiring flat-field correction
- **After running White Balance Calibration** (for JAI/prism cameras)

**Workflow**:
1. Position microscope at clean, blank area (uniform background)
2. Select **"Collect Background Images"** from menu
3. Choose modality, objective, and output folder
4. Review/adjust angles and initial exposure estimates
5. **For JAI cameras**: Verify "Use per-channel white balance" is checked (default: ON)
6. System acquires backgrounds, adjusting exposure automatically
7. Metadata files saved with actual exposure values for each angle

#### Special Considerations for JAI/Prism Cameras

> **Important**: For JAI and other prism-based cameras, you must run [White Balance Calibration](#white-balance-calibration-jaiprism-cameras) **before** collecting backgrounds.

**Per-Channel White Balance Checkbox**:
- Located in the Background Collection dialog
- **Default: Checked (ON)** - recommended for JAI cameras
- When checked: Uses calibrated per-channel (R,G,B) exposures from WB calibration
- When unchecked: Uses unified adaptive exposure (may cause flat-field correction issues)
- **Setting is remembered** between QuPath sessions

**Automatic JAI Detection**:
The system automatically detects JAI cameras and will:
- Load WB calibration automatically, even if checkbox is unchecked
- Warn you if no calibration exists for the current objective
- Force per-channel mode when calibration is available

**Why This Matters**:
Background images must be captured with the **same exposure settings** used during acquisition. For JAI cameras with per-channel exposures, if backgrounds use different exposures, flat-field correction will produce incorrectly colored or intensity-shifted images.

**Verification**: After background collection, the saved images should appear **white/neutral** (similar to the WB calibration verification images). If backgrounds appear colored or gray, re-run WB calibration first.

### Polarizer Calibration (PPM)

**Purpose**: Determine exact hardware offset (`ppm_pizstage_offset`) for PPM rotation stage calibration.

**Key Features**:
- **Two-Stage Calibration**: Coarse sweep to locate minima, then fine sweep for exact hardware positions
- **Hardware Position Detection**: Works directly with encoder counts for precise calibration
- **Automatic Offset Calculation**: Determines the exact hardware position for optical angle reference (0°)
- **Sine Curve Fitting**: Uses `scipy` to fit intensity vs. angle data for validation
- **Comprehensive Report**: Generates text file with exact hardware positions and config recommendations

**When to Use**:
- **CRITICAL**: After installing or repositioning rotation stage hardware
- After reseating or replacing the rotation stage motor
- After optical component changes that affect polarizer alignment
- To recalibrate `ppm_pizstage_offset` in `config_PPM.yml`
- **NOT needed** for routine imaging sessions or between samples

**Two-Stage Calibration Process**:

**Stage 1 - Coarse Sweep:**
- Sweeps full 360° rotation in hardware encoder counts
- User-defined step size (default: 5°, equivalent to 5000 encoder counts for PI stage)
- Identifies approximate locations of 2 crossed polarizer minima (180° apart)
- Takes ~90 seconds at 5° steps

**Stage 2 - Fine Sweep:**
- Narrow sweep around each detected minimum
- Very small steps (0.1°, equivalent to 100 encoder counts)
- Determines exact hardware position of each intensity minimum
- Takes ~20 seconds per minimum (40 seconds total for 2 minima)

**Workflow**:
1. Position microscope at uniform, bright background
2. Select **"Polarizer Calibration (PPM)..."** from menu
3. Configure calibration parameters:
   - Coarse step size (default: 5°; recommended range: 2-10°)
   - Exposure time (default: 10ms; keep short to avoid saturation)
4. Start calibration (~2 minutes total for full two-stage calibration)
5. Review generated report containing:
   - **Exact hardware positions** (encoder counts) for each crossed polarizer minimum
   - **Recommended `ppm_pizstage_offset` value** (hardware position to use as 0° reference)
   - Optical angles relative to recommended offset
   - Intensity statistics and validation data
   - Raw data from both coarse and fine sweeps
6. **Update `config_PPM.yml`** with recommended offset value

**Output Report Includes**:
```
EXACT HARDWARE POSITIONS (CROSSED POLARIZERS)
================================================================================
Found 2 crossed polarizer positions:

  Minimum 1:
    Hardware Position: 50228.7 encoder counts
    Optical Angle: 0.00 deg (relative to recommended offset)
    Intensity: 118.3

  Minimum 2:
    Hardware Position: 230228.7 encoder counts
    Optical Angle: 180.00 deg (relative to recommended offset)
    Intensity: 121.5

Separation between minima: 180000.0 counts (180.0 deg)
Expected: 180000.0 counts (180.0 deg)

CONFIG_PPM.YML UPDATE RECOMMENDATIONS
================================================================================
CRITICAL: Update ppm_pizstage_offset to the recommended value below.
This sets the hardware reference position for optical angle 0 deg.

ppm_pizstage_offset: 50228.7

After updating the offset, you can use the following optical angles:

rotation_angles:
  - name: 'crossed'
    tick: 0   # Reference position (hardware: 50228.7)
    # OR tick: 180   # Alternate crossed (hardware: 230228.7)
  - name: 'uncrossed'
    tick: 90  # 90 deg from crossed (perpendicular)
```

**Important Notes**:
- This calibration determines the **hardware offset itself**, not just optical angles
- The offset value is specific to your rotation stage and optical configuration
- After updating `ppm_pizstage_offset`, the optical angle convention (tick values) remains simple: 0°, 90°, 180°
- Hardware automatically converts: `hardware_position = (tick * 1000) + ppm_pizstage_offset`

### Autofocus Configuration Editor

**Purpose**: Configure per-objective autofocus parameters in an easy-to-use GUI without manually editing YAML files.

**Key Features**:
- **Per-Objective Configuration**: Set different autofocus parameters for each objective (10X, 20X, 40X, etc.)
- **Three Key Parameters**:
  - **n_steps**: Number of Z positions to sample during autofocus (higher = more accurate but slower)
  - **search_range_um**: Total Z range to search in micrometers (centered on current position)
  - **n_tiles**: Spatial frequency - autofocus runs every N tiles during large acquisitions (lower = more frequent but slower)
- **Live Validation**: Warns about extreme values that may cause poor performance
- **Separate Storage**: Settings stored in `autofocus_{microscope}.yml` (e.g., `autofocus_PPM.yml`)
- **Working Copy**: Edit multiple objectives before saving to file

**When to Use**:
- Initial microscope setup
- After changing objectives or optical configuration
- When autofocus performance needs tuning (too slow, not accurate enough, etc.)
- To optimize autofocus frequency for different sample types

**Workflow**:
1. Select **"Autofocus Configuration Editor..."** from menu
2. Select objective from dropdown
3. Edit parameters:
   - **n_steps**: Typical range 5-20 (default: 9-15 depending on objective)
   - **search_range_um**: Typical range 10-50 μm (default: 10-15 μm)
   - **n_tiles**: Typical range 3-10 (default: 5-7)
4. Switch between objectives to edit other settings (changes saved automatically)
5. Click **"Write to File"** to save all settings
6. Click **"OK"** to save and close, or **"Cancel"** to discard unsaved changes

**Parameter Guidance**:
- **Higher magnification** → More n_steps, smaller search_range_um (e.g., 40X: 15 steps, 10 μm range)
- **Lower magnification** → Fewer n_steps, larger search_range_um (e.g., 10X: 9 steps, 15 μm range)
- **Thick samples** → Increase search_range_um
- **Time-critical acquisitions** → Increase n_tiles (less frequent autofocus), decrease n_steps
- **Critical focus quality** → Decrease n_tiles (more frequent autofocus), increase n_steps

**Configuration File Format** (`autofocus_PPM.yml`):
```yaml
autofocus_settings:
  - objective: 'LOCI_OBJECTIVE_OLYMPUS_10X_001'
    n_steps: 9
    search_range_um: 15.0
    n_tiles: 5

  - objective: 'LOCI_OBJECTIVE_OLYMPUS_20X_POL_001'
    n_steps: 11
    search_range_um: 15.0
    n_tiles: 5

  - objective: 'LOCI_OBJECTIVE_OLYMPUS_40X_POL_001'
    n_steps: 15
    search_range_um: 10.0
    n_tiles: 7
```

**First-Time Use**:
- If `autofocus_{microscope}.yml` doesn't exist, editor loads sensible defaults
- Objectives from main config automatically populate
- Save creates the file with all configured objectives

</details>

---

<details>
<summary><h2>Building from Source</h2></summary>

If you want to build the extension yourself (for development or to get the latest changes), follow these steps:

### Prerequisites

- **Java 25+** (JDK, not just JRE)
- **Git** for cloning repositories

### Build Steps

**1. Clone both repositories:**

```bash
git clone https://github.com/uw-loci/qupath-extension-tiles-to-pyramid.git
git clone https://github.com/uw-loci/qupath-extension-qpsc.git
```

**2. Publish tiles-to-pyramid to Maven Local** (required one-time setup):

```bash
cd qupath-extension-tiles-to-pyramid
git checkout v0.7.1
./gradlew publishToMavenLocal
```

This installs the tiles-to-pyramid dependency to your local Maven repository (`~/.m2/repository/`). Check out the version that `build.gradle.kts` in `qupath-extension-qpsc` pins (0.7.1 at the time of writing); the head of `main` is a later version and will not satisfy the build.

**3. Build the QPSC extension:**

```bash
cd qupath-extension-qpsc
./gradlew shadowJar
```

**4. Find the output JAR:**

The built JAR will be at:
```
build/libs/qupath-extension-qpsc-<version>-all.jar
```

The `-all` JAR does not contain tiles-to-pyramid. That extension is installed separately, and QPSC needs it at run time to stitch tiles.

### Troubleshooting Build Issues

**OME Repository Unavailable:**

If you see errors about `repo.openmicroscopy.org` being unreachable:
```
Could not resolve ome:formats-gpl:8.1.1
> No such host is known (repo.openmicroscopy.org)
```

This can happen when the OME artifact server is down. The build configuration has been updated to minimize dependence on this repository, but if issues persist:

1. Ensure you're using the latest version of both repositories (`git pull`)
2. Try building with `--offline` if you've built successfully before:
   ```bash
   ./gradlew shadowJar --offline
   ```

**tiles-to-pyramid Not Found:**

If you see:
```
Could not resolve io.github.uw-loci:qupath-extension-tiles-to-pyramid:0.7.1
```

Make sure you completed Step 2 (publishToMavenLocal) in the tiles-to-pyramid directory, on the `v0.7.1` tag.

### Development in IntelliJ IDEA

For development with hot-reload via QuPath:

1. Clone the [qupath-qpsc-dev](https://github.com/uw-loci/qupath-qpsc-dev) repository (custom QuPath build with QPSC pre-installed)
2. Open as a Gradle project in IntelliJ
3. **Set the Gradle JVM to Java 25** (`Settings -> Build Tools -> Gradle`). QuPath 0.7.0's artifacts require a JVM 25 to resolve; the extension still targets Java 21 bytecode. Getting this wrong is the most common setup failure -- see [INSTALLATION.md](documentation/INSTALLATION.md#development-with-intellij-idea)
4. Run the QuPath main class to launch with the extension

</details>

---

<details>
<summary><h2>File Structure (For Developers)</h2></summary>

```text

qupath-extension-qpsc/
├── .github/
├── .gradle/
├── .idea/
├── build/
├── documentation/
│   ├── tools/              # Individual tool documentation (23 pages)
│   ├── UTILITIES.md         # Utilities overview with links to tool pages
│   ├── WORKFLOWS.md         # Workflows overview with links to tool pages
│   ├── PREFERENCES.md       # All preferences explained
│   └── TROUBLESHOOTING.md   # FAQ and error reference
├── gradle/
├── src/
│   ├── main/
│   │   ├── java/
│   │   │   └── qupath/
│   │   │       └── ext/
│   │   │           └── qpsc/
│   │   │               ├── controller/
│   │   │               ├── modality/
│   │   │               ├── preferences/
│   │   │               ├── service/
│   │   │               ├── ui/
│   │   │               │   └── setupwizard/     # First-time config wizard
│   │   │               ├── utilities/
│   │   │               ├── QPScopeChecks.java
│   │   │               └── QpscExtension.java
│   │   └── resources/
│   │       └── qupath/
│   │           └── ext/
│   │               └── qpsc/
│   │                   └── ui/
│   │                       └── strings.properties
│   └── test/
│       └── java/
│           └── qupath/
│               └── ext/
│                   └── qpsc/
│                       ├── CoordinateTransformationTest.java
│                       ├── QPProjectFunctionsTest.java
│                       └── WorkflowTests.java
├── resources/
│   ├── config_PPM.yml
│   ├── resources_LOCI.yml
│   └── ...
├── heartbeat_client.py
├── build.gradle.kts
├── settings.gradle.kts
├── .gitignore
├── README.md
└── project-structure.txt

```

Legend
controller/ – Main workflow logic for acquisition, bounding box, existing image, etc.

modality/ – Pluggable modality handlers (e.g., PPM) and rotation utilities.

preferences/ – User settings and persistent configuration.

service/ – Abstractions for CLI/Python process integration.

ui/ – User dialogs (JavaFX), UI controllers for user input and feedback.

utilities/ – Helpers for file IO, YAML/JSON, tiling, stitching, etc.

resources/ – Configuration files (YAML), FXML, localizable strings.

test/ – Unit and integration tests.

heartbeat_client.py – Python script for test/integration workflows.



Workflow Overview:
The diagram below illustrates the sequence of operations when a user performs a "Bounded Acquisition" workflow in the QP Scope extension. User input and configuration guide the Java workflow, which orchestrates microscope control via Python scripts, handles asynchronous stitching, and integrates the final OME-TIFF into the QuPath project.
### Bounded Acquisition Workflow
```mermaid
sequenceDiagram
    participant User
    participant Q as QuPath GUI
    participant Ext as QP Scope Extension
    participant WF as BoundedAcquisitionWorkflow
    participant Py as Python CLI (PycroManager)
    participant Stitch as Stitcher
    participant Proj as QuPath Project

    Q->>Ext: Calls QpscExtension.installExtension()
    Ext->>Q: Adds menu item
    User->>Ext: Bounded Acquisition menu item selected
    Ext->>WF: QPScopeController.startWorkflow("boundedAcquisition")

    WF->>User: Show sample setup dialog
    User->>WF: Enter sample/project info
    WF->>User: Show bounding box dialog
    User->>WF: Enter bounding box

    WF->>WF: Read prefs/config\n(Get FOV, overlap, etc)
    WF->>Proj: Create/open QuPath project

    WF->>WF: Write TileConfiguration.txt
    WF->>Py: Launch acquisition CLI (Python)
    Py-->>WF: Output progress (stdout)
    WF->>Q: Update progress bar

    WF->>Stitch: Start stitching (async)
    Stitch->>Proj: Add OME.TIFF to project

    WF->>Q: Show notifications/errors
```

</details>

<details>
<summary><h2>YAML Configuration</h2></summary>
Microscope config: Describes imaging modes, detectors, objectives, stage limits, etc. (config_PPM.yml)

Shared resources: Centralized lookup for hardware IDs (cameras, objectives, stages), e.g., for multi-microscope setups (resources/resources_LOCI.yml).

</details>

<details>
<summary><h2>Development & Testing</h2></summary>
Workflows are in controller/. GUI dialogs are in ui/.

Unit tests use JUnit and Mockito. See src/test/ for examples.

Extending: Add new dialogs, Python commands, or custom modalities by implementing a `ModalityHandler` and registering it via `ModalityRegistry.registerHandler`.

</details>

<details>
<summary><h2>Future Plans</h2></summary>

The following features and improvements are planned for upcoming releases:

**Documentation & Onboarding**:
- **Configuration templates**: Annotated YAML examples for common microscope setups
- **Quickstart guide**: Step-by-step tutorial for first-time acquisition
- **Video tutorials**: Installation and workflow walkthroughs

**Additional Improvements**:
- Pre-built JAR releases via GitHub Actions
- Expanded troubleshooting documentation

</details>

---

<details>
<summary><h2>Troubleshooting</h2></summary>

**Common Issues:**

| Problem | Likely Cause | Solution |
|---------|--------------|----------|
| "QP Scope" menu doesn't appear | Extension not loaded | Verify both JAR files are in extensions folder, restart QuPath |
| "Cannot connect to server" | Python server not running | Start the Python microscope server before acquisition |
| Stage won't move | Micro-Manager not configured | Check Micro-Manager can control your stage independently |
| Timeouts during acquisition | Network/heartbeat issue | Check Python script heartbeat, adjust timeout settings |
| Stitching fails | tiles-to-pyramid missing | Install the [tiles-to-pyramid extension](https://github.com/uw-loci/qupath-extension-tiles-to-pyramid) |

**For detailed troubleshooting**, see the comprehensive [Troubleshooting Guide](documentation/TROUBLESHOOTING.md) with:
- Quick diagnostic checklist
- FAQ organized by category
- Error message reference
- Configuration validation tips
- Log file interpretation guide

</details>

---

## Detailed Documentation

**Overview pages:**

| Document | Description |
|----------|-------------|
| **[Utilities Reference](documentation/UTILITIES.md)** | Overview of all utilities with links to individual tool pages |
| **[Workflows Guide](documentation/WORKFLOWS.md)** | Overview of all acquisition workflows with links to individual pages |
| **[Preferences Reference](documentation/PREFERENCES.md)** | All QPSC preferences explained with recommendations |
| **[Troubleshooting Guide](documentation/TROUBLESHOOTING.md)** | Comprehensive FAQ, error messages, and diagnostic procedures |

**Individual tool documentation** (in `documentation/tools/`):

| Tool | Page |
|------|------|
| Acquisition Wizard | [acquisition-wizard.md](documentation/tools/acquisition-wizard.md) |
| Bounding Box Acquisition | [bounded-acquisition.md](documentation/tools/bounded-acquisition.md) |
| Existing Image Acquisition | [existing-image-acquisition.md](documentation/tools/existing-image-acquisition.md) |
| Microscope Alignment | [microscope-alignment.md](documentation/tools/microscope-alignment.md) |
| Live Viewer | [live-viewer.md](documentation/tools/live-viewer.md) |
| Camera Control | [camera-control.md](documentation/tools/camera-control.md) |
| Stage Map | [stage-map.md](documentation/tools/stage-map.md) |
| Communication Settings | [server-connection.md](documentation/tools/server-connection.md) |
| Background Collection | [background-collection.md](documentation/tools/background-collection.md) |
| White Balance Calibration | [white-balance-calibration.md](documentation/tools/white-balance-calibration.md) |
| WB Comparison Test | [wb-comparison-test.md](documentation/tools/wb-comparison-test.md) |
| Noise Characterization | [noise-characterization.md](documentation/tools/noise-characterization.md) |
| Autofocus Editor | [autofocus-editor.md](documentation/tools/autofocus-editor.md) |
| Autofocus Benchmark | [autofocus-benchmark.md](documentation/tools/autofocus-benchmark.md) |
| Setup Wizard | [setup-wizard.md](documentation/tools/setup-wizard.md) |
| **PPM Tools** | **See [qupath-extension-ppm documentation](https://github.com/uw-loci/qupath-extension-ppm/tree/master/documentation)** |

---

## Getting Help

- **Report a Bug**: Use the built-in **Report a Bug** tool (Extensions > QP Scope > Report a Bug...) to submit bug reports directly to the issue tracker. No GitHub account needed — includes optional system info, logs, and screenshots. See [Report a Bug](documentation/UTILITIES.md#report-a-bug) for details.
- **Troubleshooting Guide**: [documentation/TROUBLESHOOTING.md](documentation/TROUBLESHOOTING.md) - Comprehensive FAQ and error reference
- **GitHub Issues**: [GitHub Issues](https://github.com/uw-loci/qupath-extension-qpsc/issues) - Browse, search, and manually create issues
- **General support and feature requests**: post on the [image.sc forum](https://forum.image.sc/) with the `#qupath` tag and mention `@Mike_Nelson` to flag the topic for my attention
- **Micro-Manager Help**: [Micro-Manager Documentation](https://micro-manager.org/wiki/Documentation)

**When reporting bugs:**
- Use the built-in **Report a Bug** tool when possible — it automatically includes system info and logs
- Include clear steps to reproduce the problem
- Attach relevant log excerpts if needed (see [Troubleshooting Guide](documentation/TROUBLESHOOTING.md#log-files-and-diagnostics))

---

## License

This project is licensed under the Apache License 2.0 - see the [LICENSE](LICENSE) file for details.

## Citation

If you use QPSC in published work, please cite:
- The [QuPath platform](https://qupath.github.io/)
- This repository

## Acknowledgments

Developed by [LOCI](https://eliceirilab.org/), University of Wisconsin-Madison.

With thanks to the QuPath community and everyone contributing to open-source microscopy software.

## AI-Assisted Development

This project was developed with assistance from [Claude](https://claude.ai) (Anthropic). Claude was used as a development tool for code generation, architecture design, debugging, and documentation throughout the project.