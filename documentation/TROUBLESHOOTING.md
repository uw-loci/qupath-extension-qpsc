# QPSC Troubleshooting Guide & FAQ

**Last Updated:** May 10, 2026
**Target Audience:** Pathologists, researchers, and microscopy users
**Skill Level:** All levels (clear explanations provided)

---

## Table of Contents

1. [Quick Diagnostic Checklist](#quick-diagnostic-checklist)
2. [Getting Started Troubleshooting](#getting-started-troubleshooting)
3. [FAQ by Category](#faq-by-category)
4. [Error Messages Reference](#error-messages-reference)
5. [Component-by-Component Troubleshooting](#component-by-component-troubleshooting)
6. [Configuration Validation](#configuration-validation)
7. [Log Files and Diagnostics](#log-files-and-diagnostics)

---

## Quick Diagnostic Checklist

**Before starting any acquisition, verify ALL of these are working:**

- [ ] **Micro-Manager is running** and shows live camera view
- [ ] **Python server is running** (command window should be open with "Server started" message)
- [ ] **QuPath is open** with QPSC extension loaded (check Extensions menu)
- [ ] **Microscope hardware is initialized** in Micro-Manager (stage, camera, rotation stage if using PPM, laser/PMT/scan engine if using SHG)
- [ ] **Configuration files exist** in the correct location (config_<name>.yml, resources_LOCI.yml)
- [ ] **Project folder exists** or you have permission to create one

**Quick Test:** Use Extensions > QPSC > Utilities > Microscope Configuration > Communication Settings to verify communication between all components.

---

## Getting Started Troubleshooting

### Where to Look First

**1. Check the error dialog** - QuPath will show clear error messages with recommended actions

**2. Check QuPath logs** - Most helpful information:
   - Location: `<QuPath-Directory>/logs/qpsc/qpsc-acquisition.log`
   - Look for ERROR and WARN messages near the time of the problem

**3. Check Python server console** - If you see errors there, the server crashed or has issues

**4. Check Micro-Manager** - If Micro-Manager is frozen or showing errors, restart it first

### Most Common Issues (90% of problems)

1. **Python server not running** - Start it before using QPSC
2. **Micro-Manager not started** - Launch Micro-Manager first
3. **Hardware not initialized** - Load hardware configuration in Micro-Manager
4. **Wrong configuration file** - Check file paths in microscope config
5. **Missing pixel calibration** - Image metadata lacks pixel size information

---

## FAQ by Category

### Installation & Setup

#### Q: Where do I install the QPSC extension?

**A:** Copy `qupath-extension-qpsc-0.3.0-all.jar` to your QuPath extensions folder:
- **Windows:** `C:\Users\<YourName>\QuPath\extensions\`
- **Mac:** `~/Library/Application Support/QuPath/extensions/`
- **Linux:** `~/.qupath/extensions/`

Then restart QuPath.

#### Q: How do I know if the extension loaded correctly?

**A:** Check the Extensions menu - you should see "QPSC" with options like "Bounded Acquisition", "Acquire from Existing Image", etc. If not:
1. Check the extensions folder contains the .jar file
2. Look at QuPath console for error messages on startup
3. Verify you're using QuPath 0.7.0 or newer

#### Q: I see a "Stitching unavailable" warning dialog at startup

**A:** QuPath SCope could not find the `qupath-extension-tiles-to-pyramid` extension,
which handles image stitching. The extension still loads and runs -- analysis,
utilities, and the offline placeholder all work -- but acquisition workflows that
stitch tiles into a mosaic are disabled, and the stitching output-format
preference is hidden. To enable stitching, put the tiles-to-pyramid JAR in your
QuPath extensions folder and restart QuPath. Download:
https://github.com/uw-loci/qupath-extension-tiles-to-pyramid

If you just added tiles-to-pyramid and still see the warning, restart QuPath once
more so both extensions load together (the warning can appear if QPSC happens to
load before tiles-to-pyramid during a mid-session extension-directory change).

### Offline / Analysis mode

#### Q: I just installed QPSC and the acquisition menu items are grayed out. Is it broken?

**A:** No. On a fresh install -- with no microscope configured -- QPSC selects a
bundled **Offline / Analysis** placeholder microscope automatically. The
extension loads cleanly (no error dialog), and you get a one-time notification
that it is in Offline / Analysis mode. In this mode the hardware/acquisition
workflows (Acquisition Wizard, Bounded/Existing Image, alignment, calibration
utilities) are intentionally disabled, while analysis and project utilities --
PPM analysis (via the PPM extension), Propagation Manager, Stitching Recovery,
Make Project Portable, Stage Map, Live Viewer, Report a Bug -- remain
available. To enable acquisition, run the **Setup Wizard** to configure a real
microscope.

#### Q: Where does the offline placeholder config live?

**A:** It is extracted to `<QuPath user directory>/qpsc-offline-microscope/`
(`config_Offline.yml` plus its `imageprocessing_Offline.yml` and
`resources/resources_LOCI.yml` sidecars). It is created once and never
overwritten, so any edits survive restarts. If you delete it while it is still
selected, QPSC re-extracts it on the next launch. Selecting any real config (or
running the Setup Wizard) replaces it and re-enables acquisition.

### Demo microscope

#### Q: Connect to a Demo Microscope says it could not start the microscope command server

**A:** The dialog is headed *QPSC could not start the microscope command server* and begins
*Nothing is listening on port 5000 and the server did not start:*, followed by one of three
details.

- `microscope-command-server: Cannot run program "microscope-command-server"`: the program
  was not found. A Python virtual environment's programs are found only while it is
  activated, so when QuPath starts the server the `microscope-command-server` program
  installed with the Python packages is usually not found. **Fix A, start it yourself:**
  1. Activate the environment (`venv_qpsc\Scripts\activate.bat`). 2. Run
  `microscope-command-server --demo`. 3. Choose **Connect to a Demo Microscope...** again;
  QPSC uses the demo server that is already listening. **Fix B, point QPSC at the program once:**
  1. Click **Locate server program...**. 2. Pick `venv_qpsc\Scripts\microscope-command-server`
  (Windows), `venv_qpsc/bin/microscope-command-server` (Linux/macOS), or the repository's
  `start_server.bat`. The choice is stored in the *Server launcher* preference (**Edit >
  Preferences > QuPath SCope > Server Launcher**, where it can be changed or cleared) and
  used from then on.
- `<program> exited with code N:` followed by the server's last output lines. A line
  `ModuleNotFoundError: No module named '...'` means a Python package is missing from that
  environment; see [Step 3.4](INSTALLATION.md#34-troubleshooting-python-installation).
  With `start_server.bat`, a failed preflight check (no Python found, a missing package, a
  conda environment that cannot be activated) also lands here, as `exited with code 1` with
  the batch file's own message.
- `<program>: still no server on port 5000 after 60 s` followed by its last output, or by
  `and no output.`: the program kept running but never listened. QPSC stops it and everything
  it started. Run the same command by hand to watch it start.
  Every one of these dialogs is also written to the QuPath log at ERROR, with the server's
  output, so a bug report carries it.

#### Q: Connect to a Demo Microscope says a microscope server is already running with a real camera

**A:** Something already listens on the server port, and it is not the demo. QPSC asks it for
its camera before sending anything else. A server reporting a camera other than the demo's
`DCam` or `DMonoCam` (the demo's two cameras) is driving real hardware, so QPSC refuses rather than send it the demo configuration
and its stage limits. The message names the camera, for example
*A microscope server is already running on port 5000 with a real camera (JAICamera), not the
demo.* If nothing answers like a microscope server, the message says *Something is listening
on port 5000 but did not answer as a microscope server.* The server always listens on port 5000,
so the demo cannot run beside it: stop that server, then choose **Connect to a Demo
Microscope...** again.

#### Q: The demo asks "Point the server connection at this computer?"

**A:** The server host preference names your scope PC, but the demo server runs here.
**Use localhost** sets the host to `localhost` for the demo; **Cancel** aborts the connect.
Restore the old host under **Extensions > QP Scope > Utilities > Microscope Configuration >
Communication Settings...** when you return to the real microscope.

#### Q: The demo connected, but the Live Viewer is blank white or black

**A:** Click **Live: OFF** (top left of the Live Viewer) so it reads **Live: ON**. The
simulated camera renders bare glass near-white (about 243 of 255) at 10 ms exposure and
lamp intensity 25, and brightness scales as (exposure / 10 ms) x (intensity / 25). At
intensity 25 the glass clips above about 10.5 ms, the pink tissue above about 11 ms, and
the whole frame is white above about 50 ms; below about 2 ms it is nearly black. Lamp
**State** off or intensity 0 gives a black frame at any exposure. To change the exposure,
click **Stage Control**, open the **Camera** tab and set **Exposure (ms)** to 10 and the Demo
lamp **Intensity** to 25; the demo connect sets 10 ms for you. The stage starts at the
slide center, which is tissue, but best focus there is at about Z = +4 um, so a frame that
looks blurred rather than blank is focus, not exposure: click **Autofocus**.

#### Q: Autofocus defers, or says the field has no tissue

**A:** About half the demo slide is bare glass. The demo's `dense_texture` strategy scores
only fields with at least 20 % tissue and defers the rest to a neighbor, as it would on a
real slide. Pan into a pink island. The camera's **Gain** property is accepted but changes
nothing, and **Binning** 1, 2 or 4 shrinks the frame while keeping the same 333 um field.

#### Q: Connect to a Demo Microscope shows "Could not connect to the demo server", or a Switch Microscope error

**A:** *Could not connect to the demo server: ...* means the demo config was already active
and a server answered on the port, but the CONFIG handshake failed, usually a server that
was not started with `--demo`; its console should show `DEMO MODE: no Micro-Manager,
driving a simulated microscope`. *The new config did not validate; the previous microscope
configuration has been restored* means `config_Demo.yml` or one of its sidecars was edited
and no longer validates: delete `<QuPath user directory>/qpsc-demo-microscope/` and choose
the menu item again, and the bundle is re-extracted. *An acquisition is running in this
QuPath* or *The microscope server reports an acquisition in progress* means the switch the
demo needs is refused during an acquisition; wait for it to finish or cancel it. *Could not
write the demo microscope config* means the QuPath user directory is not writable; choose a
writable one in QuPath's preferences.

#### Q: How do I get back to my real microscope after the demo?

**A:** Set the Microscope Config File preference to your own `config_<scope>.yml` and accept
the offer QPSC makes, or choose **Extensions > QP Scope > Utilities > Microscope
Configuration > Switch Microscope...**. If the demo changed the server host to `localhost`,
set **Host** back under **Communication Settings...**. The demo also set the Live Viewer's
remembered exposure to its 10 ms; if your first live frame on the real scope is dark, set
**Exposure (ms)** again on the Camera tab. The camera orientation and the stage polarity come
with each microscope's config, so nothing needs to be put back. A demo server that QPSC started stops when
QuPath exits; one you started yourself keeps running until you close its window, and while
it runs nothing else can use the server port (5000 by default), so your real server will
not start on this computer.

### Setup Wizard

#### Q: How do I run the Setup Wizard?

**A:** On a fresh install QPSC runs in Offline / Analysis mode (see above); open
the Setup Wizard from Extensions > QP Scope > Utilities > Microscope Configuration > Setup Wizard to
configure a microscope. (If a configuration is present but *invalid*, the wizard
also appears as the first menu item, "Setup Wizard (Start Here)...".) Once a
valid real config is selected, the wizard stays under Utilities.

#### Q: The Setup Wizard created config files but QPSC still says "no valid configuration"

**A:** Accept the **Switch Microscope** offer if QuPath shows one after the wizard completes (or run Extensions > QP Scope > Utilities > Microscope Configuration > Switch Microscope...). Otherwise restart QuPath. The config file preference is set automatically, but a restart always reloads every component.

#### Q: Can I re-run the Setup Wizard to modify my configuration?

**A:** Yes. After initial setup, find it under Extensions > QP Scope > Utilities > Microscope Configuration > Setup Wizard. It will create new config files -- back up your existing ones first if you want to preserve them.

#### Q: The wizard doesn't show my hardware in the catalog

**A:** The catalog contains known LOCI hardware. Use "Add Custom" to manually enter your hardware IDs, names, and specifications. The LOCI IDs you assign should match your Micro-Manager device names.

### Configuration Files

#### Q: Where are the configuration files located?

**A:** Default location depends on your installation. Common locations:
- Windows: `C:\Users\<YourName>\QPSC\configurations\`
- Linux/Mac: `~/QPSC/configurations/`

Files needed:
- `config_ppm.yml` - Main microscope configuration
- `resources_LOCI.yml` - Hardware component definitions
- `autofocus_PPM.yml` - Autofocus settings (optional, can be in YAML or config)

#### Q: How do I know which config file QuPath is using?

**A:** Check the QuPath preferences:
1. Edit > Preferences > QPSC
2. Look at "Microscope configuration file" field
3. This shows the currently loaded config file path

If the field is empty or shows a missing file, use "Browse" to select your config file.

#### Q: I changed the config file but nothing happened

**A:** Configuration files are loaded once at startup. To apply changes:
1. Save your changes to the YAML file
2. Restart QuPath completely
3. Verify changes in Edit > Preferences > QPSC

Some settings (like exposure times for backgrounds) are saved separately and need to be updated via the background collection workflow.

#### Q: Microscope config file not found after the LC-PolScope configs were merged

**A:** The LC-PolScope had one config per camera, `config_LCPolScope.yml` (FLIR Oryx) and `config_LCPolScope_Hamamatsu.yml`. They are now one file, `config_LCPolScope.yml`, which holds both cameras; the Hamamatsu file is gone from `microscope_configurations`.

1. Pull `microscope_configurations`.
2. Edit > Preferences > QuPath SCope > **Microscope Config File**: choose `config_LCPolScope.yml`. In the **Switch Microscope** dialog, click **OK**.
3. Start Micro-Manager with the camera you want and connect. QPSC takes the camera in use from the camera Micro-Manager has loaded, by matching its label to the detectors' `device:` (`Flash4` for the Hamamatsu, `Oryx ORX-10G-51S5M` for the Oryx); nothing else needs to be chosen. When the camera in use changes, the QuPath log says `Camera in use: <detector> (Micro-Manager camera '<name>')`; connecting with the same camera as last time logs nothing. If the log says `Micro-Manager's camera '...' matches none of the config's detectors`, QPSC is still using the camera from before: see the table below.
4. For each project with slides aligned or acquired under the old Hamamatsu config, run `scripts/migrate_lcpolscope_merge.groovy` once (below). Without it, QPSC does not find those slide alignments.

**Running `migrate_lcpolscope_merge.groovy`:**

1. Open the project in QuPath. Close the Stage Map and any QPSC workflow.
2. **Automate > Script editor**, then open [`scripts/migrate_lcpolscope_merge.groovy`](../scripts/migrate_lcpolscope_merge.groovy) from the QPSC repository (it does not come with the extension jar), or paste its text. Leave `DRY_RUN = true`.
3. **Run.** The output lists what would change: each `<slide>_LCPolScope_Hamamatsu_alignment.json` to be renamed `<slide>_LCPolScope_alignment.json`, and each image whose `source_microscope` or `acquired_on_microscope` would change from `LCPolScope_Hamamatsu` to `LCPolScope`. Where an Oryx alignment of the same slide already has the new name, it is kept beside it as `.oryx-bak`. The last line reads `<N> alignment file(s) and <M> metadata value(s) would change (dry run; set DRY_RUN = false to apply).`; `0 alignment file(s) and 0 metadata value(s)` means there is nothing to do.
4. Set `DRY_RUN = false` and **Run** again. The last line reads `<N> alignment file(s) and <M> metadata value(s) changed.` and the project is saved.

QPSC does not read `.oryx-bak` files. To acquire that slide with the Oryx, align it again with the Oryx in use; one slide keeps one alignment per microscope, so this replaces the Hamamatsu one.

The scanner presets (`saved_transforms.json`) were migrated in `microscope_configurations` itself; the script does not touch them. On a two-camera microscope, a preset or slide alignment made with the other camera is not used: the two camera ports are millimeters apart, so align each slide with the camera you will acquire with. The camera orientation is kept per camera too: the one-time copy from the old preference goes to whichever camera was in use first, so run **Calibrate Directions** once with each camera.

| Symptom | Cause | Fix |
|---|---|---|
| Log: `Micro-Manager's camera 'HamamatsuHam_DCAM' matches none of the config's detectors [...] (id_detector.<id>.device)`. Exposures, black level or the objective preset group are those of the other camera. | Micro-Manager was started with a config whose camera label is not a detector's `device:`. The older `MM2_rec04_HamMead_12132024.cfg` calls the Hamamatsu `HamamatsuHam_DCAM`, not `Flash4`. QPSC keeps the camera it used last. | Start Micro-Manager with `MM2-Flash4-20261021.cfg` (label `Flash4`) or the Oryx config (label `Oryx ORX-10G-51S5M`), then reconnect. |
| Calibrate Directions > **Apply**: *Could not save the calibration: which camera is in use is not known yet; connect to the microscope first*. The camera orientation is not saved, and the dialog closes. | QPSC has no camera in use recorded for this two-camera config: it has never connected on this computer, or Micro-Manager's camera matched no detector (row above). | Connect, check the log for `Camera in use:` or the mismatch warning, then run Calibrate Directions again. |

### Python Server

#### Q: A "Microscope Server Errors" window opened

**A:** The microscope server logged an error, or stopped answering. QPSC asks the server for its
status every 3 s and shows each distinct error the server logs in this window, with the time it
happened; each one is also in the QuPath log as *Microscope server error: ...*. Check the
microscope before relying on the Live view or moving the stage. *The microscope server has not
answered for N s* means a request has waited that long: during a long stage move or autofocus that
can be normal, and the window says *The microscope server answers again* when it does. If it does
not, the Live view and stage positions are out of date. A command to Micro-Manager or the hardware
has then probably not returned: restart Micro-Manager (and the camera or stage controller if it still
hangs), then restart the server. The window is not
modal: **Close** hides it, **Clear** empties it and lets the list start again. Each distinct error
is listed once (its repeats are logged in the QuPath log at DEBUG level), and the window comes
forward at most once every 2 minutes, so a part that keeps failing (Micro-Manager closed while the
server runs, the stage switched off) does not keep pushing it in front of you. During an
acquisition, and for a minute after it ends, the window still lists errors but does not come
forward: the acquisition shows its own failure dialog instead.

#### Q: How do I start the Python server?

**A:** Open a command window and run:
```bash
cd /path/to/microscope_command_server
python -m microscope_command_server.server
```

You should see:
```
Server started on localhost:5000
Waiting for connections...
```

Keep this window open while using QPSC.

#### Q: Server won't start - says "Address already in use"

**A:** Another program is using port 5000. Two options:

**Option 1 (Recommended):** Stop the other server
```bash
# Find what's using the port (Windows)
netstat -ano | findstr :5000

# Kill the process (use PID from above)
taskkill /PID <process_id> /F
```

**Option 2:** Use a different port
- Start the server with a different port: `python -m microscope_command_server.server --port 5001`
- Update QuPath preferences to match the new port

#### Q: Server won't start after a Windows update - `PermissionError: [WinError 10013]` at `s.bind`

The server window shows `Micro-Manager core: Connected` and the startup banner, then stops with:

```
  File "...\microscope_command_server\server\qp_server.py", line 1014, in main
    s.bind((HOST, PORT))
PermissionError: [WinError 10013] An attempt was made to access a socket in a way forbidden by its access permissions
```

**A:** Micro-Manager is fine; Windows has reserved port 5000. Windows' network address
translation service (WinNAT, used by Hyper-V, WSL and Docker) reserves blocks of ports and picks
new blocks after a reboot or a Windows update, so a microscope that worked yesterday can fail
with no change to its software. Check, in an Administrator PowerShell:

```powershell
netsh interface ipv4 show excludedportrange protocol=tcp
```

If a range in the list contains 5000 (on the PPM rig it was `4928 5027`), close the server window
and reserve 5000 for the server:

```powershell
net stop winnat
netsh int ipv4 add excludedportrange protocol=tcp startport=5000 numberofports=1
net start winnat
```

Run the `show excludedportrange` command again: `5000 5000 *` should now be listed (the `*` marks a
reservation you added), and no other range should cover 5000. Start the server. The reservation
survives later updates, and the server can still use the port.

Micro-Manager's connection to Python (Pycro-Manager) listens on port 4827, which a reserved block
can also swallow; then the server cannot reach Micro-Manager at all. To protect it, close
Micro-Manager and add `startport=4827` the same way.

If no range contains 5000, another program holds the port: see "Address already in use" above
(`netstat -ano | findstr :5000`).

Seen 2026-12-16 on the PPM microscope (Windows 10, Python 3.10, mambaforge) right after a Windows
update, with microscope_command_server `bcaf094`, microscope_control `03689e9`,
microscope_imageprocessing `603c452` and ppm_library `37a74d3`. The cause is Windows, not these
versions; the server's bind code had not changed since January 2026.

#### Q: Server starts but QuPath can't connect

**A:** Check these:
1. **Firewall:** Windows Firewall might be blocking Python - allow it
2. **Port number:** Verify config file has same port as server (default: 5000)
3. **Server running:** Make sure server console is still open and not showing errors
4. **Test connection:** Use Extensions > QPSC > Utilities > Microscope Configuration > Communication Settings

#### Q: "Not connected to microscope server" but Live Viewer works fine

**A:** QPSC uses two independent socket connections to the Python server:

- **Primary socket:** Acquisition commands, configuration, and other long-running operations
- **Auxiliary socket:** Live Viewer frames, stage control, and position polling

The Live Viewer and stage control operate exclusively through the auxiliary socket, which auto-connects when first used. Workflow dialogs (Z-Stack, Acquisition, etc.) check overall connection status, and the primary socket auto-reconnects when needed.

If you see this error despite Live Viewer working:
1. Open **Communication Settings** (Extensions > QP Scope > Utilities)
2. Check the status line -- it shows both socket states
3. Click **Connect Now** to reconnect the primary socket (the auxiliary stays running)
4. If the status shows "Auxiliary only," the primary will reconnect automatically the next time a command is sent

**Technical detail:** The Connection dialog shows four possible states:
- **Green** "Connected (primary + auxiliary)" -- fully operational
- **Green** "Primary connected" -- auxiliary will connect on first Live Viewer use
- **Orange** "Auxiliary only" -- Live Viewer works; primary reconnects on demand
- **Gray** "Disconnected" -- no connection to server

#### Q: "Read timed out" / "Acquisition failed" / `WinError 10053` mid-acquisition with multi-annotation runs

**A:** This was a known failure mode through 2026-04-25. Three independent issues stacked:

- The Java client's primary `getAcquisitionStatus` poll used a 5s read timeout. During a 3-angle JAI tile capture (~10-15s on PPM 20x), the server-side STAT handler queued behind the workflow command on the same client thread, so the poll timed out even though the server was healthy.
- The auxiliary socket's commands (GETXY/GETZ/etc.) shared the server's hardware lock with the primary's tile capture and hit the same 5s timeout, triggering `cleanupAuxiliary` and a reconnect storm from StageMap, LiveViewer-FramePoller, and StagePositionManager-Poller.
- The server's same-IP CONFIG takeover guard checked only the most recent CONFIG-sender's acquisition state. With the dual-socket layout, the auxiliary often became the "active" addr while acquisition ran on the primary -- a takeover could then proceed and kill the in-flight workflow.

**As of 2026-04-26, all three are fixed:**
- Primary `getAcquisitionStatus` per-call timeout bumped to 30s.
- Auxiliary socket read timeout bumped to 30s.
- Server CONFIG takeover guard now scans every connection from the same IP for an active workflow before allowing a takeover; rejected attempts come back as `CFG_BLCK: BLOCKED: Active acquisition on (...)`.

If you still see the symptom:
1. Make sure both the QPSC JAR and the Python server are at or after these changes (server commit `a980062`, QPSC `2208ef0` and `9e5cc48`).
2. Check the server log for `CONFIG: Refusing same-IP takeover ... actively running acquisition` lines -- those indicate the guard is doing its job and the workflow is *not* being interrupted; the Java side may still log retry warnings until the next status poll succeeds.

#### Q: Server crashes during acquisition with "UnicodeEncodeError"

**A:** This is a Windows encoding issue. The fix is already in the code, but if you see it:
- Your Python code has non-ASCII characters (like arrows, degrees symbols)
- Update to the latest version of microscope-command-server
- If editing code yourself, use only ASCII characters in logging statements

### Micro-Manager Connection

#### Q: Error says "Hardware not initialized" or "MicroManager not running"

**A:** Start Micro-Manager first:
1. Launch Micro-Manager application
2. Load your hardware configuration (.cfg file)
3. Verify you can see live camera feed
4. Move the stage manually to confirm it responds
5. Now start QuPath and QPSC will connect

#### Q: Micro-Manager crashes when QPSC tries to acquire

**A:** This usually means:
1. **Stage limits exceeded:** Check if your acquisition region is within stage travel range
2. **Hardware conflict:** Close any other software controlling the microscope
3. **Micro-Manager needs restart:** It sometimes gets stuck - restart helps
4. **Not enough memory:** Check if Micro-Manager is set to circular buffer mode with reasonable size

#### Q: The Live Viewer shows a red line such as "Server connected; Stage not responding since 12:40"

**A:** The server is answering, but one part of the microscope behind it is not. The Live Viewer asks the server every 3 seconds and names the part that is failing, with the time it started (local time of day, no date):

- **Micro-Manager not answering** -- calls to Micro-Manager timed out. Micro-Manager may be busy with a dialog, frozen, or closed. Bring it to the front, close any dialog, or restart it and reconnect.
- **Stage not responding** -- the server's last three stage position reads failed (it reads the stage twice a second, so the line appears within a few seconds). The stage controller may be off, unplugged or hung. Check its power and cable, and whether Micro-Manager can move it.
- **Camera snaps failing** -- the last snaps failed. Check the camera's power and cable, and whether Micro-Manager's Snap works.

The line goes away by itself once the part answers again. The server reports only failures it has already seen on snaps and stage reads, so a part nobody has used since it failed can stay listed until something tries it. The check runs on the auxiliary connection, so it does not wait behind an acquisition. When the server leaves the check unanswered three times in a row (a server older than the check, or one that is not responding), QPSC stops asking, and the log says `The server left status requests (HWSTAT) unanswered three times; not asking again`. Restart QuPath to start it again. When the server answers with an error, the line reads *Server connected; hardware status unavailable:* followed by the server's message.

#### Q: Stage doesn't move even though everything else works

**A:** Check in this order:
1. Can you move stage manually in Micro-Manager? If NO - hardware problem
2. Are stage limits set correctly in config? If NO - see configuration validation section
3. Is stage control enabled in Micro-Manager device properties? If NO - enable it
4. Look at Python server console for error messages about stage movement

### Coordinate System & Alignment

#### Q: The Stage Map refuses a double-click inside a dish or slide with "Stage Limits Exceeded"

**A:** The target is outside the stage's XY travel limits (`stage.limits` in the microscope configuration), which apply to every insert; the message names the limit, for example *Y 26239.5 is above the Y high limit 25826.0*. The map draws an insert from its own calibration, so a dish can sit partly beyond limits that were measured earlier. When the stage can physically go there (with the controller's joystick, say), the limits are out of date: a controller that re-zeros at power-off (the Prior stage on the PPM does) moves every absolute position measured before. Open **Stage Map > Stage Limits...**, drive the stage to each end of travel that is safe for the objective (past the saved limit only with the controller's joystick or Micro-Manager, since QPSC does not drive past it), press **Use current X/Y** for that limit, and **Save to config**; commit the configuration afterwards.

#### Q: My acquired images don't line up with the QuPath annotations

**A:** This is a coordinate alignment issue. Check:

1. **Image flip settings:** In the sample setup dialog, make sure "Invert X" / "Invert Y" match your microscope orientation
2. **Pixel size calibration:** Verify your image has correct pixel size metadata (check image properties in QuPath)
3. **Stage coordinate system:** Some microscopes have inverted stage coordinates - adjust flip settings to compensate

**To fix:**
- Use Extensions > QPSC > Microscope Alignment to calibrate coordinate transformation
- Mark reference points in QuPath and on microscope stage
- System will calculate the correct transformation automatically

#### Q: What is the stage polarity (`stage.polarity`, formerly "Inverted X stage" / "Inverted Y stage")?

**A:** It describes the hardware wiring polarity of the stage — whether a positive MicroManager stage command moves the physical stage in the lab's positive or negative direction on each axis.

- **`INVERT_X`:** MM `+X` command moves the stage in lab `-X` (i.e. the stage encoder / device adapter is wired backwards on the X axis).
- **`INVERT_Y`:** Same for the Y axis. `INVERT_XY` is both, `NORMAL` neither.

It is `stage.polarity` in the microscope config file, not a QuPath preference (it was one until 2026-10-27, which let one microscope's value follow QuPath to the next).

These are NOT the same as macro image flip (which is about how the loaded macro image looks on screen) or camera orientation (which is about how the live image is oriented).

**To diagnose:** run this in a MicroManager script:

```java
core.setXYPosition(core.getXPosition() + 100, core.getYPosition());
```

Observe which direction the physical stage actually moves. If it moves in the lab `-X` direction (from the operator's neutral viewpoint), X is inverted. Same procedure for Y. Write the result as `stage.polarity` in the config, or with Calibrate Directions > Manual override.

#### Q: Arrow buttons, joystick, or double-click-to-center move the wrong way

**A:** This is the "stage-vs-image sign math" problem. Starting with commit `e3cb133` (2026-04-09), all three of these — plus the stitcher's tile placement — go through a single `StageImageTransform` that composes two independent settings:

1. **Stage polarity** (`stage.polarity` in the microscope config) — hardware wiring
2. **Camera orientation** (`hardware.camera_orientation.<detector ID>` in the microscope config, one value per camera) — how the camera mounts / optical path flips the image

**Quick fix (try first):** Open the Live Viewer → Navigate tab → click **Calibrate Directions...** (also available as an optional step in the Setup Wizard). The dialog jogs the stage in +X then +Y, asks which direction the tissue in the image moved across the screen (the opposite of the view's pan), and writes the correct `Camera orientation` for you under your current polarity, to `hardware.camera_orientation.<detector ID>` in the microscope config, for the camera in use. Polarity itself is treated as a hardware-wiring fact and is NOT changed by the tool — if the dialog reports "no camera orientation matches," that is a signal that your polarity may be wrong; verify polarity by direct stage observation (MicroManager-script procedure above) before retrying.

**Manual diagnosis procedure (when the tool isn't applicable, e.g. server not connected):**

1. Open the QuPath log (Help → Show Log) and find the startup line:
   ```
   Live-view coordinate transform at startup:
     StageImageTransform[stage=..., camera=...]
       Arrow right (pan right) -> mmDelta (..., ...)
       Arrow up    (pan up)    -> mmDelta (..., ...)
       ...
   ```
   This tells you exactly what the extension thinks your scope is configured as.

2. In the Live Viewer, test the four gestures:
   - Arrow right button (with "Sample Movement" checked)
   - Arrow up button
   - Joystick drag upward
   - Double-click on a feature that's currently visible but off-center

3. Each gesture should produce the "obvious" visual direction. If they don't:
   - **Only Live Viewer X gesture is wrong** → flip X in `stage.polarity` (e.g. `NORMAL` to `INVERT_X`)
   - **Only Live Viewer Y gesture is wrong** → flip Y in `stage.polarity`
   - **Both Live Viewer axes are wrong** → flip both
   - **Live Viewer gestures all work, BUT the stitched output has wrong corners** → change "Camera orientation", see below

4. Acquire a small 2×2 bounding box test. Place it on a recognizable feature, run the acquisition, and look at the stitched output. Compare corner-by-corner against what you see in the live view at each stage position. **Do this step even if the Live Viewer gestures all look correct** — it's possible for gestures to look right while stitching is wrong (OWS3 showed exactly this during the 2026-04-09 refactor test).

5. If the stitched output is wrong, the fix is in `Camera orientation` (`hardware.camera_orientation.<detector ID>` in the microscope config; set it with Calibrate Directions > **Manual override**, or edit the file and restart QuPath):
   - **Only stitched X mirrored** → set `Camera orientation` to `FLIP_H`
   - **Only stitched Y mirrored** → set `Camera orientation` to `FLIP_V`
   - **Both axes mirrored (180° rotation)** → set `Camera orientation` to `ROT_180`

**CRITICAL misconception to avoid:** Setting `Camera orientation` to `FLIP_H` does **not** change what the Live Viewer shows. It does not flip your camera image on screen. It only tells the software that your scope's optical path already produces a horizontally-flipped relationship between stage coordinates and displayed pixels — and the software should do sign math accordingly. If your live image looks correct but your stitched output has mirrored corners, that's a legitimate reason to pick `FLIP_H` even though "nothing looks flipped" in the live view.

**Real example from OWS3 (Nikon Ti2 + Hamamatsu Orca):** Live Viewer arrows, joystick, and double-click all worked correctly with Y polarity inverted and `Camera orientation` = NORMAL. But a 2×2 stitched acquisition showed tiles with their X corners mirrored. The correct setting turned out to be `Camera orientation` = `FLIP_H`, because the Ti2 body's optical path produces a horizontally-flipped image. Nobody physically modified the camera; the flip is inherent to the scope. Setting `FLIP_H` did not alter the Live Viewer image at all — but it fixed the stitched output.

**Axis-aligned vs rotation values:**
- `NORMAL`, `FLIP_H`, `FLIP_V`, `ROT_180` are the four axis-aligned values. These work everywhere, including the stitcher.
- `ROT_90_CW`, `ROT_90_CCW`, `TRANSPOSE`, `ANTI_TRANSPOSE` are the rotation/transpose cases for scopes whose camera sensor is physically rotated 90°. The Live Viewer gestures work with them, but the stitcher does NOT fully support them — stitched output will be mis-oriented and a warning will be logged. If you actually have a rotated camera, file an issue and request full rotation support.

#### Q: "Alignment Flip Frame Unverified"

**A:** This dialog appears when you load a slide alignment that was saved before flip-frame verification was implemented (May 19, 2026). The alignment JSON has `flipMacroX` and `flipMacroY` fields but lacks the `flipFrameVerified` indicator, and the active microscope's saved presets require a "(Camera View)" companion for at least one source scanner.

**What this means:**
- The alignment was saved between May 2026 (when flip-frame metadata was first introduced) and May 19, 2026 (when verification stamping was added)
- During that window, alignments saved the flip metadata but always hardcoded it to `false`, regardless of whether the transform was actually built on the "(Camera View)" image
- If the alignment was built on a "(Camera View)" image but recorded as `(false, false)`, downstream workflows will apply an extra flip and send the stage to the X/Y mirror of the intended target
- The 2026-05-18 OWS3 acquisition log shows this exact failure: annotation appearance flipped, partially overlapped with slide tissue

**Why this matters:** On a flip-needing scope, frame mismatch produces coordinates that are mirrored horizontally. Your annotations will appear to disagree by X, and acquired tiles will land at X-mirrored positions.

**To fix:**
1. **Recommended:** Cancel the workflow, run **Microscope Alignment** on this slide to rebuild the alignment JSON with the new flip-frame verification stamping, then retry. The new JSON will record `flipFrameVerified: true` and downstream workflows will compose it correctly.
2. **At your own risk:** Continue anyway if you are confident this alignment was built on the unflipped base entry (not the "(Camera View)" companion).

#### Q: "Legacy Alignment -- Flip Frame Unknown"

**A:** This dialog appears when you load a slide alignment saved before flip-frame metadata was introduced (before May 2026), and the active microscope's saved presets require a "(Camera View)" companion for at least one source scanner.

**What this means:**
- The alignment JSON predates Phase 3 (May 2026) and has no `flipMacroX` / `flipMacroY` fields at all
- The active microscope has at least one preset pair where flipping matters (e.g., flipped and unflipped macro images for the same source scanner)
- We cannot determine which frame the saved transform was built in
- Reusing it risks applying a flipped-frame transform to unflipped pixel coordinates (or vice versa), causing an X-mirror effect

**Why this matters:** On a flip-needing scope, frame mismatch produces coordinates that are mirrored horizontally. Your annotations will appear to disagree by X, and acquired tiles will land at X-mirrored positions.

**To fix:**
1. **Recommended:** Cancel the workflow, run **Microscope Alignment** on this slide to rebuild the alignment JSON with flip-frame metadata, then retry.
2. **At your own risk:** Continue anyway if you are confident the saved alignment's frame matches what the workflow will use now.

#### Q: Coordinate transformation fails - "No valid transformation found"

**A:** The alignment calibration needs more data points:
1. You need at least 3 reference points for reliable transformation
2. Points should be spread across the slide (not clustered)
3. Points must be on the same image (can't mix images)
4. Reference points must have both QuPath and stage coordinates recorded

#### Q: Go to Centroid button is disabled on a BoundingBox acquisition output

**A:** Every BoundingBox acquisition registers its own stage alignment automatically at stitch-import time, so the button should enable as soon as the new image is opened. If it does not, check in this order:

1. **Open the image first.** The button state is re-evaluated on image change. Click the stitched image in the project tab.
2. **Session log** (QuPath menu: View → Show log). Look for a line beginning `Auto-registered stage alignment for '<file>' from BoundingBox metadata`. If that line is missing, the registration never ran -- most likely because the stitched file was not readable by the image server at import time (Windows file lock, partial write, or merged file was never produced). Check the lines above it for a `ChannelMerger` / `PyramidImageWriter` warning.
3. **Alignment file on disk.** Look in `{project}/alignmentFiles/` for a file named `{your-image}_alignment.json`. If it exists, the registration succeeded and the button should be enabled -- restart QuPath to force `StageControlPanel` to re-initialize. If it does not exist, re-run the BoundingBox acquisition after fixing any merge warnings.
4. **Wrong lookup key.** The alignment is keyed by the on-disk file name returned by `QPProjectFunctions.getActualImageFileName(imageData)`. If you renamed the image in the project browser, the key no longer matches and the button will show `No alignment for: ...` -- either revert the rename or run Microscope Alignment to register a new one under the current name.

For multi-channel IF / BF+IF acquisitions where the merge failed and each per-channel file was imported individually, every channel gets its own alignment. Opening any one of them should enable the button.

#### Q: Auto-Align (SIFT) fails even though the live view is on the correct tile

**A:** The most common cause is a bit-depth mismatch between a 16-bit monochrome microscope camera (e.g. OWS3) and an 8-bit reference WSI (typical H&E or PPM scan). Most cameras only use 12-14 of their 16 bits, so the legacy `gray / 256` bit-shift compresses the camera's useful range to a sliver of 8-bit, leaving SIFT with one near-black image and one full-contrast reference. The fix landed 2026-05-06 (Java commit `0f13ca2`, server commit `59c8d41`).

Defaults now handle this correctly: `Bit-depth normalization` = `PERCENTILE` 2/98 with `CLAHE` on (clipLimit 2.0), and `RGB conversion` = `GREEN` (for H&E and color brightfield references). All knobs live in the SIFT Settings dialog (open via the **Settings...** button next to **Auto-Align (SIFT)**).

If matching still fails on a tile that visually overlaps the camera's live view:

1. Confirm the camera and server are running the post-fix versions. The server log line `_to_gray: mode=PERCENTILE, ...` should appear during a SIFT call. If you see `BIT_SHIFT applied`, the legacy mode is still selected -- update the dropdown.
2. Raise CLAHE clipLimit to 4.0 (Settings dialog) for very low-contrast samples.
3. Widen the percentile range to 0.5/99.5 if the camera produces very faint features that are being clipped.
4. Lower the SIFT contrast threshold to 0.02 (Preferences > SIFT) for pale tissue.
5. As a last resort, switch normalization mode to `MIN_MAX`. Note: this is more sensitive to a few saturated pixels than `PERCENTILE`.

#### Q: Auto-Align (SIFT) fails when the live view is far from the target tile

**A:** SIFT is a *refinement*, not a search. The WSI region pulled around the target tile extends only ~160 um beyond the tile (configurable via `Search margin (um)` in the SIFT Settings dialog). Auto-Align first tries a smaller region, about half a field beyond the tile, and reads the configured one only when that finds nothing. If the live view doesn't overlap the WSI region at all, there's nothing to match against and SIFT will report `insufficient features` or `matching failed`.

Drive the stage roughly close (a few hundred microns is enough) using the joystick, Live Viewer click-to-center, or the initial transform estimate before clicking SIFT. If you genuinely need a wider capture range, raise the search margin -- but matching cost grows with margin squared, so 300-400 um is a reasonable upper bound.

When SIFT finds no match in the refinement pane, it says how far it searched and shows a **Search wider (3 mm)** button. That reruns SIFT once for this point with a 3 mm margin, without changing your preference. Use it when the Live Viewer does not show the tile's tissue: the slide's alignment is probably off by more than the margin. On 2026-10-19 a slide's alignment was 2.5 mm out, and five 1 mm searches failed before one matched. The wider search takes several seconds, because QPSC reads a region of about 6.4 mm square at 1 um per pixel. If even the 3 mm search finds nothing, move the stage onto the tile and **Capture position**, or skip the point and re-align the slide.

#### Q: Multi-slide batch stopped with "Alignment could not be confirmed"

**A:** Before each slide in an unattended multi-slide acquire pass, the system
verifies the stored alignment by matching the camera against the macro image. If
the match fails, or disagrees by more than one camera field diagonal, the batch
stops -- every slide was aligned in the same frame, so one failing means the rest
are suspect.

**What the message means depends on the outcome:**

- **"Alignment confirmed against the sample: NN µm off, within the ... µm
  tolerance of one camera field diagonal"** — Proceed normally. The NN value is
  worth noting: it is how far the frame moved between this slide's alignment and
  its acquisition.
- **"The sample is ... from where this slide's alignment says it is, ... beyond the
  field-diagonal tolerance"** — A *measurement*: the camera matched, but at a distance
  too large to be noise. The sample is not where this alignment says it is. Set
  the slides up again before acquiring.
- **"The camera could not be matched to the macro image at any of ... points on
  this slide"** — Nothing recognizable is under the objective (consistent with a
  slide displaced by more than a field, but also with a blank or badly defocused
  field). Check the live image first: if it is in focus and on tissue, the stage
  is not where it reports. If it is blank or defocused, check the stage and
  objective. Either way, set the slides up again.
- **"The alignment check could not be completed at any of ... points ... this says nothing about where the slide is. Last error: ..."** — The check
  failed with an error at every point before it compared anything, most often
  because the microscope stopped answering. The slide was not judged, so the
  alignment is neither confirmed nor refuted. Get the microscope answering again
  (Micro-Manager and the server window), then run **Acquire All Set-Up** again. The
  slides do not need setting up again.
- **"The alignment check could not set up the camera: ..."** — Nothing was
  snapped. Before its snaps the check starts the Live Viewer and applies the
  modality's alignment state (on PPM, the uncrossed angle and its exposures and
  gains). The message gives the reason. Fix that first (Live Viewer or
  Micro-Manager connection, the modality's hardware), then run again. In `warn`
  mode the slide is acquired without a check and the log says so.

**How to see the numbers before the check stops a run:**

Change the preference **Check alignment against the sample before acquiring** to
`warn` mode (Edit > Preferences > QuPath SCope Multi-Slide). The check will measure and
report, but acquire anyway, so you can see what tolerances look like on your rig
before letting it stop a run.

**Why this check exists:**

A Prior stage is open-loop: the controller reports the step count it was given,
so a reported position always agrees with a commanded position whether or not the
stage actually traveled. On 2026-10-02 a four-slide run showed a provably clean
position counter across 34 hours while three of four slides came out offset in Y,
the last badly enough to image the slide label for 1,714 tiles. Nothing that asks
the controller where it is can catch that; only matching against the sample can.

See [PREFERENCES > Check alignment against the sample before
acquiring](PREFERENCES.md#check-alignment-against-the-sample-before-acquiring)
for the technical details and tolerance rationale.

### Acquisition Problems

#### Q: An acquisition stopped with "Error in device ...: Unknown error in the device (1)"

**A:** Micro-Manager's driver for that device (for example the Hamamatsu camera `Flash4`) stopped responding, and it usually stays unusable until Micro-Manager is restarted; the camera itself is fine afterwards. If the device does not work again by itself, close Micro-Manager, start it again (power-cycle the device too if that is not enough), then reconnect QPSC. The tiles acquired before the failure are kept: the **held tiles** window offers to stitch them, or use **Re-stitch Tiles** on the region folder. On the LC-PolScope this has happened shortly after midnight (2026-12-05 00:00:16; on 2026-11-21 at 00:00:25 the tiles went about 14x darker instead), so look for something scheduled at that time on the microscope PC before starting an overnight run.

#### Q: "Macro image pixel size is not set" when starting Existing Image Acquisition

**A:** This error **no longer occurs** as of the latest release. The Existing Image Acquisition and Multi-Slide Acquisition workflows now automatically resolve pixel size from the open image's calibration instead of requiring a preference to be set.

**Historical context (for reference):**
Prior versions crashed with "Macro image pixel size is not set" when the preference was empty. The preference is now **deprecated and optional** — if you have set it in the past, it is safe to leave it in place and will not interfere with acquisition.

**What changed:**
- Pixel size for tiling now comes from the open image's own calibration metadata instead of the legacy preference
- The preference is no longer read by Existing Image Acquisition or Multi-Slide Acquisition workflows
- No action required on your part — acquisitions will work whether or not the preference is set

**If you're curious about the technical details:** See [PREFERENCES > Macro image pixel size in microns](../PREFERENCES.md#macro-image-pixel-size-in-microns) for the full explanation of why the preference was needed historically and why it is no longer required.

---

#### Q: "Sub-image Missing Objective -- Workflow Canceled" error

**A:** The open sub-image entry has no `objective` metadata, and the workflow cannot safely proceed with acquisition.

**What this means:**
- The sub-image was acquired without recording which microscope objective was used
- The objective is critical for computing the half-FOV correction applied to the tile-grid origin
- Without it, the system would fall back to whatever objective Micro-Manager happens to be on right now, which may not match the saved sub-image's original objective
- This fallback could shift all tiles by half a field of view with no warning

**To fix:**
1. **Recommended:** Re-acquire the sub-image using the current workflow. The new acquisition will stamp the objective metadata on import.
2. **Alternative:** If you know the original objective, hand-edit the project entry's metadata to add it (not recommended unless you are certain of the value).

#### Q: "Sub-image Objective Mismatch" Continue/Cancel dialog

**A:** The open sub-image's recorded objective differs from the wizard's current objective setting.

**What this means:**
- The sub-image was acquired at objective A (recorded in entry metadata)
- The wizard is configured for objective B
- The entry's objective drives the half-FOV correction; the wizard's objective drives the tile grid size
- A mismatch shifts every tile by half the FOV difference between the two objectives (may be hundreds of microns)

**To fix:**
1. **Recommended:** Cancel and either:
   - Switch the wizard to the entry's objective (safest)
   - Re-acquire the sub-image at the wizard's desired objective (if you want to keep that objective)
2. **At your own risk:** Continue anyway (you accept the shift risk)

#### Q: "Camera ROI Mismatch -- Workflow Canceled" error

**A:** The live camera frame dimensions do not match the configured sensor dimensions. The camera is cropped to a sub-region of the full sensor — historically left behind by a prior streaming Autofocus call that did not restore the camera ROI on exit. MicroManager remembers the last ROI across sessions, so the cropped state persists.

**Now mostly a safety net.** As of microscope_command_server commit `7f40a47` (2026-05-11), the streaming-AF code path anchors absolutely on the full sensor: every entry calls `clear_roi()` first to read the canonical full-sensor baseline, every exit calls `clear_roi()` first to return there. The path that historically leaked a cropped ROI is unreachable from streaming AF. This dialog should now essentially never fire from streaming AF; if it does, the camera was cropped by something else (operator-set MM Property Browser, an unrelated handler, a future regression).

**What happens if you continue:** Every acquired tile captures only the cropped portion of the planned field of view. The stitched mosaic ends up with empty space between tiles and alignment lands at the wrong stage position.

**What the dialog shows:**
- Configured sensor dimensions (from microscope resources YAML)
- Live camera dimensions (queried from MicroManager)
- The percentage difference on each axis (threshold is 5%)
- Step-by-step instructions to reset the ROI in MicroManager

**To fix:**
1. Open MicroManager
2. Find the camera's ROI / SubROI property (or use the "Clear ROI" / "Reset ROI" button in the toolbar if available)
3. Set ROI to full sensor dimensions or clear it completely
4. Restart the workflow in QuPath

**Why this matters:** A cropped ROI is invisible in the Live Viewer but has catastrophic effects on acquisition geometry. The tile grid is planned for the full sensor's field of view, but each tile captures only the cropped portion. The resulting mosaic has ~50% empty space between tiles (if cropped to 50%) and alignment calculations are completely wrong. This gate catches the condition before any data is corrupted.

**If the dialog fires after `7f40a47` is on the server:** capture the server log and grep for `STREAM_AF:entry camera ROI` — if the first AF run after MM startup logs a cropped entry, the camera was already cropped before the Live Viewer was opened (operator-set, or an external Python session). If you see a `STREAM_AF:cropped` line without a matching `STREAM_AF:restored ... [full sensor]` line at the end of the same run, file an issue: the absolute anchoring has been defeated.

#### Q: "Source Microscope Missing -- Workflow Canceled" error

**A:** The open entry has no `source_microscope` metadata, and the active microscope requires a "(Camera View)" companion for visual-UX during alignment.

**What this means:**
- The image was imported without recording which microscope (scanner) it came from
- The active microscope has saved alignment presets with `flipMacroX` or `flipMacroY` set (meaning the optical path is flipped)
- The workflow cannot determine which preset's flip state applies to this entry, so it refuses to proceed

**Why this matters:** Without knowing the source microscope, the workflow can't resolve which preset to use. On a flip-needing scope, proceeding with the wrong flip assumption would cause the live camera view to disagree with the annotations by a mirror, breaking alignment and driving the stage to the wrong physical location.

**To fix (two options):**

**Option 1 (Recommended for multi-slide batch acquisitions):** Use the Multi-Slide Assignment Dialog source scanner picker:
1. Before starting the acquisition workflow, open the Multi-Slide Assignment Dialog (Extensions > QP Scope > Bounded Acquisition, then select a multi-slide carrier)
2. At the top of the dialog, select the **Source scanner** from the dropdown (the microscope that originally captured the macro images)
3. Complete your slide assignments and start the workflow
4. The source scanner is stamped on every assigned slide that lacks it

**Option 2 (For single-image or Stage Map workflow):**
1. Go to **Extensions → QP Scope → Stage Map**
2. Select the **Preset** dropdown to display the correct source scanner's macro overlay
3. This confirms which source scanner to use; restart the workflow

**Alternative:** If you don't know the original source microscope, open the parent macro entry (overview image) instead of a sub-image and re-run the workflow on that.

#### Q: Some slides in the multi-slide Stage Map are shifted, with a dark band at the top

**A:** Those slides are probably recorded as coming from the microscope (for example `source_microscope` = PPM) instead of the scanner that made them. The slot preview crops each macro by its scanner's settings, and a microscope has none, so the whole uncropped macro is drawn and the slide looks shifted. The wrong label also makes the alignment preset and macro flip resolve for the wrong (scanner, microscope) pair. Older QPSC versions could record the active microscope as the source.

The log line `Scanner 'PPM' does not require cropping, returning original image` during the multi-slide set-up confirms it.

**To fix:** run [`scripts/fix_source_microscope.groovy`](../scripts/fix_source_microscope.groovy) in the project. Edit `WRONG_SOURCE` and `CORRECT_SOURCE` at the top, run it once with `DRY_RUN = true` to see the list, then again with `DRY_RUN = false`. It changes only images whose file has a macro image and that carry no `acquired_on_microscope`, so tiles acquired on the microscope keep their label.

#### Q: A slide has several (Camera View) entries

**A:** For example, three `MetroHealth_370.svs (rotated 270) (Camera View)` entries under one slide. Versions before 2026-11-15 built the Camera View of a `(rotated N)` entry without recording its rotation, so later runs could not find it and built another. Current versions record the rotation, so no new copies appear, but the old ones stay in the project until you remove them.

**To fix:** open an image that is not a Camera View entry, then run [`scripts/fix_camera_view_duplicates.groovy`](../scripts/fix_camera_view_duplicates.groovy) in the project, once with `DRY_RUN = true` to see the list and again with `DRY_RUN = false`. It records the missing rotation, keeps one copy of each view (the one most acquisitions were made from), moves acquisitions made from the other copies onto it, and deletes the extra entries. The slide files are not touched.

#### Q: Bounded Acquisition images share a collection with an unrelated image

**A:** Versions before 2026-12-06 recorded whatever image was open in the viewer as the parent of a stage-bounds run. Its images took that image's `image_collection` and `base_image` and got an `original_image_id`, so images of different samples and objectives could end up in one collection, and the Stage Map logs *source-trace failed* for them. Current versions give such a run no parent. Entries already in a project keep their values.

**To fix:** run [`scripts/fix_bounds_run_grouping.groovy`](../scripts/fix_bounds_run_grouping.groovy) in the project. Close the Stage Map first. Run it once with `DRY_RUN = true` to see the list, then again with `DRY_RUN = false`. Each run's images get that run's own `base_image` (`bounds_<modality>_<objective>_<run number>`), lose `original_image_id`, and share one `image_collection`. Scanner images and sub-images of annotations are not touched.

#### Q: "Objective Pixel-Size Mismatch -- Workflow Canceled" error

**A:** The dialog shows that MicroManager's active objective does not match the wizard's selection. The tile grid is planned for the wizard's objective; if the actual objective in MicroManager is different, tiles will be spaced incorrectly and the mosaic will not be usable.

**What the dialog shows:**
- Wizard objective and expected pixel size
- MicroManager's reported pixel size
- The closest configured objective that matches MicroManager's value (so you can see what MM probably has active)
- The difference percent (threshold is 5%)

**To fix:**
1. **Option A (recommended):** Change the objective in MicroManager to match what the wizard selected, then restart the workflow.
2. **Option B:** Change the wizard's objective dropdown to match what is physically on the microscope, then restart the workflow.

**Why this matters:** The previous version allowed a "Continue anyway?" but this produced gap-mosaics (empty space between tiles at 10x spacing while acquiring at 20x FoV) or silent calibration mismatch (White Balance and Background Collection write files under the wrong magnification key). The 5% threshold is tight enough to catch any user-induced mismatch (like a turret change) but wide enough to absorb calibration drift. A mismatch always cancels now; fixing it and restarting is the safe path.

#### Q: A "Pixel size has drifted" notification appeared, but the acquisition went ahead

**A:** The config pixel size for the objective and MicroManager's reported pixel size differ by 0.5% to 5%. That is too small to be the wrong objective, so the acquisition continues. Tile registration absorbs the difference, and the stitch still lines up. The QuPath log has a WARNING with both values. The notification appears once per session for each objective, detector and MicroManager value.

**To fix (optional):** If the difference persists, re-measure the pixel size for that objective and update `pixel_size_xy_um` in the microscope config. Differences above 5% still cancel the workflow; see the mismatch question above.

#### Q: I chose an objective in QPSC, but Micro-Manager still reports the old objective (pixel size 0, SIFT refuses)

**A:** On a scope whose nosepiece is turned by hand, Micro-Manager picks its pixel size from the preset for the objective it believes is mounted. Choosing an objective in QPSC does not turn the nosepiece, so Micro-Manager can stay on another label and report pixel size 0.

QPSC can select the Micro-Manager preset for you, but only for objectives that declare it in the microscope YAML (group and preset names differ between labs, so nothing is assumed):

```yaml
hardware:
  objectives:
  - id: LOCI_OBJECTIVE_OLYMPUS_20X_POL_001
    mm_preset: {group: Objective Lens, preset: 20x, motorized: false}
```

- `motorized: false` (a labeling device that moves nothing): QPSC applies the preset silently when you choose the objective, and again when it connects.
- `motorized: true`, or the key left out (a motorized turret): QPSC asks first in a dialog whose default answer is **Don't move**. It never moves a turret on connect or during an acquisition.
- If the group or preset name does not exist, QPSC shows a warning listing the groups or presets that do exist. Correct `mm_preset` in the YAML and choose the objective again.

Objectives without `mm_preset` are left alone, so for those, set the objective in Micro-Manager by hand. The server must be the version that supports `MMPRESET`.

#### Q: Acquisition starts but no images appear

**A:** Check Python server console for errors. Common causes:

1. **Camera not triggering:** Check Micro-Manager can acquire images manually
2. **Wrong save location:** Python server might be saving to unexpected folder - check console messages
3. **Permissions error:** Python server can't write to the output directory
4. **Out of disk space:** Check available space on target drive

#### Q: First few tiles are black or very dark

**A:** Camera needs time to stabilize after starting acquisition:
1. Increase "settling time" in microscope config (default: 100ms, try 500ms)
2. Check camera exposure time is reasonable for your sample
3. Verify illumination is on and stable

#### Q: Images are overexposed (too bright/white)

**A:** Exposure time too long. PPM exposures are auto-derived from background flat-field → config file → preferences. To adjust:
1. Run **Background Collection** with lower exposure times
2. Or edit `imageprocessing_PPM.yml` to lower exposure values for the angles
3. Or change PPM exposure preferences (Extensions > QP Scope > Preferences > PPM)
4. Check if adaptive exposure is enabled (it should auto-adjust, but initial value might be wrong)

#### Q: Images are underexposed (too dark)

**A:** Exposure time too short or illumination problem. To fix:
1. Run **Background Collection** with higher exposure times
2. Or edit `imageprocessing_PPM.yml` to increase exposure values for the angles
3. Or change PPM exposure preferences (Extensions > QP Scope > Preferences > PPM)
4. Check microscope illumination is on at correct intensity
5. Verify camera gain settings in Micro-Manager

#### Q: Autofocus isn't working - images out of focus

**A:** Several possibilities:

**Tissue Detection Issue:**
- Autofocus might think there's no tissue at that position
- Check logs for "Tissue stats: texture=X" messages
- If texture values are low (< 0.005), tissue detection thresholds might need adjustment
- Edit `autofocus_PPM.yml` and lower `texture_threshold` value

**Autofocus Hardware:**
- Verify Z-stage works in Micro-Manager
- Check autofocus search range is reasonable (default 30um)
- Try manual focus workflow to verify Z-control works

**Configuration:**
- Check `n_steps` (number of focus steps) - should be 15-25 for most applications
- Verify `search_range_um` covers your sample thickness variation

#### Q: Live Viewer shows only the cropped center after streaming Autofocus refused

**A:** Two iterations:

- **First fix (2026-05-08, microscope_command_server `44b0ab0`):** the two pre-flight `UNAVAILABLE` early returns (blur-budget exceeded, saturation > threshold) sat outside the try/finally that called `_restore_roi`, so the centered 50% scan crop leaked past the refusal. Both branches now restore the ROI explicitly before returning.
- **Second fix (2026-05-11, microscope_command_server `7f40a47`):** `_apply_crop_roi` and `_restore_roi` were *relative* — they read whatever ROI the camera was in on entry and restored to that, not to full sensor. If the camera entered AF in an already-cropped state (from any pre-`44b0ab0` leak, an MM Property Browser action, or an external code path), every "restore" preserved the crop instead of recovering. After `7f40a47` both functions anchor *absolutely* on full sensor: entry calls `clear_roi()` first to establish the canonical baseline, exit calls `clear_roi()` first to return there. The camera unconditionally ends streaming AF at full sensor regardless of entry state.

Combined, the symptom (live image stuck at the central 50% after Autofocus reports "NO FOCUS" or shows a saturation dialog) is unreachable on a current build. Diagnostic: server log now contains `STREAM_AF:entry camera ROI = (X, Y, AxB)` at the start of every AF run and `STREAM_AF:restored camera ROI to (X, Y, AxB) [full sensor]` at the end. If those two lines disagree, the absolute anchoring has been defeated -- file an issue.

#### Q: Streaming Autofocus refuses with "metric range X% of peak is within noise"

**A:** This is the `metric_flat` refusal, raised when the focus metric varies by less than 4% of the peak across the scanned Z range AND no clean Gaussian shape is detected AND no monotonic slope is detected. Three distinct failure modes share this message:

1. **The scan window is genuinely inside one depth-of-field.** Widen the range from the Live Viewer dropdown (the dropdown now repopulates per-objective: 10x up to 100 um, 20x up to 50 um, 40x up to 20 um, 60x+ up to 10 um -- see [tools/live-viewer.md](tools/live-viewer.md)) or fall back to Sweep Autofocus.
2. **The stage is not actually moving at the configured slow speed.** As of 2026-05-05 (commit `a5e2b87`) the server logs `STREAM_AF:post-scan stage Z=... (expected z_end=...); achieved X% of planned Y um` after the scan loop. If `X%` is below 50% or above 150%, the warning line names the YAML key to fix: `stage.streaming_af.slow_speed_value` and `stage.streaming_af.slow_speed_um_per_s`. The same commit dumps the per-sample (t, z, metric) trace on the refusal path so you can confirm whether all samples are at one Z (stuck stage) or actually swept (featureless sample).
3. **The metric is the wrong tool for this objective / sample.** As of 2026-05-12 (commits `401f014` through `8d89d9b`), three layered edge-detection checks fire BEFORE this refusal so a peak just past the scan boundary or a clean monotonic slope across the scan gets a retry walk instead of UNAVAILABLE. If you still see `metric_flat` after those checks, the metric genuinely has no signal in this Z range -- consider changing `score_metric` per objective in `autofocus_<scope>.yml` (see "Streaming Autofocus keeps focusing on dust" below).

#### Q: Streaming Autofocus commits the wrong Z when I start far from focus

**A:** Fixed 2026-05-12 (commit `8d89d9b`). Previously, when streaming AF started 10-30 um from focus, the gaussian fit converged at the edge of the sampled samples (where `_gaussian_peak` clamps `mu` to `[z_arr.min(), z_arr.max()]`), and the algorithm committed that boundary-pinned peak instead of walking past it to find the real peak. The legacy edge-of-window check used the commanded `z_start`/`z_end` with a 10%-of-range tolerance, but `HEAD_DISCARD_MS=600` removed the first ~7 um of every scan, so a peak at the actual sampled boundary sat 7 um inside the commanded boundary and was mis-classified as interior.

The fix adds three layered checks before the success commit:
1. **mu-at-sampled-boundary**: when the gaussian fits a clean peak (R^2 >= 0.70, sigma < 0.45*span) and `mu` is within `sigma_fit` of the first/last in-motion sample's z, classify as `edge_low`/`edge_high` and walk one full range in that direction. Returns `best_z = mu_fit` as a fallback.
2. **Pearson-correlation slope detector**: when the gaussian fit is degenerate (sigma at upper bound), check Pearson r between z and metric; if `|r| >= 0.5` and amplitude >= 0.5%, classify as `edge_low`/`edge_high` per sign of r.
3. **Post-loop mu-fallback**: when retries exhaust without a `success`, commit to the best `mu` from an earlier mu-at-boundary attempt instead of UNAVAILABLE.

Diagnostic: a successful walk-and-recover logs `STREAM_AF:gaussian mu=... pinned within ... um of sampled ... boundary` on attempt 1, followed by `STREAM_AF:committed final Z=...` after attempt 2 finds the real peak. See `claude-reports/archive/2026-05/2026-05-12_streaming-af-edge-detection-layers.md` for the full design and verification protocol.

#### Q: Streaming Autofocus keeps focusing on dust / commits to a non-tissue Z

**A:** The default per-objective `score_metric` in `autofocus_<scope>.yml` is `laplacian_variance` for PPM modalities. This metric is `var(scipy.ndimage.laplace(gray))` -- variance of squared Laplace responses -- which means a handful of sharp dust pixels at a non-tissue focus plane can outvote broader tissue contrast (the squared per-pixel responses blow up for high-curvature outliers). The AF then walks toward the dust speck, not the tissue.

Workaround: change `score_metric` for the affected objective to `brenner_gradient`. Brenner is `sum((I[x+2] - I[x])^2)` -- still squared, but a directional first difference where broader tissue features contribute area-proportionally. Confirmed 2026-05-12 on OWS3 PPM 10x: laplacian_variance committed Z=-16.7 (dust) when true tissue focus was at Z=-26; switching to brenner_gradient found Z=-26 on the same FOV.

Steps:
1. Open the Autofocus Editor (Extensions > QP Scope > Autofocus Editor)
2. Select the affected objective (e.g. `LOCI_OBJECTIVE_OLYMPUS_10X_001`)
3. Change `score_metric` from `laplacian_variance` to `brenner_gradient`
4. Save and retry.

The packaged manifest's default per-modality is still `laplacian_variance`; per-rig YAML override is the current recommendation. If multiple rigs hit this, consider promoting `brenner_gradient` to the modality default (out of scope for now -- need more evidence across scopes/scenes).

#### Q: Focus went bad partway through an acquisition and every tile after that is out of focus

**A:** Two-part answer -- what the software now does to contain it, and the underlying cause to fix.

This is a *focus runaway*: a sweep correction (or a standard-AF edge-retry) commits a large wrong Z, that Z carries forward as the hint for the next tile, and focus walks progressively further off the sample. The stitched mosaic shows a hard seam -- sharp tiles before the event, uniformly blurry tiles after. It is most likely when the focus metric is *contrast-inverted*: on a heavily saturated channel (e.g. PPM red clipping at 255), moving out of focus can *raise* the apparent gradient, so the focus curve ramps toward an edge instead of peaking at focus.

As of 2026-06-02 the software fails safe instead of walking: the sweep drift check will not commit a correction larger than one search window from where it started (it holds the current Z), standard AF refuses an edge peak that never brackets focus (falling back to `p98_p2` or manual focus), and the acquisition workflow rejects a single-tile Z jump > 25 um from the last good plane rather than carrying it forward. You will see warnings like `refusing to chase boundary peak`, `Edge-retry budget exhausted ... refusing unbracketed edge peak`, or `Rejecting runaway final Z` in the logs. Full analysis: `claude-reports/archive/2026-06/2026-06-02_autofocus-focus-runaway.md`.

To remove the *cause* (so AF works normally instead of falling back every tile): check the server log for `SATURATION WARNING` lines and a session-wide `metric is contrast-inverted at this XY` on the focus curve. If the red (or any) channel is clipping, lower the per-angle exposure / fix the white balance for that objective so no channel saturates -- a non-clipped image gives a normal focus curve and AF stops needing the `p98_p2` fallback.

#### Q: Autofocus is too slow

**A:** Reduce the number of autofocus positions:
1. Edit `autofocus_PPM.yml`
2. Increase `n_tiles` value (e.g., from 2 to 5)
3. `n_tiles=5` means autofocus every 5 tiles instead of every 2 tiles
4. Faster acquisition but less frequent focus updates

#### Q: "Stage safe-Z clearance" notification after multi-slide batch

**A:** This notification appears at the end of a multi-slide acquisition run when the achieved focus positions have drifted dangerously close to (or across) the declared safe Z retraction point.

**What this means:**

The safe Z is the position where the objective retracts to clear the sample during autofocus and tool exchange. It is measured once during setup, but the thing it must clear moves: slides vary in thickness, an insert gets re-seated, a dish is swapped for a plate. If the sample plane drifts toward the retraction point, "retracting" stops providing clearance.

The notification reports one of two findings:

1. **"Focus positions fell on BOTH SIDES of the configured safe Z"** (serious)
   - Your achieved focus Z values straddle the retraction point
   - For some samples, retracting to the safe Z would drive the objective INTO the sample
   - This is the case where collision risk is real

2. **"Focus came within X um of the configured safe Z"** (warning)
   - Clearance is shrinking, though still on the correct side
   - The sample plane is drifting toward the retraction point

**Why it matters:**

Silent focus-drift is dangerous: autofocus will keep succeeding as the sample plane drifts toward the retraction point, right up to the run where collision actually occurs. There is no autofocus metric that would catch it — everything looks fine until the hard stop.

**What to do:**

1. **For the serious case (both sides):** Stop running unattended autofocus immediately. Do not proceed until you have re-measured the safe Z.

2. **For the warning case (within 50 µm):** Schedule a re-measurement, but the data from this run is still safe. The warning exists so you catch the drift before it becomes dangerous.

**How to re-measure:**

1. Manually focus on the sample using the Live Viewer
2. Note the Z position
3. Manually move to your declared safe Z and confirm the objective is clear of the sample
4. If the measured Z and safe Z are closer than expected, or if measured Z is on the wrong side of safe Z, update the YAML configuration:

```yaml
stage:
  inserts:
    configurations:
      <insert_id>:
        safe_z_um_by_modality:
          <modality>: <new_measured_safe_z>
```

5. Restart QuPath and retry

See [PREFERENCES > Safe Z](../PREFERENCES.md#safe-z-retraction-point) for the full configuration hierarchy.

#### Q: Autofocus failed and the dialog asks me to focus, but the Live Viewer Z controls do nothing

**A:** Fixed 2026-09-17. Stage movement is locked while an acquisition is active, and that lock also caught Z during the manual-focus dialog -- the one moment the software is explicitly asking the user to set focus by hand, which made "Use Current Focus" the only reachable answer. The Z field, the Z scroll wheel and the Z bar are now unlocked while that dialog is open (the status line reads "Manual focus: Z unlocked"). XY stays locked on purpose: moving off the tile would acquire the wrong field. If Z still does nothing, check that Live View is on -- movement is gated on it separately, and the Navigate tab shows "Live View is Off".

The same dialog now carries an **Open Autofocus Configuration...** button, which opens the strategy editor without answering the dialog, so a mismatched AF strategy can be changed before choosing Retry.

#### Q: I enabled "Disable All Autofocus" but the manual focus dialog still appeared

**A:** Fixed 2026-04-26. The Java side previously dropped the `--af-tiles`/`--af-steps`/`--af-range` triplet but didn't tell the server "no AF at all", so the server fell back to YAML defaults and ran AF normally (including the manual-focus prompt on the first failure). Now the Java side sends an explicit `--af-disabled` flag the server short-circuits on. If you still see manual focus prompts after this fix, confirm: (1) the QuPath build is current (commit `98edcf2` or later), (2) the server is current (commit `b5ae861` or later), (3) "Disable All Autofocus (Danger)" is actually checked in Preferences (Extensions > QP Scope > Preferences). Server log should show a single `Autofocus DISABLED for this acquisition` line at workflow start.

**Note:** autofocus has one preference switch -- the Preferences "Disable All Autofocus (Danger)" toggle. A Z-stack also runs without autofocus while **Autofocus off for Z-stacks** is checked under Z-Stack Options (on by default), so a stack can run without autofocus even with the preference off; clear that box to autofocus the stack. **Autofocus off for time-lapse** under Time-Lapse Options (also on by default) does the same for a time-lapse. The Acquisition Wizard shows a read-only `Autofocus: enabled / DISABLED` status reflecting that preference (the old wizard "Disable Autofocus" checkbox was removed; it wrote the same preference and caused exactly this kind of confusion). Don't confuse it with "No Manual Autofocus", which leaves AF running and only suppresses the failure prompt.

#### Q: Time-remaining estimate is wildly off after a slow start

**A:** Fixed 2026-04-26 (commit `df1092f`). The mid-run estimator previously computed `(now - workflowStartTime) / totalTilesCompleted`, which folded everything that happened *before* the first tile finished -- pre-acquisition AF, blocking modals, manual-focus dialog wait time -- into the per-tile mean. A 30-second pause at the start could turn a 12-tile / 4 s-per-tile acquisition into "5 hours remaining" once the first tile finished. Now the estimator uses the rolling `allTileTimes` mean (already collected with tile 1 excluded for this exact reason). The first-tile fallback keeps the legacy formula because there's no sample yet, but from tile 2 onward the estimate reflects steady-state cadence only.

#### Q: Multi-slide batch halted with "Stage position is not trustworthy"

**A:** The stage reported a position well outside the region being acquired, for several samples running. The region's acquisition is canceled and the rest of the pass is halted.

**What it means.** A Prior controller has no absolute reference and nothing to home to: it knows only where it is relative to wherever it was zeroed. A controller that restarts resumes with position 0,0 wherever it happens to be standing, and from then on it moves exactly where commanded and reports exactly that -- which is why nothing that compares a commanded position against the position reported after the move can see it. A moved origin is the most likely explanation for this alert, but a stage that physically failed to reach a commanded position looks the same from here, so the alert says the position and the coordinates disagree rather than naming a cause.

**Why the whole pass stops.** Every slide in the batch had its alignment measured against the old origin. Acquiring the rest would image the wrong part of each one. On 2026-10-02 a four-slide run did exactly that: the first slide, acquired seconds after its alignment was measured, was correct, and the three acquired 9, 12 and 30 hours later were progressively offset -- the last badly enough to return two regions of slide label.

**To recover.** Re-establish the origin; nothing in software can do it for you.

1. Fit the calibration slide, face up, text in the upper right, and select the 40x objective.
2. Position so the grid inside the circle sits in the upper-right corner of the Micro-Manager viewer.
3. On the controller itself: **Menu -> XY mode -> Zero**. This is a controller operation, not a Micro-Manager one.
4. Verify before trusting it. On PPM, slide 2's center should read about `(10598, -12592)`. If a slide center reads outside the configured travel limits, the frame is still wrong.
5. Run **Set Up All Remaining** to re-measure every alignment against the corrected origin. Do **not** use **Acquire All Set-Up** -- those alignments are the ones measured against the old origin, which is why the pass stopped.

**If it fires again.** The alert is re-armed each time you start a pass, so a second alert is a second detection, not an echo of the first. Check for an intermittent controller fault, and consider capping the XY motion profile (`stage.xy_motion` in `config_<SCOPE>.yml`) if it is not already set -- maximum speed and acceleration on the long slot-to-slot traverses is the suspected trigger.

**What this check cannot do.** It only sees the disagreement while the stage is still parked at the reading that exposed it; after the next commanded move the controller's reports agree with the region again. The deterministic detectors live in the command server, which compares the reported position against the last commanded one before each move and reads the motion profile back after long moves.

#### Q: "Saturation Limit Exceeded" dialog appears during acquisition (PPM)

**A:** This dialog appears when the birefringence saturation guard (PPM modalities) detects that the initial monitoring tiles are saturated. The acquisition pauses and offers two options:

**What each choice does:**

- **Continue anyway** (red button) -- Acquire despite saturation. Useful for faint signal that needs a higher exposure. This choice disables the saturation guard for the rest of this acquisition run. Saturated angles cannot be background-corrected, but the data will be acquired and stitched normally.

- **Cancel acquisition** (default button) -- Abort the acquisition as you would in the old hard-abort behavior. You can lower settings and retry.

**Why saturation happens and how to avoid it:**

The saturation guard monitors the initial tiles to detect overexposed data before committing to a full multi-angle scan. Saturation typically occurs when the White Balance Target Intensity is too high for your sample.

**To fix:**
1. Click Cancel to abort the current acquisition
2. Lower the White Balance Target Intensity in the next acquisition attempt (try reducing by 10-20 units)
3. Retry the acquisition

Alternatively, if you are confident the faint signal genuinely requires the higher exposure, click Continue anyway.

**Server compatibility:** Older versions of `microscope_command_server` (before 2026-05-22) hard-abort on saturation instead of prompting. The interactive dialog requires a matching server build. If your server is older and saturation is detected, the acquisition will abort without showing this dialog.

#### Q: Z-stack with fluorescence channels saves only one image per tile (no Z planes)

**A:** Fixed 2026-04-26 (commit `e8e3799`). The widefield IF tile path was snapping once per channel and ignoring `ctx.z_offsets` entirely, so Z-stack settings on fluorescence acquisitions silently dropped to single-plane (logs showed "264 total images" but only 24 saved when channels=2, planes=11). Now the channel loop iterates Z planes per channel, accumulates, and applies the configured projection. Output: one projected file per `<output>/<channel>/<tile>.tif`; with `--save-raw` also `<output>/<channel>/z000/`, etc.

#### Q: Z-stack progress dialog shows 34/12 positions

**A:** Fixed 2026-04-26 (commit `e86ae06`). `AcquisitionManager.monitorAcquisition` was computing `stepsPerPosition` as `max(channels, angles)` and ignoring Z-planes entirely. With FITC + Cy5 + 11 Z-planes the server reported 264 progress increments but Java divided by 2 instead of 22, overshooting the 12-position denominator. Now the multiplier includes `ceil(zRange/zStep) + 1` when Z-stack is enabled, matching the existing logic in `BoundedAcquisitionWorkflow`.

#### Q: "Interval too short for acquisition" dialog blocks my time-lapse

**A:** This blocking validation dialog appears before starting a time-lapse when the configured interval is shorter than the estimated per-timepoint acquisition duration.

**What the dialog shows:**

- Modality, Z planes, timepoints, and configured interval
- Estimated per-timepoint duration (conservative lower bound)
- Two options: **Adjust settings** or **Proceed anyway**

**Why this triggers:**

The estimate catches order-of-magnitude misconfigurations:
- **Single-plane brightfield:** ~0.5 seconds per timepoint
- **Single-plane PPM (4 angles):** ~1.2 seconds per timepoint  
- **Multi-plane acquisitions:** (planes) × (angles × 0.25 sec/frame + 0.2 sec/plane overhead)

For example: 21 planes × (4 angles × 0.25 + 0.2) ≈ 25 seconds per timepoint. An interval of 10 seconds would trigger the warning.

**To fix:**

**Option 1 (recommended):** Click **Adjust settings** and:
- Increase the interval to match or exceed the estimated duration, OR
- Reduce Z planes by increasing step size, OR
- Switch to a single-angle modality if 4-angle PPM is not needed

**Option 2:** Click **Proceed anyway** if you understand the tradeoff. The time-lapse will run, but timepoints will overlap and the system cannot keep pace with the interval. After acquisition completes, a post-acquisition warning dialog shows how far behind the run fell.

**Note:** This pre-flight dialog only fires in the **Z-Stack / Time-Lapse single-point dialog** and the standalone **Stack / Time-Lapse** workflow. The bounded multi-tile wizard surfaces slip via a **runtime** "Time-lapse falling behind" modal after the slip is detected mid-acquisition, not pre-flight.

**The warning choice is remembered for this session**, so you won't see it again for the same (modality, planes, interval) combination if you pick "Proceed anyway."

### Micro-Manager MDA Export

See [UTILITIES.md -- Exporting to Micro-Manager MDA](UTILITIES.md#exporting-to-micro-manager-mda) for the full feature overview.

#### Q: MM MDA file loaded, but autofocus fails to run.

**A:** Expected. QPSC ran its own per-tile server-side streaming autofocus during the original acquisition, so the exported MDA writes `useAutofocus: false` to keep MM's `AutofocusManager` from fighting that focus. If you want MM to autofocus when re-running the plan, re-tick the **Autofocus** checkbox in the MDA window and pick an MM AF method.

#### Q: Stage Position List "Load..." button shows the .pos file but positions don't appear.

**A:** The `.pos` file references stage devices by name. Confirm the `mm_stage_devices:` block in the microscope YAML (`xy_stage` and `z_stage`) names the same device labels as your MM hardware config (default `XYStage` and `ZStage`). If they differ, edit the YAML and re-export, or hand-edit the `Device` entries in `MDA_<region>.pos` to match the MM device labels. If the YAML block was omitted, the writer falls back to `("XYStage", "ZStage")` and logs a WARN to that effect.

#### Q: Stage Position List "Load..." silently ignores the .pos file -- no positions, no error.

**A:** The file is not in MM's property-map format. MM 2.0 saves position lists as a "Micro-Manager Property Map" version 2 document: every value is wrapped in a `{"type": ..., "scalar"|"array": ...}` envelope under a top-level `map` key. A plain JSON object carrying the same field names parses as JSON but has no `map` key, so `PositionListDlg` discards it without raising a dialog -- the Load appears to do nothing at all. QPSC wrote that wrong shape before 2026-09-18; re-export the region with a current build. A valid QPSC `.pos` begins:

```json
{
  "encoding": "UTF-8",
  "format": "Micro-Manager Property Map",
  "major_version": 2,
  "minor_version": 0,
  "map": {
    "StagePositions": { "type": "PROPERTY_MAP", "array": [
```

If the first key you see is `STAGE_POSITIONS`, the file is from an old build and will never load.

#### Q: Live progress shows "Dimension counters out of sync".

**A:** The client-side decomposer detected a tile index past its expected total, so it cannot map the index back to a single channel / Z / position. The aggregate progress bar is still accurate. Check the latest WARN log line (it carries `k`, the plan counts, and the observed indices) and report if this is reproducible -- it most likely indicates the server's per-position loop order changed and `LiveDimensionDecomposer` needs an update. See [SOCKET_PROTOCOL.md -- Client-side dimension inference](developer/SOCKET_PROTOCOL.md#client-side-dimension-inference-no-protocol-change).

### Stitching Issues

#### Q: Stitching takes forever - where is it?

**A:** Stitching runs in the background after each region is acquired and can take several minutes for large images. It does not block QuPath and never changes the open image:

1. **Extensions > QP Scope > Acquisition controls > Stitching queue** lists every job of the session (queued, stitching, done, failed) with its latest status, elapsed time and **Time left**, and the title says when the whole queue should be done ("all done in about 3 h 20 min (around 17:55)"). A queued job's time is an estimate from its tile folders, marked "(estimate)"; a running job's comes from the speed tiles-to-pyramid measures as it stitches, so it settles within a minute or two of each step starting. Time left needs a tiles-to-pyramid that reports progress; with an older one the column stays empty. The window opens on its own when a job is enqueued and hides itself a while after the queue drains; a failed job keeps it open with the reason.
2. You can keep working, including aligning and acquiring the next slide; the stitched image is added to the project when it lands but is not opened. Use the **Open** button on its row, or the project browser.
3. Stitching time depends on the image's size, channels and bit depth and on the compression: a few minutes for a small region, hours for a whole slide at 20x (on 2026-11-06 a 2,381-tile PPM region with J2K wrote each angle's full-resolution level in 1.5 h alone and about 2 h with three angles side by side). Only one job stitches at a time, so a queue of several regions is served in order; the tiles-to-pyramid log also prints each stitch's time left every five minutes.
4. The project entries for a region appear as soon as it is handed to stitching, showing a four-piece puzzle picture ("Stitching in progress" in the description) until the file lands. An entry that keeps the picture after the queue is empty is a stitch that failed: its description says why, and **Utilities > Re-stitch Tiles...** can try again from the tiles on disk.

**Stitching time guide** (small regions; large 20x regions with J2K or several angles take far longer, see step 3):
- 10 tiles: ~30 seconds
- 50 tiles: ~2 minutes
- 150 tiles: ~5-8 minutes
- 500+ tiles: ~10-20 minutes

#### Q: Stitched image has visible tile boundaries

**A:** This is normal for zero-overlap acquisitions:
1. Add overlap percentage in acquisition settings (try 10%)
2. Overlap helps stitching algorithm blend tiles smoothly
3. More overlap = better stitching but longer acquisition time

#### Q: Fluorescence existing-image acquisition is rotated 180 degrees relative to its parent brightfield image

**A:** Fixed 2026-04-26 (commit `d94ea94`). The channel-merge import path (`StitchingHelper.importMergedImageOnly`) was passing `metadata.flipX, metadata.flipY` to `addImageToProjectWithMetadata`, but the per-channel pyramids were already written with the stitcher's `flipStitchingX/Y` baked in. The result was a second `TransformedServerBuilder` flip on top of the already-flipped merged file -- a 180° net rotation on any scope whose `stitcherFlipFlags` are non-trivial (e.g. OWS3 with inverted stage polarity). The BF single-pass path was always correct because it imported with `false, false`. Now both paths agree. If you still see rotated FL output after the fix, check that you're on commit `d94ea94` or later and re-run the affected acquisition.

#### Q: Camera Control preset Load fails with `ERR_ILLM` after a different-modality acquisition

**A:** Fixed 2026-04-26 (commit `d88fdd8`). The preset format previously stored `exp|gain|illum` with no modality binding, so loading a Brightfield preset after a Fluorescence acquisition routed power calibrated for DiaLamp into the Epi LED (which raised in `set_power` and surfaced as `ERR_ILLM`). The new format prepends the active profile name (`profile|exp|gain|illum`) and the Load path runs `APPLYPR` for the saved profile *before* `SETCAM`/`SETILLM`. Legacy presets still load (the leading segment is detected by whether it parses as a float) and auto-resolve to the first profile matching the section's modality.

#### Q: Camera Control "Set intensity" field accepted any number but Apply gave `Cannot set property "State" to "1.000000"`

**A:** Fixed 2026-04-26 (commits `f5be41e` / `e010910` / `698e487`). Some MM device adapters expose only an enumerated `State` property with discrete values like `"0"` / `"1"` and no continuous intensity knob. Configs declare these by pointing `state_property` and `intensity_property` at the same MM property name. The old `set_power` flow wrote `State="1"` (string, OK) then `State=1.0` (float, serialized by pycromanager as `"1.000000"`) which MM rejected. Now `DevicePropertyIllumination._is_binary()` detects this case and skips the float intensity write entirely. The Camera Control dialog also reads `value_type` from `GETCAP` and renders a checkbox instead of a TextField for binary sources, so users can't type invalid values in the first place.

#### Q: Stitching fails - "TileConfiguration.txt not found"

**A:** The tile coordinate file is missing:
1. Check the temp tiles folder still exists (QuPath might have cleaned it up early)
2. Look for Python server errors during acquisition (acquisition might have failed silently)
3. Verify Python server completed acquisition successfully before stitching started

#### Q: My older stitched images have black upper pyramid levels - is that still a risk?

**A:** No -- this was fixed by replacing QuPath's `OMEPyramidWriter` with a direct tiled-pyramidal OME-TIFF writer (`DirectTiffOutputWriter` in `qupath-extension-tiles-to-pyramid`).

**The old bug (for context):** at pyramid levels whose dimensions were not a clean multiple of the 512 px tile size, QuPath's writer queued tiles past the right/bottom edge; the underlying TiffWriter rejected them (`FormatException: X:1024 must be < 854` or similar) and *logged* the failure at ERROR without throwing. The full-resolution level wrote fine, so the image opened, but the downsampled levels came out black. Stitched mosaics almost never have clean-multiple dimensions, so this was common. It spawned a tower of workarounds: per-tile error monitoring, automatic retry (3 attempts), and an `OME_TIFF_VIA_ZARR` escalation that stitched to ZARR and converted back to TIFF in the background.

**Now:** the direct writer drives Bio-Formats with only the safe `Math.min`-clamped tile loop, so partial edge tiles are correct by construction; the bug cannot occur. The error monitor, the retry/escalation logic, and the `OME_TIFF_VIA_ZARR` format have all been removed. The writer also writes straight to its final path (no temp-file rename), which removed the separate Windows "being used by another process" rename failures.

If you have *old* stitched files with black upper levels from before this fix, re-stitch them with **Extensions > QPSC > Utilities > Project Tools > Re-stitch Tiles** (tiles in `TempTiles/` are preserved).

#### Q: Stitching failed but my tiles were acquired - how do I re-stitch?

**A:** This is fully recoverable. Your tiles and TileConfiguration.txt files are preserved in the TempTiles folder after a stitching failure.

**Recommended method - QPSC Re-stitch utility (adds images to project):**

1. Open the QuPath project where you want the stitched images
2. Go to **Extensions > QPSC > Utilities > Project Tools > Re-stitch Tiles**
3. Browse to your tile directory (the folder containing angle or channel subdirectories or TileConfiguration.txt)
4. Verify the pixel size (filled in from the tile folder's records once you choose it, or from the microscope config; if none is found the field stays empty and you enter it, see [UTILITIES](UTILITIES.md#re-stitch-tiles))
5. Select **Output format**: OME_TIFF (standard, single file) or OME_ZARR (faster, directory format)
6. Select **Compression**: available options are filtered by format. TIFF allows all compression types (LZW, JPEG, J2K, zstd, etc.), while ZARR-based formats are restricted to LZW, ZLIB, Uncompressed, and Default
7. For **Matching String**: leave it empty (the default), or enter `"."`, to stitch every sub-folder that holds a `TileConfiguration.txt`, including PPM angle folders (`0.0`, `90.0`), channel folders and LC-PolScope folders. Otherwise, sub-folders are selected when their name *contains* this text; for a single channel, enter its name (e.g. `"DAPI"`)
8. **Stitch duplicate image types in parallel** (checkbox): PPM angles and fluorescence channels are both "duplicate image types" — multiple captures of the same field at one stage position, captured with different settings. When checked, angles/channels stitch simultaneously (faster on SSDs); when unchecked, they stitch sequentially (safer for spinning-disk HDDs)
9. Click **Stitch & Import**

The **Stitching queue** window (Extensions > QP Scope > Acquisition controls > Stitching queue) opens and shows one row per angle (for PPM) or channel (for fluorescence) as it is stitched, with its status ("solving registration...", "stitching...") and elapsed time. For large acquisitions this can take several minutes. The window is non-modal: you can keep working in QuPath while it runs, and the stitched images are not opened when they finish; use the row's **Open** button or the project browser.

The stitched images will be created in `<projectDir>/SlideImages` (project-anchored, matching the regular acquisition path) and automatically imported into your project. When the failed run left a pending or failed placeholder entry for an output (same sample, region, angle and objective), that entry is filled in place under its own name instead of a second entry being added; when more than one placeholder could match, the output is added as a new entry. Filenames follow your configured naming pattern (respecting Objective, Annotation, Angle, and other preferences).

### Stitch record: how an image was produced

Every stitched image in `SlideImages/` has a plain-text `<image name>.stitch-info.txt` beside it (for `X.ome.tif` or `X.ome.zarr`, the file is `X.stitch-info.txt`). Open it in any text editor to see how that image was made. It has these sections:

- `[image]`: the file and when it was written.
- `[source tiles]`: the tile folder, number of tile positions, tile size, and mosaic size.
- `[stitching]`: method, pixel size, downsample, stage-axis negation, overlap blending, format, compression.
- `[registration]`: whether tile positions were corrected from image content and how. The possible results are off, solved, reused from a sibling channel/angle, refused, or failed. It also records which channel(s) were aligned on, how many overlaps were accepted, the settings, and, for a merged alignment, each channel's scale. It includes a copy of the header of `TileRegistration.txt`.
- `[software]`: tiles-to-pyramid, QuPath, Java and OS versions, and the computer.
- `[acquisition]` (added by QPSC): sample, modality, objective, detector, microscope, region, parent image and offset, stage bounds, field of view, the white balance mode, the stage/camera transform, the QPSC version, the acquisition folder and its record files (`acquisition_command_*.txt`, `acquisition_metadata.*`, `MMproperties.txt`, autofocus diagnostics, tile manifests), and the full acquisition command. Stitching Recovery notes that it produced the image.

**Which white balance was used?** Look for the `white balance:` line in `[acquisition]`, for example `white balance: Per-angle (PPM) (per_angle)` or `white balance: Off (off)`. It is read from `--wb-mode` in the acquisition command. `not recorded` means the command had no `--wb-mode` (or the acquisition folder is gone); that is not an error. The same mode is saved on the image's project entry as `white_balance` (protocol name: `off`, `camera_awb`, `simple`, `per_angle`), so it shows in QuPath's image metadata. Entries imported before this was added do not have it; their stitch record's acquisition command still shows `--wb-mode`.

**Which background was used?** The `background profile:` and `background folder:` lines in `[acquisition]`, read from `--bg-profile` and `--bg-folder` in the acquisition command. `none` means the acquisition ran without background correction; `not recorded` on the profile line means a folder was sent by a QPSC from before background profiles. The profile id is also saved on the image's project entry as `background_profile`. The server's `acquisition_metadata.json` in the acquisition folder records `bg_profile`, `bg_folder`, the files it loaded and whether it switched correction off (needs the matching microscope_command_server).

**Was a BaSiC profile used?** The `BaSiC profile:` line in `[acquisition]`, read from `--flatfield-folder` in the acquisition command. `none` means no BaSiC profile was applied (background images, or no correction). The folder is also saved on the image's project entry as `flatfield_profile`. A BaSiC profile and background images are never both applied to one acquisition.

**Was LC-PolScope background drift correction on?** The `background drift correction:` line in `[acquisition]`, read from `--bg-drift` and `--bg-drift-interval-min` in the acquisition command: `ON, background spot every 10 min`, `ON, tile glass only` or `OFF`. The line is absent for other modalities and for acquisitions from before the setting existed. The same text is saved on the image's project entry as `background_drift_correction`. To find when the setting changed, search the QPSC log for `Background drift correction changed by`: each change names the dialog that made it.

A merged multichannel image's record lists the per-channel images it was built from and includes each one's record. The record follows the image when QPSC renames it, but not if you rename or move the image yourself. Rename the `.stitch-info.txt` to match, or it will no longer be next to its image. Needs tiles-to-pyramid 0.7.1 or later. With an older version, images have no record.

**Alternative method - standalone stitching (file only, no project import):**

If you just need the stitched file without project integration:
1. Go to **Extensions > Tiles to Pyramid > Tiles-to-pyramid**
2. Set **Stitching Method** to **TileConfiguration.txt file**, click **Select Folder**, and choose the annotation folder (e.g. `TempTiles/bounds`)
3. In **Stitch sub-folders with text string**, enter `.` for PPM angle folders (or the channel name for a channel folder). Check that **Pixel size, microns** matches the camera pixel size for the objective used (tick **Manually edit pixel size** to change it; needs tiles-to-pyramid 0.6.9 or later, which shows this field for the TileConfiguration method), then click **Stitch**
4. When it finishes, the **Tiles to Pyramid - Result** window lists the output paths; the files are written into the folder you selected. Add them to your project via **File > Open** or drag-and-drop

**Tile directory structure for reference:**
```
TempTiles/
  annotationName/           (e.g., "Tissue_12345_67890" or "bounds")
    0.0/                    (angle subdirectory - PPM only)
      tile_001_001.tif
      tile_001_002.tif
      ...
      TileConfiguration.txt
    5.0/
      ...
    90.0/
      ...
```

**If you see `_temp_` folders (e.g., `_temp_90_0`):**

During multi-angle stitching, each angle is temporarily isolated into a `_temp_<angle>` directory. If stitching crashes before cleanup completes, tiles for that angle get stuck there:
```
annotationName/
  _temp_90_0/              <-- angle 90.0 stuck here after crash
    90.0/
      tile_001_001.tif
      TileConfiguration.txt
  0.0/                     <-- other angles may be fine
    ...
```

To recover stuck angles:
- **Option A (recommended):** Point the Re-stitch utility at the `_temp_90_0` folder and use matching string `90.0` (or leave it empty)
- **Option B:** Manually move the angle folder (e.g., `90.0/`) back up to the annotation directory, then delete the empty `_temp_*` folder. This restores the normal layout for any stitching approach.

Only the angle that was being processed when stitching failed will be stuck -- angles that completed before the crash were already restored to their normal location.

**Tips:**
- If the original stitching failed due to memory, try closing other images first or increasing QuPath memory (Edit > Preferences > General)
- For very large acquisitions (1000+ tiles), stitching may take 5-15 minutes -- do not interact with QuPath during stitching
- The tiles-to-pyramid extension must be installed (it should be, as QPSC depends on it)

#### Q: Stitched image is in wrong location in QuPath

**A:** Pixel size calibration issue:
1. Check if the original image has pixel size metadata
2. Verify microscope config has correct `pixel_size_microns` value
3. For annotation-based acquisitions, pixel size MUST be set - check logs for warnings

### PPM-Specific Issues

#### Q: Warning says "exposure settings don't match background"

**A:** This is informational, not an error:
- You selected different exposure times than what's in your saved background images
- You can proceed anyway (background correction won't be applied)
- Or collect new background images with matching exposures

To fix permanently:
1. Run Extensions > QPSC > Utilities > Image Quality > Background Collection
2. Use the same angles and exposures you plan to use for acquisitions
3. System will use these backgrounds automatically in future acquisitions

#### Q: Some tiles in stitched image are very bright (saturated)

**A:** This was a rotation stage bug that's been fixed, but if you see it:

**Cause:** Wrong rotation angle during acquisition (likely 90 deg instead of intended angle)

**Fix:**
1. Update smart-wsi-scanner to latest version (includes rotation fixes)
2. Check Python server console during acquisition for "Angle sequence issue" warnings
3. If you see these warnings, the rotation stage is having trouble - may need hardware reset

**Workaround:** Restart Micro-Manager and Python server between acquisitions

#### Q: Birefringence images show tile-to-tile brightness variations

**A:** This was a normalization bug that's been fixed. Make sure you have latest version:
- Update smart-wsi-scanner to latest version
- Old version normalized each tile separately causing brightness mismatch
- New version uses consistent scaling across entire mosaic

### PPM Reference Slide Calibration

#### Q: Calibration fails with "no spokes detected"

**A:** The detection thresholds may not match your camera output. Check the debug mask image in the failure dialog:
- **All BLACK mask:** Thresholds are too high. Lower saturation threshold (try 0.05) and/or value threshold (try 0.05).
- **All WHITE mask:** Thresholds are too low. Raise saturation threshold (try 0.2) and/or value threshold (try 0.2).
- **Partial mask but wrong shapes:** Slide may not be properly positioned or focused.

Use the "Open Folder" button in the failure dialog to inspect the saved debug images.

#### Q: Detection works on sample data but fails on live camera images

**A:** Camera output characteristics may differ from test data:
1. Check camera exposure -- overexposed or underexposed images produce poor hue detection
2. Verify you are using a low polarizer angle (7, 0, or -7 degrees) for best color saturation
3. Camera white balance or gain settings may shift hue values
4. Try saving the camera image and running detection offline to isolate the issue

#### Q: Where are calibration files saved?

**A:** Files are saved to: `{calibration_folder}/ppm/{name}_*`

Default calibration folder is set in Edit > Preferences > QPSC under "Default calibration folder". The default location is a `ppm_reference_slide` subfolder under your microscope configuration directory.

Output files:
- `{name}_image.tif` -- Acquired calibration image
- `{name}.npz` -- Calibration data for PPM analysis
- `{name}_plot.png` -- Visual verification plot
- `{name}_mask.png` -- Debug segmentation mask (on failure)

#### Q: R-squared value is low (below 0.95)

**A:** A low R-squared indicates poor calibration fit:
1. Ensure the slide is flat and properly focused
2. Try a different polarizer angle
3. Check for dust, scratches, or damage on the calibration slide
4. Verify the expected spoke count matches your slide
5. Check the calibration plot for outlier points

### SHG / Laser Scanning Issues

#### Q: Live Viewer shows a completely black image with the scan engine

**A:** Check these in order:
1. **PMT is enabled** -- verify in Micro-Manager that the PMT controller (e.g., DCC100) is powered on and the gain is set above 0%
2. **Pockels cell voltage is above 0** -- a Pockels cell at 0V blocks all laser light
3. **Laser shutter is open** -- check both the physical shutter and any digital IO shutter state
4. **Laser is on and at the correct wavelength** -- verify in Micro-Manager
5. **Correct camera is selected** -- the scan engine (e.g., OSc-LSM) must be the active camera, not the brightfield camera

#### Q: SHG image is very noisy or has hot pixels

**A:** This is typically a signal-to-noise issue:
- **Increase averaging** -- set averaging to 2-4 frames in the acquisition profile
- **Reduce scan speed** -- lower the pixel rate (longer dwell time per pixel improves SNR)
- **Reduce PMT gain** if the image is saturated; increase if too dim
- **Check for ambient light** -- PMTs are extremely sensitive; room lights, monitor screens, or indicator LEDs can contribute noise

#### Q: Image resolution or pixel size seems wrong

**A:** For laser scanning microscopes, pixel size depends on scan resolution:
- Pixel size = `base_pixel_size_um * 256 / current_resolution`
- At 256px: base pixel size (e.g., 0.509 um)
- At 512px: half the base (e.g., 0.255 um)
- At 1024px: quarter of base (e.g., 0.127 um)
- Verify the `LSM-Resolution` property in Micro-Manager matches your expectation
- Check that the zoom factor matches `zoom.default` in your config

#### Q: Autofocus fails on SHG tissue

**A:** SHG signal is often sparser than brightfield -- not all tissue generates second harmonic:
- Lower `texture_threshold` (try 0.003-0.005)
- Lower `tissue_area_threshold` (try 0.05)
- The `normalized_variance` and `laplacian_variance` metrics both work well for SHG
- If the sample has very sparse SHG signal, consider using `n_tiles=1` (autofocus every tile)

#### Q: PMT overload warning

**A:** The PMT has been exposed to excessive light. This is a safety concern:
1. **Immediately reduce gain** or disable the PMT
2. Check for stray light sources (room lights, brightfield lamp still on)
3. Verify the modality switching sequence correctly disables the PMT before turning on the brightfield lamp
4. The DCC100 controller has a hardware overload latch -- clear it after resolving the light source

### White Balance Calibration (JAI Camera)

#### Q: Calibration fails at 40x -- channels stuck at max exposure

**A:** At higher magnifications (40x, 60x), less light reaches the sensor, particularly at polarizer angles far from uncrossed. The calibration algorithm may hit the configured max exposure without reaching target intensity.

**What happens:** The algorithm detects channels stuck at the exposure ceiling and takes corrective action:
1. **Gain boost:** If analog gain has headroom, gain is increased and exposure reduced proportionally.
2. **Exposure extension:** If gain is already at hardware max (4.0x for R/B, 64.0x for green), the max exposure limit is automatically extended up to the hardware ceiling (7900ms).
3. **Early termination:** If channels remain stuck at both hardware max gain AND hardware max exposure for 3 consecutive checks, calibration stops early with a clear message.

**If you see the warning "Extending max exposure to Xms":** This is normal behavior. The algorithm is adapting to low-light conditions.

**If you see "hardware limits reached":** The scene is too dim for the camera to achieve target intensity even at maximum settings. Try:
- Using a brighter light source or increasing lamp intensity
- Moving to an area with more signal (tissue vs. empty glass)
- Lowering the target intensity value in the calibration dialog
- Reducing the base_gain setting if R/B channels are clamped (check logs for "clamped" warnings)

#### Q: What do "base gain clamped" warnings mean?

**A:** The JAI camera has different analog gain ranges per channel:
- Red: 0.47x - 4.0x
- Green: 1.0x - 64.0x
- Blue: 0.47x - 4.0x

If `base_gain` is set higher than 4.0, the R/B channels are clamped to 4.0x while green uses the full requested value. This is expected behavior. The calibration algorithm tracks the actual clamped values and compensates accordingly.

#### Q: Where are white balance calibration files saved?

**A:** Calibration diagnostics are saved to the output path specified in the dialog. Files include:
- `convergence_log.csv` -- Per-iteration data showing exposure, gain, and intensity values
- `white_balance_settings.yml` -- Final calibration settings (can be reloaded)
- `white_balance_verification.tif` -- Image captured with final calibrated settings
- `intensity_histograms.png` -- Visual histogram and convergence plots

### Background Collection

#### Q: What are background images and do I need them?

**A:** Background images correct for uneven illumination:

**What they do:** Divide your sample images by background images to remove illumination variations

**When to collect:**
- When you change objectives
- When you change modality (e.g., PPM to brightfield)
- When illumination settings change
- Periodically (recommended monthly or after lamp changes)

**How to collect:**
1. Remove your slide (focus on empty stage or coverslip)
2. Extensions > QPSC > Utilities > Image Quality > Background Collection
3. Select modality and objective
4. Set exposure times (use same as your sample acquisitions)
5. Acquire - takes 30-60 seconds

#### Q: Background collection fails with timeout

**A:** The Python server took too long to respond:
1. Check Python server console for errors
2. Verify camera is working (test in Micro-Manager)
3. Check rotation stage isn't stuck (for PPM backgrounds)
4. Increase timeout in config if you have a slow camera

#### Q: Should I use the same exposure for backgrounds and samples?

**A:** **YES - this is critical:**
- Background and sample exposures MUST match for proper correction
- If they don't match, background correction is automatically disabled
- System will warn you if exposures don't match
- Use the same exposure times you plan to use for your samples

#### Q: Background / Acquisition Settings Mismatch warning dialog appears during acquisition

**A:** Flat-field background correction divides each tile by a reference image 
captured at known settings. When acquisition settings differ from those recorded 
in the background, the correction is applied against the wrong reference, 
causing intensity/vignetting seams in tiles.

The warning can be triggered by:

1. **Illumination intensity mismatch (brightfield/lamp-based only):** The lamp 
   intensity at background collection no longer matches the active acquisition 
   profile's `illumination_intensity` setting.

2. **Exposure mismatch (brightfield + PPM, angle-based):** Per-angle exposures 
   differ from those recorded when the background was collected. Common causes:
   - Overriding an angle's exposure in the acquisition dialog
   - Selecting an angle that has no background reference
   
   (Fluorescence per-channel exposures are not covered by this check.)

This is a **non-blocking warning** -- you can click "Proceed anyway" to continue 
acquisition, but flat-field correction will not be valid. Recommended solution:
- Re-collect backgrounds (Extensions > QPSC > Utilities > Image Quality > Background Collection)
  at the current acquisition settings, **or**
- Revert the acquisition setting (profile, exposure, lamp intensity) to match 
  the background collection settings.

Lamp intensity is sourced from the acquisition profile and is shown read-only in
the Background Collection dialog. PPM and non-lamp scopes do not show illumination
intensity warnings but will still warn on exposure mismatches.

#### Q: Fluorescence Background step says "Missing backgrounds for channel(s): ..."

**A:** A fluorescence profile collects one background per **in-use** channel
(keyed by profile). A channel is in use when it has a non-zero exposure and a
non-zero illumination intensity; channels with 0 intensity are treated as unused
and need no background. The warning means an in-use channel has no background
image yet. Re-run Background Collection with that profile selected -- the
per-channel table in the dialog shows which channels will be collected and which
are skipped as unused.

### File Management

#### Q: Where are my acquired images saved?

**A:** Location depends on workflow:

**Bounded Acquisition:**
- Creates new QuPath project in: `<Projects Folder>/<Sample Name>/`
- Stitched images in: `<Sample Name>/SlideImages/`
- Temporary tiles in: `<Sample Name>/TempTiles/` (auto-deleted after stitching)

**Acquire from Existing Image:**
- Uses currently open project
- Stitched images added to existing project
- Check project folder in QuPath (Project > Show project location)

#### Q: Can I delete the TempTiles folder?

**A:** **After stitching completes - YES**
- QuPath automatically deletes temp tiles after successful stitching (or zips them if you selected that preference)
- **Exception:** if the microscope server could not compute an LC-PolScope run's retardance and orientation images, QuPath asks whether to keep or delete the tiles before cleanup, because they are the only data those images can be computed from (see PREFERENCES > Tile Handling Method)
- **Exception:** a run that includes a Points annotation keeps all its tiles, whatever the tile-handling preference says, because Points regions are not stitched (see PREFERENCES > Tile Handling Method)
- **On acquisition failure, the tiles of unfinished regions are always deleted** regardless of your tile-handling preference (see PREFERENCES > Tile Handling Method). This prevents incomplete/corrupt tile sets from accumulating. Regions that finished earlier in the same run keep their tiles. Tile recovery is only possible if you selected "Zip" in preferences -- the zip archive will be created even on error
- **A stitch that fails keeps its tiles** whatever your tile-handling preference says, so you can run **Re-stitch Tiles** on them (see PREFERENCES > Tile Handling Method)
- You can manually delete TempTiles folder after confirming stitched images are correct
- To keep tiles for re-stitching on a successful run, set your preference to "None" (keep tiles) or "Zip" (compress them)

#### Q: Stitched images are huge - can I reduce file size?

**A:** Yes, several options:

**Option 1: Use OME-ZARR format (recommended)**
1. Edit > Preferences > QPSC
2. Change "Stitching output format" to OME_ZARR
3. 20-30% smaller files, 2-3x faster to create

**Option 2: Reduce overlap**
- Less overlap = fewer total tiles = smaller file
- But too little overlap hurts stitching quality

**Option 3: Increase compression**
- Edit tiles-to-pyramid config if you know how
- Default LZW compression is already pretty good

#### Q: ZARR files won't open in QuPath

**A:** ZARR is a directory format:
- The `.ome.zarr` folder is the complete image
- Don't move or delete files inside the folder
- QuPath should recognize ZARR automatically
- If not, check QuPath has bio-formats extension installed
- Fallback: Switch to OME-TIFF format in preferences

### Workflow-Specific

#### Q: What's the difference between "Bounded Acquisition" and "Acquire from Existing Image"?

**A:**

**Bounded Acquisition:**
- For new acquisitions starting from scratch
- You specify physical coordinates or region size
- Creates a new QuPath project
- Use when you don't have an existing overview image

**Acquire from Existing Image:**
- For targeted acquisition on loaded images
- You draw annotations in QuPath on an existing image
- Adds acquisitions to current project
- Use when you have a macro/overview image and want to acquire specific regions

**Simple rule:** If you have an overview image already, use Acquire from Existing Image. If starting fresh, use Bounded Acquisition.

#### Q: "Acquire from Existing Image" says "No macro image available"

**A:** This workflow needs an overview/macro image to define coordinates:

**Fix:**
1. Acquire or load a macro image of your entire sample first
2. Open it in QuPath before starting the workflow
3. The macro image provides the coordinate reference system

**Alternative:** Use Bounded Acquisition instead, which doesn't need a macro image

#### Q: Can I run multiple acquisitions in one session?

**A:** Yes, with some notes:

**Bounded Acquisition:**
- Creates new project each time by default
- Or if project already open, adds to existing project
- Each sample gets its own folder structure

**Acquire from Existing Image:**
- Always adds to currently open project
- Can acquire multiple annotations in one workflow run
- Best for batch processing regions of interest

**Best practice:** Keep same project open to add multiple samples, or close/reopen between completely different experiments

#### Q: "Sub-image Acquired on a Different Microscope -- Workflow Canceled"

**A:** This error appears when you try to acquire from a sub-image using the Existing Image workflow, but the sub-image was acquired on a different microscope than the one currently active.

**Why this matters:** Sub-images are acquired at a specific stage position on a specific microscope. When you use the Existing Image workflow, the sub-image's `xy_offset` metadata is interpreted as stage coordinates **on the acquiring microscope's stage frame**. If you try to use those same coordinates on a different microscope, the stage will move to the wrong physical location.

**What you see:**
- A dialog explaining the problem
- The name of the microscope that acquired the sub-image
- The name of the currently active microscope
- Two options to fix it

**To fix:**

**Option 1 (Recommended if possible):** Open the sub-image on the microscope that originally acquired it
1. Switch Micro-Manager or the scope selector to the original acquiring microscope
2. Restart QuPath or reconnect to the microscope
3. Open the sub-image entry
4. Run Acquire from Existing Image on that microscope

**Option 2 (More flexible):** Open the parent macro entry instead
1. Find and open the parent macro image (usually the overview image that contains this sub-image)
2. Draw a new annotation on the parent for the region you want
3. Run Acquire from Existing Image on the parent
4. The cross-scope alignment path will compose a fresh transform for the current microscope

**When this constraint applies:**
- You are using **Acquire from Existing Image** on a sub-image (an image that was created from a prior Bounded Acquisition or Acquire from Existing Image workflow)
- The active microscope name differs from the one that acquired the sub-image
- The system blocks the acquisition to prevent silent stage position errors

**Legacy note:** Sub-images acquired before 2026-05-14 may not have the microscope-name metadata. The system falls back to parsing the microscope name from the derived alignment JSON filename. If neither source exists, the gate logs a warning and proceeds (preserving pre-2026-05-14 behavior).

### Multi-Channel Acquisition (Widefield IF, BF+IF)

Quick fixes for the most common multi-channel failure modes. For the full reference on how channels are configured in YAML, how profile-level overrides work, and more exotic failures, see [CHANNELS.md](CHANNELS.md).

#### Q: The channel picker is empty

**A:** The acquisition dialog's Fluorescence Channels panel shows "No fluorescence channels configured for this microscope" instead of a channel grid.

**Possible causes:**
1. The selected profile's modality has no `channels:` library in YAML. The channel path only activates for widefield (`type: widefield`) and BF+IF (`type: bf_if`) modalities that declare a non-empty library.
2. The YAML parsed but every entry was rejected (e.g. missing or non-numeric `exposure_ms`). Check the log for `Skipping channel '<id>' in modalities.<modality>.channels` warnings on startup.
3. The Microscope Config File preference is pointing at the wrong YAML, or the config failed to load.

**Fix:** Add a `channels:` block under the intended modality, fix any parse warnings, and verify `Edit > Preferences > QuPath SCope > Microscope Config File` points at the right YAML. See [CHANNELS.md](CHANNELS.md#2-channel-library-schema) for the schema.

#### Q: "Acquisition refused -- no channels selected"

**A:** The picker's master "Customize channel selection" checkbox is on, but every individual channel checkbox is off. The workflow blocks the acquisition rather than silently falling back to the full library.

**Fix:** Either check at least one channel row, or un-tick the master checkbox to acquire every library channel at its default exposure.

#### Q: One channel is missing from the merged OME-TIFF

**A:** The per-channel stitch for that channel failed, so its single-channel pyramid never existed when `ChannelMerger` ran.

**Fix:** Open the acquisition log and search for warnings around `stitchChannelDirectories` that mention the missing channel id. Common root causes: no tiles were written for that channel (filter wheel timed out, server dropped the channel mid-acquisition), the `TileConfiguration.txt` references a missing tile, or the channel subdirectory is empty. The raw per-tile TIFFs under `{projectsFolder}/{sample}/<profile>/{annotation}/{channel_id}/` survive stitch failures, so you can re-run stitching with [Stitching Recovery](WORKFLOWS.md#utility-tools) once the underlying issue is fixed.

#### Q: The Acquisition Wizard, Background Collection dialog, and Live Viewer Camera tab show different modalities

**A:** They no longer can -- as of 2026-05-25 a central `ModalityState` is the single source of truth. Changing modality in any of the 8 linked dialogs (Acquisition Wizard, Background Collection, Sample Setup, Unified Acquisition, Existing Image Acquisition, Single Point Acquisition, Stack/Time-Lapse, Live Viewer Camera tab) propagates to all open dialogs AND fires `APPLYPR` to drive the hardware (filter cube, lamp / LED, condenser) -- so the "selected modality" everywhere always equals the physical hardware state.

Two combos are intentionally NOT linked:
- **Camera Control > Profile filter** -- a display filter to narrow the visible profile table; changing it does not touch hardware or other dialogs.
- **Setup Wizard > Modality** (config-time) -- runs before the scope is connected; not a runtime selector.

If you see a stale modality somewhere, it is a bug -- report it with which dialog disagreed and what was open at the time.

#### Q: Switching modality leaves my sample out of focus (e.g. brightfield -> fluorescence on the same detector)

**A:** The optical path shifts the focal plane when you switch modality even on the same detector -- filter cubes, LED-vs-lamp illumination, and condenser changes all move focus. Without calibrated parfocality the stage Z does not move when you switch modalities, so the new path starts out of focus.

**Fix:** Run [Calibrate Parfocality](tools/parfocality-calibration.md) (`Extensions > QP Scope > Utilities > Microscope Configuration > Calibrate Parfocality...`). Capture a reference Z under one profile, then refocus and capture each other profile on the same objective. Save. Subsequent modality switches via the Live Viewer Camera tab Modality dropdown will refocus automatically.

If the dialog says a switch was "skipped" in the log, the most common reasons are: (1) one of the two profiles has no calibrated offset, (2) the profiles are on different objectives (cross-objective is handled by the [turret design](../../claude-reports/design/2026-05-23_motorized-objective-turret-design.md), not parfocality), or (3) the very first switch of a session establishes the baseline -- subsequent switches apply deltas.

#### Q: BF channel is washed out or too dark on BF+IF

**A:** Transmitted-lamp intensity is wrong for the objective. The BF library entry has a `DiaLamp Intensity` (or equivalent) set for a different objective and has not been overridden for this profile.

**Fix:** Add a `channel_overrides.BF.device_properties` entry to the profile, tuning the right property for this objective. The extended merge rule replaces the matching `(device, property)` in the library entry and leaves everything else alone -- you do not have to redeclare the BF channel. Example for a low-magnification profile:

```yaml
BF_IF_10x:
  modality: BF_IF
  channels: [BF, DAPI, FITC, TRITC, Cy5]
  channel_overrides:
    BF:
      exposure_ms: 20
      device_properties:
        - { device: DiaLamp, property: Intensity, value: 70 }
```

See [CHANNELS.md](CHANNELS.md#3-profile-level-selection-and-overrides) for the full extended override schema.

#### Q: Channel transitions race the snap (first tile of a channel looks dim or wrong)

**A:** Some hardware (filter wheels, reflector turrets, certain light paths) reports `isBusy() = false` before the LED intensity or filter position has actually settled. Micro-Manager's `waitForDevice` cannot detect the remaining settling time, so the camera snaps too early.

**Fix:** Add `settle_ms: <N>` to the offending channel in its YAML library entry. Start with 50-100 ms and tune down. This is a dumb sleep applied after all presets and property writes have been issued and `waitForDevice` has returned, immediately before the exposure is set and the image is snapped.

### Widefield IF / BF+IF Gotchas (2026-04-13/14 session)

This section documents failure signatures that were shaken out during the OWS3 widefield IF and BF+IF bring-up. Each item is: symptom -> what the log looks like -> root cause -> where it was fixed. If you are running an older build and see one of these, upgrading to the listed commit (or newer) is the real fix.

#### Q: I picked two channels but the result only has one

**A:** The merged OME-TIFF opens in QuPath with a single channel even though two (or more) channels were checked in the picker and acquisition appeared to succeed.

**Log signature:**
```
StitchingHelper: Stitching region: bounds (single pass, no rotation or channel axis)
...
Updating server metadata for 1 channel
```

**Root cause:** The channel-library lookup used the base modality name (e.g. `widefield`) instead of the enhanced profile key (e.g. `Fluorescence_10x`) when deciding whether this was a channel-based run. The lookup returned no library, so the channel branch silently fell through to the single-pass stitcher, which flattened all the per-tile TIFFs it found into a single pancaked image.

**Resolved in:** `b40c98e` + `0a67083` -- the channel branch is now wired into `performRegionStitching` as well as `performAnnotationStitching`, and both lookups use the enhanced profile key.

#### Q: Merge said success but the output OME-TIFF is still 1 channel

**A:** The stitching log clearly reports a multichannel merge, but when you open the file in QuPath (or read the OME metadata) it has one channel.

**Log signature:**
```
ChannelMerger: Channel-merged (2 sources, 2 channels)
PyramidImageWriter: Writing plane 1/1
...
1 channel
```

**Root cause:** `PyramidImageWriter.writeOMETIFF` unconditionally called `channelsInterleaved()` on the OME builder. Under JPEG-2000 compression this packs channels as samples-per-pixel, which the downstream writer then truncates to the first sample, dropping every channel after the first.

**Resolved in:** tiles-to-pyramid `b60b689` -- `channelsInterleaved()` is now gated on `isRGB()` so only RGB images use interleaved samples. Grayscale multichannel OME-TIFFs write channels as separate planes and survive the round-trip.

#### Q: Acquisition succeeds but all tile channels look identical

**A:** Every channel subdirectory has the same number of tiles and they line up, but opening a DAPI tile and a FITC tile from the same position shows essentially the same image. Nothing is switching between channels at the hardware level.

**Log signature (server side):**
```
'mmcorej_CMMCore' object has no attribute 'setConfig'
'mmcorej_CMMCore' object has no attribute 'setProperty'
'mmcorej_CMMCore' object has no attribute 'waitForDevice'
```
These warnings appear once per channel per tile.

**Root cause:** `apply_channel_hardware_state` in the Python server used Java-style camelCase method names (`setConfig`, `setProperty`, `waitForDevice`) instead of pycromanager's snake_case equivalents (`set_config`, `set_property`, `wait_for_device`). Every hardware call raised an AttributeError, was caught by the guard clause, and was logged as a warning. The camera kept snapping, but whatever state the previous tile had left on the scope was what actually got captured -- so every "channel" came from the same hardware configuration.

**Resolved in:** server commit `2498383` -- all pycromanager calls in `apply_channel_hardware_state` now use the correct snake_case API.

#### Q: "Cannot set property State to 1.000000" on LappMainBranch1 at acquisition start

**A:** Acquisition fails immediately on the first tile (or sometimes during mode setup) with a property rejection from `LappMainBranch1`.

**Log signature:**
```
Cannot set property "State" to "1.000000" [ LappMainBranch1: Invalid property value: State (3) ]
```

**Root cause:** `apply_mode_setup` step 5 called `illumination.set_power(1.0)` using the profile's legacy `illumination_intensity` field. OWS3's `Fluorescence` modality declares its legacy illumination device as `LappMainBranch1` with `intensity_property: State`, which is a discrete integer property (0/1/2/3) and rejects float strings like `"1.000000"`. For channel-based profiles the per-channel library already handles illumination, so the profile-level `set_power` call is both wrong and unnecessary.

**Resolved in:** `microscope_control/8e04254` -- `apply_mode_setup` now skips profile-level illumination for any profile whose modality has a `channels:` library. The per-channel `intensity_property` writes are still honored.

#### Q: "Acquisition refused -- no channels selected" even though I opened the picker

**A:** You checked "Customize channel selection for this acquisition" but did not tick any individual channel rows, then clicked OK.

**Root cause:** The master override checkbox and the individual row checkboxes are independent. Turning on the master checkbox means "I am going to explicitly pick the channels for this run." An empty channel list in that mode is a different thing from leaving the master checkbox off, and the workflow refuses to run rather than silently falling back to the full library (which would be an invisible surprise downstream).

**Fix:** Either tick at least one row, or turn the master checkbox off and rerun. See [WORKFLOWS.md Multi-Channel section](WORKFLOWS.md#multi-channel-acquisition-widefield-if-bfif) for the full picker behavior.

#### Q: FITC / TRITC entries flicker into my QuPath project before a merged entry appears

**A:** During acquisition you see per-channel project entries pop up (`..._FITC`, `..._TRITC`, etc.), then disappear and get replaced by a single merged entry. QuPath also prompts "Save changes to <entry>.qpdata?" as the old entries are removed.

**Root cause:** `processAngleWithIsolation` imported every per-channel stitched OME-TIFF to the QuPath project as it was produced. The merge step then imported the merged file as a new entry and removed the per-channel ones -- but not before they had already appeared in the project tree and triggered auto-save dialogs on switch.

**Resolved in:** `882367d` -- per-channel stitched files are now written with `skipProjectImport: true`. They still land on disk as recovery artifacts in the channel subdirectories, but the merged multichannel OME-TIFF is the only thing the project ever sees. No flicker, no qpdata save prompt.

#### Q: Autofocus fails on sparse samples (beads, pollen, seeds)

**A:** Autofocus refuses to run on a clearly-visible sample. The tissue texture gate passes but the area gate fails.

**Log signature:**
```
Tissue stats: texture=0.0499 (threshold=0.0050)  PASS
Tissue stats: area=0.009 (threshold=0.200)  FAIL
```

**Root cause:** The area gate ("fraction of the tile that is tissue") is a dense-sample assumption baked into the default autofocus strategy. Sparse samples -- fluorescent beads, pollen grains, individual seeds, single cells on a clean coverslip -- legitimately cover 1% of the field of view, so the gate fires every time.

**Current workaround:** `autofocus_OWS3.yml` now ships with a v2 schema that has per-modality strategies (`dense`, `sparse`, `dark-field`, `manual_only`, ...). The loader reads them at acquisition start and logs which one was chosen. **The AF call-site swap that actually consumes the strategy object is deferred**, so today the way to tune the area threshold for a sparse sample is to hand-edit `autofocus_OWS3.yml`:

```yaml
strategies:
  sparse:
    texture_threshold: 0.003
    area_threshold: 0.005
    n_steps: 21
    search_range_um: 40
```

and pick it (or `manual_only`) as the modality's default. The GUI dropdown for strategy selection is a follow-up feature -- see the [Autofocus Strategy Override note in WORKFLOWS.md](WORKFLOWS.md#autofocus-strategy-override-partial-feature).

### Performance & Optimization

#### Q: Acquisition is very slow - how can I speed it up?

**A:** Several factors affect speed:

**1. Autofocus frequency:**
- Edit `autofocus_PPM.yml`
- Increase `n_tiles` from 2 to 5 or even 10
- Autofocus less often = faster acquisition
- But risk of defocusing if sample isn't flat

**2. Overlap percentage:**
- Reduce overlap from 10% to 5% or even 0%
- Less overlap = fewer total tiles
- But stitching quality may suffer

**3. Camera exposure:**
- Shorter exposures = faster acquisition
- But images might be too dark
- Use adaptive exposure to find optimal balance

**4. Camera cooling/settling:**
- Reduce settling time in config (try 100ms instead of 500ms)
- Only if your camera stabilizes quickly

**5. Stitching format:**
- Use OME-ZARR instead of OME-TIFF
- 2-3x faster to create stitched images

#### Q: QuPath is using too much memory

**A:**
- Close unused projects
- Don't open multiple large stitched images simultaneously
- Increase QuPath memory limit (Edit > Preferences > Memory)
- Consider using lower resolution overview images

---

## Error Messages Reference

### Socket/Connection Errors

#### "Connection refused"

**Meaning:** QuPath can't reach the Python server

**Likely causes:**
- Python server not running
- Wrong port number in config
- Firewall blocking connection

**Solution:**
1. Start Python server
2. Verify port 5000 in both server and config
3. Check Windows Firewall settings

#### "Read timed out"

**Meaning:** Python server didn't respond in time

**Likely causes:**
- Micro-Manager crashed or frozen
- Python server busy with long operation
- Network issue (rare for localhost)

**Solution:**
1. Check if Micro-Manager is responsive
2. Check Python server console for errors
3. Restart both if necessary

#### "Hardware error: XY stage not initialized"

**Meaning:** Micro-Manager doesn't have stage control

**Solution:**
1. Launch Micro-Manager
2. Load hardware configuration
3. Verify stage shows in device list
4. Test stage movement manually

#### "CONFIG handshake failed" / "CFG_FAIL"

**Meaning:** The microscope server rejected the configuration file sent during connection

**Likely causes:**
- Microscope config preference not set in QuPath
- Config file path is invalid or file does not exist
- The preference names a companion file (`autofocus_*.yml` or `imageprocessing_*.yml`) instead of the microscope's `config_*.yml`
- Server version too old (requires microscope-command-server v1.1.0+)
- Server cannot read the configuration file

QPSC shows a **Microscope config refused** notification with the file name and the server's reason. It is shown once per file and reason. QPSC keeps retrying the connection, but the retries back off instead of running every second, and stop once the config is accepted.

**Solution:**
1. Verify microscope config is set: Edit > Preferences > QPSC > Microscope Config File
2. Ensure the config file exists at the specified path
3. Update microscope-command-server to v1.1.0 or later (CONFIG handshake required since v0.3.0)
4. Check Python server console for the specific rejection reason

#### "Microscope server is not responding" (accepts connections but not responding to commands)

**Meaning:** The Python microscope server is accepting TCP connections but not responding to configuration or workflow commands. New operations will hang, but existing Live Viewer connections may still work.

**Likely causes:**
- A stuck server connection thread, usually from a streaming autofocus abort that left an operation mid-flight (most common)
- True MicroManager crash or loss of camera connection (less common)
- Server process hung due to unresponsive hardware

**Solution (try in order):**
1. **Restart the Python microscope server first** - This resolves the stuck-thread issue in most cases and is faster than restarting MicroManager
   - Stop the server process
   - Start it again (e.g., `python microscope_command_server/server.py`)
   - Click **Retry** on the dialog once the server is back up
2. **If Python server restart doesn't help, also restart MicroManager**
   - Close MicroManager completely
   - Reload your hardware configuration
   - Verify Live Viewer shows frames again
   - Click **Retry** on the dialog

**Shutting down for the night?** If Micro-Manager and the server were closed on purpose, the dialog's heading reads "The microscope server has stopped." instead (it checks whether anything is still listening on the server's port). Click **Dismiss**: QuPath stops trying to reconnect, and the message does not come back until you reconnect, either with **Retry** or with **Connect Now** in *Utilities > Microscope Configuration > Communication Settings*.

### Configuration Errors

#### "Pixel size must be set for annotation-based workflows"

**Meaning:** The image lacks pixel calibration data

**Likely causes:**
- Image imported without metadata
- Incorrect import settings
- Microscope config missing pixel_size_microns

**Solution:**
1. Check image properties in QuPath (right-click image > Image > Show metadata)
2. If pixel size is missing, add it manually (Image > Set pixel size)
3. Or ensure microscope config has correct pixel_size_microns value

#### "Configuration file not found"

**Meaning:** QuPath can't find the YAML config

**Solution:**
1. Edit > Preferences > QPSC
2. Use Browse button to select config_ppm.yml
3. Verify file exists at the specified path

#### "Missing required configuration key: exposures"

**Meaning:** YAML file structure is incorrect

**Solution:**
1. Check YAML file formatting (indentation matters!)
2. Compare with example config files
3. Look for missing or misspelled keys in the modalities section

### Acquisition Errors

#### "The acquisition you canceled is still stopping"

**Meaning:** You canceled an acquisition and started another before the server had finished stopping the first. The server (2026-12-10 or later) refuses the new run until the canceled one has stopped. Older servers accepted it, which could un-cancel the first run while both drove the stage.

**Solution:** Wait a few seconds and start the run again. If the message keeps coming back, check the microscope server log for the canceled run.

#### "Stage position exceeds limits" / "Position out of range"

**Meaning:** A tile is outside the stage's configured travel (`stage.limits` in the microscope
configuration). The server cannot move there, so the acquisition stops at that tile.

**Before the run:** Existing Image Acquisition checks every tile against `stage.limits` before
acquiring, and a multi-slide batch checks each slide during its setup pass. Bounded Acquisition
is not checked. The **Tiles past the stage limit**
dialog names each region, how many tiles are outside, how far the worst one is, and the tile
the run would stop at, for example "Region '42606_60590': 2 of 4418 tiles are past the stage
limit, up to 67 um past X -56723 um. The acquisition would stop at tile 741.tif." Choose
**Cancel** and move or shrink the annotation, or **Continue anyway**. In the unattended acquire
pass of a batch there is no dialog: the warning is logged and sent as a notification.

**If a run stops there anyway:** the tiles acquired up to that point are kept, not deleted;
see "Tiles held after a run stopped" below. The error dialog names the axis and the value the
server refused (for example, "Z = -113.4 um"). It explains that the stage's zero has probably
moved since the limits were set, usually because the stage controller was switched off or
re-zeroed. Set the limits again for the current zero in **Stage Map > Stage Limits...** (X, Y
and, under **Z (focus)**, Z), or put the zero back. Saved alignments
and insert calibrations use the old zero too.

**Solution:**
1. Check `stage.limits` in the microscope config against the stage's real travel
2. Move or shrink the annotation so its tiles stay inside
3. On a multi-slide holder, a slot near the end of the stage may be partly unreachable: keep
   regions on that slide away from the outer edge

#### Tiles held after a run stopped

**Meaning:** A region of an Existing Image Acquisition (or of a multi-slide slide) stopped part
way (an error, or a cancel) after acquiring tiles. Those tiles are kept until you decide, instead of being deleted with the failed run.

**What you see:** a notification ("Tiles held: <region>"), and the **Held tiles** window, one
block per region, with the number of tile images, why the run stopped, and the folder. The
window does not block anything: a multi-slide batch carries on to its next slide. For each
region:
- **Stitch as a normal acquisition...** opens **Re-stitch Tiles** on that folder. Missing tiles
  are left as gaps. When every angle is stitched and imported, the tiles are then handled by
  your tile-handling preference (Delete / Zip / Keep), as after any acquisition.
- **Delete tiles...** deletes them after you confirm. Files in the region's `_protected` folder
  (the background and drift-correction records) are kept.

Once a region is stitched or deleted, its block says so ("15 tile images deleted"), and when no
region is left waiting, the top line says that closing the window changes nothing.

Closing the window without choosing keeps the tiles on disk; **Re-stitch Tiles** can still
stitch the folder later. Regions that finished are never touched, and an unfinished region
with no tile images (only its tile grid) is deleted as before.

#### "Target position is outside the stage's travel limits" -- every Stage Map move rejected

**Meaning:** The bounds check rejects *every* position, not just out-of-range ones.

**Cause:** `stage.limits` in the microscope YAML must use **MicroManager
coordinates** -- the values MicroManager's `getXYPosition` / Z reports -- not
the microscope's own stage readout. On some scopes (e.g. OWS3) MicroManager's
frame is mirrored relative to the physical stage. If `x_um.low` is *greater*
than `x_um.high` (or the same for `y`/`z`), older builds rejected all moves
because the check was a literal `pos >= low && pos <= high`.

**Solution:**
1. Make sure `stage.limits` values are MicroManager coordinates.
2. Prefer `low` = the most negative MM coordinate, `high` = the most positive.
3. Builds from 2026-05-22 onward normalize `low`/`high` with min/max, so
   either ordering works -- update the extension if you cannot reorder them.

#### "Autofocus failed at position"

**Meaning:** Couldn't find focus at one or more positions

**Likely causes:**
- No tissue at that position (normal - acquisition continues)
- Z-stage not responding
- Autofocus settings inappropriate for sample

**Solution:**
- If only a few positions: Normal, tissue detection working correctly
- If all positions: Check Z-stage in Micro-Manager, verify autofocus config

#### "Background acquisition error"

**Meaning:** Couldn't collect background images

**Likely causes:**
- Camera not responding
- Rotation stage stuck (for PPM)
- Server timeout

**Solution:**
1. Test camera in Micro-Manager
2. For PPM: verify rotation stage moves manually
3. Check Python server console for details

### Stitching Errors

#### "TileConfiguration.txt not found"

**Meaning:** Missing coordinate file for stitching

**Likely causes:**
- Acquisition failed before completion
- Temporary folder was deleted prematurely
- File permissions issue

**Solution:**
1. Check Python server completed acquisition successfully
2. Verify temp tiles folder exists and contains TileConfiguration.txt
3. Re-run acquisition if file is truly missing

#### "Failed to create OME-ZARR directory"

**Meaning:** Can't write ZARR output

**Solution:**
1. Check disk space
2. Verify write permissions on output folder
3. Check path length isn't too long (Windows limit: 260 characters)

### Other Errors

#### "No project is currently open"

**Meaning:** Some workflows require an open QuPath project

**Solution:**
- Bounded Acquisition: Creates project automatically
- Acquire from Existing Image: Open or create project first

#### "No annotations found in current image"

**Meaning:** Acquire from Existing Image workflow needs annotations

**Solution:**
1. Draw annotations with rectangle or polygon tool
2. Select annotations before starting workflow
3. Or use Bounded Acquisition if you don't have annotations

---

## Component-by-Component Troubleshooting

### QuPath Extension

**Problem:** Extension doesn't appear in menu

**Check:**
1. Extension .jar file in extensions folder
2. QuPath version 0.7.0 or newer
3. No error messages on QuPath startup
4. Dependencies installed (tiles-to-pyramid extension)

**Solution:**
- Reinstall both extensions in correct order
- Check console for Java exceptions
- Verify .jar files aren't corrupted (should be ~10MB each)

**Problem:** Menu items are grayed out

**Check:**
1. Configuration file loaded (Edit > Preferences > QPSC)
2. Python server running
3. Project open (for workflows that need it)

**Solution:**
- Load valid configuration file
- Start Python server
- Create or open project as needed

### Python Server (microscope-command-server)

**Problem:** Server won't start

**Check:**
1. Python version (3.8 or newer required)
2. Dependencies installed (`pip install -e .` from microscope_command_server directory)
3. Port 5000 not in use
4. Micro-Manager running

**Solution:**
```bash
# Check Python version
python --version

# Install dependencies
cd microscope_command_server
pip install -e .

# Start server with explicit port
python -m microscope_command_server.server --port 5000
```

**Problem:** Server crashes during acquisition

**Check:**
1. Python console for exception traceback
2. Micro-Manager still responsive
3. Hardware errors (stage, camera, etc.)

**Solution:**
- Read error message in console carefully
- Check if Micro-Manager device is disconnected
- Restart server and try again
- Check logs for hardware communication errors

### Micro-Manager

**Problem:** Micro-Manager won't control hardware

**Check:**
1. Hardware configuration loaded
2. Devices initialized (green lights in device list)
3. No error messages in Micro-Manager console
4. Hardware physically connected and powered

**Solution:**
- Reload hardware configuration
- Reinitialize devices in Tools > Device Property Browser
- Check physical connections
- Restart Micro-Manager

**Problem:** Stage moves to wrong positions

**Check:**
1. Stage calibration in Micro-Manager
2. Origin set correctly
3. No hardware errors

**Solution:**
- Re-home stage
- Verify stage coordinates in property browser match physical position
- Check for mechanical binding

### Hardware (Microscope Components)

**Problem:** Camera not acquiring

**Check:**
1. Camera power
2. Camera driver loaded in Micro-Manager
3. Camera settings (binning, exposure, etc.)
4. USB/connection cable

**Solution:**
- Power cycle camera
- Reload camera driver in Micro-Manager
- Test with Micro-Manager Snap Image button
- Check device manager (Windows) for camera recognition

**Problem:** Rotation stage not moving (PPM)

**Check:**
1. Rotation stage controller powered
2. Stage position readable in Micro-Manager
3. No mechanical binding
4. Controller communication

**Solution:**
- Power cycle controller
- Check cable connections
- Manually move stage via controller
- Verify Micro-Manager can query position

**Problem:** Laser scanning hardware not responding (SHG/multiphoton)

**Check:**
1. Scan engine (e.g., OSc-LSM) recognized in Micro-Manager
2. PMT controller powered and connected
3. Pockels cell analog output device configured
4. Laser is on and at correct wavelength

**Solution:**
- Verify scan engine is listed as a camera device in Micro-Manager
- Check PMT controller status -- clear overload latch if triggered
- Test Pockels cell by setting voltage manually in Micro-Manager property browser
- Verify NI DAQ analog output channels are correctly assigned

### Stage Map

**Problem:** The Stage Map's status says **Stage not answering - retrying every few seconds**, and the position marker does not move.

The last ten position reads failed: the microscope, the stage controller or the server is off or not answering. You do not need to close the map. It tries again every 5 seconds and returns to normal polling on the first good read; reconnecting to the server also restarts it at full rate. The QuPath log says `Stage Map position polling resumed: the stage answers again` when it comes back. If the message stays while the Live Viewer moves the stage, check the server console for errors on stage reads.

**Problem:** Cursor lands outside the green box on the macro overlay even when the stage is inside the alignment annotation; cursor appears mirrored from the actual physical position.

**Check:**
1. Alignment 3-tile prediction was perfect when you ran `Microscope Alignment` (sanity check that the underlying transform is correct).
2. Open the QuPath log (Help -> Show Log) and watch the Stage Map render lines:
   - `Macro overlay (anchor-based): macro pixel (...) at screen (...); sign=(sX=..., sY=...) m00=... m11=... dirX=... dirY=...` -- when this fires the Stage Map is using the alignment build anchor, not corner extrapolation.
   - `Macro overlay anchor: preset has no anchor metadata (legacy preset) -- 4-corner placement will be used` -- the saved preset predates anchor metadata; re-run `Microscope Alignment` to regenerate it.

**Solutions:**

- **Cursor and green box agree at one point but disagree elsewhere:** the saved preset is on the legacy 4-corner path. Re-run `Microscope Alignment` -- the new preset will have anchor metadata and the Stage Map will pin on the build point.
- **Saved preset isn't picked up after running alignment without clicking Reload:** older builds (before commit `2c5d7c1`, 2026-05-01) cached `activePreset` in memory. Pull the latest extension; the post-save image-change handler now re-resolves from disk.
- **Macro overlay Y orientation disagrees with the Live Viewer:** known cosmetic mismatch on instruments without an explicit `slide_holder` / `inserts:` block in the YAML. The cursor positions correctly across the slide, but the macro IMAGE itself may render Y-mirrored from what the camera shows. This does not affect alignment correctness or stage moves; it's a display-only discrepancy between the scanner's macro Y direction and the camera's Y direction. Adding a measured `inserts:` block to the YAML lets `fromConfigMap` detect axis inversion from aperture corners and resolves it.

**Background:** Three things must agree on stage Y direction for an instrument's overlay to look right: (1) hardware stage polarity (`stageInvertedY` preference -- which way the stage moves on positive commands); (2) macro image display orientation (driven by the slide-holder `inserts:` block when measured, otherwise unspecified and assumed normal); (3) the saved `macro->stage` alignment transform. The cursor uses (1)+(3) and is therefore correct regardless of (2). The macro image rendering uses (2). When the YAML has no measured `inserts:` block, (2) defaults to "no flip" while the actual scanner Y direction may differ -- producing a cosmetic Y mirror in the macro image while cursor and stage moves remain correct. Adding a measured `inserts:` block lets the system detect axis inversion from aperture corners and resolves the cosmetic mismatch.

---

## Configuration Validation

### Microscope Config File (config_<name>.yml)

**Essential settings to verify:**

```yaml
microscope_settings:
  name: "Your_Microscope_Name"
  socket_port: 5000                    # Must match Python server

stage_limits:
  x_min_um: 0                          # Adjust to your stage
  x_max_um: 200000
  y_min_um: 0
  y_max_um: 150000

camera:
  width_pixels: 2064                   # Match your camera
  height_pixels: 1544
  pixel_size_um: 0.325                 # CRITICAL for coordinate calculation

modalities:
  ppm_20x:                             # Must match objective in GUI
    detector: "LOCI_DETECTOR_..."      # Must exist in resources
    objective: "LOCI_OBJECTIVE_..."    # Must exist in resources
    angles: [90.0, 0.0, 7.0, -7.0]    # Your PPM angle sequence
    exposures: [50, 50, 50, 50]        # Match angles list length
```

**Common mistakes:**
- Mismatched angles and exposures list lengths
- Wrong pixel_size_um (causes coordinate errors)
- Misspelled detector/objective references
- Port mismatch between config and server

### Resources File (resources_LOCI.yml)

**Structure:**
```yaml
detectors:
  LOCI_DETECTOR_ANDOR_ZYLA:
    name: "Andor Zyla"
    fov_width_um: 1416.1424            # Width of camera FOV
    fov_height_um: 1060.1104           # Height of camera FOV

objectives:
  LOCI_OBJECTIVE_OLYMPUS_20X_POL_001:
    name: "20x Polarization"
    magnification: 20
    na: 0.45
```

**Common mistakes:**
- FOV dimensions don't match camera + objective combination
- Missing entries referenced in main config
- Incorrect magnification values

### Autofocus Config (autofocus_PPM.yml)

**Per-objective settings** (the PPM 20x row as of 2026-09-12):
```yaml
- objective: LOCI_OBJECTIVE_OLYMPUS_20X_POL_001
  n_steps: 100                         # Number of Z-steps in the full search
  search_range_um: 100.0               # Total Z search range
  n_tiles: 1                           # AF grid spacing, in fields
  score_metric: brenner_gradient       # The focus metric
  channel_reduction: green             # Score the green channel only
  sweep_range_um: 30.0                 # Z range of the narrow sweep
  sweep_n_steps: 30
```

**Tissue detection is set per modality, not here.** PPM binds the `stained_colour` strategy,
which judges tissue by stain color. Its `validity_params` (`min_chroma`,
`chroma_area_threshold`) decide whether a field is focused or skipped. The
`texture_threshold` and `tissue_area_threshold` on the objective row do not apply to PPM. See
[What decides what on PPM](AUTOFOCUS.md#what-decides-what-on-ppm).

**Common mistakes:**
- n_tiles too high (focus is measured too far apart and drifts between points), or too low
  (autofocus runs too often and the scan is slow)
- search_range_um too small (doesn't find focus)
- Tuning `texture_threshold` on the objective row to stop PPM skipping tissue. Change
  `min_chroma` or `chroma_area_threshold` in the `stained_colour` strategy instead.

### Validation Checklist

Run through this before first use:

- [ ] All YAML files have valid syntax (use YAML validator online)
- [ ] Detector and objective references match between files
- [ ] Camera FOV calculated correctly: pixel_size x width/height
- [ ] Stage limits set to physical range
- [ ] Port 5000 available and not firewalled
- [ ] Modality names match what you select in GUI
- [ ] Exposure times reasonable for your samples (50-1000ms typical)
- [ ] Autofocus parameters tested on sample slides

---

## Log Files and Diagnostics

### Where to Find Logs

**QuPath Logs:**
- Primary: `<QuPath-Directory>/logs/qpsc/qpsc-acquisition.log`
- Older logs: Same folder, dated files kept for 7 days
- Project-specific: `<Project-Folder>/logs/acquisition.log` (when workflows enable it)

**Python Server Logs:**
- Console output (not saved by default)
- To save: redirect output when starting server
  ```bash
  python -m smart_wsi_scanner.qp_server > server.log 2>&1
  ```

**Micro-Manager Logs:**
- Micro-Manager console window (not saved by default)
- Enable logging in Tools > Options if needed

### Reading QuPath Logs

**Log format:**
```
14:23:45.123 [Thread] LEVEL  Logger.Class - Message
```

**Important levels:**
- **ERROR:** Critical failures - read these first
- **WARN:** Problems that don't stop execution - check these second
- **INFO:** Normal operation - helpful for timing and progress

**What to look for:**

1. **Error messages** with stack traces (Java exceptions)
2. **WARN messages** before failures (often indicate root cause)
3. **Timestamp gaps** (system waiting or hung)
4. **Repeated messages** (stuck in loop or retry)

**Common log patterns:**

**Successful acquisition:**
```
14:23:45 INFO  BoundedAcquisitionWorkflow - Starting acquisition for SampleName
14:23:46 INFO  TilingUtilities - Generated 150 tile positions
14:25:30 INFO  UIFunctions - Acquisition completed successfully
14:25:35 INFO  StitchingHelper - Stitching 150 tiles...
14:28:12 INFO  TileProcessingUtilities - Successfully imported stitched image
```

**Failed connection:**
```
14:23:45 INFO  MicroscopeController - Connecting to localhost:5000
14:23:55 ERROR MicroscopeSocketClient - Connection refused
```
**Fix:** Start Python server

**Hardware error:**
```
14:25:30 INFO  MicroscopeSocketClient - Querying XY position
14:25:30 ERROR MicroscopeHardwareException - XY stage not initialized
```
**Fix:** Initialize stage in Micro-Manager

**Coordinate transformation:**
```
14:26:15 INFO  TilingUtilities - Pixel size: 0.325 um/pixel
14:26:15 INFO  TilingUtilities - Converting QuPath pixels to stage microns
14:26:15 INFO  TilingUtilities - QuPath (1000, 2000) -> Stage (325.0, 650.0) um
```
Verify pixel size is correct for your setup

### Enabling Debug Logging

**For more detailed logs:**

1. Find QuPath's `logback.xml` (in extensions .jar or QuPath installation)
2. Change log level:
   ```xml
   <logger name="qupath.ext.qpsc" level="DEBUG" additivity="false">
   ```
3. Restart QuPath

**Debug logs show:**
- Detailed socket communication
- Coordinate calculations step-by-step
- Configuration file parsing
- Intermediate workflow states

**Warning:** Debug logs are VERY verbose - use only for troubleshooting specific issues

### Common Log Messages Explained

#### "Stage XY position: (x, y)" [repeated many times]

**Meaning:** Health check heartbeats - normal operation

**This appears during:** Long acquisitions while checking server is alive

**Action:** None needed - this is filtered from main log but might appear in debug log

#### "Tissue stats: texture=X, area=Y"

**Meaning:** Autofocus tissue detection results

**If texture very low (< 0.005):** No tissue detected, autofocus deferred

**Action:** Normal if occasional. If frequent, lower texture_threshold in autofocus config

#### "Found X existing OME-TIFF files before stitching"

**Meaning:** Tracking files in output folder before adding new stitched images

**Action:** None - informational only

#### "Adjusting exposure: Xms -> Yms"

**Meaning:** Adaptive exposure changing camera exposure

**Action:** Normal during background collection or adaptive acquisition

---

## Getting Help

If this guide doesn't solve your problem:

1. **Collect information:**
   - What were you trying to do?
   - What happened instead?
   - Any error messages (exact text)?
   - QuPath log file (last 50-100 lines around the error)
   - Python server console output
   - Screenshot of error dialog if applicable

2. **Check versions:**
   - QuPath version
   - QPSC extension version
   - Python version
   - Micro-Manager version

3. **Try these first:**
   - Restart QuPath
   - Restart Python server
   - Restart Micro-Manager
   - Reboot computer (really - Windows USB/driver issues sometimes need this)

4. **Report issues:**
   - GitHub: https://github.com/uw-loci/qupath-extension-qpsc/issues
   - Include all info from step 1
   - Steps to reproduce the problem
   - What you've already tried

---

## Appendix: Quick Reference

### Essential Commands

**Start Python Server:**
```bash
cd /path/to/microscope_command_server
python -m microscope_command_server.server
```

**Test Microscope Connection:**
QuPath: Extensions > QPSC > Utilities > Microscope Configuration > Communication Settings

**Check Logs:**
QuPath: Help > Show log file location

**Reload Configuration:**
QuPath: Edit > Preferences > QPSC > Browse to config file, then accept the Switch Microscope offer (or Extensions > QP Scope > Utilities > Microscope Configuration > Switch Microscope...). Restart QuPath if no switch is offered.

### File Locations Summary

| Item | Location |
|------|----------|
| QuPath extensions | `<QuPath>/extensions/` |
| QPSC logs | `<QuPath>/logs/qpsc/` |
| Config files | Your configured location |
| Project data | `<ProjectsFolder>/<SampleName>/` |
| Stitched images | `<Project>/SlideImages/` |
| Temp tiles | `<Project>/TempTiles/` (auto-deleted) |

### Common Port Numbers

| Service | Port | Configurable? |
|---------|------|---------------|
| Python server | 5000 | Yes (in config) |
| Micro-Manager | N/A | N/A |
| QuPath | N/A | N/A |

### Workflow Decision Tree

```
Do you have an overview image of your sample?
+-- YES -> Use "Acquire from Existing Image"
|          Draw annotations on overview
|          Acquire high-res at annotated regions
|
+-- NO  -> Use "Bounded Acquisition"
           Specify region by coordinates or size
           Creates new project automatically
```

---

**Document Version:** 1.2
**Last Updated:** May 10, 2026
**GitHub:** https://github.com/uw-loci/qupath-extension-qpsc
