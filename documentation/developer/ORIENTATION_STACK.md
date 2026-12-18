# Orientation stack -- one source of truth for alignment & directional settings

> **UPDATED 2026-08-11 (v0.9.0) -- consolidated into `LightPath`; `flip_x/flip_y` removed.**
> The composition below is now owned by the cohesive **`utilities/lightpath.LightPath`**
> class (with a `Parity` value type and `LightPathSnapshot`), which is per-detector and
> forkable -- a differently-configured scope plugs in its geometry there. Key changes:
> - **Per-entry orientation no longer uses the lossy `flip_x`/`flip_y` bit.** It is
>   replaced by a per-entry **light-path metadata set** (`lp_*` keys via
>   `ImageMetadataManager.setLightPath/getLightPath`) plus a derived net
>   **`ImageMetadataManager.bakedParity(entry)`** -- the successor every consumer
>   (SIFT residual, transform pixel-frame, back-prop) reads.
> - **Slide placement (factor 1b) is now PER-SLIDE**, stored on the entry
>   (`lp_slide_insertion`, set from the Stage Map "Slide in holder" control) instead of the
>   global YAML, and is **baked into the corrected image** so it matches the live
>   camera for the placement used: `companionBake = rawToCamera XOR
>   slideRotationFlipFlags(placement)` (`LightPath.companionBake`).
> - **The corrected companion is one "(Camera View)" entry** (was `(flipped X|Y|XY)`);
>   detection is by the `camera_view` metadata flag (`isCameraView`), not the name. The
>   name carries the microscope (`ImageMetadataManager.cameraViewName`, e.g.
>   `S.svs (PPM Camera View)`); a companion reused by another microscope that needs the
>   same flip is renamed for it when opened.
> - `LightPathModel` remains the YAML/token reader that `LightPath` wraps; the global
>   `slide_insertion` YAML is now only a fallback default for unstamped entries.
>
> **UPDATED 2026-08-11 (v0.9.1):** the baked quarter-rotation of a companion (multi-slide
> holder mounting) is also metadata now -- **`lp_rotation_deg`**, read via
> `ImageMetadataManager.getRotationDeg(entry)`. Together with `bakedParity` and the
> `camera_view` flag this makes orientation **entirely metadata-driven**: no code path reads
> the entry name for rotation or companion classification (the `(rotated N) (Camera View)`
> name is user-reference only). Companion lookup matches on `base_image` + baked rotation +
> `camera_view`. The multi-slide path (`createRotatedFlippedDuplicate` +
> `MultiSlideAssignmentDialog`) now stamps this light-path metadata on the companion at
> creation -- previously only the single-slide flip path did, so multi-slide companions were
> unstamped (baked parity `(false,false)`, `isCameraView` false), which broke annotation
> transfer and `FlipResolver`.


This is the canonical developer reference for **how a slide on the stage becomes the pixels QPSC
displays and stitches**, and for **where every orientation / directional setting lives per
microscope**. When a report says "the arrows move the wrong way", "the Stage Map is 180 off", or
"SIFT moved to the mirror", start here.

Companion material:
- **Code aggregator:** [`LightPathModel`](../../src/main/java/qupath/ext/qpsc/geometry/LightPathModel.java)
  -- reads every factor from its authoritative source and prints one `describe()` dump. Logged at
  startup as `Orientation stack at startup: ...` (see `QpscExtension`).
- **Composite transform:** [`StageImageTransform`](../../src/main/java/qupath/ext/qpsc/geometry/StageImageTransform.java).
- **Macro flip resolution:** [`FlipResolver`](../../src/main/java/qupath/ext/qpsc/geometry/FlipResolver.java).
- **Narrative + visual model:** [`COORDINATE_TRANSFORMS.md`](COORDINATE_TRANSFORMS.md) and the
  published Stage Map orientation artifact.

> **Rule for this whole area: never guess a sign.** The frame composition below is rigorous. The
> per-factor *directions* are physical facts of a specific rig -- they come from measurement or from
> the operator's eye, never from reasoning. Reasoning about signs has produced repeated regressions.

## The stack (light path, slide to pixels)

Four factors stack along the light path, plus the macro-image flip that orients the overlay:

| # | Factor | What it is | Authoritative source | Status |
|---|--------|-----------|----------------------|--------|
| 1a | **Scope type** | Upright (objective above, face up) vs inverted (objective below, face down). Mirrors the *naked-eye* view of the slide on the stage; leaves the camera view of a given feature unchanged (coverslip always faces the objective). | YAML `light_path.scope_type` -> `LightPathModel.scopeType()` | encoded |
| 1b | **Slide insertion** | Which side the label is on -- the two ways a slide drops into the holder (an in-plane 180). With scope type, spans all four axis-aligned orientations; there is **no separate turn-over axis** (turning a slide over its long vs short axis == an in-plane 180 == insertion). | YAML `light_path.slide_insertion` -> `LightPathModel.slideInsertion()` | encoded |
| 2 | **Optical flip** | Objective + tube-lens parity -- the camera-vs-stage flip. **This is why a scope needs a distinct Camera View at all** (e.g. PPM objective inversion = 180/XY). Display only. | YAML `light_path.optical_flip` -> `LightPathModel.opticalFlip()` (the per-detector `flip_x/flip_y` stays for macro resolution) | encoded |
| 3 | **Camera orientation** | Camera mounting rotation on the port. One value per camera. | `hardware.camera_orientation.<detector>` in the microscope config -> `CameraOrientationSetting.current()` (the camera in use) / `forDetector(id)`; written by Calibrate Directions (`CameraOrientationSetting.save`) | config, per camera |
| 4 | **Stage polarity** | Physical stage direction for a `+X/+Y` command. **Net of MicroManager's own axis inversion** (e.g. OWS3 inverts X in MM) plus wiring -- detected from behavior, so never add a QPSC flip to compensate for the MM invert. Settled: unchanged across all working versions. | `stage.polarity` in the microscope config -> `StagePolarity.current()` (a preference until 2026-10-27) | config |
| + | **Macro image flip** | Parity between a scanner's macro image and the target microscope. Per `(source-scanner, target)` pair, applied to overlay pixels only -- **not** a camera-vs-stage flip. | Active `TransformPreset.flipMacroX/Y` -> `FlipResolver` | per-preset |

### How they compose (what is trustworthy)

- **Composite** `StageImageTransform.stitcherFlipFlags()` = factor 4 XOR factor 3. Drives
  acquisition, stitching, arrows, click-to-center, SIFT match. **Verified correct on both rigs** --
  and the per-slide alignment transform (fit to real image-to-stage correspondences) captures the
  *combined* effect of every factor, so acquisition/navigation/stitching are correct regardless of
  the display factors below. This is why the Stage-Map/SIFT display bugs never corrupted data.
- **Stage Map Camera View** = `cameraFlipFlags()` (factor 3) XOR `opticalFlipFlags` (factor 2) --
  so the map matches the Live Viewer. **Display only.**
- **Stage Map Stage View** = `slideRotationFlipFlags(insertion)` (factor 1b) XOR the stage polarity
  (factor 4) XOR a residual per-microscope mirror (`light_path.stage_view_flip`, default `none`).
  The polarity term (2026-10-27) is what every rig needed by eye: the LC-PolScope (polarity Y) had
  been given `stage_view_flip: y` by hand, OWS3 (polarity X and Y) drew the slide turned 180 with
  the label on the left, and the PPM (polarity normal) needed nothing. The map draws stage
  coordinates through the insert's axis inversion, which is the polarity, so without the term an
  inverted axis came out mirrored relative to the stage seen from the front. Superseded text
  follows: It does **not** apply
  the scope-face flip (factor 1a) -- that is not derived from `scope_type`. On an inverted
  scope the physical inversion is already carried by the stage polarity (factor 4) and the per-slide
  alignment transform, so the Stage Map's macro overlay is already drawn in that inverted baseline
  (OWS3 2026-08-09: the macro overlay's own `sX=sY=+1` because the insert inversion `dirX=dirY=-1` and
  the transform sign `m00=m11<0` cancel). Re-applying `benchFlipFlags`'s scope-face mirror on top
  double-counted it and mirrored an already-correct macro. `slideRotationFlipFlags(insertion) ==
  benchFlipFlags(upright, insertion)`, so this is a no-op on upright scopes (PPM) and only removes the
  spurious mirror on inverted ones. `benchFlipFlags` remains the full physical reduction for the setup
  wizard preview, which shows the whole bench (scope + insertion); the Stage Map does not.

### Known values

| Rig | Scope | Insertion | Optical flip | Camera (`hardware.camera_orientation`) | Polarity |
|-----|-------|-----------|--------------|--------|----------|
| **PPM**  | upright | **B** | **180 / XY** (objective inversion) | NORMAL | NORMAL |
| **OWS3** | inverted | A | `xy` in `config_OWS3.yml` since 2026-08-09; the Camera View check against the Live Viewer is still owed (see the 2026-10-27 report) | NORMAL | INVERT_XY (gives Stage View its 180, 2026-10-27) |
| **LC-PolScope** (both cameras) | inverted | A | **`y`** (2026-10-27: with `none` the Camera View macro was mirrored top/bottom against the Live Viewer) | FLIP_V (Calibrate Directions, 2026-10-19, when it was one shared preference; the one-time copy gives it to the camera recorded as in use the first time QPSC reads the orientation, and the other camera needs its own Calibrate Directions run) | INVERT_Y (also gives Stage View its Y mirror) |

The rig configs in `microscope_configurations` do not declare `hardware.camera_orientation` yet; each install's value arrives through the one-time copy from its old preference, or from Calibrate Directions, and is then written to that PC's copy of the config.

PPM was pinned by matching the simulator. The optical value on the other rigs is the *net* the
operator observes by holding the Stage Map's Camera View next to the Live Viewer; the
camera-vs-optical split is unknown and does not need splitting. It is display only: alignment
and acquisition read the camera orientation and the stage polarity, so a wrong value here cannot move the stage. The
LC-PolScope also carries `stage_view_flip: y`, so until 2026-10-27 its two views were the same
picture (camera Y flip = Stage View mirror); with `optical_flip: y` Camera View is now the
unmirrored stage frame and the two views differ, which is the expected state on an inverted
scope.

## The Stage Map orientation controls (factors 1 and 2, made explicit)

The Stage Map is the surface that reads the decomposition, so factors 1 and 2 are described **per
microscope** in the YAML `light_path` block:

```yaml
light_path:
  scope_type: upright      # factor 1a: upright | inverted (face up | face down)
  slide_insertion: B       # factor 1b: A | B (which side the label is on; in-plane 180)
  optical_flip: xy         # factor 2:  none | x | y | xy (objective + tube-lens parity)
  stage_view_flip: none    # mirror added to Stage View so it shows the slide as seen from above
```

- **Camera View** = `cameraFlipFlags` (factor 3) XOR `opticalFlipFlags` (factor 2) -- matches the
  Live Viewer. The optical flip is why Camera View differs from Stage View at all.
- **Stage View** = `slideRotationFlipFlags(insertion)` (factor 1b, the slide-180 rotation) XOR the
  stage polarity (factor 4, since 2026-10-27) XOR the residual **Stage View mirror**
  `light_path.stage_view_flip` (`none | x | y | xy`, default `none`; `none` on every rig now). The
  text below describes the 2026-10-26 hand-set mirror the polarity term replaced. The scope-face flip is not derived from `scope_type`: whether the macro's baseline on the
  map already carries the inversion depends on the stage polarity and the alignment transform (OWS3
  2026-08-09: it did, and re-applying it double-counted; LC-PolScope 2026-10-26: it did not, and Stage
  View showed the face-down slide face up while Camera View was right). So it is set per rig by
  looking, like the optical flip: if Stage View shows the slide face up on an inverted scope, set
  `y`. `LightPathModel.stageViewFlipFlags(insertion, mirror)`, unit-tested in
  `LightPathModelBenchFlipTest`. Edited in Utilities -> Microscope Configuration -> Light Path
  Orientation.
- **"Slide in holder" captions** name where the label is as the operator faces the microscope,
  which is where Stage View draws it: the scanner's label side (`macro.label_side` in
  `config_<scanner>.yml`; right on the Ocus40, left when absent), turned by the open entry's
  companion rotation (`lp_rotation_deg`; `LightPathModel.rotatedLabelSide`), XOR the active
  preset's `flipMacroX` (the overlay is drawn from the preset-flipped macro, and both OWS3
  presets record `flipMacroX: true`; without this term "Label on your right" drew the label on
  the left there, 2026-10-27), XOR the macro's baseline sign on that axis (`sX` for a side, `sY`
  for an end) when the overlay is placed XOR the Stage View flip for A. A slide lying across the stage gets "Label on your right (A)" /
  "Label on your left (B)" (the LC-PolScope). A slide standing in a vertical holder (the
  four-slide carrier, `single_v`; the slot takes the scan a quarter-turn, 270 by default, which
  puts a label-right scan's label at the top) gets "Label away from you (A)" / "Label toward you
  (B)": the far end is the top of Stage View, which shows the stage as seen from the front
  (`LightPathModel.placementCaptions(vertical, ...)`). "As scanned" is deliberately not used in
  the captions: it says nothing about the stage. Before the macro is placed the generic captions
  for the selected insert show (`genericPlacementCaptions`). The captions worked out from the
  picture are remembered per microscope and insert (`rememberPlacementCaptions`, preference
  `stageMapPlacementCaptions`), and text away from the Stage Map -- the Background Profiles form,
  its suggested name and description, the profile-mismatch and placement-change warnings -- uses
  them through `placementLabel(insertion, insertId)` / `labelSide`. Until the Stage Map has drawn a
  slide on that insert they fall back to the side-neutral "Placement A (as scanned)" / "Placement B
  (rotated 180)"; no side is ever assumed (the profile form suggested "label left" for A on the
  LC-PolScope, where A is label right, 2026-10-28).
- Defaults (`upright + A + optical none`) reduce both to identity, so Camera View == Stage View --
  the historical, inert behavior. No regression until the rig is described.

**Where each control lives (2026-08-09).** The Stage Map exposes **only** the slide-180 rotation
(`slide_insertion`) -- a "Slide in holder" combo, captioned by the drawn label side once the macro is placed
(`LightPathModel.placementCaptions`) -- because that is the only thing that changes run to run. The set-once
properties **scope type**, **optical flip** and **Stage View mirror** are edited in
**Utilities -> Microscope Configuration -> Light Path Orientation** (`LightPathSetupDialog`), which
writes the same YAML block and calls `MicroscopeConfigManager.reload()` so the change takes effect
(reopen the Stage Map / Live Viewer to see it). All three still route through
`ConfigYamlEditor.setTopLevelChildScalar` and are read back through `LightPathModel`, the single source
of truth, so the map, the Utilities dialog, and the setup wizard never diverge. Everything here is
**display only** -- it never touches acquisition, which the empirical alignment transform already gets
right.

## Per-microscope source of truth + setup (status)

The goal is **one per-microscope source of truth** for these settings, reviewed/confirmed during
initial setup. Where each factor lives today:

- Factors 1 and 2 (scope type, slide insertion, optical flip): **per-microscope YAML `light_path`
  block** (done).
- Factor 3 (camera): **per-microscope config, per camera** (`hardware.camera_orientation.<detector>`), written by Calibrate Directions for the camera in use. It was one install-wide preference; `CameraOrientationSetting` copies that preference's value into a config once, the first time the config has no value for the camera in use (never into the bundled demo/offline configs, which declare `NORMAL`). Factor 4 (polarity): **per-microscope config** (`stage.polarity`, since 2026-10-27); polarity is settled.

Decisions locked (2026-08-07):

1. **DONE** -- `light_path` YAML block (`scope_type`, `slide_insertion`, `optical_flip`), read by
   `LightPathModel` and written by `ConfigYamlEditor.setTopLevelChildScalar`. The turn-over axis was
   removed as redundant with insertion.
2. **DONE (revised 2026-08-09)** -- controls split by how often they change. The **Stage Map** exposes
   only the **slide-180 rotation** (`slide_insertion`); **scope type** and **optical flip** moved to
   **Utilities -> Microscope Configuration -> Light Path Orientation** (`LightPathSetupDialog`). Stage
   View is `slideRotationFlipFlags(insertion)` (scope-face flip dropped -- it double-counted the
   polarity/transform baseline on inverted scopes; OWS3 2026-08-09) XOR the per-microscope Stage View
   mirror (2026-10-26: the LC-PolScope needs `y`). Camera View still adds the optical flip. Superseded the earlier three-dropdown Stage Map design (and the interim by-eye
   `stageViewOrientation` pref, removed).
3. **PENDING (Phase 3)** -- a **fully editable setup-wizard page** with a live slide + FOV preview
   (mirroring the light-path simulator) that writes all orientation factors to the YAML. This is the
   remaining piece; it needs JavaFX runtime verification and will build on `LightPathModel`.

Known values (by matching, not derivation): **PPM** = upright, Slide B, Optics 180 (XY). **OWS3** =
inverted scope, slide rotation per placement; `config_OWS3.yml` says Optics `xy` (2026-08-09) while
the same day's note here said `none`, and the on-screen Camera View check is still owed. On OWS3
the Stage View is correct with the scope-face flip **dropped** -- the inversion is already in the
polarity/transform baseline. **LC-PolScope** = inverted scope, Slide A, Optics `y`, Stage View
mirror `y` (both 2026-10-26/27, by looking).

`LightPathModel` and this document remain the single source of truth in code.
