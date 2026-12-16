# Autofocus System

QPSC uses a multi-layer autofocus system that keeps images in sharp focus during tiled acquisitions. This page explains how the system works, when each mode is used, and how to configure it. For hands-on configuration, see the [Autofocus Editor](tools/autofocus-editor.md) and [Autofocus Benchmark](tools/autofocus-benchmark.md) tool guides.

The autofocus system is in the middle of a rollout from a single fixed gate (tissue texture + area) to a **modality-aware strategy library** so that sparse fluorescence, dark-field / SHG, and brightfield runs can each use a validity gate appropriate for their contrast. See [Modality-Aware Autofocus](#modality-aware-autofocus) for the schema, strategy list, and current partial-rollout status.

---

## Overview

During a tiled acquisition, the sample's focal plane can shift due to slide tilt, warping, or mechanical drift. QPSC addresses this with three complementary strategies:

| Strategy | When Used | Speed | Accuracy |
|----------|-----------|-------|----------|
| [Standard Autofocus](#standard-autofocus) | First tissue position per annotation | ~55s | High (full Z search) |
| [Sweep Autofocus](#sweep-autofocus) | Subsequent AF positions during tiling | ~9s | Good (narrow Z range) |
| [Z-Focus Tilt Model](#z-focus-tilt-prediction) | Between annotations | Instant | Approximate (guides AF search center) |

Additionally, the [Live Viewer](tools/live-viewer.md) provides an interactive **Autofocus** button (runs either Streaming or Sweep Autofocus depending on your selection in the Autofocus Configuration dialog).

---

## How It Works During Acquisition

### 1. Annotation Ordering

When you start a multi-annotation acquisition, QPSC sorts annotations by **spatial proximity** starting from the annotation nearest to the current stage position. This means the stage travels efficiently and nearby annotations share similar Z focus values.

### 2. Z-Focus Hint

Before each annotation's autofocus runs, the system provides a **Z-focus hint** -- an estimate of where focus should be. This centers the AF search range so it covers the correct Z neighborhood.

The hint comes from (in order of preference):
1. **Focus surface** (experimental, opt-in, if available) -- When the **"Focus surface"** preference is not `off`, and the slide carries a surface measured at a previous refinement with the same objective, it predicts Z at the tile where the region's first autofocus runs (the tissue-scored tile QPSC sends, or the server's own choice), which on a large region can be millimeters from the annotation's center. A focus surface is more spatially aware than a scalar, so position-dependent Z variation across the slide is captured rather than averaged. See [Focus Surface Measurement](#focus-surface-measurement-experimental) for details.
2. **Tilt prediction model** -- After 6+ completed annotations, a least-squares plane fit predicts Z at the same first-autofocus tile (see [Tilt Prediction](#z-focus-tilt-prediction)). Each completed annotation adds its final Z at the position of its last tile, where that Z was measured.
3. **Last acquisition Z** -- The final Z from the previous annotation (good for nearby annotations thanks to proximity ordering)
4. **First-annotation starting Z** -- for the very first annotation, before any acquisition or tilt data exists:
   - **Persisted focus-Z seed** -- when an alignment is reused and its JSON carries a focus Z captured during a previous refinement, that value seeds the first annotation's AF so it starts near focus instead of searching from scratch (a meaningful saving at high magnification).
   - **Current microscope Z** -- otherwise, the user's current focus position.

   Either way this is only the *starting* hint: the first annotation's AF still runs, and the focus surface / tilt model / last-acquisition Z take over for subsequent annotations. A stale hint is bounded by the max-focus-step clamp, so it degrades to a normal search rather than driving the stage to a wrong Z.

Every acquisition also sends the slide's **setup focus points** (the Z values measured during slide setup, for the objective in use). The server keeps each tile's autofocus in a band around the Z those points predict, so a sparse first tile cannot lock onto a false peak far from the tissue. Each is sent only when it exists: the points when the slide has usable ones, and the insert's Z limit when the mounted insert declares one (see [Stage Map](tools/stage-map.md)).

### 3. Per-Tile Focus During Acquisition

Within each annotation's tile grid, autofocus runs at selected tile positions:

- **Small grids (9 tiles or fewer):** Autofocus at **every** tile for safety
- **Large grids:** Autofocus every N tiles (configurable via `n_tiles` parameter), with positions spread to maintain minimum spacing

At each AF position:

1. **Tissue detection** -- A test image is snapped and checked for sufficient tissue content (texture and area thresholds). Blank or near-blank tiles are skipped and AF is deferred to the next suitable tile.
2. **Focus measurement** -- Either Standard AF (first position) or Sweep Autofocus (subsequent positions) runs to find optimal Z.
3. **Quality validation** -- The focus curve is checked for a clear peak. If validation fails, a [manual focus dialog](#manual-focus-fallback) may appear.

### 4. WSI Tile Pre-Scoring (Existing Image Workflow)

When acquiring from an existing image, QPSC pre-scores tiles from the overview image for three purposes:

1. **Best starting tile selection** -- Picks the first autofocus tile, avoiding holes in tissue or blank regions.
2. **The autofocus allow-list** -- Every tile whose tissue fraction reaches the threshold is sent to the server as `--af-tissue-tiles`, and the server never starts a focus search on any other tile: not a planned one, not one forced by the distance safety nets, not one deferred from a rejected tile. A glass tile takes its Z from the nearest focused tile, and a focus search the nets wanted there runs on the next tissue tile instead. When scoring ran and no tile qualified, the server is told so (`none`) and searches only the preferred tile. When the macro image could not be scored, the flag is absent and the server plans by distance as before. The log says how many tiles qualified (`WSI tissue scoring: 23/140 tiles hold >= 15% tissue`). Added after a sparse LC-PolScope region on 2026-10-27 drew 28 focus searches, most on bare glass that the camera-side texture gate could not tell from tissue; each found a noise peak tens of micrometres away and the seeding spread those Zs across the mosaic.
3. **Focus surface pre-measurement** (optional, experimental) -- If enabled via the **"Focus survey points"** preference, QPSC selects N spread-out, tissue-bearing tiles and measures focus at each one before the tile loop begins. These measurements populate the focus surface, so the tile loop itself runs with a measured, position-aware focus hint instead of discovering the plane tile by tile.

All three use the same tissue-detection thresholds, configured in the autofocus YAML:

| Parameter | Default | Description |
|-----------|---------|-------------|
| `wsi_tissue_threshold` | 0.15 | Minimum fraction of tissue pixels to accept a tile |
| `wsi_tissue_white_threshold` | 230 | Pixel mean RGB above this = white/blank |
| `wsi_tissue_dark_threshold` | 20 | Pixel mean RGB below this = background/artifact |

---

## Standard Autofocus

The initial autofocus for each annotation uses a thorough Z search:

1. Moves Z through `n_steps` positions spanning `search_range_um` (centered on the Z hint)
2. At each position, snaps an image and computes a focus score using the configured `score_metric`
3. Validates the focus curve for a clear peak (prominence, symmetry, ascending/descending trends)
4. Interpolates the curve to find the sub-step Z with maximum sharpness
5. If the primary metric fails validation, a **fallback metric** (p98_p2) is tried on the same data without re-acquiring images

### Focus Metrics

The full registry lives in `microscope_configurations/focus_metrics_manifest.yml` (canonical) with bundled copies at `qupath-extension-qpsc/src/main/resources/focus/focus_metrics_manifest.yml` and `microscope_imageprocessing/microscope_imageprocessing/focus/_packaged_manifest.yml`. Both Java (editor dropdown, header generator) and Python (runtime dispatcher) read it. Edit the canonical file -- never hardcode metric names in code.

| Metric | Speed | Best For | Constraints |
|--------|-------|----------|-------------|
| `tenengrad` | ~3ms | Brightfield, PPM tissue (streaming-AF default for tissue) | -- |
| `laplacian_variance` | ~5ms | Lower-mag BF; **best for sparse fluorescence** (FISH spots, beads, scattered objects) | -- |
| `brenner_gradient` | ~3ms | Fast checks, low-contrast / dark-field | -- |
| `normalized_variance` | ~5ms | High-mag brightfield with non-uniform illumination | **BF/PPM only, 20x+** -- the var/mean ratio is illumination-dominated at low mag (the OWS3 BF 10x failure mode from 2026-05-01) and unstable on FL where both var and mean are noise-dominated |
| `vollath_f5` | ~5ms | Fluorescence and other shot-noise-dominated samples; periodic structure | streaming-only path |
| `sobel` | ~5ms | High-contrast edge-rich tissue | standard / strategy paths only |
| `p98_p2` | ~3ms | Fallback metric (auto-computed alongside the primary in standard AF); was the PPM 20x primary until 2026-08-28, when `brenner_gradient` replaced it; PPM 20x now scores `brenner_gradient` on the green channel only (see [Channel reduction](#channel-reduction)) | **modality-agnostic as a peak finder, NOT as a "higher = sharper" comparator** -- focus pulls p2 down on BF and pulls p98 up on FL, so the curve peaks in both cases but the sign and magnitude meanings flip |
| `robust_sharpness_metric` | ~20ms | dense_texture strategy with bright-particle noise | strategy path only |
| `hybrid_sharpness_metric` | ~8ms | dense_texture strategy on BF/PPM tissue | **BF/PPM only** -- the mid-gray soft mask weights mid-gray pixels highest, which actively suppresses fluorescence (sharper FL field -> lower score) |

**Manifest-declared constraints:** the `valid_modalities` and `min_magnification` fields on each metric entry drive the editor dropdown's constraint badges (`[BF/PPM only]`, `[20x+]`) and the per-modality binding warning. Constraints are informational, not enforced -- operators retain the ability to pick a metric outside its declared range when they have reason. See `claude-reports/archive/2026-05/2026-05-10_focus-metric-modality-and-streaming-af-roi-restore.md` for the design.

**Acquisition-sweep metric wiring (2026-07-16):** the acquisition (standard-sweep) autofocus resolves the YAML `score_metric` **name** to a profile function through a fixed map in the command server; that map was missing a `p98_p2` entry, so `autofocus_PPM.yml`'s `score_metric: p98_p2` for the 20x objective silently degraded to `laplacian_variance` (a gradient metric that reads flat on the bright PPM 20x background). The flat metric never bracketed focus, driving the edge-retry sweep into a multi-minute runaway (three progressively wider sweeps) that produced zero tiles and tripped the acquisition client's ~300 s no-progress watchdog -- surfacing as a multi-slide acquisition "hang." Fixed by adding a real `autofocus_profile_p98_p2` (P98-P2 percentile spread) and mapping `"p98_p2"` to it, plus a wall-clock cap on the sweep's edge-retry so a flat metric can no longer run away past the watchdog. The streaming/drift-check path already honored `p98_p2` by name; only the acquisition sweep was affected. See `claude-reports/archive/2026-07/2026-07-16_multislide-acquire-af-deadlock.md`.

**Channel reduction is uniform across modalities by default.** An objective can opt into the green channel instead; see [Channel reduction](#channel-reduction). Otherwise all metrics see a 2D grayscale array produced by an equal-weighted color mean across channels (alpha dropped). RGB BF (JAI 3-CCD BGRA) is averaged across B/G/R; mono BF (Hamamatsu) and fluorescence are pass-through. The earlier BT.601 luminance reduction over-weighted G and let cover-slip features in R win on PPM eosin (z=83 instead of z=92); the equal-mean form was confirmed on the standard-AF path and applied to streaming AF on 2026-05-04 (commit `4f35859`).

### Peak Validation

The focus curve must show:
- **Minimum score variation** -- At least 0.5% relative range (rejects flat/featureless regions)
- **Peak quality >= 0.5** -- Weighted combination of prominence (40%), ascending trend (20%), descending trend (20%), and symmetry (20%)
- **Peak prominence >= 0.15** -- The peak must stand out from the mean

If validation fails on both the primary and fallback metrics, autofocus reports failure and triggers the manual focus fallback.

**Unbracketed edge-peak refusal (2026-06-02):** When the edge-retry budget is exhausted (or stage Z limits leave no room) and the peak is *still* at the window edge with a one-sided, never-bracketed trend, the metric never found focus in any window searched -- committing that boundary Z is how a contrast-inverted / saturated metric walks the stage off the sample. Standard AF now refuses the unbracketed boundary peak: it falls back to `p98_p2` (which must itself bracket -- a fallback that is also an edge guess is rejected) and otherwise defers to manual focus, targeting the original hint Z rather than the unverified boundary. See `claude-reports/archive/2026-06/2026-06-02_autofocus-focus-runaway.md`.

**Starting far from focus (2026-10-17):** a run whose starting Z is wrong by more than half the search window used to stay wrong. On slide 4 of the 2026-10-04 batch the setup pass left a starting Z of -285.8 um while the tissue was at -330 to -394 um. About a third of the tiles were captured out of focus, and 6.9 of 20.7 hours went into failed searches. Four changes let a run recover:

- Every standard autofocus may widen its window (`edge_retries` in `autofocus_<scope>.yml`), not only the first one of an acquisition.
- When the primary metric reads flat, which is what a window far from focus looks like, the search follows a one-sided `p98_p2` trend from the same frames. A peak is still accepted only once a metric brackets it, so following a trend cannot commit an unverified edge. The log now says why a `p98_p2` peak was refused ("its peak is at the low-Z edge ... never bracketed") instead of "also invalid: Valid focus peak detected".
- A skipped autofocus falls back to the last focus accepted in this acquisition, not the request's starting Z, and its fallback Z is not recorded in the autofocus map, so neighboring tiles do not inherit it. In QuPath's tile measurements it reads `af_type` 3.
- The runaway guard on each annotation's final Z (25 um step cap) still holds a single large jump, but when two annotations in a row are rejected on the same side and agree with each other to within the cap, the second is adopted: the anchor was the stale value. A real runaway walks further each time, so it never agrees with its predecessor.

When tiles slow down while autofocus keeps being skipped, the progress sanity check now says the starting Z is the likely cause rather than suggesting a different strategy. See `claude-reports/2026-10-06_slide4-autofocus-stale-seed-z.md`.

### Saturation and autofocus

Saturation is the *root* cause behind the contrast-inverted focus curves the guards above defend against: when a channel clips at 255, in-focus highlights flatten (low gradient) while defocus spreads them back below clipping (higher gradient), so the focus metric inverts and ramps toward defocus. Autofocus cannot recover real focus from a clipped frame, so the system does two things (2026-06-07):

1. **AF auto-reduces its own exposure / illumination** (server-side, `_guard_af_saturation`). Once per run, at the first autofocus, it snaps a frame at the AF profile and -- if the brightest channel is saturated beyond the strategy's tolerance -- halves the AF exposure (or, for illumination-driven modalities, the illumination power) and re-snaps until it is under tolerance, then remembers that reduction for the rest of the run. This only touches the *autofocus* frames; the acquisition's own per-tile exposure is unchanged (your images are still exposed as you set them). If halving hits its floor while still saturated, AF proceeds but logs a clear warning.

2. **The end-of-run Saturation Summary warns you** when concerning saturation is high that it degrades autofocus and that the *sample* exposure/illumination should be lowered. The auto-reduction is a stopgap for focus quality, not a substitute for correct exposure.

**The tolerance is per-strategy** (a `saturation_threshold` fraction in each strategy's `validity_params` in `autofocus_<scope>.yml`, falling back to a code default): dense tissue / confluent fluorescence **0.10** (10%), sparse-signal (beads, FISH spots) and dark-field **0.03** -- a sparse field clips *all* of its real signal in only a few percent of pixels, so a tissue-style 10% gate would never fire even when every spot is blown out. `manual_only` opts out entirely. See `claude-reports/archive/2026-06/2026-06-02_autofocus-focus-runaway.md` (Follow-up).

---

## Sweep Autofocus

After the first tissue position uses standard AF, subsequent positions use a faster **sweep autofocus** to correct for small Z drift between tiles. Sweep Autofocus runs entirely server-side (via the `TESTADAF` socket command) with no per-frame client loop.

The server-side sweep:

- Sweeps a narrow Z range (configured via `sweep_range_um`, default 6-10um)
- Uses fewer steps (`sweep_n_steps`, default 6-10)
- **Boundary retry (3 attempts):** When the peak is at a sweep boundary (monotonic profile), the sweep extends up to 2 additional times in the peak direction, each shifting the window by one full range. Total coverage is 3x `sweep_range_um` (e.g., 30um for a 10um setting), clamped to stage Z limits. This prevents dead zones where autofocus cannot recover from a bad starting Z on tilted samples.
- Rejects flat profiles (score variation < 2% -- no retry, since retrying won't help)
- **Total-drift cap (2026-06-02):** A drift check corrects small thermal drift, not lost focus. The committed correction is capped at one search window (`max_total_drift_um`, default = `sweep_range_um`) from the starting Z. If the edge-retry would chase a boundary peak beyond the cap -- the signature of a contrast-inverted / saturated metric ramping toward an edge -- the sweep **holds at the starting Z** and leaves real focus loss to the standard AF / manual path. This is the containment net for the focus runaway analyzed in `claude-reports/archive/2026-06/2026-06-02_autofocus-focus-runaway.md` (PPM 40x walked Z=7 -> 34 -> 104 um). A contrast-inverted *symmetric* U-shape is also held (separate guard).
- Failed sweeps with flat profiles (no slope, no drift) are not recorded in the AF position map, preventing stale Z values from propagating to neighboring tiles via nearest-neighbor lookup

The sweep is designed for corrections of 1-5um per attempt, with the retry loop extending reach to ~15um (bounded by the total-drift cap above).

**Multi-slide slot-jump override (2026-07-20):** the streaming focus search (STRMAFZ) accepts a per-request `--max-attempts` cap on its edge-retry march (default 3). The multi-slide **slot-jump** autofocus passes **6** for this call only, because a fresh slide's focus depends on its mounting-media thickness and can sit well beyond one narrow sweep from the previous slide's Z; the extra narrow-step attempts let the march reach a far focus without widening the global `sweep_range_um`/`search_range_um` (which operators are warned against enlarging). Once focus is known on the slide (a later refinement point), the call passes 3 instead: that focus is microns away, and more steps only march away from it. This is a single-call override, not a config change; see [Autofocus on slot jump](PREFERENCES.md#autofocus-on-slot-jump) and `claude-reports/archive/2026-07/2026-07-20_multislide-alerts-af-saturation-estimate-session.md`.

**A sweep that finds no focus says so.** A drift check that holds at its starting Z, because the peak is past its cap, at the edge of the search, or too flat to trust, now reports failure with the reason instead of "Z shift 0.00". Z stays where it started and is not recorded as a focus measurement.

**Slide changes use the wide search, not a drift check.** When the method is Sweep, or no Live Viewer stream is open, the multi-slide slot-jump autofocus sends `TESTADAF --wide-search`, which runs the search an acquisition runs at its first tissue tile: `search_range_um`, widening toward the peak by `edge_retries`. On the LC-PolScope at 20x that is 30 um, then 60 um, about a minute when one retry is needed. Per-tile drift checks are unchanged and keep `sweep_range_um` and its cap. The search refuses a result unless the focus score varied by at least 5% across every sample, because on a blank field `p98_p2` noise reads as a trend and the retries would follow it tens of micrometers.

In the Live Viewer, when you select Sweep Autofocus, clicking the Autofocus button sends a `TESTADAF` command to the server and displays "Sweeping..." on the button while the server performs the scan. The focus range dropdown always defers to the `sweep_range_um` YAML setting for Sweep Autofocus (unlike Streaming AF, where explicit um values override the YAML).

**Speed note (2026-04-14):** The internal Z-wait path in `microscope_control/hardware/stage.py` now uses a tight `device_busy` poll instead of `wait_for_device`. On the Prior ProScan this cut the blocking round-trip for a 20 um move from ~240 ms to ~80 ms (~3x) with no behavioral change. Per-sweep savings are ~900 ms across a 6-step check, which adds up to ~11 minutes across a 750-sweep acquisition. Other stages see smaller but still positive gains.

---

## Autofocus (Live Viewer)

The [Live Viewer](tools/live-viewer.md) contains a single **Autofocus** button that runs either **Streaming** or **Sweep** autofocus depending on your selection in the Autofocus Configuration dialog (Extensions > QP Scope > Utilities > Image Quality > Autofocus Configuration). The choice is stored per QuPath installation, so each rig naturally tracks its own preferred method.

### Streaming Autofocus

Streaming autofocus uses continuous-Z scanning. Unlike the stepped Sweep Autofocus above, it does not stop and snap at each Z position. Instead it:

1. Drops the stage speed property (`MaxSpeed` on Prior, `Velocity` on ASI/Marzhauser, etc.) to a slow value
2. Starts the camera in continuous sequence acquisition
3. Fires a **non-blocking** Z move across the scan range
4. Pops every frame from the circular buffer as it arrives, recording `(t_ms, z_at_pop, metric)` per frame
5. Parabolic-fits the (z, metric) curve
6. Commits the peak Z with a blocking move
7. Restores the stage speed property

On PPM at the production 0.73 ms exposure, a 6 um Streaming scan completes in ~1 second and delivers ~25-30 usable (z, metric) samples -- far denser than the stepped Sweep could produce in the same time.

**Where a sample's Z comes from (2026-08-26).** `z_at_pop` is read from the parallel Z-poll trace -- a background thread sampling `core.get_position()` throughout the scan -- and not from `wall_ms * slow_speed_um_per_s`. The velocity model extrapolates from a hand-calibrated constant and cannot represent the stage's acceleration and deceleration ramps, so its error accumulates with distance traveled. Measured on PPM 20x over a 267 um approach traverse: configured 11.5 um/s against a real ~11.96 um/s in the constant-velocity phase, which by the sample plane had become an 8.6 um labeling error (operator focus -237.0; peak at measured Z -236.65 versus modeled Z -228.08).

This matters far more for approach-from-safe-Z than for a routine sweep. The same mis-calibration over a 20-40 um sweep is sub-micron and invisible, which is why it went unnoticed; the approach traverses ten times further from a retracted start. Note that the endpoint-average velocity check in the logs cannot detect it -- the stage still arrives at `z_end`, so displacement over total time lands back on the configured value while the mid-scan labeling is wrong throughout. Each scan now logs the model-versus-measurement drift (warning past 2 um) and the achieved sampling density in um/sample.

### Feasibility envelope

Streaming autofocus runs only when the server confirms three pre-flight gates. If any fails, the Autofocus button triggers the failure dialog and explains why:

| Gate | What it checks | Typical failure |
|---|---|---|
| Stage speed property | `MaxSpeed`, `Velocity`, `Speed`, or `MaxVelocity` exists and is writable on the focus device | Piezo stages without a velocity knob; demo adapters |
| **Motion blur budget** | `expected_blur = min_velocity * exposure_ms` must be within 25% of DOF (~0.5 um default) | Long exposures on slow stages -- e.g., above ~43 ms on Prior at MaxSpeed=1 |
| Saturation | Saturated-pixel fraction below the per-modality threshold (brightfield 50%, PPM 50%, fluorescence/widefield 2%, laser-scanning/SHG 1%) | Camera overexposed -- focus metric would not discriminate |

If streaming fails on any gate, the failure dialog appears with the diagnostic reason. If you encounter these gates frequently (e.g., your stage is slow or your exposures are long), switch to **Sweep Autofocus** in the Autofocus Configuration dialog -- Sweep uses blocking step-and-snap moves and has no blur constraint or stage-speed requirement.

If no peak is found but a focus slope is detected (monotonic profile after edge retries), the stage is left at the best Z found rather than returning to the starting position.

**What you see during an edge retry (the "pop out of focus").** When the metric peaks at a window edge, the true focus is outside the scanned range, so the retry shifts the whole search window one full range in the inferred direction (no overlap with the previous window) and scans there. In the Live Viewer you watch the stage physically travel away from your current focus and the image go badly out of focus mid-scan, then snap back sharp when a peak is found (or bracketed between two windows). That transient excursion is normal -- it is the scan exploring Z it has not seen yet. It should **end sharp**; if the image instead *settles* out of focus, that is a genuine miss (a large XY move can put focus well outside the configured window -- widen the range or use Sweep Autofocus for far-from-focus recovery, per below). This is also why the excursion is larger the wider your `sweep_range_um` and the farther focus has drifted.

### When it helps

- **Tilted samples** where the current sweep window is marginal but a wider range would be prohibitively slow stepped
- **Short exposures** (<=20 ms at 20X-ish blur budget on a Prior): blur is negligible and sample density is high
- **Testing / iteration on focus workflows** -- the Live Viewer button lets you A/B against Sweep Autofocus on real tissue

### When to stick with Sweep Autofocus

- **Long-exposure modalities** (dark fluorescence, low-angle PPM): Autofocus's blur budget is dominated by exposure, and above the per-stage ceiling it will refuse
- **Slow/fast-readout cameras where `snap_image` is competitive with streaming**: Autofocus's advantage disappears (and Sweep is already 3-4x faster thanks to the busy-poll wait)
- **First-AF-from-scratch situations**: Streaming Autofocus is designed for drift correction, not as a full search. Use a wider range (select from the Live Viewer dropdown) or Sweep Autofocus for recovery from far-from-focus starting positions.

### Configuration

Both Streaming and Sweep autofocus read `sweep_range_um` from `autofocus_<scope>.yml` per objective. There is no separate range field -- both methods share the same range knob. Change it in the [Autofocus Configuration Editor](tools/autofocus-editor.md) and both paths use the new value.

Select your preferred method (Streaming or Sweep) via the radio buttons in the Autofocus Configuration dialog (Extensions > QP Scope > Utilities > Image Quality > Autofocus Configuration). The choice is stored per QuPath installation. Each rig typically has one preferred method:
- **Streaming** on rigs with stages capable of slow continuous motion (e.g., PPM)
- **Sweep** on rigs with stages that cannot move slowly (e.g., OWS3), or for long-exposure modalities where Streaming's blur budget is restrictive

**Live Viewer dropdown behavior:** The focus range dropdown ("Config" or explicit um values) affects Streaming AF only. Streaming AF honors explicit dropdown overrides to let you widen the scan window on-the-fly. Sweep Autofocus always reads `sweep_range_um` from the YAML and ignores dropdown overrides.

**YAML setting (server-side):** `stage.streaming_af.enabled: false` in `config_<scope>.yml` is a separate, server-side guard, independent of the dialog radio. When false, the server refuses streaming-AF requests outright. The dialog radio controls which method the *client* Live Viewer button sends; the YAML flag controls what the *server* does with a streaming request. On a rig where streaming AF genuinely cannot work (e.g. OWS3, whose stage cannot do slow continuous motion), keep the YAML flag false *and* set the dialog radio to Sweep.

### How the server picks an objective

The Live Viewer button does not currently pass an objective identifier, so the server resolves it in a 3-tier lookup:

1. Client-provided `--objective` (not used from the Live Viewer yet; used by TESTAF-style commands)
2. **Pixel-size auto-match**: query `core.get_pixel_size_um()` and find the objective in `config.hardware.objectives` whose `pixel_size_xy_um[*]` is within 0.01 um
3. First entry in `autofocus_<scope>.yml` with a warning

If your rig's MM pixel size is not wired up, the Autofocus Editor still lets you configure the per-objective values, but Autofocus will fall back to the yaml's first entry.

### Characterization

The feasibility envelope for a new rig can be measured with the **PROBEZ** diagnostic probe. See [developer/PROBEZ.md](developer/PROBEZ.md) for the detailed guide. PROBEZ is also the right first diagnostic if Autofocus is returning UNAVAILABLE unexpectedly on a working rig -- its Step 0 property snapshot and Step 5 metric-stability sweeps show exactly which gate is failing and why.

---

## Z-Focus Tilt Prediction

Across a multi-annotation acquisition, QPSC builds a **tilt model** that predicts the focal plane across the slide. After each completed annotation, the final Z position and stage coordinates are added to a least-squares plane fit: `z = ax + by + c`.

### Guardrails

The model is conservative -- it only makes predictions when confident:

| Check | Threshold | Purpose |
|-------|-----------|---------|
| Minimum data points | 6 (standard) or 4 (jumps >1mm) | Enough redundancy that one bad AF doesn't corrupt the fit |
| Residual error | < 5 um RMS | Rejects the model if data doesn't fit a plane (warped sample or bad data) |
| Deviation check | < 20 um from last known Z | Catches wild extrapolation |

When any check fails, the system falls back to the **last known good Z** from the previous annotation.

### When It Helps

The tilt model is most valuable when proximity ordering must eventually jump back across the slide (e.g., after working along one edge, the closest remaining annotation is far away). Without the model, the Z hint would come from the distant last annotation. With the model, Z is predicted from the global tilt, which is much more accurate for the target position.

---

## Focus Surface Measurement (Experimental)

A **focus surface** is a tilted plane (or, when the points show curvature clearly, a gently curved surface) fitted to focus measurements, capturing how the focal plane varies across a slide. Once measured on a slide, it persists in the alignment record and is reused on subsequent acquisitions to provide spatially-aware Z-focus hints.

### Why It Helps

Measured across ten regions, a single tilted plane describes focus to 0.3–1.1 µm RMS across a whole annotation while the focal plane itself travels 4–150 µm. The wide standard autofocus at the first tile of a region starts from a scalar hint (last acquisition Z, or the tilt model), and measured against that plane it lands more than 5 µm out **25% of the time** and more than 15 µm out 21% of the time, worst case 73 µm — and its answer then seeds every tile around it. A position-aware hint centers the search near the actual focal plane at that position instead, which is the difference between a wide search that starts inside the sample's focus range and one that does not.

Note what this does **not** claim: nobody has yet measured how much it improves first-tile autofocus success on this rig. The 25% figure says how often the wide search is wrong today; whether a better starting hint fixes that is the point of the hardware check in `claude-reports/MANUAL_TEST_QUEUE.md`.

### When It's Measured

A focus surface is fitted and saved once a slide has **three or more** measured focus points. Multi-tile refinement records one per reference tile it visits. Before an unattended acquire, the alignment check adds the point where it focused and matched the camera to the macro image (a confirmed match only). So a two-point refinement plus the alignment check makes a plane. A plane has three parameters, so two points cannot define one. Points are kept on the slide's alignment record until then, and a new refinement starts them afresh (it is a new placement). Single-tile refinement adds no point; it saves only the scalar focal-plane height it always did.

Why the check's point counts: on 2026-11-10 (PPM, a slide tilted about 7.5 um/mm) refinement measured two points and the check a third, 21 mm from the region's first autofocus tile. Only the check's Z (139.4 um) was used as the hint there, about 70 um below focus. The plane through the three points predicts that tile at 210 um, and the region's clear autofocus peaks to within 4 um. Each point is the stage Z at the moment that reference tile was captured -- the focus the operator (or SIFT) confirmed by eye in the capture pane, whether autofocus found it or the operator focused by hand. A point whose autofocus failed is not left out, and nothing is recorded at the moment the scan returns.

Measuring is unconditional and costs nothing: the record is additive and the next refinement replaces it. **Using** it is opt-in -- see [Enabling](#enabling-focus-surface-optimization).

### How It's Used

On subsequent acquisitions of the same slide (with the same objective):

1. **On first annotation of a run:** The surface predicts Z for each region's first autofocus, replacing the generic scalar hint with a position-specific one. The wide initial search still runs, but from the right starting height.
2. **Inherited hint chain:** If no focus surface is available, the tilt model takes over (after 6+ annotations). Both sources describe position-dependent focus, but the surface draws from a previous session's direct measurement while the tilt model is built fresh from this run's AF results.
3. **Region to region:** After each region, the server fits a surface through that region's own autofocus results and writes `focus_surface.json` beside its tiles. When that surface is licensed and has at least as many points as the one the slide already has, QPSC keeps it as the slide's surface, so the next region on the slide (and a later run on the same mount) starts from hundreds of measurements rather than the two or three taken at alignment. Using it still follows the **"Focus surface"** preference below.

4. **Clearer peaks win:** within a run, the server's surface remembers the peak prominence of each standard autofocus it rests on (drift sweeps and manual focus carry none). When two results at different places both disagree with the surface, both have a clearer peak than any of its points, and both say it is off by about the same amount (within the gate), the surface is rebuilt from those two (server log `FOCUS SURFACE RESET: two autofocus results found clearer peaks`). One such result alone is still judged against the surface. Needs a `microscope_control` that reports `last_autofocus_validation`; without it no point has a prominence and this rule never fires.

The slide surface is only ever used to **approach** a region at roughly the right height; it never overrules a measurement. A measurement from an autofocus search is authoritative; the surface is an initial guess.

### Caveats

- **Objective-specific, and the other way round from what you might expect:** the *tilt* is geometry -- it is the slide sitting at an angle, and it is the same angle whichever objective looks at it. What does not carry is the *absolute height*, which shifts by the parfocal offset between the two objectives, and that offset has never been measured on this rig. So a surface measured at 20x is refused for a 10x scan: its tilt would have been fine, but its height would be wrong by exactly the amount nobody knows. The refusal happens in QPSC, before the acquisition command is built -- the server never sees the surface.
- **Three points cannot check themselves:** three points determine a plane exactly, so the residual is zero whatever those points were. The record stores no residual at all in that case rather than a reassuring `0.00`, and the log says the surface is exactly determined. It is a reasonable thing to approach a slide with and not evidence that the plane is right -- which is a second, independent reason to add a fourth refinement point, alongside the rotation/scale advisory.
- **Session-scoped holder tilt** (experimental): When a slide yields fewer than 3 points, it can inherit the focus tilt from other slides in the same holder loading if they agree. This hypothesis rests on thin evidence (two slides) and is off by default. See [Preferences: Inherit focus tilt within a holder](PREFERENCES.md#inherit-focus-tilt-within-a-holder-experimental).

### Enabling Focus Surface Optimization

Measurement needs no preference: once a slide has three or more focus points (see [When It's Measured](#when-its-measured)), its surface is always saved. Nothing reads it while **"Focus surface"** is `off`, which is the default, so an update is inert even on a slide that has already accumulated a record.

Set **"Focus surface"** to `observe` or `enforce` to use it ([Preferences: Focus surface](PREFERENCES.md#focus-surface-experimental)). The same preference governs the in-acquisition surface the server fits from this run's own autofocus results, because they are two uses of one idea and splitting them into two switches would invite turning on half of it.

To measure the surface up front rather than inheriting it from a previous refinement, set **"Focus survey points"** ([Preferences](PREFERENCES.md#focus-survey-points-experimental)).

Start with `observe`. It changes nothing and reports what enforcing would have done.

---

## Focus Approach Validation

**Menu: Extensions > QP Scope > Image Quality > Focus Approach Validation...**

Measures how the focus metric behaves while approaching the sample from the retracted safe Z,
for one modality and objective. Run it before relying on unattended focus; the multi-slide
assignment dialog reports when a combination has not been characterised.

**Why two scans.** Approaching from outside, the objective may cross a coverslip or slide/air
interface that produces a genuine contrast peak *before* the tissue -- at high magnification the
coverslip is the first thing it meets. Rather than guess with a threshold, the tool runs the same
scan twice: once with the camera over tissue, once over bare slide. **A peak present in both
cannot be tissue**, because there was no tissue in the second scan. That makes the coverslip
question a measurement.

**Use the highest-magnification objective** you scan with for this kind of work. It has the
shortest working distance, so a safe Z clear for it is clear for everything else, and the
narrowest focus peak, so a profile that is clean there is cleaner at lower magnification.
Validating the worst case licenses the rest.

**Procedure:**

1. Set exposure and illumination to what you actually acquire with.
2. Move the stage in XY over **tissue** and focus by hand **using Live Mode** -- judge focus from
   the live camera image, not the eyepiece. The two are not necessarily parfocal, and every
   measurement here is made on camera frames; this Z is the reference the measured peak is checked
   against within 5 um, so an eyepiece focus can fail a microscope that is working perfectly.
   If the Live Viewer is not already streaming, QPSC opens it automatically so you can see the
   live image while focusing. Confirm.
3. A confirmation dialog appears with:
   - **Objective picker** (dropdown) -- Confirm which objective is actually mounted. The result
     record is **keyed on the objective**, so a wrong selection licenses the wrong objective and
     leaves the mounted one unlicensed. The picker defaults to the pixel-size match (if available)
     or the session state, but you should verify it visually.
   - The focused Z, the declared safe Z, the movement distance, and the direction (POSITIVE or
     NEGATIVE). **Verify that this direction moves the objective AWAY from the sample.** If
     uncertain, cancel and verify manually in the Live Viewer first.
   
   **Mechanical direction check:** If your microscope YAML declares `stage.focus.retract_sign`,
   the workflow performs an additional check: it refuses to move if the safe Z is on the wrong
   side of focus (i.e., would drive the objective toward the sample). This check happens before
   you confirm, and the error message tells you to fix the safe Z value in the YAML. If the
   direction is undeclared in the YAML, this check is skipped and the human confirmation
   remains the only guard.
   
   - **Save images** (checkbox) -- By default, QPSC saves the focus-metric measurements (samples.csv)
     and the analysis verdict, but not the individual camera frames from the scan. Each scan
     captures several hundred frames (roughly 750 MB per scan, 1.5 GB for both tissue and blank
     scans), so saving frames is opt-in. Turn this on only if you need to visually inspect the raw
     frames afterward to understand why the curve looks the way it does. The verdict comes entirely
     from the CSV measurements regardless of whether images are saved.

     Each scan writes a folder under `<microscope config dir>/autofocus_tests/`, named
     `streaming_af_<timestamp>_tissue` or `streaming_af_<timestamp>_blank` so the two halves of
     a validation run can be told apart afterwards. Inside are `samples.csv` (the focus-metric
     trace), `z_poll.csv` (the raw stage-position poll), and `manifest.json`.
   
   Click "Proceed" or "Direction is correct" to continue after confirming the objective,
   the retraction direction, and the save-images option.
4. The stage retracts to the safe Z and scans in, continuing ~30 um past your focus so the far
   side of the peak is captured. A window stays up for the whole traverse with a vertical
   focus-metric plot and a red **CANCEL** button, which aborts the scan and returns the stage to
   the safe Z. The window stays on top but does not block QuPath, so the log and the Live Viewer
   can be read during the scan. Do not move the stage from the Live Viewer while it runs.
   
   **The plot:**
   - **Vertical orientation** -- The plot fills from top to bottom as the stage moves toward the
     sample, matching the direction of the traverse. Top is the safe Z (retracted), bottom is the
     far end (toward the sample).
   - **Live trace** (yellow) -- During the scan, the plot shows per-frame focus metrics from the
     Live Viewer (`brenner_gradient`), accumulating as frames arrive. This is only a client-side
     approximation and may not be the metric the server uses. The label reads "live preview only --
     [metric], not the validated metric" to remind you that this curve is monitoring only, not the
     measurement the server will record.
   - **Server profile** (cyan, replaces live) -- When the scan returns, the server's actual
     measurements replace the live trace. The label shows "measured profile -- [metric] ([sample count])"
     to distinguish it from the live preview and indicate the number of Z positions sampled.
   - **Reference lines:**
     - **Green dashed line** -- Your hand-focused Z (the sample focus). The measured peak should
       land within ~5 um of this line.
     - **Gray crosshair** -- The stage's current Z position during the scan, so you can watch
       progress.
   - **After scan completion** -- The window stays open on the finished plot with a **Continue**
     button (replacing the CANCEL button) so you can review the curve and check that the peak is
     where you expected. When ready, click **Continue** to proceed to the next scan.
   
   **Watch the stage during this.** One limit worth knowing: the initial retraction is a plain stage
   move, so canceling during it stops the scan that follows but does not interrupt the move
   already in flight. After a successful scan the stage returns to the Z **you** focused at, not
   the peak the scan measured (those can differ -- the gap between them is one of the things being
   checked). It is a position the stage was at moments earlier, so re-running the validation needs
   no re-focusing. A canceled or failed scan returns to the safe Z instead.
5. Move in XY to a **bare** part of the same slide, changing nothing else; confirm.
6. The identical scan runs there, with the same cancellable window. The direction confirmation
   in step 3 is asked only once -- the retraction is unchanged for the second scan.

**What it records** (per microscope / modality / objective):

| | |
|---|---|
| Usable | the strongest focus peak sits within ~5 um of the sample plane (the Z you manually focused at), distinguishable from any surface peak |
| Requires tissue gate | surfaces sit *before* focus, so the approach must stop only where tissue is detected |
| Focus metric | the metric the server used to measure the profile (e.g., `tenengrad`, `p98_p2`). The verdict is only valid for this metric; changing `score_metric` for this objective invalidates the record |
| Approach distance | safe Z to focus, which sets the expected scan duration |
| Peak width (FWHM) | bounds how fast the approach may scan without stepping over focus |
| Exposure / illumination | the conditions the profile was measured under |

**Peak positioning requirement.** The strongest peak must sit within ~5 um of the sample plane
you focused on by hand. If it lands elsewhere the validation **fails** — it does *not* simply
recommend the tissue gate, because a peak in the wrong place is a different problem from a
surface peak before focus, and the gate does not fix it.

Failing is the useful outcome: a failed record disables approach mode, so autofocus falls back
to the standard walk. Passing it would be worse than not validating at all, because
`approachDistanceUm` is measured *to the strongest peak* — so a peak 207 um short of the sample
also writes a travel bound 207 um short, and the licensed approach then scans a range that never
reaches the sample. That is exactly what happened on 2026-08-28, when a PASSED record put focus
200 um short.

**The tissue gate is yours to set, not just the measurement's.** The validation result dialog
carries a **"Require a tissue gate on every approach"** checkbox, pre-ticked to what the two
scans measured **or whatever you had it set to on your last validation run for this
(microscope, modality, objective) combination** — whichever is more restrictive. The measurement
is a recommendation: it is taken on one slide at one XY, so "no surface peak here" is not
"no surface peak on every slide this objective will see" — and getting it wrong is quiet and
expensive, because the approach commits the first peak it meets and logs that as a success.

When the checkbox differs from the measurement (the measurement says not required but you had it on
before), the checkbox text adds a note: **"(kept on from your last run)"** to explain why the
pre-filled setting does not match the measurement.

**When to turn it on:** whenever focus lands short of the sample, or you simply want the
safer behavior. With the gate on, the approach snaps at each candidate peak and stops only
where tissue is actually detected, so a coverslip or slide surface is rejected and it carries
on inward. Cost is one extra snap per rejected peak.

**When to turn it off:** only if a sparse sample makes the gate reject the *real* peak. That
failure looks different — autofocus fails outright (`metric_flat`, stage retracted to the safe
Z) rather than landing in the wrong place. If you hit it, prefer lowering
`tissue_area_threshold` for that modality binding over disabling the gate; the LC-PolScope
binding already does exactly that, to 0.1, because the default 20% floor rejects valid fields.

The value is stored per `(microscope, modality, objective)` in `focus_approach_validation.json`,
alongside the microscope config — not in a QuPath preference and not in `autofocus_<scope>.yml`.

**Exposure and illumination matter.** The focus metric is an intensity spread, so both rescale
it, and a large enough increase saturates the sensor and flattens the very peak the record
claims exists. The peak's *position* should not move, so a change is a prompt to re-measure
rather than proof the record is wrong -- but a profile taken at a tenth of the current exposure
is not evidence about the current one. QPSC treats a change of more than 2x in either as stale
and asks you to re-run.

### How Validation Enables Approach-from-Safe-Z Autofocus

When a Focus Approach Validation run completes successfully for a modality/objective combination,
QPSC uses its measurements to enable a safer autofocus strategy called **approach-from-safe-Z**.
Instead of the standard edge-retry walk that starts from wherever the stage was left and
guesses whether moving further is correct, the approach-from-safe-Z strategy:

1. Retracts to the measured safe Z (the operator-verified retraction point)
2. Scans toward the sample in one bounded motion (bounded by the measured approach distance plus headroom)
3. Returns to safe Z if focus is not found

The validation captures **both the safe Z and the actual focus Z** from your measurements. The approach
bound is computed as a *signed* value: the sign is determined by the difference (focus Z - safe Z), so
it encodes which direction to scan. This is critical: an unsigned bound would send the scan the wrong way
on a rig where retraction is the positive Z direction, finding nothing instead of focus.

**This is the more dangerous option, not the safer one.** The edge-retry walk creeps in 30 um
steps near the last focus; the approach deliberately traverses the whole distance toward the
sample, on a bound extrapolated from a single slide, starting from a position entered by hand. It
trades "the algorithm overshoots by 30 um" for "the safe Z was wrong and the objective hit the
slide".

What it buys is control and auditability: bounded, one-directional travel that can be checked
after the fact. That only pays off with the preparation -- a physically verified safe Z for the
insert in use, a passing validation run, and attention during the first few runs. Accuracy relative
to the walk is untested on hardware so far.

Note that the two direction safeguards guard different moments and are not interchangeable. The
**confirmation dialog** guards the very first move -- the blind retraction to a hand-entered safe Z,
before anything has been measured. The **signed bound** is derived from the measurements taken
afterward, and only governs which way the server scans on later runs. A correct signed bound cannot
rescue a wrong-side safe Z, because the crash would already have happened during that first move.

**When it applies:** Slot-jump autofocus during multi-slide batch acquisition. This is the
autofocus that runs when moving between slides in a carrier, where the focus position can vary
significantly and a far-from-focus starting Z is common.

**When it falls back:** If no validation record exists, if the record is stale (safe Z or
imaging conditions have changed significantly), if the validation found a problem, or if a focus
already measured on this carrier in this run implies a safe-Z-to-focus distance that differs from
the record's by more than 250 um (the record was measured on other glass, in another holder or
another Z frame), QPSC logs a warning and falls back to the standard scan, which starts from the
focus just measured. The workflow still runs and acquires images, but using the slower edge-retry
strategy.

The approach is also refused when the stage is on the far side of safe Z from the validated approach
(for example, the stage is at +258 while the validation says the sample lies toward -693 from safe Z 0).
Retracting to safe Z would then move toward the sample, so the standard scan runs instead. The log names
the stage Z and the safe Z, and asks you to re-run Focus Approach Validation. This usually means the Z
frame or the mounting has changed since the validation (a stage re-zero, or another insert).

**Validation is advisory, not a gate.** Multi-slide acquisition will proceed whether or not
validation exists. The multi-slide assignment dialog shows the validation status so you can
choose to re-run it if needed; nothing is blocked.

---

## Finding tissue before focusing (multi-slide first landmark)

A focus scan needs something to focus on. In a multi-slide batch, the FIRST measured point
of each slide is predicted by the **raw base transform**, and that prediction is off by a
median of **613 um** (worst case **1507 um**, measured over 8 slides on 2026-08-24) —
frequently far enough to leave the camera over blank glass. Scanning there commits to
coverslip contrast or exhausts the attempt budget, and the alignment that follows is done
against an out-of-focus view.

"First point" means whichever of these the slide's alignment route reaches first — they are
alternatives, not a sequence:

| Route | First point |
|---|---|
| Green box + scanner preset (what a batch normally does) | Multi-tile refinement **point 1**, or single-tile refinement's one point |
| 3-point manual landmarks (fallback when no scanner preset is usable) | Landmark **1** |

Before focusing at that landmark, QPSC asks the microscope to look for tissue
(`FINDTISS`): snap where it is, check the frame with the **same tissue/background gate the
acquisition path uses** — resolved through the same modality binding, so a modality that
widens its tissue band or lowers its area floor in `autofocus_<scope>.yml` gets those
values here too — and if it is background, step one field-of-view diagonal outward
and check again — fanning around a direction hint that points toward the center of the
tile grid, since that is where the tissue is. Two rings of eight bearings are swept by
default -- seventeen positions, reaching roughly 890 um at 20x.

The hint decides the **order** bearings are tried in, never which ones. A good hint means
the search returns on its first or second position; a bad one costs attempts rather than
the slide. That matters because the hint is measured in the transform's own frame, and the
transform is off by the very offset being defeated -- so when the predicted point sits near
the tile-grid center (common: the tile picker favors interior tiles) the hint's direction
is dominated by that error and can point anywhere.

The step is deliberately coarse and leaves gaps between fields. That is the right trade
here — the search is looking for a tissue mass many fields across, not for one particular
field, and covering every micrometre would cost far more stage moves for no benefit.

**Every measured point searches for tissue.** The earlier version restricted this to the first
point, reasoning that later points — predicted by an estimate already corrected by the
first — land within **26 um** and that searching again would only cost time. That
conflated two different ideas: the 26 um figure describes WHERE a point lands, but the
search is about whether there IS tissue WHERE IT LANDED. On sparse samples like FNA
slides, a point can land exactly on its target tile and still find a field that is mostly
background, leaving the focus scan with nothing to work with and SIFT matching against
blur.

The cost argument was also overestimated. The search's first offset is always (0, 0) —
the point's own location — so when the field already has tissue the search returns on
its first attempt having taken a single frame. It only actually searches (tries other
offsets) when the field is poor, which is precisely when the search is worth running.

**It only has to find tissue, not the right tile — and it gives the stage back.** What the
search produces is a Z value, not a position. Once focus is measured, QPSC drives back to
the predicted position and keeps the focus; the sample plane is flat to a couple of
micrometres over the ring or two the search covers, the same assumption per-tile AF seeding
already makes.

That return is not optional. SIFT matches the camera against a WSI region extracted around
the **tile**, expanded by the SIFT search margin (*Alignment* preferences, 160 um by
default). A camera left sitting several hundred micrometres away has no overlap with that
region at all — so a search that kept the stage would trade a focus scan over glass for an
alignment that cannot match, which is the worse failure of the two.

**What it does not do:** it never changes Z, exposure, or any camera setting. The modality
has just been put into its alignment reference state (for PPM, the calibrated uncrossed
angle and exposure) and SIFT is about to match against that state, so a brightness-chasing
loop here would silently change what the next step depends on. This is a deliberate
difference from the acquisition path's first-tile search, which does adjust exposure.

**When nothing is found:** the stage is returned to the predicted position and focusing
runs anyway. The search is an optimization on a step that already worked without it, so a
failed search does **not** hand the slide back or stop an automatic batch — on a small or
sparse section the pattern can miss while autofocus and SIFT both succeed, and halting
there would make the feature that exists to keep an unattended run moving the thing that
stops it. The steps that can actually tell — autofocus, and the SIFT confidence gate —
hand the slide back themselves if they fail.

> **Not yet verified on a microscope.** The search geometry is unit-tested on both sides;
> the behavior on real tissue is not.

**If the command server is too old to know `FINDTISS`,** the client detects the missing
reply, stops asking for the rest of the session, reconnects its primary socket, and focuses
from the predicted position — the behavior that predates the search. The reconnect is not
cosmetic: an old server consumes the command's text payload as if each eight bytes were
another command, which would otherwise shift every later command on that connection. Update
the command server alongside the extension.

---

## Safe-Z Clearance Monitoring

During multi-slide batch acquisitions, QPSC continuously monitors the focus positions achieved by autofocus and compares them against the declared safe (retracted) Z for the insert and modality in use. At the end of the run, if the clearance has shrunk or the focus positions straddle the retraction point, a warning notification is shown.

**Why this matters:** The safe Z is measured once during setup, but the thing it must clear moves. Slide thickness, re-seated inserts, and different coverslips shift the sample plane, and that drift is invisible to autofocus — focus still succeeds right up to the run where retracting drives the objective into the sample.

**Two levels of warning:**

1. **"Focus positions on BOTH sides of safe Z"** — the most serious case. Focus measurements this run sat both above and below the retraction point, meaning retracting to it is not a retraction for at least some samples and risks collision. Re-measure the safe Z for this insert/modality immediately before running another unattended batch.

2. **"Focus within 50 um of safe Z"** — the clearance has shrunk below the recommended margin. Still on the correct side, but far enough to warrant re-measurement. Useful as an early warning before the drift crosses over.

**What to do:**

- Retract the stage until the objective is clearly clear of the sample for the insert that
  triggered the warning, and read the Z off the Live Viewer
- Update `stage.inserts.configurations.<insert>.safe_z_um` (or
  `...safe_z_um_by_modality.<modality>`) in the microscope YAML, keeping the value inside
  `stage.limits.z_um`
- Reload the config (Stage Map's **Reload** button, or restart QuPath)

The clearance check is a warning at the end of a run. The hard stop on the sample side is the
insert's **Z limit** (`stage.inserts.configurations.<insert>.z_limit_um`, captured from
**Stage Map > Calibrate...**): no streaming autofocus scan, no acquisition and no Z move from QPSC
goes past it while that insert is selected. See [Stage Map](tools/stage-map.md) for how to capture it.

The check watches whatever focus positions a run produces, from both slot-jump autofocus and
manual Live Viewer autofocus. It covers **multi-slide batches and single Existing Image runs**;
a multi-slide batch reports once across all its slides rather than once per slot. It does
nothing when no autofocus runs, or when no safe Z is configured for the insert and modality in
use.

---

## Manual Focus Fallback

When autofocus fails (both primary and fallback metrics), the system can request manual intervention:

- A dialog appears in QuPath asking the user to manually adjust focus
- Options: **Retry** (re-runs AF at current position), **Use Current** (accept whatever Z is set), **Cancel** (abort acquisition)
- The dialog now includes a **diagnostic hint** explaining why AF failed and suggesting how to fix it. Common failures include:
  - **Sparse vs. dense strategy mismatch** -- e.g., pollen with a tissue-texture strategy (switch to `sparse_signal`)
  - **Z starting position far from focus** -- widen the search range or move closer manually and retry
  - **Exposure issues** -- saturation (reduce exposure) or too-long exposure for streaming AF (use Sweep Autofocus)
  - **Narrow search range** -- increase `sweep_range_um` for this objective
- The hint also points you to where to change the AF strategy: the acquisition wizard's Advanced panel (one-time override) or Settings > Autofocus Configuration > Modality Bindings (persistent)
- While the server waits, the Live Viewer's stage controls (Z and XY) are unlocked, so you can move to tissue to find focus by hand. The server returns the stage to the tile afterwards and finds Z for it. Other acquisition states keep the controls locked.
- The server sends keepalive pings every 30 seconds while waiting

This can be disabled with the **"No Manual Autofocus"** preference (Extensions > QP Scope > Preferences), in which case failures automatically use the current Z position.

## Disable All Autofocus

The **"Disable All Autofocus"** preference (Extensions > QP Scope > Preferences > "Disable All Autofocus (Danger)") suppresses *every* AF call for an acquisition, not just manual fallback. When ticked, the Java side emits `--af-disabled` on the wire (in place of the `--af-tiles`/`--af-steps`/`--af-range` triplet). The server's `_configure_autofocus` short-circuits on this flag: no autofocus YAML load required, no AF positions scheduled, no pre-acquisition AF, no per-tile sweep autofocus, no manual-focus prompts. Use only when Z drift over the acquisition window is known to be small or you're staging a hint-Z manually. Server log shows a single `Autofocus DISABLED for this acquisition` line at workflow start. The acquisition progress dialogs then show "Off: Disable All Autofocus is on in Preferences, so no focus searches run in this acquisition." and draw no focus curve.

A Z-stack also runs without autofocus when **Autofocus off for Z-stacks** is checked under Z-Stack Options in the acquisition dialog (on by default), even with this preference off. The stack is then centered on the Z set in the dialog. Clear that box to autofocus a Z-stack as configured. A time-lapse likewise runs without autofocus when **Autofocus off for time-lapse** is checked under Time-Lapse Options (on by default), so every timepoint is taken at the same Z.

## Canceling during autofocus

A cancel during an acquisition's autofocus (the pre-acquisition search, a focus survey point, a per-tile standard search or a drift sweep) does not wait for the search to finish. The server checks for the cancel between Z steps, moves Z back to where the search started and ends the acquisition as canceled.

If the server restarts or the connection drops in the middle of a search, the search's end never arrives. The Live Viewer and the progress dialogs then show that search as "interrupted" instead of still running; if the search was in fact still running on the same server, it is shown again from its start once the connection is back.

## Last-Tile AF Skip

When a tile scheduled for AF lands at the end of the position list (e.g. spatial-coverage AF picks `[0, 11]` for a 12-tile acquisition), the corrected Z would never be applied to a subsequent tile. The server skips AF in that case automatically, saving ~3-5s per acquisition. Server log shows `Skipping AF at final position N/N (no downstream tiles to use the result)`.

---

## Why a slide change sometimes uses the slow scan

Approach-from-safe-Z (one retract, one traverse toward the sample) is **licensed per scope / modality / objective by a Focus Approach Validation run**, not enabled by a setting. When no license applies, slot-jump autofocus falls back to the standard edge-retry scan, which starts at the current Z and widens and shifts its window -- the "jump toward the sample, then back off through Z it has already covered" pattern.

The license lapses when:

- **No validation exists** for that scope / modality / objective. *(Appears in status line.)*
- **The validation failed** when it was measured (no usable peak, or the peak was on glass). *(Appears in status line.)*
- **The safe Z of the currently-selected insert has changed by more than 1 um since the validation was measured.** The record itself is stored per scope / modality / objective, not per insert -- what makes it insert-specific is that the safe Z it is checked against is resolved through the insert selected in the Stage Map, so switching inserts invalidates it whenever they clear different distances. One stored record therefore cannot cover two inserts: re-validating for one overwrites the other. Re-measuring the safe Z -- which is exactly what happens after discovering it was on the wrong side -- also invalidates the validation for that insert. Re-run Focus Approach Validation afterward with the insert mounted and selected. *(Appears in status line.)*
- **A focus measured on this carrier in this run disagrees with the record.** Each focus measured this run implies its own safe-Z-to-focus distance; if one differs from the record's by more than 250 um, the record was measured on other glass, in another holder or in another Z frame, and the approach is refused. A refinement point the operator focused by hand and accepted counts as a measured focus here too. *(Appears in status line.)*
- **Focus is already established on this slide.** Deliberate: later points on the same glass are microns from the number already measured, and a full retract-and-traverse would spend ~40 s rediscovering it. Any successful focus on the slide counts -- the slot-jump scan, Live Viewer autofocus, the post-SIFT refocus or a sweep -- not only the slot-jump scan, and so does a refinement point the operator accepted, even when its autofocus failed and they focused by hand. Autofocus still runs -- as the standard scan, starting from the Z already measured, which is a short search. *(Server log only, no status line.)*

When the license is missing or lapsed (first four reasons), the Live Viewer status line shows "Focusing (standard scan: <reason>)" and the server log carries the same detail. The fifth case is logged only, since it is the expected path for every point after the first on a slide.

Note that the standard scan centers on the **current Z**, so where it searches depends on where the stage was left. A search running hundreds of micrometres from the sample means the starting Z was wrong, not the search width.

## Dedicated focus channel (multi-channel modalities)

On a channel modality, autofocus runs under whichever channel the acquisition loop last applied -- the previous tile's final channel -- so the focus frame's brightness and contrast follow acquisition order rather than any deliberate choice. The **Focus on a dedicated channel** option in the bounded-acquisition dialog names the channel to focus on and gives it its own exposure and intensity, applied before every focus attempt (pre-acquisition search and per-tile AF alike). Existing Image acquisition offers the same option. On LC-PolScope it sets the focus state's exposure only, with no intensity (see [CHANNELS.md](CHANNELS.md#dedicated-focus-channel-optional)).

Intended use: focus on a bright channel with good coverage, at a short exposure. Focus frames are scored for contrast, not archived, so imaging-quality exposure is wasted time on every attempt. The channel may be one the run does not acquire at all.

Wire format and server behavior: `--af-channel` / `--af-channel-exposure` / `--af-channel-intensity`, handled by `apply_af_channel_state` (see [CHANNELS.md](CHANNELS.md#dedicated-focus-channel-optional)). Opt-in: without the flags, nothing about autofocus changes. The acquisition loop re-applies each acquired channel before snapping, so the focus channel never appears in an image.

## Modality-Aware Autofocus

**Status: COMPLETE -- 2026-04-15.** Both AF call sites in `workflow.py` (pre-acquisition validation and per-tile sweep autofocus) now route through `af_strategy.is_valid()` / `af_strategy.brightness_acceptable()`. The strategy's `StrategyFailureMode` (DEFER / PROCEED / MANUAL) drives the existing defer-to-next-tile / manual-focus-dialog dispatch. The autofocus editor GUI (Extensions > QP Scope > Utilities > Image Quality > Autofocus Configuration Editor) has been extended with two new tabs that expose the full v2 strategy library and modality bindings for editing. This redesign was driven by autofocus failures on sparse-fluorescence samples (pollen, beads, FISH) where the old `has_sufficient_tissue` area gate was the wrong question to ask.

### Why

The existing autofocus validity gate (`has_sufficient_tissue`) assumed H&E-style contrast: enough textured pixels covering enough of the FOV. That works for brightfield H&E, IHC, PPM, and confluent IF, but it's the wrong gate for:

- **Sparse fluorescence** (beads, pollen, scattered cells, FISH spots) -- mostly dark background with a handful of bright spots, fails the area gate, triggers the "dim image -> double exposure" safety loop, and eventually saturates perfectly good samples.
- **Dark-field / SHG / LSM** -- ~black background with localized gradient energy, fails both the texture and area gates.
- **Manual-only modalities** -- the user wants the focus dialog every time, regardless of image content.

### Schema (v2)

The new YAML schema is opt-in via a top-level `schema_version` field in `autofocus_<scope>.yml`. Setting `schema_version: 2` enables the strategies library and modality bindings; omitting it (or setting `1`) preserves the exact legacy flat-loader behavior. Existing configs continue to work unchanged.

```yaml
schema_version: 2

# Per-objective hardware rows: Z geometry, AF spacing, and the focus metric.
autofocus_settings:
- objective: LOCI_OBJECTIVE_OLYMPUS_20X_POL_001
  n_steps: 100
  search_range_um: 100.0
  n_tiles: 1
  score_metric: brenner_gradient     # the metric every focus search on this objective uses
  channel_reduction: green           # optional; see "Channel reduction" below
  sweep_range_um: 30.0
  sweep_n_steps: 30
  # ... further per-objective parameters ...

# Named strategies: how to decide whether a field is worth focusing on.
strategies:
  dense_texture:
    score_metric: laplacian_variance
    validity_check: texture_and_area
    validity_params: { texture_threshold: 0.01, tissue_area_threshold: 0.2 }
    on_failure: defer
  stained_colour:
    score_metric: laplacian_variance
    validity_check: chroma_deviation
    validity_params: { min_chroma: 28.0, chroma_area_threshold: 0.15, saturation_ceiling: 250.0 }
    on_failure: defer
  manual_only:
    score_metric: none
    validity_check: always_false
    validity_params: {}
    on_failure: manual

# Per-modality bindings: which strategy each modality uses.
modalities:
  ppm:         { strategy: stained_colour }
  brightfield: { strategy: stained_colour }
```

The excerpt follows `autofocus_PPM.yml` as of 2026-09-12. A binding can also carry
`overrides: { validity_params: {...} }` to adjust one modality without a new strategy.

### The Shipped Strategies

| Strategy | Validity Gate | Score Metric | Failure Mode | Target Modalities |
|----------|---------------|--------------|--------------|-------------------|
| `dense_texture` | Texture threshold + tissue area fraction | `laplacian_variance` | `DEFER` (skip tile, try next) | H&E, IHC, PPM, confluent IF, BF channel of BF+IF |
| `stained_colour` | Stain color: the fraction of pixels whose chroma, max(R,G,B) - min(R,G,B), is at least `min_chroma` (default 28 counts) must reach `chroma_area_threshold` (default 0.15). Color survives defocus, so a blurred tissue field still passes and neutral glass does not. Needs a color camera; a monochrome frame always fails. | `dense_texture`'s scoring (it has no class of its own; the YAML's `validity_check: chroma_deviation` replaces the texture test) | `DEFER` | H&E, IHC and PPM on a color camera. The PPM binding since 2026-08-28. |
| `sparse_signal` | Bright-spot count using `bg_median + k*MAD` threshold (no area requirement) | `laplacian_variance` on the spot ROIs, fallback `brenner_gradient` | `PROCEED` (run AF anyway on whatever signal is present) | Sparse fluorescence (beads, pollen, scattered cells, FISH spots) |
| `dense_fluorescence` | Whole-FOV gradient energy above a floor (`total_gradient_energy`) | `vollath_f5` -- autocorrelation form rejects shot noise | `PROCEED` | Confluent fluorescent signal (whole-cell IF, dense membrane stains, packed nuclei). Closes the gap where picking `dense_texture` for an FL binding inherited `laplacian_variance` and its sparse-FL weakness. Added 2026-05-08 (commits `c67bd14`, `bd535e9`, `447d4dd`). |
| `dark_field` | Whole-FOV gradient energy above a minimum | `brenner_gradient` | `PROCEED` | SHG, LSM, 2P, confocal, dark-field contrast |
| `manual_only` | Always returns invalid | -- | `MANUAL_DIALOG` (always pop the manual focus dialog) | User-requested manual focus |

Two design choices deserve special mention:

- **`sparse_signal` uses a dynamic-range brightness check, not a median floor.** The legacy `has_sufficient_tissue` gate used median brightness as a proxy for "is this image dark enough to need more exposure?", which caused the autofocus exposure-doubling safety loop to fire on dark-background samples with legitimate bright spots -- and then saturate the spots that would have focused perfectly well. Replacing the median floor with a dynamic-range test (peak minus background) makes the check signal-aware instead of average-aware.
- **Failure modes are per-strategy.** `DEFER` (skip the tile, advance to the next candidate) is correct for dense samples where any given tile might legitimately land on a hole in tissue. `PROCEED` (run the focus search on whatever signal we have) is correct for sparse and dark-field samples where the next tile is not guaranteed to be any better than this one.

### Focus-Channel Interaction

For channel-based modalities (widefield IF, BF+IF, LC-PolScope), the user picks which channel autofocus runs against via the "Focus" radio-button column in the channel picker (see [CHANNELS.md](CHANNELS.md#focus-channel-radio-new----2026-04-13)). That choice has two effects:

1. The picked channel is **the AF reference**. The strategy's validity gate and score metric evaluate against an image acquired with that channel's hardware state (filter, LED, exposure, any per-run intensity override from the picker).
2. The picked channel is **moved to position 0** in the per-tile acquisition sequence. The AF snap and the first real image for each tile therefore share hardware state, avoiding a filter-wheel toggle between focus and the first channel.

This pairing is what makes sparse-signal autofocus practical: the user can point AF at the brightest channel (e.g. DAPI on nuclei) without paying a filter-turret penalty, and the rest of the channels are collected immediately afterward from the same Z.

**LC-PolScope special case.** The extinction state (`State0`) is near-black by construction: the calibration drove it to minimum transmission, so every gradient- and texture-based focus metric collapses into noise on it. It is never a usable autofocus reference.

The picker's fallback used to be the first channel in library order, which for an LC-PolScope profile is exactly `State0`. That default is now decided by the modality handler instead: `ModalityHandler.defaultFocusChannelId(...)` returns library order by default (correct for fluorescence, where any channel with signal is a usable focus target), and `LCPolScopeModalityHandler` overrides it to return the first non-extinction state. The picker asks the registry rather than hardcoding any of this, so the dialog stays generic.

It remains a *default*, not a constraint -- the user can pick any swing state on the Focus radio, and that choice is remembered across runs.

See [CHANNELS.md](CHANNELS.md#5-the-lcpolscope-modality-type-liquid-crystal-polarization) for why extinction-safe autofocus matters.

### Naming: `has_sufficient_tissue` -> `has_sufficient_signal`

The legacy validity predicate has been renamed from `has_sufficient_tissue` to `has_sufficient_signal` to reflect the fact that it now also covers fluorescence and dark-field contrast where "tissue" was never really the right word. A thin compatibility shim keeps the old name callable and logs a one-time deprecation `INFO` message on first call, so existing scripts and configs continue to work during the transition.

---

## Configuration

Autofocus parameters are configured **per objective** in the autofocus YAML file (e.g., `autofocus_PPM.yml`). Use the [Autofocus Editor](tools/autofocus-editor.md) GUI to modify these settings.

### Key Parameters

| Parameter | Description | Typical Range |
|-----------|-------------|---------------|
| `n_steps` | Z positions to sample during standard AF | 15-40 |
| `search_range_um` | Total Z search range in micrometers | 12-50 |
| `n_tiles` | Spatial grid spacing for AF positions (every ~N tiles in each axis) | 3-7 |
| `score_metric` | Focus quality algorithm | `normalized_variance` |
| `channel_reduction` | How a color frame becomes the gray image the metric scores. Omit it for the equal-weighted mean of R, G and B. `green` scores the green channel alone. Not shown in the editor; edit the YAML. See [Channel reduction](#channel-reduction). | omitted, or `green` |
| `texture_threshold` | Min texture for tissue detection. A modality bound to a strategy with its own `validity_params` (PPM is) uses those instead; see [What decides what on PPM](#what-decides-what-on-ppm). | 0.005-0.030 |
| `tissue_area_threshold` | Min tissue coverage fraction | 0.05-0.30 |
| `sweep_range_um` | Z range for sweep autofocus | 6-10 |
| `sweep_n_steps` | Steps in sweep autofocus | 4-8 (per 10 um), scale up ~1 per um for wider ranges |
| `edge_retries` | Additional sweep attempts on boundary peaks. Applies to BOTH the dense pre-acquisition AF and the mid-acquisition sweep autofocus. Each retry doubles the search range and shifts the center toward the inferred peak direction; sweeps are clamped to the configured stage Z limits, and retries that have nowhere new to search are skipped. (0=disable, 2=default) | 0-3 |
| `gap_index_multiplier` | Force AF after this x `n_tiles` without AF (safety net) | 2-5 (default 3) |
| `gap_spatial_multiplier` | Force AF when nearest AF exceeds this x grid spacing (fragment safety net) | 1.5-3.0 (default 2.0) |
| `slow_speed_um_per_s` | Streaming-AF scan speed for THIS objective, overriding the scope-wide `stage.streaming_af.slow_speed_um_per_s`. Sets sampling density: frames arrive at the camera's rate, so um-per-sample is speed divided by frame rate. Aim for roughly ten samples across the focus peak's full width at half maximum, which is objective-dependent -- a 40x peak is a few um across where a 10x peak is tens. Leave unset to inherit the scope-wide value. | 2-20 |

### Channel reduction

Every focus metric scores a single gray image. By default a color frame becomes one by
averaging R, G and B with equal weights, which is also what standard autofocus has always done.
Setting `channel_reduction: green` on an objective scores the green channel alone.

Green helps when achromatic debris shares the field with stained tissue. A dust speck or a dark
fiber has the same contrast in all three channels, while tissue's contrast sits in the channels
its stain absorbs. Averaging keeps all of the debris signal and dilutes the tissue's, so the
debris can win. On four PPM 20x traverses measured on 2026-09-04, the equal-weighted mean put
focus on a fiber 113 um from the tissue on one field. Green found the tissue there and was as
good or better on the other three. The measurements are in the `microscope_imageprocessing`
source, in `focus/metrics.py`.

It is opt-in per objective, because changing the default would change focus on every scope at
once. PPM sets it on the 20x objective only.

### What decides what on PPM

Three separate settings in `autofocus_PPM.yml` control PPM autofocus, and they live in
different places:

| Question | Where it is set | PPM value (2026-09-12) |
|---|---|---|
| Is there tissue in this field worth focusing on? | The `ppm` modality binding and its strategy's `validity_params` | `stained_colour`: at least 15% of pixels with chroma of 28 counts or more |
| Which metric scores sharpness? | `score_metric` on the objective's row | 10x and 20x `brenner_gradient`, 40x `tenengrad` |
| Which gray image is scored? | `channel_reduction` on the objective's row | 20x `green`; 10x and 40x the equal-weighted mean |

The flat `texture_threshold` and `tissue_area_threshold` on each objective row do not decide
tissue for PPM, because the binding's check replaces them. The `score_metric` written inside a
strategy is not the metric autofocus uses either: the objective row's `score_metric` is.
Read the file on the rig for current values. The values in the table are from the
2026-09-12 commit of `autofocus_PPM.yml`.

### How AF Position Selection Works

Autofocus positions are selected in three layers:

1. **Spatial grid (primary):** A uniform 2D lattice is laid over the scan area with spacing of `((fov_x + fov_y) / 2) * n_tiles` micrometers. Each lattice point is mapped to its nearest tile. This produces evenly-distributed AF positions independent of scan order, avoiding the "vertical pillar" pattern that scan-order-based selection produces in serpentine scans.

2. **Index gap safety net:** If more than `gap_index_multiplier x n_tiles` tiles pass in scan order without any AF (because the spatial grid happens to skip a region), force AF on the next tile. The `3x` default is loose enough to avoid recreating the pillar pattern but tight enough that focus cannot drift catastrophically between grid AF points. Set to a smaller multiplier for warped slides; larger for very flat samples.

3. **Spatial gap safety net:** If the current tile is more than `gap_spatial_multiplier x af_min_distance` from any completed AF position, force AF. This catches **disconnected tissue fragments** within a single annotation -- two tiles can be adjacent in the positions list but physically far apart if tile generation skipped blank space between fragments. The default `2.0x` ensures this only fires for true fragments, not for normal inter-row transitions (which sit at roughly 1x distance).

For non-AF tiles, the Z value is inherited from the **spatially nearest** completed AF position (not the most recently applied AF), preventing horizontal Z bands across serpentine rows.

### Magnification Guidelines

| Magnification | search_range_um | n_steps | n_tiles | sweep_range_um |
|---------------|----------------|---------|---------|----------------|
| Low (4x-10x) | 50-100 | 15-35 | 3-5 | 10 |
| Medium (20x-40x) | 25-50 | 15-40 | 3-7 | 6-10 |
| High (60x-100x) | 10-25 | 15-50 | 1-3 | 4-6 |

See the [Autofocus Editor](tools/autofocus-editor.md) for detailed parameter descriptions and the [Autofocus Benchmark](tools/autofocus-benchmark.md) for systematic parameter optimization.

---

## Troubleshooting

### Reading autofocus failure hints

When autofocus fails, QPSC now provides diagnostic hints in:
- The **Live Viewer** error dialog (Autofocus or Sweep Autofocus)
- The **Autofocus Editor** Test button result popup
- The **Manual Focus** dialog (during acquisition)

These hints name the likely cause and suggest fixes. Common hints:
- **metric_flat / within noise** -- Sample type doesn't match the current AF strategy (e.g., sparse particles with a dense-texture strategy). Switch to `sparse_signal` for beads/pollen or `dark_field` for low-contrast samples. Two places to change: acquisition wizard Advanced panel (one-time) or Settings > Autofocus Configuration > Modality Bindings (persistent).
- **no peak found / edge** -- Z starting position is far from focus. Move the stage closer manually, or widen `sweep_range_um` for this objective.
- **saturation** -- Camera is overexposed. Reduce exposure time, close the aperture, or lower illumination.
- **blur** -- Exposure is too long for streaming AF's motion blur budget. Try Sweep Autofocus instead, which has no blur constraint.
- **no_slow_speed** -- Stage hardware cannot run streaming AF. Use Sweep Autofocus, or update the stage's configuration.

### Autofocus fails on first tile
- The AF position may be on a blank region or hole in tissue
- **For existing image workflows:** WSI tissue scoring should select a better tile automatically. Check that `wsi_tissue_threshold` is not too high for sparse tissue.
- **For bounded acquisitions:** The diagonal heuristic moves 1 FOV inward from the corner. If tissue doesn't extend to the corner, lower `tissue_area_threshold`.

### Focus drifts during large acquisitions
- Reduce `n_tiles` to refocus more frequently
- Check that `sweep_range_um` is large enough to capture the drift between AF positions
- For warped samples, consider `n_tiles=1` (every tile)

### Autofocus locks onto wrong Z (false peak)
- The search range may not be centered near the correct focus. This can happen if the Z hint is far from reality.
- Check the server log for the Z hint value. If it's consistently wrong, verify that the acquisition completed successfully on prior annotations (failed AF can corrupt the tilt model).
- Increase `search_range_um` if the correct focus is outside the search window.

### Pre-acquisition AF pops a manual focus dialog ("peak at edge" / "peak too close to start/end")
- This means the Z hint inherited from the previous annotation is more than half a search window away from the true focus for this region.
- As of 2026-04-26, the dense pre-acq AF auto-retries with `edge_retries` widen-and-shift attempts before falling through to the manual dialog. The retries are logged at WARNING level (`Edge retry N/M: center X -> Y, range A -> B`).
- If you are still seeing the manual dialog, either: (a) the stage Z limits prevent any further expansion (the retry log will say so explicitly), (b) the failure mode isn't a directional edge (e.g. flat scoring curve), or (c) `edge_retries` is set to 0. Bump `edge_retries` to 2-3 in `autofocus_<scope>.yml` for slides with significant region-to-region Z drift.
- If the bumped retries still don't reach the true focus, the underlying `search_range_um` is probably too narrow for the slide's Z drift -- raise it in the YAML.

### All tiles show "no tissue detected"
- Lower `texture_threshold` (try 0.003-0.005 for low-contrast samples)
- Lower `tissue_area_threshold` (try 0.05 for sparse tissue)
- Check that the test image exposure is appropriate (not too dark or too bright)

### Sweep autofocus shows "score range < 2%"
- The focus metric cannot discriminate focus in the narrow sweep range
- This is normal for very flat, featureless regions -- the system keeps the current Z and continues
- If it happens on tissue, try a different `score_metric` or increase `sweep_range_um`

### Sparse brightfield walks out of focus on empty tiles (wrong strategy)
- **Symptom:** on a sparse monochrome brightfield slide (mostly empty tiles), Z drifts badly between samples; the min-intensity projection shows defocused, bright-cornered tiles.
- **Root cause:** the modality is bound to `sparse_signal` instead of `dense_texture`. `sparse_signal`'s validity check is `bright_spot_count` (bright dots on a *dark* background) with `on_failure: proceed`. Brightfield is the inverse (dark features on a *bright* background), so the check effectively always fails and `proceed` then **runs autofocus on every tile, including empty ones**, walking Z off focus on noise.
- **Fix:** bind brightfield to `dense_texture` (validity `texture_and_area`, `on_failure: defer`) in `autofocus_<scope>.yml` -- the documented default (see [Modality-Aware Autofocus](#modality-aware-autofocus)). Empty tiles then fail the texture gate and **defer** (AF is skipped; the stage holds / reuses the nearest completed-AF Z) instead of focusing on noise. OWS3 had drifted to `sparse_signal` for brightfield and was corrected to `dense_texture` (2026-06-21).
- This is the brightfield counterpart of the sparse-*fluorescence* mismatch in [Reading autofocus failure hints](#reading-autofocus-failure-hints): match the gate to the contrast (bright-on-dark -> `sparse_signal`; dark-on-bright tissue -> `dense_texture`).
- **Note (16-bit mono residual):** the `texture_and_area` gate normalizes each tile by its own min-max range, so a *noisy* blank bright tile can occasionally pass the texture gate (mono has no brightness pre-rejection -- the `rgb_brightness_threshold` check only fires for 3-channel RGB). The sweep's U-shape / boundary-peak guards and the drift cap bound any resulting walk; a monochrome absolute-contrast blank guard in `focus/validity.py` would remove it entirely if it recurs.

### Z-stack used in place of autofocus (background-correction artifacts)
- Acquiring a Z-stack with autofocus **disabled** (`--af-disabled`) fixes the stack center at the last/drifting Z. On a brightfield slide with flat-field (background) correction, the divide correction (`image * background_mean / background_pixel`) amplifies the vignetted corners wherever the acquisition Z no longer matches the *focused* Z at which the background reference was captured -- producing bright-cornered tiles that survive the min-intensity projection.
- Background correction is applied **per Z-plane before the projection** (verified 2026-06-21), so the projection operates on already-corrected planes; the artifact is the focus/reference mismatch, not the projection order.
- **Fix:** re-enable autofocus (uncheck [Disable All Autofocus](#disable-all-autofocus-danger), and clear **Autofocus off for Z-stacks** under Z-Stack Options, which is on by default) so tiles are acquired at the focused Z that matches the background reference, and keep only a small Z bracket (e.g. +/-5-10 um) as residual safety rather than a coarse +/-20 um stack.

---

## Related Documentation

- [Autofocus Editor](tools/autofocus-editor.md) -- GUI for per-objective parameter configuration
- [Autofocus Benchmark](tools/autofocus-benchmark.md) -- Systematic parameter optimization tool
- [Live Viewer](tools/live-viewer.md) -- Interactive focus tools (Autofocus, Sweep Autofocus)
- [Preferences](PREFERENCES.md) -- "No Manual Autofocus" setting
- [Autofocus YAML Template](../../microscope_configurations/templates/autofocus_template.yml) -- Full parameter reference with inline documentation
