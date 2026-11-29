# QPSC Installation Guide

## Overview

**QPSC (QuPath Scope Control)** is an extension for [QuPath](https://qupath.github.io/) that lets you control your microscope directly from QuPath. You draw regions of interest in QuPath, and QPSC automatically moves the stage, acquires tiled images, stitches them into pyramidal whole-slide images, and adds them back to your project. The system connects QuPath (Java) to your microscope hardware through a Python socket server that uses [Pycro-Manager](https://pycro-manager.readthedocs.io/) and [Micro-Manager](https://micro-manager.org/).

**What you will need:**

- A Windows PC connected to your microscope (primary platform)
- QuPath 0.7.0+
- Micro-Manager 2.0+ configured for your hardware
- Python 3.10+
- About 30 minutes for full setup (assuming Micro-Manager is already configured)

No microscope yet? Steps 1, 3 and 4 are enough to try QPSC on the bundled **demo
microscope** -- see [Try It Without a Microscope](#try-it-without-a-microscope-optional).

---

## System Requirements

| Component           | Minimum Version | Notes                                           |
|---------------------|-----------------|--------------------------------------------------|
| Operating System    | Windows 10+     | Primary platform. Linux has limited testing. macOS is untested. |
| Java (JDK)         | 21+             | Required for QuPath 0.7.0 and for building from source |
| QuPath              | 0.7.0+          | Download from https://qupath.github.io/          |
| Micro-Manager       | 2.0+            | Download from https://micro-manager.org/          |
| Python              | 3.10+           | Required for the microscope server and all Python packages |
| pip                 | Latest           | Python package installer (comes with Python)     |
| Git                 | Latest           | Required for `pip install git+https://...` commands |

**Hardware Requirements:**

- Motorized XY microscope stage (controlled via Micro-Manager)
- Digital camera compatible with Micro-Manager
- Optional: Motorized Z-stage for autofocus
- Optional: Rotation stage for polarized imaging (PPM)

---

## Step 1: Install QuPath

1. Download QuPath 0.7.0 or later from https://qupath.github.io/
2. Run the installer for your platform.
3. Launch QuPath to confirm it opens correctly.

You should see the QuPath main window with menus across the top. No project needs to be open yet.

For detailed QuPath installation help, see the [QuPath documentation](https://qupath.readthedocs.io/).

---

## Step 2: Install Micro-Manager

1. Download Micro-Manager 2.0 from https://micro-manager.org/Download_Micro-Manager_Latest_Release
2. Run the installer.
3. Launch Micro-Manager and configure your hardware devices (camera, stage, etc.) using the Hardware Configuration Wizard.

**Important:** Micro-Manager must be fully configured and able to control your hardware before proceeding with QPSC setup. You should be able to:

- Move the XY stage using the Stage Control window
- Snap an image from your camera
- (If applicable) Move the Z-stage

We do not cover Micro-Manager device configuration here. See the [Micro-Manager documentation](https://micro-manager.org/Micro-Manager_Configuration_Guide) for hardware setup instructions.

---

## Step 3: Install Python Packages

QPSC requires four Python packages that handle microscope communication, hardware control, and image processing. Install them in the order shown below (the order matters because of dependencies).

### 3.1 Create a virtual environment (recommended)

```bash
python -m venv venv_qpsc
```

Activate it:

```bash
# Windows (PowerShell)
venv_qpsc\Scripts\Activate.ps1

# Windows (Command Prompt)
venv_qpsc\Scripts\activate.bat

# Linux / macOS
source venv_qpsc/bin/activate
```

You should see `(venv_qpsc)` at the beginning of your command prompt.

### 3.2 Install the four packages

**Option A: Install from GitHub (recommended for most users)**

```bash
# 1. ppm-library (PPM calibration, birefringence, hue analysis - OPTIONAL, no hardware dependencies)
pip install git+https://github.com/uw-loci/ppm_library.git

# 2. microscope-control (hardware abstraction layer via Pycromanager)
pip install git+https://github.com/uw-loci/microscope_control.git

# 3. microscope-imageprocessing (background correction, TIFF I/O, Z-stack projections, debayering)
pip install git+https://github.com/uw-loci/microscope_imageprocessing.git

# 4. microscope-command-server (socket server - depends on all above)
pip install git+https://github.com/uw-loci/microscope_command_server.git
```

**Option B: Clone and install in editable mode (for developers)**

```bash
git clone https://github.com/uw-loci/ppm_library.git
cd ppm_library
pip install -e .
cd ..

git clone https://github.com/uw-loci/microscope_control.git
cd microscope_control
pip install -e .
cd ..

git clone https://github.com/uw-loci/microscope_imageprocessing.git
cd microscope_imageprocessing
pip install -e .
cd ..

git clone https://github.com/uw-loci/microscope_command_server.git
cd microscope_command_server
pip install -e .
cd ..
```

### 3.3 Verify installation

Run these commands to confirm all four packages installed correctly:

```bash
python -c "import ppm_library; print('ppm_library: OK')"
python -c "import microscope_control; print('microscope_control: OK')"
python -c "import microscope_imageprocessing; print('microscope_imageprocessing: OK')"
python -c "import microscope_command_server; print('microscope_command_server: OK')"
```

You should see four "OK" lines with no errors. If you see `ModuleNotFoundError`, check that your virtual environment is activated and re-run the pip install commands.

### 3.4 Troubleshooting Python installation

**Problem: `ModuleNotFoundError: No module named 'cv2'`**

Install OpenCV manually:
```bash
pip install opencv-python
```

**Problem: `pip install git+https://...` fails**

Make sure Git is installed and available on your PATH:
```bash
git --version
```
If this command fails, install Git from https://git-scm.com/

---

## Step 4: Install the QPSC Extension JAR

### Option A: Download from GitHub Releases (simplest)

1. Go to https://github.com/uw-loci/qupath-extension-qpsc/releases
2. Download the latest `qupath-extension-qpsc-<version>-all.jar` file.
   The `-all` suffix means this is a "fat JAR" that bundles QPSC's own dependencies.
   It does **not** include the `qupath-extension-tiles-to-pyramid` stitching
   extension -- that is a separate JAR you must install as well (see Step 4b). QPSC
   loads and runs without it, but it cannot create final stitched images and warns
   you at startup.

### Option B: Build from source

See the [For Developers: Building from Source](#for-developers-building-from-source) section at the end of this guide.

### Step 4b: Install the tiles-to-pyramid stitching extension

Required to turn acquired tiles into final stitched images. Without it, acquisition
and analysis still run, but no stitched output is produced and QPSC shows a
"Stitching unavailable" warning at startup.

1. Go to https://github.com/uw-loci/qupath-extension-tiles-to-pyramid/releases
2. Download the latest `qupath-extension-tiles-to-pyramid-<version>-all.jar`.
3. Place it in the same QuPath `extensions/` folder as QPSC and restart QuPath.

When installing QPSC from the QPSC extension catalog, install tiles-to-pyramid from
the same catalog so both stay in sync.

### Install the JAR in QuPath

**Method 1 (drag and drop):**

1. Launch QuPath.
2. Drag the `.jar` file into the open QuPath window.
3. QuPath will ask to copy it to the extensions folder. Click **Yes**.

**Method 2 (manual copy):**

1. Find your QuPath extensions folder:
   - In QuPath, go to **Edit -> Preferences -> Extensions**
   - Note the "Extensions directory" path
   - If no directory is set, click **Set extension directory** and choose a folder
2. Copy the `.jar` file into that folder.

### Verify

1. Restart QuPath after installing the JAR.
2. Look for the **"QP Scope"** menu in the menu bar (between the other menus).

You should see "QP Scope" as a top-level menu. If it does not appear, verify the JAR is in the correct extensions folder and restart QuPath.

---

## Try It Without a Microscope (optional)

QPSC ships a simulated microscope. It needs Steps 1, 3 and 4 only: QuPath, the Python
packages and the two JARs. No Micro-Manager, no hardware, no Setup Wizard. Use it to learn
the dialogs before booking scope time, to check an install on a new PC, or to reproduce a
bug for a report.

**If you installed the Python packages in a virtual environment (Step 3.1), QPSC will not
find the server program the first time.** Expect the dialog *QPSC could not start the
microscope command server*. Step 2 below says what to do.

1. Choose **Extensions -> QP Scope -> Utilities -> Microscope Configuration -> Connect to a Demo Microscope...**. Starting the server
   takes a few seconds (QPSC waits up to a minute). When it is up, a notification reads
   *Started the demo server and connected.* and the Live Viewer opens.
2. If the dialog *QPSC could not start the microscope command server* appears instead, click
   **Locate server program...** and pick `venv_qpsc\Scripts\microscope-command-server`
   (Windows) or `venv_qpsc/bin/microscope-command-server` (Linux/macOS). QPSC remembers the
   choice as the *Server launcher* preference, starts the server, and connects.
3. If QPSC asks *Point the server connection at this computer?*, click **Use localhost**. It
   means Communication Settings pointed at another computer; the demo server runs on this
   one. Set the host back when you return to the real microscope.
4. Click **Live: OFF** at the top left of the Live Viewer. It turns green, reads **Live: ON**,
   and shows a virtual H&E slide: pink is eosin-stained stroma with darker wavy collagen
   fibers, the small dark purple spots are nuclei, purple rings around a pale center are
   glands, red-dotted bands are blood vessels, and near-white is bare glass (or fat, where
   thin pink lines outline the fat cells). No two fields look alike, so you can tell which
   way the stage moved. The stage starts at the slide
   center, which is tissue, but best focus there is at about Z = +4 um, so the first frame is
   slightly soft: click **Autofocus**. The arrow buttons on the **Navigate** tab pan across
   the slide. Tissue sits in islands a few millimeters across, and about half the slide is
   glass.
5. Optional: **Extensions -> QP Scope -> Acquisition controls -> Stage Map** shows the slide
   outline with the stage crosshair at its center.
6. Optional: **Extensions -> QP Scope -> Acquisition controls -> Bounded Acquisition** acquires
   and stitches tiles. A worked example: Sample Name `DemoSample01`; **Center Point + Size**
   with Center X `0`, Center Y `0`, Width `2000`, Height `2000` (the preview reads *Tile Grid:
   8 x 8 = 64 tiles*); **Flat-field correction** set to **None**; **Start Acquisition**. About
   70 s later `DemoSample01_0.0_001.ome.tif` (3737 x 3737 px at 0.65 um/px) appears in the
   project.

Only the hardware is simulated. The connection, autofocus, tiled acquisition and
stitching run the same code as a real microscope. The demo is a 10x objective looking at a
40 x 20 mm slide centered on the stage origin; beyond it the camera sees bare glass.
Brightfield uses a 512 x 512 color camera (0.65 um/px, a 333 x 333 um field). The
**Modality** list on the Live Viewer's **Camera** tab also offers **Fluorescence** (four
channels, DAPI to Cy5) and **lcpolscope** (five LC-PolScope states, with retardance and
orientation reconstructed from them) on a 640 x 512 monochrome camera (0.586 um/px); see
[Connect to a Demo Microscope](UTILITIES.md#connect-to-a-demo-microscope). The slide pattern is fixed, so the
same stage position always shows the same tissue, and each frame adds simulated read noise.
The Stage Map also draws the virtual slide as an overview image under the slide outline, so you can
see where the tissue lies relative to the stage.
What the simulation leaves out is listed in the
[server README](https://github.com/uw-loci/microscope_command_server#demo-mode---demo).

![Live Viewer on the demo microscope: Live: ON, a pink virtual H&E slide with purple nuclei at 10x, Exposure 10 ms, Demo lamp 25](images/Docs_DemoMicroscope_LiveViewer.png)

![Stage Map on the demo microscope: one slide outline labeled Slide 1 with the stage crosshair at its center, Source set to Demo](images/Docs_DemoMicroscope_StageMap.png)

Already have the server environment open? Run the server there, then choose the menu item.
QPSC connects to a demo server that is already listening instead of starting one. It asks
the server for its camera first and refuses one with a real camera, so the demo
configuration never reaches a real microscope:

```bash
microscope-command-server --demo
```

**Where things go.** The demo configuration is extracted once to
`<QuPath user directory>/qpsc-demo-microscope/` (`config_Demo.yml` with its autofocus,
imageprocessing and resources files) and selected as the Microscope Config File. Your edits
to those files survive updates, unless an update ships a newer demo: then the old files move
to a `previous-<date>` folder beside the new ones. Delete the folder for a fresh copy. Acquired tiles and the
stitched image go into the project, as on a real scope. A server QPSC started is stopped when
QuPath exits. To return to a real microscope, set **Edit -> Preferences -> QuPath SCope ->
Microscope Config File** to your own `config_<scope>.yml` and accept the Switch Microscope
offer, or choose **Extensions -> QP Scope -> Utilities -> Microscope Configuration -> Switch
Microscope...**, or run the Setup Wizard below. Problems and their messages are in
[Troubleshooting: Demo microscope](TROUBLESHOOTING.md#demo-microscope).

---

## Step 5: Create Configuration Files (Setup Wizard)

QPSC needs YAML configuration files that describe your microscope hardware (objectives, cameras, stage limits, imaging modalities, etc.). The **Setup Wizard** walks you through creating these files.

![Setup Wizard welcome step](images/Docs_SetupWizard_Welcome.png)

### Launch the Setup Wizard

1. In QuPath, go to **Extensions -> QP Scope -> Setup Wizard**
   - Note: The wizard also appears automatically the first time you try to use QPSC if no valid configuration is found.

### Walk through the 7 wizard steps

| Step | Name                | What you configure                                                        |
|------|---------------------|---------------------------------------------------------------------------|
| 1    | Welcome             | Output directory for config files, microscope name, microscope type       |
| 2    | Hardware            | Objectives and detectors (cameras) - select from the LOCI resource catalog or define custom entries |
| 3    | Pixel Size          | Pixel size (um/pixel) for each objective + detector combination           |
| 4    | Stage               | Stage ID and XYZ travel limits (min/max in micrometers)                   |
| 5    | Modalities          | Imaging modes (brightfield, PPM, laser scanning/SHG, fluorescence) with modality-specific settings (rotation angles, laser/PMT/Pockels cell parameters, etc.) |
| 6    | Server Connection   | Host and port for the Python microscope_command_server (default: localhost:5000) |
| 7    | Review              | Summary of all settings - review and confirm before writing files         |

### What gets created

After completing the wizard, YAML configuration files are written to the directory you chose in Step 1. These typically include:

- `config_<MicroscopeName>.yml` - Main microscope configuration (objectives, detectors, stage, modalities)
- `resources_LOCI.yml` - Shared hardware resource definitions (if using LOCI catalog entries)

You should see a confirmation message listing the files that were created. The wizard also updates your QuPath QPSC preferences to point to these new configuration files.

---

## Step 6: Start the Python Server

The Python server bridges QuPath and your microscope hardware. It must be running whenever you use QPSC for acquisition.

### Prerequisites

- Micro-Manager must be running with your hardware configuration loaded
- Your Python virtual environment must be activated

### Start the server

```bash
# Option 1: Entry point command (note: hyphens, not underscores)
microscope-command-server

# Option 2: Python module syntax
python -m microscope_command_server.server.qp_server
```

### Expected output

You should see output similar to:

```
INFO - Starting microscope command server on 0.0.0.0:5000
INFO - Connecting to Micro-Manager...
INFO - Connected to Micro-Manager core
INFO - Server ready. Waiting for connections...
```

The server is now listening for commands from QuPath. Leave this terminal window open.

### Troubleshooting server startup

**Problem: `OSError: [Errno 48] Address already in use` (or `[WinError 10048]`)**

Another process is using port 5000. Find and stop it:

```bash
# Windows
netstat -ano | findstr :5000

# Linux / macOS
lsof -i :5000
```

Or change the port in both the server startup and QuPath's QPSC communication settings.

**Problem: `ModuleNotFoundError: No module named 'microscope_command_server'`**

Your virtual environment is not activated, or the package is not installed. Activate your environment and verify with:

```bash
pip show microscope-command-server
```

**Problem: Server starts but cannot connect to Micro-Manager**

Make sure Micro-Manager is running and has loaded a hardware configuration. The server uses Pycro-Manager to communicate with Micro-Manager, which requires MM to be open.

---

## Step 7: Verify Installation

With the Python server running, test the full connection from QuPath.

### Test the connection

1. Open QuPath with the QPSC extension loaded.
2. Go to **Extensions -> QP Scope -> Communication Settings**
3. Verify the host and port match your server settings:
   - **Host**: `localhost` (or the IP address if the server is on a different machine)
   - **Port**: `5000` (default)
4. Click **"Test Connection"**

### Expected result

- A green status indicator and a message confirming the connection was successful.
- The log area shows the server response.

### If the test fails

| Symptom                          | Check                                                      |
|----------------------------------|------------------------------------------------------------|
| Connection refused               | Is the Python server running? Check the server terminal.   |
| Connection timed out             | Is the host/port correct? Is a firewall blocking port 5000?|
| Server responds but stage fails  | Is Micro-Manager running with hardware loaded?             |

### Recommended first test

Once the connection is verified, use the **Live Viewer** to confirm end-to-end functionality:

1. Go to **Extensions -> QP Scope -> Live Viewer**
2. You should see a live camera feed from your microscope.
3. Use the stage control arrows to move the stage.

If you see a camera image and can move the stage, your QPSC installation is complete and working.

---

<details>
<summary><h2>For Developers: Building from Source</h2></summary>

If you want to build the extension yourself (for development or to get the latest unreleased changes), follow these steps.

### Prerequisites

- **Java 25 JDK** (not just JRE) - download from https://adoptium.net/. QuPath 0.7.0's published artifacts require a JVM 25 to resolve, even though QuPath itself runs on Java 21; both CI workflows use Temurin 25.
- **Git** for cloning repositories

### Clone repositories

```bash
git clone https://github.com/uw-loci/qupath-extension-tiles-to-pyramid.git
git clone https://github.com/uw-loci/qupath-extension-qpsc.git
```

### Build tiles-to-pyramid first (one-time setup)

The QPSC extension depends on tiles-to-pyramid. You must publish it to your local Maven repository before building QPSC:

```bash
cd qupath-extension-tiles-to-pyramid
./gradlew publishToMavenLocal
```

This installs the dependency to `~/.m2/repository/`. You only need to do this once (or again if you update tiles-to-pyramid).

### Build the QPSC extension

```bash
cd qupath-extension-qpsc
./gradlew shadowJar
```

The built JAR will be at:

```
build/libs/qupath-extension-qpsc-0.4.0-all.jar
```

Copy this file to your QuPath extensions folder (see Step 4 above).

### Python packages for development

For development, install all Python packages in editable mode so your changes take effect immediately:

```bash
cd ppm_library
pip install -e .
cd ..

cd microscope_control
pip install -e .
cd ..

cd microscope_imageprocessing
pip install -e .
cd ..

cd microscope_command_server
pip install -e .
cd ..
```

### Build troubleshooting

**"Could not resolve io.github.uw-loci:qupath-extension-tiles-to-pyramid"**

You need to publish tiles-to-pyramid to Maven Local first. Run `./gradlew publishToMavenLocal` in the `qupath-extension-tiles-to-pyramid` directory.

**"Could not resolve ome:formats-gpl" or OME repository errors**

The OME artifact server may be temporarily down. Try:

```bash
# If you have built successfully before, use cached dependencies
./gradlew shadowJar --offline
```

Or pull the latest code (`git pull` in both repos) which includes fallback repository URLs.

### Development with IntelliJ IDEA

For development with hot-reload via QuPath, clone the [qupath-qpsc-dev](https://github.com/uw-loci/qupath-qpsc-dev) repository (custom QuPath build with QPSC pre-installed), open it as a Gradle project in IntelliJ IDEA, and run the QuPath main class to launch with the extension loaded.

After cloning the extension, IntelliJ requires a few configuration steps to build correctly with Gradle.

#### 1. Set the Gradle JVM to Java 25 (Critical)

This is the most common source of build errors. Gradle uses its own JVM setting, separate from the Project SDK, and **it must be Java 25** -- not 21, and not "any JDK 17+".

Go to:
`File -> Settings -> Build, Execution, Deployment -> Build Tools -> Gradle`

Set **Gradle JVM** to **Java 25**.

> **Why 25 when QuPath itself runs on Java 21?** QuPath 0.7.0 publishes its Maven artifacts with `org.gradle.jvm.version=25`, so dependency *resolution* needs a JVM 25. The extension still compiles to Java 21 bytecode (`options.release = 21` in `build.gradle.kts`) so the jar loads on QuPath's Java 21 runtime. Both CI workflows use Temurin 25 -- if your local build disagrees with CI, this setting is the first thing to check.

> **Common errors if this is wrong:**
> ```
> No matching variant of org.qupath:qupath-core:0.7.0 was found.
> ... required a runtime of a library compatible with Java 21,
> ... but the library requires a runtime compatible with Java 25
> ```
> or, on a much older JDK:
> ```
> Dependency requires at least JVM runtime version 11. This build uses a Java 8 JVM.
> ```
> Both mean Gradle is running on the wrong JDK. Fix the Gradle JVM setting above -- changing only the Project SDK will not help.

#### 2. Set the Project SDK

Go to:
`File -> Project Structure -> Project`

Set the **SDK** to **Java 25**, matching the Gradle JVM above.

#### 3. Install a JDK if Needed

If Java 25 is not listed in either dropdown, IntelliJ can download one for you:

1. In either dropdown, select **"Download JDK..."**
2. Choose **Version: 25**, **Vendor: Eclipse Temurin** (matching CI) or Amazon Corretto
3. Click **Download**

Alternatively, install manually from [Adoptium Temurin](https://adoptium.net/) and point IntelliJ to the installation directory.

#### 4. Sync and Build

After updating JDK settings:

1. Click the **Reload Gradle** button in the Gradle tool window, or go to `File -> Sync Project with Gradle Files`
2. Run `./gradlew build` from the terminal or use the Gradle tool window in IntelliJ

> **Note on `gradle.properties`:** this file is gitignored, so a fresh clone does not have one. If you create one to pin `org.gradle.java.home`, remember the path is machine-specific -- it will not carry to another system, which is exactly why it is not committed.

#### 5. Create the QuPath Run Configuration

The dev build launches through Gradle's `run` task, which lives on the **root** project (the root
`build.gradle.kts` applies `qupath.application-conventions`).

`Run -> Edit Configurations -> + -> Gradle`, then:

| Field | Value |
|---|---|
| Name | `QuPath` (anything) |
| Run | `run` |
| Gradle project | the **absolute path** to your clone, e.g. `C:\qpsc-extension\qupath-qpsc-dev` |

> **Always pick the Gradle project with the folder icon -- do not type the project name.** The field
> stores an absolute path internally but *displays* only the project's name, so a correct config and a
> broken one look identical in the dialog. If you type `qupath` (which is `rootProject.name` in
> `settings.gradle.kts`), IntelliJ treats it as a relative path and resolves it against your user home:
>
> ```
> The specified project directory 'C:\Users\<you>\qupath' does not exist.
> ```
>
> That message comes from Gradle itself, not QuPath. The giveaway is the path shape --
> `%USERPROFILE%` + `\qupath` -- pointing at a directory you never created. Replace the field with the
> full path to the clone.

If the folder picker offers nothing, the build is not linked: in the **Gradle** tool window click **+**
(Link Gradle Project), select `<clone>/settings.gradle.kts`, let it sync, then set the field. A sync
that fails outright is usually the Gradle JVM (step 1) rather than anything about the run configuration.

</details>

---

<details>
<summary><h2>Adding New Hardware</h2></summary>

If you need to support new microscope hardware beyond what was configured in the Setup Wizard, here is a summary of what to update.

### Adding new devices in Micro-Manager

New hardware devices (cameras, stages, filter wheels, etc.) must first be configured in Micro-Manager using its Hardware Configuration Wizard. QPSC does not manage device drivers -- it communicates with whatever Micro-Manager exposes.

### Updating YAML configuration files

After adding devices in Micro-Manager, update the QPSC configuration files (typically in the directory you chose during Setup Wizard Step 1):

- **`config_<Microscope>.yml`** - Add new objectives, detectors, or stage settings. Each device is referenced by a hardware ID string.
- **`resources_LOCI.yml`** (if using the LOCI resource system) - Add entries for new hardware components. This file acts as a shared catalog so that multiple microscopes can reference the same hardware definitions.

Hardware IDs in the config file must match exactly what Micro-Manager reports. For example, if Micro-Manager names your camera "Hamamatsu_C15440", that exact string is used in the YAML configuration.

### When you need to modify the Python server

You will need to modify the Python code if your new hardware requires:

- **Custom camera property handling** (e.g., per-channel exposure control for multi-sensor cameras) -> modify `microscope_control/hardware/pycromanager.py`
- **Custom stage behavior** (e.g., non-standard coordinate systems, encoder-based positioning) -> modify `microscope_control/hardware/pycromanager.py`
- **New server commands** (e.g., a new calibration routine) -> modify `microscope_command_server/server/qp_server.py`
- **New acquisition workflow logic** -> modify `microscope_command_server/acquisition/workflow.py`

### Where to find key files

| Purpose                          | Repository                  | Key file(s)                              |
|----------------------------------|-----------------------------|------------------------------------------|
| Microscope config (YAML)         | microscope_configurations   | `config_*.yml`, `resources/resources_LOCI.yml` |
| Hardware control (Python)        | microscope_control          | `hardware/pycromanager.py`               |
| Server command routing (Python)  | microscope_command_server   | `server/qp_server.py`                    |
| Acquisition workflows (Python)   | microscope_command_server   | `acquisition/workflow.py`                |
| QuPath extension (Java)          | qupath-extension-qpsc       | `config/MicroscopeConfigManager.java` |

For most new-hardware scenarios, you only need to update the YAML config files. Python or Java changes are only necessary if the new hardware requires behavior not already supported by the existing abstractions.

</details>

---

## Quick Reference: GitHub Repositories

| Repository                     | URL                                                           | Description                  |
|--------------------------------|---------------------------------------------------------------|------------------------------|
| qupath-extension-qpsc          | https://github.com/uw-loci/qupath-extension-qpsc             | Main QuPath extension (Java) |
| microscope_command_server      | https://github.com/uw-loci/microscope_command_server          | Python socket server         |
| microscope_imageprocessing     | https://github.com/uw-loci/microscope_imageprocessing         | Image processing (background correction, TIFF I/O, Z-stack projections, debayering) |
| microscope_control             | https://github.com/uw-loci/microscope_control                 | Hardware abstraction layer   |
| ppm_library                    | https://github.com/uw-loci/ppm_library                       | PPM calibration and analysis (optional) |
| qupath-extension-tiles-to-pyramid | https://github.com/uw-loci/qupath-extension-tiles-to-pyramid | Image stitching extension    |

---

## Next Steps

Installation complete! Choose your path:

- **[Brightfield / PPM Quick Start](QUICKSTART-BF.md)** -- First acquisition with a standard camera
- **[Laser Scanning / SHG Quick Start](QUICKSTART-LSM.md)** -- First acquisition with multiphoton or confocal
- **[Workflows Guide](WORKFLOWS.md)** -- Overview of all acquisition workflows
