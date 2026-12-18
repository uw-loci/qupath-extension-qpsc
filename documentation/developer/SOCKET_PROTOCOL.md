# Socket Communication Protocol

Developer reference for the binary TCP protocol between the QuPath Java extension (`MicroscopeSocketClient`) and the Python microscope server (`qp_server.py`).

## Connection Architecture

```mermaid
graph LR
    subgraph "QuPath (Java)"
        MSC["MicroscopeSocketClient"]
        PS["Primary Socket"]
        AS["Auxiliary Socket"]
    end

    subgraph "Python Server"
        QPS["qp_server.py<br/>Thread per client"]
    end

    MSC --> PS -->|"Acquisitions, tests,<br/>calibrations"| QPS
    MSC --> AS -->|"Live viewer, stage control<br/>(concurrent with primary)"| QPS
```

The dual-socket design allows the live viewer and stage controls to operate during long-running acquisitions. Each socket gets its own handler thread on the server.

**Every auxiliary command waits the auxiliary socket's normal read timeout.** The server answers one connection's commands in order, and MOVE sends no reply, so a request sent during a stage move is answered only when the move ends. A command that shortened the timeout either reset the connection or left its late reply in the stream for the next command to misread; the reconnect's CONFIG then made the server stop the Live stream as an orphan (HWSTAT 2026-12-03; AFTRACE and ABORTAF 2026-12-04). Only the connection setup and its CONFIG handshake set the timeout, and on any `IOException` a command calls `cleanupAuxiliary()`. `AuxTimeoutRuleTest` fails the build on any other `auxSocket.setSoTimeout(...)`.

See also [Client-side dimension inference (no protocol change)](#client-side-dimension-inference-no-protocol-change) at the end of this document for how the live progress panel infers per-axis counters from the existing tile index without any new socket commands.

## Protocol Format

### Command Structure

All commands are **8-byte ASCII strings**, padded with underscores:

```
| 8 bytes: command |
| e.g.: "acquire_" |
```

### Message Types

**Simple command (no payload):**
```
Client: [8-byte command]
Server: [response; its size depends on the command, see Command Reference]
```

**Command with string payload:**
```
Client: [8-byte command]
Client: [UTF-8 string + "ENDOFSTR"]
Server: [variable response, read until timeout]
```

**Command with binary payload:**
```
Client: [8-byte command]
Client: [4-byte big-endian length] [payload bytes]
Server: [4-byte big-endian length] [response bytes]
```

**How the server splits a `--flag value` string.** Handlers use different parsers, and a path containing a space has to be sent the way that handler's parser expects:

| Parser (server) | Used by | A path with spaces |
|---|---|---|
| `shlex.split` in `parse_acquisition_message` (`acquisition/workflow.py`) | ACQUIRE | Quoted, with backslashes turned into forward slashes. `AcquisitionCommandBuilder` does both. |
| `split_flag_message` (`server/handlers/utils.py`): splits on spaces, keeps double-quoted runs whole | ZSTACK, TLAPSE | Quoted. `MicroscopeSocketClient.appendQuotedPath` does it. |
| `parse_flags` (`server/handlers/utils.py`), CORRECTFRAME's `_read_flag_message` and BGACQUIRE's own loop (`server/handlers/acquisition.py`): each value runs to the next known flag | STRMAFZ, FINDTISS, PRBSAFZ, CORRECTFRAME, BGACQUIRE | Unquoted. A quote would become part of the value. BGACQUIRE ends a value only at a flag later in its list, so QPSC sends `--wb-folder` last. |

### CONFIG Handshake

The first command after connection must be CONFIG:

```mermaid
sequenceDiagram
    participant C as Client
    participant S as Server

    C->>S: "config__" (8 bytes)
    C->>S: path length (4 bytes, big-endian)
    C->>S: config file path (UTF-8)

    alt Success
        S->>C: "CFG___OK" (8 bytes)
        S->>C: version length (4 bytes)
        S->>C: version JSON (UTF-8)
    else Failure
        S->>C: "CFG_FAIL" (8 bytes)
        S->>C: error length (4 bytes)
        S->>C: error message (UTF-8)
    else Blocked
        S->>C: "CFG_BLCK" (8 bytes)
        S->>C: message length (4 bytes)
        S->>C: message (UTF-8)
        Note over S: Another client already connected
    end
```

**After CFG___OK on a two-camera config.** When the microscope config declares two or more detectors, QPSC (`ActiveDetectorSync`, on the configured listener) sends `GETCAM` and records the detector whose `id_detector.<id>.device` matches the camera Micro-Manager has loaded as the camera in use; a change re-reads the config with that camera's `per_detector` values. The server makes the same match during CONFIG for its own copy of the config. See `HARDWARE_ABSTRACTION.md`, "Two cameras, one config".

## Command Reference

### Stage Control

| Command | Wire Format | Payload | Response |
|---------|------------|---------|----------|
| GETXY | `getxy___` | none | 8 bytes: X,Y as big-endian 32-bit floats (`HW_ERROR` on a hardware error) |
| GETZ | `getz____` | none | 4 bytes: Z as a big-endian 32-bit float (`HWERR`, 5 bytes, on a hardware error) |
| GETXYZ | `getxyz__` | none | 12 bytes: X,Y,Z as big-endian 32-bit floats (`HW_ERROR____`, 12 bytes, on a hardware error) |
| GETZF | `getzf___` | none | 4 bytes: Z as a big-endian 32-bit float, read without X and Y (`HWERR`, 5 bytes, on a hardware error) |
| MOVE | `move____` | 8 bytes: X,Y floats | none |
| MOVEZ | `move_z__` | 4 bytes: Z float | none |
| MOVEXYZ | `movexyz_` | 12 bytes: X,Y,Z floats | none |
| MOVER | `move_r__` | 4 bytes: angle float, in ticks | none |
| GETR | `getr____` | none | 4 bytes: angle in ticks as a big-endian 32-bit float (NaN if there is no rotation stage; `HWERR`, 5 bytes, on a hardware error) |

One tick is one optical degree: the angle of the rotating polarizer, measured from the crossed position.

`GETZ`, `GETZF` and `GETR` report a hardware error as the 5 ASCII bytes `HWERR` where the 4-byte value would be. The client reads 4 bytes, recognizes `HWER`, and reads the fifth before raising the error, so the next reply starts where it should. `GETXY` and `GETXYZ` use a marker the same length as their reply (`HW_ERROR`, padded with `_` to 12 bytes for `GETXYZ`), so the client's fixed-length read stays in step. No position query answers an error with zeros.

The move commands (`MOVE`, `MOVEZ`, `MOVZNW`, `MOVEXYZ`, `MOVER`) are ignored until `CONFIG` has loaded a microscope configuration. The server reads the payload, logs a warning and does not move. Until then the server holds a generic configuration with wide stage limits.

### Acquisition

| Command | Wire Format | Payload | Response |
|---------|------------|---------|----------|
| ACQUIRE | `acquire_` | flag-based string + ENDOFSTR | STARTED -> SUCCESS/FAILED, or `BUSY:ACQUIRING` when any client's acquisition is still RUNNING, or `BUSY:CANCELLING` while a canceled one is still stopping (server 2026-12-10 or later; the client shows "wait a few seconds and start again"; the server then reads and discards the message body, which the client has already sent) |
| BGACQUIRE | `bgacquir` | flag-based string + ENDOFSTR | STARTED -> SUCCESS/FAILED |
| ZSTACK | `zstack__` | `--output --z-start --z-end --z-step [--modality --angles --wb-mode --wb-folder --yaml --objective --detector --projection --bg-correction true --bg-folder --bg-method --flatfield-folder --timepoints --interval --t-order plane]` + ENDOFSTR | `STARTED`, then the final reply (single-point stack at the current position) |
| TLAPSE | `tlapse__` | `--output --timepoints --interval [--modality --angles --wb-mode --wb-folder --yaml --objective --detector --bg-correction true --bg-folder --bg-method --flatfield-folder]` + ENDOFSTR | `STARTED`, then the final reply |
| STATUS | `status__` | none | state name padded to 16 bytes; or `COMPLETED\|final_z:<z>`, optionally followed by `\|sat:<summary>`; or `FAILED: <message>`, space-padded to at least 32 bytes and at most 500 |
| PROGRESS | `progress` | none | 8 bytes: images done and images total as two big-endian unsigned 32-bit integers |
| CANCEL | `cancel__` | none | `ACK` (3 bytes) |

### Acquisition Monitoring Poll Commands

While an acquisition runs, the client polls these best-effort channels on the primary socket alongside STATUS / PROGRESS. Each is **optional**: an older server ignores the unknown 8-byte command, the client's first read times out, and the client permanently disables that poll (via a `volatile boolean`) without disturbing the connection. New QuPath and old server, or new server and old QuPath, both work.

| Command | Wire Format | Payload | Response |
|---------|------------|---------|----------|
| REQMANF | `reqmanf_` | none | 8-byte status: `IDLE____`, or a manual-focus request |
| REQHWER | `reqhwer_` | none | 8-byte status: `IDLE____` / `HWERR___` + 4-byte big-endian length + UTF-8 body |
| REQTWARN | `reqtwarn` | none | 8-byte status: `IDLE____` / `TWARN___` + 4-byte big-endian length + UTF-8 body |
| REQFINSH | `reqfinsh` | none | 8-byte status: `IDLE____` / `FINSH___` + 4-byte big-endian length + UTF-8 body |
| REQSAT | `reqsat__` | none | 8-byte status: `IDLE____` / `SATWARN_` + 4-byte big-endian length + UTF-8 body |
| ACKSAT | `acksat__` | 8-byte choice (`continue` / `cancel`, underscore-padded) | 3-byte `ACK` |

**REQHWER** -- polled to detect a hardware error the server is waiting on. When the status starts with `HWERR`, the 4-byte length + UTF-8 message follow; the client shows a retry/skip/cancel dialog and replies with `ACKHWER`.

**REQTWARN** -- polled to detect a time-lapse "falling behind" warning. When the status starts with `TWARN`, a 4-byte big-endian unsigned length and a UTF-8 message body follow. The server raises this once the first timepoint overruns the requested interval and **keeps returning the same warning on every poll until acquisition ends** -- the client de-dupes with a one-shot latch and surfaces it exactly once (a modal dialog plus a push notification). There is no acknowledgement command; the warning is informational and the acquisition continues.

**REQFINSH** -- polled while an acquisition is RUNNING to learn when it no longer needs the microscope. After the last image the server reads what its disk-only steps need from the hardware (device properties for `MMproperties.txt`, the final Z, the pixel size for a timepoint projection), parks it (illumination off, Z retracted, XY returned) and only then runs the timepoint projection, the LC-PolScope drift-corrected copies and the record files, which can take many minutes. From the park on, the status is `FINSH___` with a message for the operator, repeated on every poll until the next acquisition starts. The client (`MicroscopeSocketClient.monitorAcquisition`, finishing callback) logs it once, disarms the stage frame watchdog, shows the message in the progress window and sends a notification, and holds off its no-new-image timeout while the server keeps answering. The state stays RUNNING until COMPLETED. An older server does not know the command; the check disables itself after the first unanswered poll.

**Reading replies.** Text replies have no delimiter, and TCP does not keep the server's writes apart, so `STARTED:` and the result can arrive in one read and a long result can arrive in several. `MicroscopeSocketClient.readReply` reads until the server has been quiet for 50 ms, and `readStartedThenResult` finds the result after the acknowledgment. New commands should use these helpers with `exchange` or `withReadTimeout`.

**Answers are not connection errors.** A `FAILED:` reply throws `ServerAnswerException` and leaves the connection alone. Only an I/O failure counts toward "Microscope Connection Unstable".

**REQSAT / ACKSAT** -- polled to detect a saturation continue/cancel decision the server is blocked on. When the birefringence saturation guard trips on the initial monitoring tiles, the server pauses its acquisition thread and returns `SATWARN_` + 4-byte length + UTF-8 reason on every `REQSAT` poll until answered. The client shows a modal with a red **Continue anyway** button and a **Cancel acquisition** button, then replies with `ACKSAT` (`continue` resumes the scan with the saturation guard suppressed for the rest of the run; `cancel` aborts as a `FAILED` acquisition). If the client has no saturation handler wired (or is an older build that never polls `REQSAT`), it answers `cancel` so the server's paused thread never blocks indefinitely -- the pre-feature hard-abort behavior. The server-side wait also short-circuits to `cancel` if a `CANCEL` arrives while the prompt is open. The `FAILED:` status payload cap is 500 bytes (within the client's 512-byte read window) so the full saturation reason survives.

### Acquisition Message Format

**Numbers in every flag-based payload use `.` as the decimal separator**, whatever QuPath's
language or "Dates & numbers" setting is: the server reads them with Python `float()`. Build
them with `String.valueOf(double)` or `String.format(Locale.ROOT, ...)`, never with a
default-locale `String.format` (which gives `1234,500` in de-DE, fr-FR, tr-TR, ...).
`SocketMessageLocaleTest` checks the RPDSCAN, POLCAL and `--hint-z` arguments under tr-TR and de-DE.

The ACQUIRE payload is a flag-based string:

```
--yaml /path/config.yml
--projects /path/projects
--sample SampleName
--scan-type ppm_20x_1
--region AnnotationName
--objective LOCI_OBJECTIVE_OLYMPUS_20X_POL_001
--detector LOCI_DETECTOR_JAI_001
--pixel-size 0.1725
--angles "(-7.0,0.0,7.0,90.0)"
--exposures "(500.0,800.0,500.0,10.0)"
--bg-correction true
--bg-method divide
--bg-folder /path/to/backgrounds/profiles/carrier4/LOCI_DETECTOR_JAI_001/ppm/20x/per_angle
--bg-profile carrier4
--wb-mode per_angle
--wb-folder /path/to/backgrounds/profiles/carrier4/LOCI_DETECTOR_JAI_001/ppm/20x/per_angle
--processing "(debayer,background_correction,white_balance)"
--af-tiles 9
--af-steps 20
--af-range 10.0
--preferred-af-tile 5
--af-tissue-tiles "2,5,9,14"
--af-disabled
--hint-z -3245.5
--z-reference "9568.5,-6512.1,150.60;8614.4,-9779.4,150.40"
--z-limit -200.00
--safe-z 200.00
--z-stack
--z-start -5.0
--z-end 5.0
--z-step 2.0
--z-projection max
--inner-axis channel
--timepoints 5
--interval 60.0
--t-projection mean
--t-order position
--save-raw true
ENDOFSTR
```

**Background method on the wire.** `--bg-method` is `divide` or `none`; `AcquisitionCommandBuilder.unsupportedBackgroundMethod` refuses anything else before ACQUIRE, CORRECTFRAME, ZSTACK or TLAPSE is written. A raw run (the acquisition dialog's **Save raw tiles** box, or `background_correction.<modality>.method: none`, on a modality whose handler does not `reconstructsFromBackground`) is sent by `AcquisitionCommandBuilder.rawTiles()` as `--bg-correction true --bg-method none`, with no `--bg-folder`, no `--bg-profile`, no `--flatfield-folder` and no `background_correction` entry in `--processing`; the server then applies no flat-field correction and records the tiles as uncorrected. LC-PolScope with `none` keeps its folder and its meaning. Tests: `BackgroundMethodRefusedTest`.

`--safe-z <um>` is the safe Z for the Stage Map's insert and the active modality (`MicroscopeConfigManager.getSafeZUm`, which falls back to the scope-level `stage.safe_z_um`); it is omitted when neither is declared. The server retracts to it at the end of the acquisition, after the same direction check it applies to the scope-level value.

`--z-reference "x,y,z;x,y,z"` carries the slide's setup focus points (stage um, for the objective in use, from `AffineTransformManager.loadSlideFocusPoints`), and `--z-limit <um>` the mounted insert's sample-side Z limit. `AcquisitionManager` sends both with every acquisition; each is omitted when the slide has no usable focus point or the insert declares no limit. The server keeps each tile's autofocus in a band around the Z the points predict, and no autofocus in the run goes past the limit. Locale-independent formatting is pinned by `AcquisitionCommandZReferenceTest`.

`--flatfield-folder <folder>` is emitted only when the run's flat-field correction is a BaSiC profile (monochrome detectors, laser-scanning or widefield modalities other than BF+IF). It is never sent together with `--bg-correction true`: a run takes background images or a BaSiC profile, not both. The folder holds one profile, or one subfolder per channel.

`--timepoints` / `--interval` are emitted by `AcquisitionCommandBuilder` only when the user enables the Time-Lapse Options pane in the acquisition dialog (`timepoints > 1`). `--interval` is the seconds between the *start* of consecutive timepoints. Omitting both flags yields a single-timepoint acquisition (byte-identical to pre-time-lapse builds). The server's main multi-tile workflow loops over timepoints with a drift-corrected scheduler; see the `REQTWARN` poll below for the falling-behind warning channel.

Every timepoint is written to its own folder, `{group}/t{tt}/{filename}` (with preserved Z planes, `{group}/t{tt}/z{zz}/{filename}`), so no timepoint overwrites another. `--t-projection mean|max|min|sum|std` reduces the timepoints once the last one is acquired, the way `--z-projection` reduces planes: each tile becomes `{group}/{filename}` (or `{group}/z{zz}/{filename}`), and the `t{tt}/` folders move under the raw folder with `--save-raw true` or are removed otherwise. LC-PolScope `orientation/` and `orientation_color/` keep their timepoints. `AcquisitionCommandBuilder` sends the flag only when `timepoints > 1` and the dialog's **Timepoint projection** is not **None** (display names map through `AcquisitionConfigurationBuilder.timeProjectionCode`); absent, every timepoint is kept. The server records the choice as `time_lapse.projection` in `acquisition_metadata.json`.

`--t-order region|position|plane` says where the timepoint loop sits. `region` (the default, and what an absent flag means): each timepoint visits every position, taking its Z planes there. `position`: each position runs all its timepoints, each with every plane, before the next position. `plane`: each Z plane of a position runs all its timepoints before Z moves to the next plane; it needs `--z-projection none` (the server refuses it otherwise, since one plane at a time cannot be projected), and without a Z-stack it runs as `position`. In `position` and `plane`, each series of timepoints is paced from its own first timepoint, and only a position's first visit moves the stage and autofocuses. The file layout is the same for all three. `AcquisitionCommandBuilder.timeOrder` sends it only with `timepoints > 1` and an order other than `region`, from the dialog's **Order** (`PersistentPreferences.getTimeLapseOrder`); the server records it as `time_lapse.order`. The progress windows decode the live image count in the same order (`LiveDimensionDecomposer`, `TimeLapseEstimate.series`).

`--wb-folder <folder>` names the active background profile's folder for the WB mode (`<base>/profiles/<id>/<detector>/ppm/<mag>/per_angle` or `.../simple`, from `ProfileWhiteBalance.folder`). The server reads that folder's `white_balance.yml` in place of the scope-wide `imaging_profiles.<modality>.<objective>.<detector>` block of the imageprocessing YAML, and records which it used as `wb_source` in `acquisition_metadata.json`. QPSC sends it on ACQUIRE and BGACQUIRE only for PPM per-angle or simple WB and only when the profile has the file; otherwise `ProfileWhiteBalanceGate` asks the operator first and the flag is left out (the server then uses the scope-wide block). The server also accepts it on ZSTACK and TLAPSE. QPSC's `startZStack` / `startTimeLapse` take a `wbFolder` and send it only with a WB mode other than `off`. The Z-Stack / Time-Lapse dialog (`SinglePointAcquisitionController.wbModeForRun`) sends `--wb-mode per_angle` on a JAI camera with a white-balance modality when Per-angle is the mode last chosen in an acquisition dialog (else the modality's default), and `off` otherwise, logging why; the server's stack path loads per-angle values whatever mode it is sent, so Simple and Camera AWB are never sent there. With `per_angle` it sends the active background profile's per-angle folder (`ProfileWhiteBalance.folder`) without checking that the folder holds a `white_balance.yml`; without one the server uses the scope-wide block. That dialog also sends `--objective` and `--detector` for the mounted hardware.

`--display-colormap <uniform|ppm|hsv>` (LC-PolScope only) is the acquisition panel's **Orientation color image** choice. It overrides `reconstruction.display_colormap` for this run and changes only the display-only `orientation_color` tiles. The flag is omitted when the panel says "As in the config", or when it says PPM and the config has no `display_hue_calibration`.

`--display-ceiling-nm <nm>` (LC-PolScope only) is the panel's **Full brightness at** value: the retardance shown at full brightness in the `orientation_color` tiles. It overrides `reconstruction.display_retardance_ceiling_nm` for this run, display only. Omitted when the panel holds the config's own value. QPSC uses the same value for the display range it gives a stitched retardance image.

`--bg-drift on|off` (LC-PolScope only) is the acquisition dialog's **Background drift correction** checkbox (saved to the `qpscBackgroundDriftCorrection` preference when a run is started, never on a cancel), sent on every LC-PolScope run so the dialog overrides `reconstruction.drift_correction` in the YAML (the glass thresholds in that block still apply). `on` measures the retardance that builds up after the background, on the glass in each tile and, with `--bg-drift-interval-min <min>`, at the stage position where the background was collected (`0` = tile glass only; `AcquisitionCommandBuilder` sends the interval only with `on`, formatted to two decimals). The server writes `driftcorr_` copies of the retardance and orientation outputs beside the originals. The flag is omitted entirely when the caller never set the choice, leaving the YAML in charge. An older server ignores it.

`--preferred-af-tile <i>` is the first autofocus tile, chosen by QPSC from the macro image as the first tile in acquisition order whose tissue fraction reaches `wsi_tissue_threshold` (else the most tissue-bearing tile). `--af-tissue-tiles <i,j,k,...>` is the autofocus **allow-list**: every tile (TileConfiguration order) whose tissue fraction reaches the threshold. The server restricts every focus search to it -- planned positions off the list move to the nearest listed tile, the index-gap and spatial-gap safety nets do not fire on an unlisted tile (the search they wanted runs on the next listed one), a rejected tile defers only to a listed one, and the pre-acquisition tissue search walks listed tiles rather than one field toward the center. `--af-tissue-tiles none` means scoring ran and nothing qualified: the server searches only the preferred tile and logs that the region holds no tissue by the macro. Absent means unscored; the server plans by distance as before. QPSC guarantees the preferred tile is on the list when both are sent. Needs microscope server 1.5.1 or later; an older server ignores the flag.

`--af-disabled` is mutually exclusive with the `--af-tiles`/`--af-steps`/`--af-range` triplet. When the Java side's "Disable Autofocus" preference is on, or a Z-stack runs with "Autofocus off for Z-stacks" checked, or a time-lapse with "Autofocus off for time-lapse" checked (`AutofocusPolicy.offForAcquisition()`), the triplet is omitted and `--af-disabled` is sent in its place. A fixed stack center is sent as `--z-center <um>` next to `--z-start`/`--z-end`/`--z-step`, and only when autofocus is off. The server short-circuits `_configure_autofocus` (no YAML load required, no AF positions scheduled), so no pre-acquisition AF fires, no per-tile sweep autofocus runs, and no manual-focus prompts appear.

`--inner-axis` selects the inner loop of the per-tile snap nest. Allowed values: `z`, `channel`, `angle`. Omit the flag to get the per-modality default (`z` for widefield channel acquisitions, `angle` for PPM angle acquisitions, ignored for single-axis non-channel non-angle paths). The flag is additive -- callers that don't set it produce byte-identical command lines to pre-toggle builds. See `documentation/tools/z-stack-timelapse.md` for the user-facing semantics (fixed-slide-fast vs drift-tolerant for widefield; angle-switch-fast for PPM z-stacks).

`--z-projection` selects how the Z-stack is reduced. Values `max` (default), `min`, `sum`, `mean`, `std`, `edf` compute a 2D projection: one projected tile per position is written to `{group}/{filename}` and stitched into a 2D mosaic. The value `none` instead *preserves* every Z-plane: the server writes each plane to `{group}/[t{tt}/]z{zz}/{filename}` (the `t{tt}` segment is present only when `--timepoints > 1`), and the stitcher (`qupath-extension-tiles-to-pyramid`) derives each tile's z/t from those directory names and assembles a single multi-dimensional (5D: x,y,z,channel/angle,t) mosaic. `max`, `min`, `sum`, `mean`, and `std` are classical projections (brightest, darkest, summed, averaged, or variance-of-Z); `edf` (Extended Depth of Field) takes each pixel from the Z-plane where that pixel is sharpest — a focus-aware fusion, and the only one of these that is correct for brightfield, where the brightest pixels are background rather than signal. **`edf` requires `microscope-imageprocessing >= 0.2.0` on the server**; the projection name is passed straight to `get_projection()` with no whitelist, so an older server fails with a `KeyError` *after* the tiles have been acquired. The command server pins that floor, but a server installed from an older checkout will not have it. `none` is mapped from the acquisition dialog's "None" projection choice; the Java side sends it only when the Z-stack pane is enabled, so omitting Z-stack or choosing any projection other than "None" yields the unchanged 2D output. The `none` plane layout matches the existing `--save-raw true` forensic layout for a single timepoint, so 2D/projected output is byte-identical.

### Background Acquisition (BGACQUIRE)

`BGACQUIRE` collects flat-field background images. Like `ACQUIRE` it takes a
flag-based string ending in `ENDOFSTR`:

```
--yaml /path/config.yml
--output /path/to/backgrounds
--modality Brightfield
--angles "(-7.0,0.0,7.0,90.0)"
--exposures "(500.0,800.0,500.0,10.0)"
--wb-mode per_angle
--objective LOCI_OBJECTIVE_OLYMPUS_20X_POL_001
--detector LOCI_DETECTOR_JAI_001
--target-intensity 51200
--profile Brightfield_10x
--channels DAPI,FITC,TRITC
--positions 5
--spacing-um 0.0
--wb-folder /path/to/backgrounds/profiles/carrier4/LOCI_DETECTOR_JAI_001/ppm/20x/per_angle
ENDOFSTR
```

`--positions` and `--spacing-um` (both optional; QPSC sends them only for more than one position) collect a consensus background: the server runs the normal collection at each of `n` positions about the current one (5 = the spot and its four neighbors, 9 = a 3 x 3 grid), `spacing-um` apart (0 = one field of view, the larger side of the camera's FOV), with the current spot last so the stage ends there and its exposures are the ones reported. Each background image is then the per-pixel median across the positions, after scaling each to that spot's exposure; a position whose images disagree with the rest (tissue, the label) is dropped unless fewer than 3 would remain, and positions outside the stage XY limits are skipped. The server writes `background_positions.json` beside the images (positions used and dropped, spacing, each position's deviation) and removes it on a single-position collection. The SUCCESS reply's third field adds `positions=<used>/<requested>` and, when any were dropped, `dropped=<x>:<y>+...`; QPSC shows them in the completion notification. Implementation: `acquisition/consensus_background.py` (server) and `correction/consensus.py` (microscope_imageprocessing).

`--wb-folder` (see ACQUIRE above) is sent last: the server reads each BGACQUIRE value up to the next flag it knows, and lists this one last.

`--profile` is optional: the server applies that acquisition profile's
`illumination_intensity` before collecting, and reports the value back. When
omitted, the server resolves a profile itself from `--modality` + `--objective`
(`_resolve_background_profile_key`); the Java client's `resolveProfileKey` is a
deliberate mirror of that algorithm.

`--channels` is optional and selects the per-channel (fluorescence) path: the
server collects one background per listed channel id at that channel's
profile-resolved exposure and intensity, instead of the angle-based path. The
client has already applied the unused-channel rule, so the server collects
exactly the channels it is given.

The server replies `STARTED:<output>` immediately, then on completion:

```
SUCCESS:<output>|<angle:exposure,...>|<meta>
```

The third pipe-field `<meta>` is `lamp=<intensity|none>;device=<label|none>;profile=<key|none>`,
plus `;chint=<id:intensity,...>` for the per-channel path. It carries the lamp
intensity actually applied (the `apply_profile_illumination` return value) so the
client can record it in `background_settings.yml` and later validate that
acquisition runs at the same lamp level. The field is optional -- an old server
omits it and the client tolerates its absence (lamp checks are then skipped).
`GETILLM` is the companion probe for "does this scope have an adjustable lamp".

### Camera Control

| Command | Wire Format | Payload | Response |
|---------|------------|---------|----------|
| GETEXP | `getexp__` | none | exposure values |
| SETEXP | `setexp__` | exposure string | ack |
| GETGAIN | `getgain_` | none | gain values |
| SETGAIN | `setgain_` | gain string | ack |
| GETMODE | `getmode_` | none | mode flags |
| SETMODE | `setmode_` | mode string | ack |
| SETCAM | `setcam__` | mode + exposures + gains | ack |
| SNAP | `snap____` | exposure bytes | image data |
| GETCAM | `getcam__` | none | camera name string |
| GETBIN | `getbin__` | none | 1-byte count + N bytes binnings + 1-byte current |
| SETBIN | `setbin__` | 1-byte unsigned binning factor | `ACK_____` / `ERR_SETB` |
| GETCAP | `getcap__` | optional 32-byte profile name (null-padded UTF-8); empty = current state | 4-byte big-endian length + UTF-8 JSON capability dict |

**Binning** (`GETBIN` / `SETBIN`, Camera Control v2 phase 1): cameras whose MM device exposes a `Binning` property report it through these commands. Cameras without binning support return `[1]` from `GETBIN` and no-op `SETBIN`. Binning factors are unsigned bytes (1..255). The server stops live-mode streaming before applying `SETBIN`.

**Capability query** (`GETCAP`, phase 2): single round-trip that returns everything the Camera Control v2 dialog needs to render — camera capabilities, every illumination source declared in the config, and the modality / channels / rotation angles for the queried profile. JSON shape:

```json
{
  "camera": {
    "name": "...", "type": "jai" | "hamamatsu" | "laser_scanning" | "generic",
    "supports_per_channel_exposure": bool,
    "supports_hardware_white_balance": bool,
    "available_binnings": [int, ...],
    "current_binning": int,
    "exposure_range_ms": [float, float],
    "gain_range": [float, float] | null,
    "significant_bits": int | null
  },
  "illumination": [
    {"label": str, "device": str, "power_range": [float, float],
     "current_power": float, "is_on": bool,
     "value_type": "binary" | "continuous" | "discrete"}
  ],
  "modality": {
    "name": str, "default_wb_mode": str,
    "is_multi_angle": bool,
    "channels": [{"id": str, "exposure_ms": float, ...}] | null,
    "rotation_angles": [float, ...] | null
  },
  "active_profile": str | null
}
```

`value_type` tells the client which input widget to render: `"binary"` → checkbox (only valid powers are 0 and `power_range[1]`); `"continuous"` → spinner / text field; `"discrete"` → reserved for a future enumerated-set source (radio buttons). Empty payload returns the current state via the server's tracked `_active_profile`; non-empty payload describes what the profile would render after Apply (no actual hardware change).

`camera.significant_bits` is the number of data-carrying bits per pixel (12 for a 12-bit camera delivering 16-bit buffers, so the Live Viewer's range is 0-4095); `null` when the server does not know. The Java side is `CameraBitDepth` in `ui/liveviewer/`.

### Illumination & Profile

| Command | Wire Format | Payload | Response |
|---------|------------|---------|----------|
| GETILLM | `getillm_` | none | 14 bytes: avail flag + 3 floats (power/min/max) + 1-byte is_on |
| SETILLM | `setillm_` | 4-byte big-endian float | `ACK_____` / `ERR_ILLM` |
| SETILLMD | `setilmd_` | 32-byte device name + 4-byte float | `ACK_____` / `ERR_DEVN` / `ERR_ILLM` |
| SETPROP | `setprop_` | 32-byte device + 32-byte property + 64-byte value | `ACK_____` / `ERR_PROP` |
| GETPROPL | `getpropl` | 32-byte device + 32-byte property | 9 bytes: avail flag + 2 floats (lower/upper) |
| APPLYPR | `applypr_` | 32-byte profile name | `ACK_____` / `ERR_PROF` |
| APPLYCH | `applych_` | 32-byte profile name + 32-byte channel id | `ACK_____` / `ERR_CHAN` |

**SETILLM** drives whichever source the active profile selected (the legacy single-source endpoint). **SETILLMD** drives a NAMED source independently; the server walks every modality, builds each illumination via `_build_illumination_from_config`, finds the device-name match, and calls `set_power` on it. Lets the dialog tune any declared source without first APPLYPRing to its modality. Note: if the source's optical path is not currently selected, the value is staged but no light reaches the sample until the user APPLYPRs the matching profile.

**GETPROPL** reports the range Micro-Manager accepts for a numeric property (`has_property_limits` / `get_property_lower_limit` / `get_property_upper_limit`), so the per-channel intensity spinners can be bounded by the device instead of a guessed maximum -- a DLED wavelength and a transmitted lamp differ by more than an order of magnitude. The availability flag is 0 (with zeroed floats) whenever the answer is not a real range: discrete property, unknown device, degenerate limits, or an unreadable Core. Clients must keep their own default range in that case rather than treat 0..0 as a bound. The reply is always 9 bytes so a "no limits" answer cannot desync the socket.

**APPLYCH** applies a single channel from a profile's library — `mm_setup_presets` (cube turret, shutter, etc.) + `device_properties` (per-channel light source + intensity) + per-channel exposure, all via the same `apply_channel_hardware_state` helper the acquisition workflow uses. Empty channel id calls `_disable_all_modality_illuminations` to fully unset (used by the Live Viewer's "None" channel radio).

### Live Mode

| Command | Wire Format | Payload | Response |
|---------|------------|---------|----------|
| GETLIVE | `getlive_` | none | 1 byte: 0/1 |
| SETLIVE | `setlive_` | 1 byte: 0/1 | 8-byte ack |
| GETFRAME | `getframe` | none | image metadata + pixel data |
| CORRECTFRAME | `crctfram` | `--bg-folder <folder> [--bg-method divide] [--modality <name>] ENDOFSTR` (QPSC never sends `--bg-method none` here: a modality configured for raw tiles gets a plain snap and the Live Viewer notice) | image metadata + pixel data, or `FAILED:<reason>` |
| STRTSEQ | `strtseq_` | none | 8-byte ack |
| STOPSEQ | `stopseq_` | none | 8-byte ack |

#### CORRECTFRAME

Same wire format as `GETFRAME` on success (20-byte big-endian header followed by raw pixel bytes); the server applies flat-field correction using the background image for the current rotation angle before sending. The payload names the background folder: the leaf QPSC resolved under the active background profile for the current detector, modality, magnification and white balance mode, the same folder an `ACQUIRE` would be sent (`BackgroundProfiles` / `BackgroundSettingsReader.resolveBackgroundFolder`). The server never derives a background folder itself, so a Snap is corrected with exactly the background an acquisition would use. On failure -- no `--bg-folder`, folder missing, no background for the current angle, shape mismatch -- the server sends a textual `FAILED:<reason>` payload instead, so the Java client can fall back to an uncorrected snap with a clear status message. A server from before this payload (1.4.0 and earlier) does not read it and corrects from its own YAML lookup; a client from before it sends no payload and the new server waits for one, so Snap correction needs both sides updated together.

Java validates settings-match (modality / objective / detector / WB mode / current angle) via `BackgroundSettingsReader.findBackgroundSettings(...)` + `ModalityHandler.validateBackgroundSettings(...)` before issuing this command -- the same pre-flight `AcquisitionConfigurationBuilder` runs for ACQUIRE -- and takes the folder from the manifest it found.

The Live Viewer's right-click "Apply background correction" menu item routes through this command; clicking Snap with the option ticked sends `CORRECTFRAME` and writes the corrected pixels to the user's chosen OME-TIFF. A `FAILED:<reason>` reply reaches Java as `MicroscopeSocketClient.CorrectFrameRefusedException` with the reply as its message and the auxiliary connection left open; `SnapAction.frameForSnap` then saves the live frame and hands the reason to the Live Viewer's notice line (`setSnapCorrectionNotice`), which stays until a corrected snap succeeds. Tests: `SnapCorrectionNoticeTest`, `BackgroundMethodRefusedTest`.

### Calibration & Testing

| Command | Wire Format | Payload | Response |
|---------|------------|---------|----------|
| TESTAF | `testaf__` | params + ENDOFSTR | AF result |
| TESTADAF | `testadaf` | `--yaml <path> --output <path> --objective <id> [--wide-search]` + ENDOFSTR | `STARTED:<output>`, then `SUCCESS:<message>\|<initial_z>:<final_z>:<z_shift>`, `CANCELLED:<message>` or `FAILED:<reason>`. Without the flag it is a drift check; with it, the wide search of a first tissue tile. `FAILED` includes finding no focus: Z is back at its start, and the client raises `AutofocusFailedException`, not a connection error |
| AFBENCH | `afbench_` | params + ENDOFSTR | benchmark results |
| SIFTAL | `siftal__` | `--wsi-region <path> --micro-px <f> --wsi-px <f> --min-px <f> --ratio <f> --min-matches <n> --contrast <f> [--nfeatures <n>] [--mono-norm PERCENTILE\|MIN_MAX\|BIT_SHIFT] [--pct-low <f>] [--pct-high <f>] [--clahe true\|false] [--clahe-clip <f>] [--rgb-conv GREEN\|LUMINANCE] [--flip-x] [--flip-y] ENDOFSTR` | `SUCCESS:x,y\|inliers:N\|confidence:C` or `FAILED:<reason>` |
| FLATFIT | `flatfit_` | JSON `{"tiles", "profile", "channel", "offset", "label", "objective", "detector"}` + ENDOFSTR (JSON because a folder path can hold spaces) | `STARTED\n` or `FAILED:<reason>\n`. The fit runs on its own server thread, so it never holds the command socket. With no channel and channel folders under `tiles`, each is fitted and saved to `<profile>/<channel id>/`. `objective` and `detector` (QPSC reads them from the acquisition command beside the tiles; null when unknown) are written to each `profile.yml`. Reads files only. |
| FLATPOLL | `flatpoll` | none | `RUNNING\n`, `SUCCESS:{"profiles": [...]}\n` with `channel`, `flatfield_min`, `flatfield_max`, `offset`, `images_used`, `images_read` for each, or `FAILED:<reason>\n`. | 
| PPMBIREF | `ppmbiref` | params + ENDOFSTR | optimization result |
| SBCALIB | `sbcalib_` | params + ENDOFSTR | calibration result |
| PPMSENS | `ppmsens_` | `--yaml <path> --output <path> --test-type <t> --base-angle <f> --repeats <n>` + ENDOFSTR | `STARTED:`, then `SUCCESS:<output dir>` or `FAILED:<reason>`. Sends no progress; the client allows one hour |
| POLCAL | `polcal__` | `--yaml <path> --output <path> --start <deg> --end <deg> --step <deg> --exposure <ms>` + ENDOFSTR | `STARTED:`, then `SUCCESS:<report path>` or `FAILED:<reason>`. Sends no progress; the client allows one hour |
| WBSIMPLE | `wbsimple` | params + ENDOFSTR, optionally `--wb-folder <folder>` | WB result |
| WBPPM | `wbppm___` | params + ENDOFSTR, optionally `--wb-folder <folder>` | `STARTED:<output>`, then one `PROGRESS:<n>:<of>:<angle deg>` per angle just before it is calibrated, then the WB result |
| PROBEZ | `probez__` | none | `PROBEZOK` or `PROBEZFL` (logs to server_session) |
| STRMAFZ | `strmafz_` | `--yaml <path> [--objective <id>] [--range <um>] ENDOFSTR` | `SUCCESS:<i>:<f>:<shift>:<n>:<span>` / `UNAVAILABLE:<reason>` / `ABORTED:<reason>` / `FAILED:<reason>` |
| ABORTAF | `abortaf_` | none | `ACK` |
| AFTRACE | `aftrace_` | 8-byte big-endian last-seen sequence number | 4-byte big-endian length + UTF-8 JSON (see below) |
| FINDTISS | `findtiss` | `--yaml <path> [--modality <name>] [--objective <id>] [--dir <dx>,<dy>] [--step <um>] [--max-attempts <n>] ENDOFSTR` | `FOUND:<x>:<y>:<attempt>:<of>` / `NOTFOUND:<x>:<y>:<of>` / `ABORTED:<x>:<y>:<done>` / `FAILED:<reason>` |

**WBSIMPLE / WBPPM `--wb-folder`.** After writing the calibration to the scope-wide imageprocessing YAML, the server also copies it to `<folder>/white_balance.yml` (a `white_balance` block with `exposures_ms`, `gains`, `wb_last_modified`, and for simple `simple_wb`). QPSC sends the active background profile's folder for the mode (`WhiteBalanceWorkflow.profileWhiteBalanceFolder`); without an active profile the flag is omitted and the calibration is stored scope-wide only. The WBPPM `PROGRESS` messages are read by `readStartedThenResult` and highlight the angle in the calibration window; an older server sends none.

#### PROBEZ

One-shot Z-stage diagnostic probe. No payload. Runs a snapshot of
the focus device's property table, move-timing tests, a MaxSpeed
sensitivity sweep, a streaming-during-motion test, and a
per-exposure metric-stability sweep. Every log line is tagged
`PROBEZ [step-N]:` for easy filtering. Two CSVs per run are
written to the same `logs/` directory as the session log:
`probez_metric_range6_*.csv` and `probez_metric_range12_*.csv`.

State restoration: all writable properties on the focus device
are snapshotted at entry and restored in a `finally` block,
including Z position and camera exposure.

Intended as diagnostic tooling for new-rig onboarding and for
debugging `STRMAFZ` UNAVAILABLE responses. See
[developer/PROBEZ.md](PROBEZ.md) for the detailed guide and
`handlers/probez.py` for the implementation.

Response: `PROBEZOK` on normal completion (~30-60 seconds),
`PROBEZFL` if a safety check failed (sequence already running,
server not configured, etc.).

#### SIFTAL

SIFT auto-alignment. Snaps a microscope image, matches it against the WSI region file at `--wsi-region`, and returns the offset in micrometers.

Required flags:

| Flag | Description |
|---|---|
| `--wsi-region <path>` | Path to the PNG/TIFF region extracted from the WSI by the Java client. |
| `--micro-px <f>` | Microscope camera pixel size (um/px). |
| `--wsi-px <f>` | WSI pixel size (um/px). |

Optional matching parameters (defaults shown):

| Flag | Default | Description |
|---|---|---|
| `--min-px <f>` | 1.0 | Both images downsampled to at least this resolution before SIFT. |
| `--ratio <f>` | 0.7 | Lowe's ratio test threshold. |
| `--min-matches <n>` | 10 | Minimum inlier matches required for success. |
| `--contrast <f>` | 0.04 | Feature-detection sensitivity. |
| `--nfeatures <n>` | 0 (unlimited) | Cap on detected features. |
| `--flip-x` / `--flip-y` | off | Flip the WSI region before matching to align with microscope orientation. |

Optional bit-depth / cross-modality preprocessing (defaults shown):

| Flag | Default | Description |
|---|---|---|
| `--mono-norm PERCENTILE\|MIN_MAX\|BIT_SHIFT` | `PERCENTILE` | How >8-bit grayscale (typical 16-bit camera capture) is compressed to 8-bit. The legacy `BIT_SHIFT` mode (raw `/256`) collapses dynamic range when the camera doesn't span the full bit depth -- which is most cameras. `PERCENTILE` is the right default; `MIN_MAX` uses the actual data extremes. |
| `--pct-low <f>` | 2.0 | Lower percentile clip used by `PERCENTILE` mode. |
| `--pct-high <f>` | 98.0 | Upper percentile clip used by `PERCENTILE` mode. |
| `--clahe true\|false` | `true` | Apply Contrast-Limited Adaptive Histogram Equalization to both grayscale images before SIFT. Standard cross-modality robustness trick when matching monochrome brightfield against 8-bit H&E. |
| `--clahe-clip <f>` | 2.0 | CLAHE clipLimit. Higher = more aggressive equalization. |
| `--rgb-conv GREEN\|LUMINANCE` | `GREEN` | How a color (RGB, e.g. H&E) reference image is collapsed to one channel. Only affects color images -- the monochrome camera snapshot is untouched. `GREEN` (default) takes the green channel: both H&E stains absorb green, so it carries the most tissue structure and keeps the tissue-dark intensity polarity of a brightfield mono camera. `LUMINANCE` is the legacy `BGR2GRAY` weighting, whose red term brightens eosin and washes out cytoplasm contrast (worse against a mono camera). Do NOT add an absorbance/OD mode here -- it inverts polarity and its gradients run opposite the intensity microscope image. |

Response formats:

- `SUCCESS:<offset_x_um>,<offset_y_um>|inliers:<n>|confidence:<f>` -- match succeeded; the server has already moved the stage by `(offset_x, offset_y)`.
- `FAILED:<reason>` -- match failed (insufficient features, missing region file, etc.). The stage is not moved.

#### STRMAFZ

Streaming autofocus scan. Used by the Live Viewer's **Autofocus**
button.
Refused with `FAILED:busy: ...` while any client's acquisition is RUNNING or
CANCELLING, because the scan moves the focus stage and the acquisition thread
still owns it; the client asks the server's STATUS first (`awaitServerIdle`)
so this is a backstop, not the normal path. Streams frames during continuous Z motion and fits the focus
curve, replacing the stepped Sweep Autofocus on calibrated hardware.

Payload flags (text, terminated by `ENDOFSTR`):

| Flag | Required | Description |
|---|---|---|
| `--yaml <path>` | yes | Path to the active `config_<scope>.yml` |
| `--objective <id>` | no | Caller's preferred objective (e.g. `LOCI_OBJECTIVE_OLYMPUS_20X_POL_001`). If missing, the server auto-resolves via pixel-size match against `config.hardware.objectives`. |
| `--range <um>` | no | Override of `sweep_range_um` from the yaml. |
| `--dump 1` | no | Enable server-side frame dumping (TIFs + CSV + manifest). When set, the server writes all captured frames and per-frame metrics to a diagnostics folder and includes the path in the response. Used by the Autofocus Configuration Editor's Test button for offline analysis. |
| `--max-attempts <n>` | no | Cap on focus-search attempts (edge retries). Pass 0 (default) to use the server default (MAX_EDGE_RETRIES + 1 = 3), appropriate for Live Viewer "find focus from scratch" use. Pass 1 from tile-AF to perform a single fast scan with the previous tile's Z as a tight seed. |
| `--z-start <um>` | no | Profiling mode: explicit Z interval start. Must be paired with `--z-end`; a partial specification is ignored with a warning. The stage returns here after the scan. Use for characterisation, where the region of interest is not near the current Z -- an ordinary scan derives its window from the current position and cannot be aimed. |
| `--z-end <um>` | no | Profiling mode: explicit Z interval end. May be greater OR less than `--z-start`; the server simply traverses from one to the other. Ordering them so the traverse runs from greater objective-sample separation toward lesser is the CALLER's business -- the server has no notion of which way retracts (see `stage.focus.retract_sign`). |

Profiling commits to nothing: it records the metric profile, returns the stage to
`--z-start`, and reports success as a measurement. Deciding what the profile means is
the caller's job. It is mutually exclusive with approach-from-safe-Z; if both are
requested, the profiling traverse runs and the approach is skipped, since profiling is
the one that moves nothing permanently.
| `--safe-z <um>` | no | Declared retracted position for approach-from-safe-Z. Must be paired with `--approach-max`; a partial specification is rejected with a warning and the standard scan runs, because neither has a safe default. |
| `--approach-max <um>` | no | Signed travel bound from the safe Z toward the sample. The **sign carries the approach direction**, so the server never infers upright/inverted or stage polarity. Clamped to `stage.limits.z_um`. |
| `--tissue-gate 1` | no | Commit only to a peak where the strategy's validity check finds tissue. Set when validation found surfaces (coverslip, slide face) *before* focus -- exactly when committing to the first peak would land on glass. |
| `--z-limit <um>` | no | The sample-side Z limit of the insert mounted now (`stage.inserts.configurations.<id>.z_limit_um`, resolved by QPSC because the server does not know which insert is fitted). Narrows `stage.limits.z_um` for this scan only, on the side `stage.focus.retract_sign` says is toward the sample (or, with no sign declared, the side the limit lies on relative to the current Z). Applies to the standard walk, the approach and the profiling traverse alike. |

**Approach-from-safe-Z** (`--safe-z` + `--approach-max`) replaces the edge-retry
walk for that call rather than seeding it. The walk starts wherever the stage was
left and decides after each scan whether to continue, so every continuation is a
guess that moving further -- possibly toward the sample -- is correct. The
approach retracts to a position the operator measured as clear of the sample and
scans in once, bounded. On failure the stage is returned to the safe Z rather
than left where the scan stopped. The walk does **not** run as a fallback: doing
so would reintroduce the open-ended travel the approach exists to avoid.

QPSC only sends these flags when a Focus Approach Validation run has licensed the
modality/objective; see `claude-reports/design/2026-08-24_approach-from-safe-z-autofocus.md`.

Server-side sequence:

1. Resolve objective (client-provided > pixel-size match > yaml first entry).
2. Load `sweep_range_um` for the objective.
3. Pre-flight: motion blur budget and saturation checks; fail with `UNAVAILABLE` if either refuses.
4. If dump enabled, create a timestamped dump folder under `config/logs/streaming_af_dumps/`.
5. Seed-move to `z_start` at full speed; drop speed property to slow for the scan motion; start continuous sequence acquisition; fire non-blocking move to `z_end`; pop every frame with `(t_ms, z_at_pop, metric)`; save frames/metrics if dump enabled; parabolic-fit peak; commit final Z.
6. Always restore speed property in `finally`.

Response formats:

- `SUCCESS:<initial_z>:<final_z>:<shift>:<n_samples>:<z_span>[:dump=<path>]`
  -- scan completed and committed a new focus; optional dump path appended if dump was enabled
- `UNAVAILABLE:<reason>[:dump=<path>]` -- a pre-flight check refused to run,
  or no interior peak found after edge retries. The stage is
  moved to the best Z found if a focus slope was detected
  (better than initial_z even without a peak). Caller should
  fall back to stepped Sweep Autofocus. This is informational,
  not an error. Dump path included if dump folder was created.
- `ABORTED:<reason>[:dump=<path>]` -- the client canceled the scan
  via `ABORTAF` (see below). The stage is returned to the pre-scan
  `initial_z`. No new focus committed; not an error.
- `FAILED:<reason>` -- mid-scan error; stage state has been
  restored but no new focus was committed

#### FINDTISS

Move the stage in **XY** until the camera is looking at tissue, so a focus scan that
follows has something to find. Never changes Z, exposure, or any camera setting -- the
caller orders the pair itself:

```
MOVE -> FINDTISS -> STRMAFZ -> (SIFT)
```

**Why it exists.** A multi-slide batch predicts each slide's first alignment landmark
from the base transform. Measured over 8 slides on 2026-08-24, that prediction lands a
median **613 um** from its target (worst **1507 um**), which frequently puts the camera
over blank glass. Autofocus there commits to coverslip contrast or exhausts its attempt
budget. The second landmark, corrected by the first's translation, lands within **26 um**,
so the base transform's error is very nearly a constant per-slide offset -- **only the
first landmark of a slide needs this**, and QPSC only sends it there.

The search only has to put tissue -- *any* tissue -- in view long enough for a focus scan
to measure a Z, which is why the pattern is coarse rings rather than a fine raster.

**The caller must give the stage back.** `FOUND` leaves the stage at the tissue, and that is
not where the next step can work: SIFT matches against a WSI region anchored on the TILE and
expanded by the SIFT search margin (160 um by default), so a camera several hundred
micrometres away has no overlap with it. QPSC therefore focuses at the found position and
then drives back to the predicted one, keeping only the Z -- the sample plane is flat to a
couple of micrometres over the ring or two involved. A caller that skips the return trades a
focus scan over glass for an alignment that cannot match.

Payload flags (text, terminated by `ENDOFSTR`):

| Flag | Required | Description |
|---|---|---|
| `--yaml <path>` | yes | Path to the active `config_<scope>.yml`; the server derives `autofocus_<scope>.yml` from it for the tissue thresholds. |
| `--modality <name>` | in practice yes | Active modality. Selects the `modalities.<name>` binding in `autofocus_<scope>.yml`, and with it the strategy whose `validity_params` define tissue for this light path. Omitting it drops to the per-objective fallback below, which on PPM and LC-PolScope means applying thresholds their own config says reject valid fields. |
| `--objective <id>` | no | Fallback only, used when no modality binding matches: the objective's flat `texture_threshold` / `tissue_area_threshold` from `autofocus_settings`. Missing falls back to the shipped defaults. |
| `--dir <dx>,<dy>` | no | Stage-space hint toward where tissue is believed to be; only its bearing is used. QPSC computes it as the vector from the predicted position to the center of the tile grid. Unusable input is ignored with a warning -- the search still works without it. |
| `--step <um>` | no | Radius increment. Default: one camera FOV diagonal. Deliberately coarse, and it DOES leave gaps -- stepping 446 um along X with a 357 x 267 um field skips 89 um. A step that could not skip anything on any bearing would be the field's short side (267 um), needing far more positions for the same reach. Acceptable because the target is a tissue mass many fields across, not a specific field. |
| `--max-attempts <n>` | no | Positions to visit **including the starting one**. Default is two complete rings, **17 either way** -- a hint reorders a ring, it does not shrink one. Capped at 33 (four rings, which is what the measured 1507 um worst case needs at a 446 um step). Derived from the bearing count rather than written as a literal, because a budget stopping mid-ring biases the search toward whichever bearings are enumerated first -- and with a hint, that is exactly where the hint is least trustworthy. |

**Search pattern** (`server/tissue_search.py`, pure and unit-tested). The first position
is always where the caller already is -- at the median error the camera is often still on
tissue, and checking costs one snap. After that, positions lie on rings at whole multiples
of `--step`, eight bearings to a ring. So the radius swept in every direction is
`step * ((max_attempts - 1) // 8)` -- an attempt budget converts directly into a distance,
which is how it was sized against the measurement above.

**A hint orders a ring; it never trims one.** `--dir` sorts the ring's bearings nearest-first
(down the hint, then +/-45, out to 180) so a good hint returns on the first or second
position. It does *not* restrict the search to a fan, and the reason is specific to how the
hint is built: it is the vector from the predicted position to the tile-grid center,
measured in the transform's own frame -- and that transform is off by the very offset the
search exists to defeat, which displaces both ends. Its angular error is therefore about
`asin(offset / separation)`: negligible when the predicted point is far from the grid
center, and **unbounded when it is close**. Close is the common case, because the reference
tile picker favors interior, high-texture tiles, which on a compact section sit near the
middle. A +/-45 deg fan would march two rings down a bearing that can be 180 deg wrong and
report `NOTFOUND` with the tissue directly behind it. Ordering costs nothing when the hint
is good and cannot fail when it is bad, so there is no separation threshold to calibrate.

**How "tissue" is decided.** By the **same strategy validity check the acquisition path
uses**, resolved through the same chain (`server/focus_validity.py`, pure and
unit-tested): `modalities.<modality>` binding -> `strategies.<name>.validity_check` +
`validity_params`, with the binding's `overrides.validity_params` merged on top. So there
is no new metric to calibrate and no second definition of "has content" to drift.

Resolving it through the modality is not a nicety. `autofocus_<scope>.yml` states the
thresholds in two places -- flat per-objective keys under `autofocus_settings`, and
per-modality `validity_params` -- and the second is where the scopes that need it tune.
LC-PolScope's binding sets `tissue_area_threshold: 0.1` against the objective entry's
`0.2`, with the comment that the 20% floor "rejects valid fields"; PPM and LC-PolScope
both widen `tissue_mask_range` to `[0.05, 0.95]`, which the flat keys cannot express at
all. A search reading only the flat keys on those scopes reports "no tissue" while
looking straight at some.

A modality bound to a manual-only strategy resolves to `always_false`, which no search can
satisfy. That is answered immediately with
`FAILED:no-automatic-tissue-check-for-this-modality` **without moving the stage**, rather
than walking the pattern to a foregone `NOTFOUND`.

**Exposure is deliberately not adjusted.** The caller has just put the modality into its
alignment reference state (for PPM, the calibrated uncrossed angle and exposure) and SIFT
is about to match against that state, so a brightness-chasing loop here would silently
change what the next step depends on. This differs from the acquisition path's first-tile
search, which does double exposure -- that one owns the camera state; this one borrows it.

Response formats:

- `FOUND:<x>:<y>:<attempt>:<of>` -- tissue found; **the stage is standing at `(x, y)`**.
- `NOTFOUND:<x>:<y>:<of>` -- every searched position was background. **The stage has been
  returned to where the search started**, and `(x, y)` is that starting point: a search
  that found nothing has no reason to prefer its last guess over its first, and leaving
  the stage elsewhere would silently invalidate the caller's own prediction.
- `ABORTED:<x>:<y>:<completed>` -- the operator canceled via `ABORTAF`. **The stage has
  been returned to the starting point**, and `completed` is how many positions had been
  checked. `FINDTISS` honors the same abort signal as `STRMAFZ` on purpose: the Live Viewer
  turns its Autofocus button into a Cancel toggle BEFORE the search starts, so from the
  operator's side the search and the scan are one action and one Cancel must stop whichever
  half is running. The signal is polled BETWEEN positions, never mid-move -- a stage move is
  a blocking hardware call and tearing one down part-way loses track of where the stage is.
- `FAILED:<reason>` -- the search could not run at all (no FOV and no `--step`, stage
  position unreadable, validity check unavailable). Nothing moved.

A move that fails mid-search (typically a stage limit) is logged and skipped; the search
continues with the offsets still reachable rather than abandoning the slide.

**Compatibility -- this verb carries a payload, and that matters.** A server without the
command does NOT simply ignore it. `qp_server.py` reads 8 bytes, finds no handler, logs
`Unknown command` and continues -- with the text payload still in the stream. It then eats
that payload eight bytes at a time as if each slice were a command, and whatever is left
over when the payload does not divide by eight stays buffered and shifts every LATER
command on that socket. Payload-free probes like `REQHWER` / `REQSAT` are safe against an
old server for exactly this reason; `FINDTISS` is not.

`MicroscopeSocketClient.findTissue` therefore treats "no usable reply" as a hard signal:
it clears a session flag so nothing asks again, drops the primary socket so the next
command reconnects onto a clean stream, and returns `FAILED`. Autofocus then runs from the
predicted position -- the behavior that predates the search. **Any future command that
sends a payload needs the same treatment.**

#### AFTRACE

The microscope server's autofocus events after a sequence number, so QPSC can show every
autofocus as it runs, whoever started it (an acquisition's initial focus, focus survey and
per-tile searches, a multi-slide slot jump, the Live Viewer's button). Payload: 8 bytes, the
last sequence number already seen (unsigned big-endian; 0 for none). Reply: a 4-byte big-endian
length, then that many bytes of UTF-8 JSON:

```json
{"seq": 60, "first": 1, "more": false,
 "active": {"type": "start", "run": 7, "method": "drift_check", ...} ,
 "events": [
   {"seq": 41, "t": 1730148000.1, "type": "start", "run": 7, "method": "drift_check",
    "context": "Tile 12 of 80", "tile": 11, "x": 1200.0, "y": -340.0, "z0": -312.4,
    "range_um": 20.0, "n_steps": 7, "score_metric": "normalized_variance"},
   {"seq": 42, "t": 1730148000.9, "type": "sample", "run": 7, "z": -322.4, "score": 1.8e5},
   {"seq": 49, "t": 1730148005.2, "type": "end", "run": 7, "method": "drift_check",
    "context": "Tile 12 of 80", "status": "ok", "z": -310.9, "elapsed_s": 5.1}]}
```

`method` is `sweep` (the full search), `drift_check` or `streaming`; `status` is `ok`, `failed`,
`aborted`, `error` or `unavailable` (streaming only), with a `reason` when one is known. A
`sample` carries `spread` (P98 - P2) when the search measured it; streaming searches report each
motion pass's samples when the pass ends. `active` is the running search's start event or null,
`first` the oldest event the server still holds (4000 kept), and `more` means the reply stopped
at 1000 events. The server reads only its in-memory log, never the hardware, so QPSC sends
AFTRACE on its **auxiliary** socket, which answers while `STRMAFZ` holds the primary.
`AutofocusFeed` polls it every 400 ms while a Live Viewer or a progress window is open. The
client waits the normal auxiliary read timeout for each reply (see the note at the top of this
document). An older server ignores the command and its payload and sends nothing, so that poll
fails with a read timeout, and the connection is cleaned up like any other auxiliary failure.
During an acquisition the server also appends the
same events to `af_trace.ndjson` in the run's output folder.

#### ABORTAF

Cancel an in-progress `STRMAFZ` scan. No payload. Response: `ACK`
(3 bytes).

Because `STRMAFZ` blocks the **primary** socket for the entire scan,
the QuPath client sends `ABORTAF` on its **auxiliary** socket. The
server keys a per-client-IP abort `threading.Event` -- both the
primary and auxiliary connections share the client IP, so the abort
set from the auxiliary connection is observed by the `STRMAFZ`
handler running on the primary connection.

`handle_streaming_focus` polls that Event between scan attempts and,
inside `_run_streaming_scan`, between captured frames (~2 ms cadence).
On abort it stops the scan, halts the stage where it is, restores the
camera ROI and stage speed, returns Z to the pre-scan position (an
approach-from-safe-Z scan first retracts to the safe Z), and replies
`ABORTED:user-cancelled` on the primary socket. The halt is
`core.stop` on the focus device; when that device has no Stop (the
Micro-Manager Prior adapter's `ZStage`) and the XY stage is the same
adapter on the same serial port, the XY stage's Stop is sent instead,
which on a ProScan halts every axis. Until 2026-10-27 the missing Stop
was swallowed and the slow scan ran to its far end before the retract
began, so a cancel on PPM looked like a drive to the bottom of the
range followed by a fast jump back.

`ABORTAF` is best-effort: `ACK` only means the request was recorded,
not that a scan was running. The client waits the normal auxiliary read
timeout for the `ACK`, because the server answers only after any move
ahead of it on that connection. An older server without the handler
discards the unknown command and sends no reply, so the wait ends in a
read timeout and the auxiliary connection is cleaned up; the cancel does
not reach the scan.

The optional `:dump=<path>` suffix is appended to any response when `--dump` was enabled. Clients extract it by searching for the `:dump=` marker and parsing the path up to the next whitespace or end of string. The path is an absolute directory containing:
- `attempt_N/` subdirectories (one per focus-search attempt)
- `attempt_N/frames/` — TIF files (one per captured frame)
- `attempt_N/samples.csv` — CSV with columns (idx, wall_ms, z_assumed_um, z_actual_um, metric)
- `attempt_N/manifest.json` — metadata (scan parameters, fit results, etc.)

See `handlers/streaming_focus.py` for the implementation.

### System

| Command | Wire Format | Payload | Response |
|---------|------------|---------|----------|
| CONFIG | `config__` | path length + path | CFG___OK/CFG_FAIL/CFG_BLCK |
| SHUTDOWN | `shutdown` | none | none (server exits) |
| DISCONNECT | `quitclnt` | none | none (close connection) |
| GETPXSZ | `getpxsz_` | none | 4 bytes: pixel size as a big-endian 32-bit float (0 before CONFIG or on error) |
| GETFOV | `getfov__` | none | 8 bytes: FOV X,Y as big-endian 32-bit floats (-1,-1 before CONFIG or on error) |
| GETLOG | `getlog__` | none | 4-byte big-endian length + UTF-8 bytes (or 0 for no active log) |
| LCREADY | `lcready_` | none | 4-byte big-endian length + UTF-8 JSON: the camera summary, `camera_fatal` / `camera_advisory` problems, `adapter_wavelength_nm`, `reconstruction_wavelength_nm` |
| LCCALIB | `lccalib_` | Flag string `--yaml ... --output ... [--modality --swing --scheme --wavelength --black-level --exposure-ms --strategy --roi-fraction]` + `ENDOFSTR` | `STARTED:<folder>`, then `PROGRESS:<n>:<total>:<msg>` messages, then `SUCCESS:<json>` (palette, extinction ratio, camera, signal, `metadata_path`) or `FAILED:<reason>` |
| LCSWEEP | `lcsweep_` | Flag string `--output ... [--modality --axes LCA,LCB --start-v --stop-v --step-v --exposure-ms --roi-fraction]` + `ENDOFSTR` | As LCCALIB; the JSON is the sweep summary (`axes`, `palette`, `palette_lines`, `metadata_path`, `curve_csv_path`) |
| LCSIGNAL | `lcsignal` | 32-byte profile name (null-padded UTF-8) + 8-byte double `exposure_ms` + 8-byte double target fraction (big-endian) | 4-byte big-endian length + UTF-8 JSON: `states[]` (id, mean, p999, max, saturated_fraction, extinction), `full_scale`, `brightest_state`, `brightest_fraction`, `clipped`, `suggested_exposure_ms`, camera problems; or `error` |
| MMPRESET | `mmpreset` | 4-byte big-endian length + UTF-8 JSON `{"action": "get" or "set", "group", "preset"}` | 4-byte big-endian length + UTF-8 JSON: `current`, `group_exists`, `preset_exists`, `presets` (or `groups` when the group is missing); for a set also `applied`, `previous`, `pixel_size_um`; a refusal is `error` |
| DARKFRM | `darkfrm_` | 4-byte big-endian length + UTF-8 JSON `{output, exposure_ms, frames, label, note}` | 4-byte big-endian length + UTF-8 JSON: `mean`, `median`, `spatial_std`, `temporal_noise`, `min`, `max`, `frame_means`, `exposure_ms`, `image_path`, `json_path`; or `error`. The mean frame is written as `dark_<label>_<time>.tif` |
| HWSTAT | `hwstat__` | none | 4-byte big-endian length + UTF-8 JSON `{stage, camera, micromanager}`, each `{ok, since, message, failures}`; `stage` also has `known`; plus `error_seq`, `errors` (recent ERROR records) and `server_time`. A server error is `{error}` |

#### GETLOG

Fetches the tail of the Python server's current session log (for bug reports). The server replies with a 4-byte big-endian length followed by that many UTF-8 bytes (already head+tail trimmed server-side, keeping the version banner for provenance plus recent lines where errors typically appear). A length of 0 indicates the server has no active session log.

**Timeout handling:** Pre-GETLOG servers ignore this command and send no reply. Callers MUST apply their own timeout (typically 6 seconds) or the read would block until the socket's default read timeout. This allows forward compatibility when deploying a newer QuPath alongside an older server deployment.

#### LCREADY

LC-PolScope readiness for the acquisition panel's "Ready to acquire?" box. Read-only. The camera as it is set (device, exposure, bit depth, significant bits, pixel type, binning, gain), the problems that make its counts non-linear or non-comparable (auto gain or exposure: `camera_fatal`; gamma, 8-bit: `camera_advisory`), and the Meadowlark adapter's wavelength against `reconstruction.wavelength_nm`. The client sets its own 6 s read timeout inside the socket lock, because an older server ignores the command and sends nothing.

#### LCCALIB and LCSWEEP

Long-running LC-PolScope commands on the **primary** socket, sharing one client loop
(`MicroscopeSocketClient.runLcLongCommand`). The server acknowledges with `STARTED:` at once; the
client waits **30 s** for it, so a server that predates the command (and sends nothing) fails fast
with "Update the microscope server" instead of hanging, then reads progress and the final reply with
a 600 s per-read timeout. LCCALIB's result file records the drive volts on every trace point and a
`palette_readback` (server 1.5.x). LCSWEEP sweeps each crystal's drive voltage directly on a clear
field, analyses the fringes and compares the measured curve with the Meadowlark adapter's
waves-to-volts table; see the microscope server README, "LC-PolScope Voltage Sweep (LCSWEEP)".

#### LCSIGNAL

LC-PolScope state signal for the Live Viewer Camera tab. Applies every state of the profile's channel library in turn (presets and device properties, as APPLYCH does), sets the ONE exposure under test after each (a channel's own `exposure_ms` is overridden), snaps, and reports each state's mean, 99.9th percentile, maximum and clipped fraction against the camera's full scale (from its significant bits, so Mono12p in a 16-bit buffer is 4095). `suggested_exposure_ms` puts the brightest swing state's 99.9th percentile at the target fraction (default 0.75) above `reconstruction.black_level`, assuming a linear camera; it is null when the field is clipped or dark. The last state measured is left applied: the client re-applies the state it was showing. The client stops live mode around it and allows 60 s.

#### MMPRESET

Reads or applies one Micro-Manager ConfigGroup preset. QPSC's `ObjectivePresetActuator` uses it to select the objective's preset in Micro-Manager when an objective is chosen, for objectives that declare `mm_preset: {group, preset, motorized}` in the microscope YAML (names are whatever that lab's Micro-Manager config uses, so nothing happens without the entry). A labeling device (`motorized: false`) is applied silently on selection and after every CONFIG; a motorized turret (or `motorized` absent) only after the operator confirms in `ObjectivePresetConfirmDialog`, and never on connect. The server refuses a set while an acquisition thread runs or before CONFIG; a set to the current preset changes nothing. The client allows 30 s, since a turret may be turning.

#### HWSTAT

Which part of the microscope is not answering. No payload. The reply is a 4-byte big-endian length and UTF-8 JSON:

```json
{
  "stage":        {"ok": false, "since": 1763404800.2, "message": "...", "failures": 14, "known": true},
  "camera":       {"ok": true,  "since": null, "message": "", "failures": 0},
  "micromanager": {"ok": true,  "since": null, "message": "", "failures": 0}
}
```

- `ok`: false while the part is failing (from its first failure after a success until its next success).
- `since`: wall-clock epoch seconds of the first failure, or null.
- `message`: the last failure's first line; `failures`: how many in a row.
- `known` (stage only): false when the server has no stage position cache, so the stage state says nothing.

The server builds it from failures it has already seen (`microscope_control.hardware.health`: camera snaps, Micro-Manager bridge timeouts on snaps and stage reads, and the stage cache's own down state) and probes no device, so it answers at once even while a part hangs. If building the report fails, the reply is `{"error": "..."}`.

The reply also carries the server's recent ERROR log records (`server/error_feed.py`): `error_seq` (the newest record's number), `errors` (the last 20, oldest first, each `{seq, time, last_time, level, logger, message, repeats}`; a repeat of one of the last 10 records is counted on it (higher `repeats`, moved to the end)) and `server_time` (epoch seconds).

QPSC sends it on the **auxiliary** socket (`MicroscopeSocketClient.getHardwareStatus`) and waits the auxiliary read timeout, like any auxiliary command. It must not use a shorter one: MOVE sends no reply, so the server is still busy with the move on that connection when the next request arrives and answers it only after the move. A 3 s timeout (before 2026-12-03) reset the auxiliary connection during a 3.4 s move; the reconnect's CONFIG made the server stop the Live stream as an orphan. One poller, `service/microscope/ServerStatusMonitor`, asks every 3 s while connected. It logs each server error not seen before at ERROR (*Microscope server error: ...*; a counted repeat at DEBUG), the **Microscope Server Errors** window (`ui/connection/ServerErrorWindow`) lists each distinct error once and comes forward at most once every 2 minutes, and a request still waiting after 15 s is reported there and in the Live Viewer's banner. After three empty replies in a row it stops asking; a `{"error": ...}` reply is shown as *Server connected; hardware status unavailable: <error>*. The Live Viewer turns each reply into its red banner (`ui/liveviewer/HardwareStatusText`: *Server connected; Stage not responding since 12:40*), listing Micro-Manager, stage and camera in that order.

GETFRAME and CORRECTFRAME send a zero header when the camera's sequence is not running: Micro-Manager keeps its last image after the sequence stops, and serving it made a stopped stream look live.

## Acquisition Lifecycle

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> STARTED: ACQUIRE command received
    STARTED --> RUNNING: Server begins tile loop
    RUNNING --> RUNNING: PROGRESS queries (tile N/M)
    RUNNING --> SUCCESS: All tiles complete
    RUNNING --> FAILED: Error during acquisition
    RUNNING --> CANCELLED: CANCEL command received
    SUCCESS --> IDLE
    FAILED --> IDLE
    CANCELLED --> IDLE
```

The client polls STATUS and PROGRESS on a background thread while the primary socket blocks on the ACQUIRE response.

## Timeouts

| Operation | Default Timeout |
|-----------|----------------|
| Socket connection | 3000 ms |
| Default read | 5000 ms |
| Acquisition acknowledgment | 30 s |
| Autofocus test (drift check) | 120 s |
| Autofocus test, wide search (`--wide-search`) | 300 s |
| Background acquisition | 180 s |
| Z-stack / time-lapse | 600 s |
| LCCALIB / LCSWEEP acknowledgement | 30 s |
| LCCALIB / LCSWEEP progress and reply (per read) | 600 s |

## Client-side dimension inference (no protocol change)

The live progress panel (under-progress-bar "Channel: ... | Z step N/M | Tile K/T" counters) does **not** add new socket commands. It reuses the existing tile-index PROGRESS poll and decodes per-axis state purely on the Java side, given the deterministic per-position loop order the server already uses.

**Loop hierarchy assumed by the decomposer** (time dimension outermost when present, `for t: for pos: ...`):

- Widefield default (`innerAxis=z`): per-position `for ch: for z`.
- Widefield `innerAxis=channel`: per-position `for z: for ch`.
- PPM default (`innerAxis=angle`): per-position `for z: for angle`.
- PPM `innerAxis=z`: per-position `for angle: for z`.

**Java consumers:**

- `qupath.ext.qpsc.service.mda.LiveDimensionDecomposer` -- pure-arithmetic helper that turns a tile index `k` plus an `AcquisitionPlan` into `(t, posIdx, chIdx, zIdx)`.
- `qupath.ext.qpsc.model.AcquisitionPlan` -- record carrying counts (positions, channels, Z, T), `innerAxis`, and total image count. Built once per annotation and shared between the MDA auto-save path and the live counters.

**Drift handling:** if any computed index exceeds its expected dimension, the per-axis labels collapse to a single note ("Dimension counters out of sync; showing aggregate only") and the aggregate progress bar continues unaffected. A WARN log line carries `k`, the plan, and the observed counts.

**Warning:** if the server's per-position loop order ever changes, the Java decomposer will drift and the live counters will collapse to an aggregate-only display. Update `LiveDimensionDecomposer` and add a server-side dimension-event protocol if the loop order needs to vary per acquisition.
