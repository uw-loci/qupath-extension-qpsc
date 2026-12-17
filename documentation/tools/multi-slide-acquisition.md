# Multi-Slide Acquisition

> Menu: Extensions > QP Scope > Multi-Slide Acquisition...
> [Back to README](../../README.md) | [All Tools](../UTILITIES.md) | [All Workflows](../WORKFLOWS.md)

## Purpose

Acquire several slides in one carrier (holder) in a single, mostly-unattended
batch. Multi-slide acquisition is a shepherding layer over the regular
[Existing Image Acquisition](existing-image-acquisition.md) workflow: it aligns
and acquires each slot in a slide holder using the same per-slide logic, but
splits the work into a **setup pass** (interactive alignment on every slot) and
an **acquire pass** (walk-away, no dialogs). Use it when you have a multi-slide
holder (currently the 4-slide vertical holder, `quad_v`) and want to set up all
slides once and then let the run proceed on its own.

![Multi-slide carrier assignment dialog](../images/Docs_MultiSlide_Assignment.png)

![Multi-slide batch progress panel at the end of a run: all four slots Done, with the measured run estimate](../images/Docs_MultiSlide_BatchPanel.png)

> **Dialogs you will see.** Two are specific to this workflow -- the **carrier /
> slot assignment** dialog and the **batch progress panel** (above). The rest
> are the *same* dialogs as the single-slide
> [Existing Image Acquisition](existing-image-acquisition.md): the acquisition
> config dialog, the green-box tissue preview, tile selection, and the
> [refinement / Auto-Align (SIFT) dialogs](microscope-alignment.md#step-4-refinement-manual-or-automatic).
> This page does not re-screenshot those shared dialogs; see their own pages.

## When the menu appears

The **Multi-Slide Acquisition...** menu item appears automatically when the
active microscope config defines a multi-slide holder (carrier) -- e.g. the
4-slide vertical holder, `quad_v`. If your config has no multi-slide holder, the
entry is hidden. (There is no preference to toggle; it follows the config. See
[Stage carrier schema](../developer/CARRIER_SCHEMA.md) for defining a holder.)

## Prerequisites

- A QuPath project containing one macro/overview entry per slide you want to
  acquire (the same kind of entry the single-slide Existing Image workflow uses).
- A configured multi-slide stage insert (e.g. `quad_v`) in the microscope
  config. See [Stage carrier schema](../developer/CARRIER_SCHEMA.md).
- A microscope connection for acquisition (the assignment and alignment steps
  are interactive; the acquire pass runs against the saved per-slide alignments).

## Before you start

When you launch **Multi-Slide Acquisition...**, the **Live Viewer** and **Stage Map** are automatically opened (if not already visible). These show the camera feed and stage context while you assign slides to carrier slots. If either window is already open, it is brought to focus instead of opening a duplicate.

## Step 1 -- Assign slides to slots

In the assignment dialog:

1. **Pick the carrier** for the holder you have mounted. The dialog defaults to the
   carrier that was most recently used in this project, so if you acquire the same
   holder type repeatedly, your last choice is pre-selected. Otherwise it defaults
   to the first carrier in the config.
2. **Set rotations.** Use **Rotate all slides** at the top to set every slot at
   once when slides are mounted the same way. The default follows the insert
   type: horizontal inserts (e.g. `single_h`) default to 0 degrees; vertical
   inserts (e.g. `quad_v`, `single_v`) use your last-saved quarter-turn choice.
   Per-slot pickers below override this for exceptions.
3. **Assign each slot** to one project macro entry and set its **Rotation** to
   match how the slide physically sits in the holder:
   - **0** -- normal orientation
   - **90** -- rotated 90 degrees clockwise
   - **180** -- upside down (label at the opposite end)
   - **270** -- rotated 270 degrees clockwise (90 counter-clockwise)

   Each non-zero rotation creates or reuses a rotated duplicate entry so
   acquisition aligns to the mounted orientation. Leave a slot's image empty when
   no slide is in it. Check **Skip** when a slide is in the slot but should not be
   acquired this time: it keeps its image and rotation, is remembered for the slot
   the next time the dialog opens, stays on the Stage Map, and starts as
   **Skipped** in the progress panel (set its **Status** back to **Pending** to run
   it after all). When the dialog closes, by **Start** or **Cancel**, the QPSC log
   lists every slot as acquired, skipped or empty, so what was in each slot can be
   found later even if no run started.
4. **Preview placement.** The [Stage Map](stage-map.md) is displayed alongside this
   dialog and shows all assigned slides rendered at their chosen rotations over the
   holder's slots, updating live as you change rotations. The preview stays
   visible after the dialog closes, as a layout reference through the alignments
   that follow. Once the batch starts, each slide's position on the map reflects
   its nominal slot center initially. As each slide's alignment is saved during
   the run, the Stage Map automatically updates that slide's position to show
   where it was actually placed in the holder (measured landing error: median ~600 µm).
   This improves over the course of the run — by the time all slides are aligned,
   the Stage Map shows their real positions rather than nominal geometry. Only the
   position is corrected, not the rotation or size, so a slide sitting slightly
   askew in its slot still looks approximate.

   ![Stage Map preview of a 4-slide vertical holder with tissue bounding boxes](../images/Docs_MultiSlide_StageMap.png)

> **Slide orientation note.** Each slot's true orientation comes from *its own
> alignment during setup*, not from the holder calibration (which only knows the
> slot center). Placing a slide label-end-reversed is a pure 180-degree rotation
> about the slot center, and a manual landmark alignment measures that rotation
> directly, so a reversed slide is still handled correctly.

### Hardware for the batch

The assignment dialog also sets the **Modality**, **Objective** and **Detector** for the
whole run, and reports underneath the status of **backgrounds**, **white balance**, and
**focus approach** calibration for that combination.

This lives here rather than in each slide's acquisition dialog for two reasons.
Calibration is keyed on (modality, objective, detector), so until those are fixed there is
nothing to check against -- previously the first point at which they were known was
slide 1's acquisition dialog, after you had already committed to a carrier and its
assignments. And every slide in the batch uses the same combination, so picking it once
removes a repeated choice from every per-slide dialog.

**Status is reported per white-balance mode, and colored per mode.** Both white
balance and background correction are checked mode by mode, and each line carries its
own color. This matters because the modes disagree in exactly the case that counts:
"Backgrounds (Per-angle): valid" in green next to "Backgrounds (Simple (90deg)):
stale" in orange tells you the mode you are about to acquire with is fine. Previously
one stale mode turned the whole block red, and there was no way to see that from the
color. A monochrome camera or a per-channel fluorescence profile shows a single
line instead, since neither splits by WB mode.

The calibration line is **advisory, not a gate** -- you may be deliberately acquiring
without background correction. It exists so that "no backgrounds for this objective" is
something you learn before the run rather than several slides into it.

**Focus approach status** reports whether autofocus has been characterised
for this modality/objective combination. Because multi-slide acquisition runs unattended,
an uncharacterised approach cannot recover from a bad landing on the first slide. The
status appears as a separate line when there is a problem:

- **Not characterised:** Run **Utilities > Focus Approach Validation** to measure the
  approach for this modality/objective. The validation measures how autofocus behaves
  on this microscope and whether surfaces (coverslips) sit before the tissue plane,
  ensuring the approach will work on tissue rather than landing on glass.
- **Stale characterisation:** The stored characterisation no longer applies because
  the selected insert's safe-Z, or imaging conditions (exposure, illumination), have changed since measurement.
  Validation is insert-specific: switching to a different slide holder, or calibrating a different safe-Z for the current holder, invalidates the record.
  Re-run the validation tool to update it, with the insert you plan to use in the batch mounted and selected in the Stage Map.
- **Failed characterisation:** The validation run completed but found a problem (e.g.
  autofocus keying on glass rather than tissue, or a coverslip sitting before focus).
  The reported reason says which; fix that before relying on unattended focus.

Your choice of modality/objective is published to the shared state, so the acquisition dialog
for each slide opens already set to it.

## Step 2 -- Run the batch

The batch progress panel is organized into collapsible sections: **Slots**
(per-slide table), **Alignment**, **Refinement**, and **Advanced / SIFT
settings**. Controls are color-coded by mode -- the **Slots** table is framed in
**green** ("one slide at a time", the per-row manual controls), and the
automated drivers are grouped in a **blue "AUTOMATED RUN"** frame at the bottom.
An **attention pulse** glows the recommended next step so you always know what to
click.

There are two ways to run, and you can mix them:

### Two-pass (walk-away) run

1. **Step 1: Set Up All Remaining** -- runs the interactive align + refine +
   tissue pass on every slot **without acquiring**. Each slot advances to
   **Set up (ready to acquire)** and remembers its acquisition settings.
2. **Step 2: Acquire All Set-Up** -- acquires every set-up slot **unattended,
   with no dialogs**, replaying each slot's settings against the alignment saved
   during setup. Before each slide is acquired, the system verifies the stored
   alignment against the sample by matching the camera to the macro image (see
   [Alignment verification](#alignment-verification-before-acquire) below). The
   acquire pass **pipelines over stitching**: a slot advances to the next as soon
   as its stage work completes, while stitching and import happen in the
   background, so later slots acquire while earlier ones stitch.

Front-load your decisions in the setup pass, then leave it running.

> **Tip:** choose **single-tile refinement** during each slot's setup -- the
> focus Z it establishes seeds that slot's first-tile autofocus in the acquire
> pass, so acquisition starts near focus instead of hunting.

#### The alignment check's focus is kept

When the alignment check before a
slide refocuses, the Z it found is written to the slide's alignment record and
used as the seed for that slide's acquisition. The check keeps a focus only at a
point where the camera matched the slide; a point over blank glass, where the
match failed, does not change the saved Z. If you run **Step 2: Acquire All
Set-Up** again without setting the slides up again (for example after a stop),
the check starts from that saved Z rather than from the one found at set-up.
Setting a slide up again measures its focus afresh and replaces it.

#### With autofocus off

When **Disable All Autofocus (Danger)** is on in
Preferences, when the run is a Z-stack and **Autofocus off for Z-stacks** is
checked under Z-Stack Options, or when it is a time-lapse and **Autofocus off for
time-lapse** is checked under Time-Lapse Options (both on by default), every tile is taken at the focus
found during set-up. Before the
unattended pass starts, **Acquire All Set-Up** compares each set-up slide's
focus points: how far apart they are in Z, highest minus lowest. If any
slide's points are further apart than half the objective's autofocus search
range (`search_range_um`; with several objectives, the smallest half-range; 15 um
when none is configured), an **Autofocus is off** dialog lists those slides, for
example `slot 4 (Slide_189): 51.8 um apart`. With the PPM 20x objective
(`search_range_um: 40`) the limit is 20 um. A slide with fewer than two focus
points cannot be checked and is never listed. The limit catches gross
disagreement only: at 20x the depth of field is about 2 um, so a slide below it
can still be out of focus on a tilted mount.

- **OK** starts the pass anyway.
- **Cancel** stops it. To turn autofocus back on, clear **Disable All Autofocus
  (Danger)** in Edit > Preferences > QuPath SCope, or clear **Autofocus off for
  Z-stacks** under Z-Stack Options for a Z-stack run, then click **Step 2: Acquire
  All Set-Up** again.

With autofocus on, nothing is asked.

### Automating the setup pass (experimental)

The setup pass is the part that still needs an operator. The preference
**Setup-pass automation** (Edit > Preferences > *QuPath SCope Multi-Slide*) can
confirm each setup dialog for you:

| Mode | Behavior |
|------|----------|
| `MANUAL` (default) | Every setup dialog waits for you. |
| `FULLY_AUTOMATIC` | Each dialog confirms its primary action after 1 second; interacting with a dialog does **not** pause it. |
| `AUTOMATIC_WITH_OVERRIDE` | Each dialog counts down, then confirms: the button it will press gets an orange outline, and the window title shows the seconds left, for example *Alignment Refinement -- auto: Continue in 7s*. Clicking or typing in the dialog cancels the countdown and gives the **rest of that slide** back to you; the next slide resumes automatically. |

Only the confirm control is ever pressed ("Collect Regions", "Set Up This Slide..." or
"Align and Acquire...", "Current Position is Accurate", "Continue") -- never Cancel, Back, or "Save MDA...".
If that control is disabled, the countdown stops rather than firing and the slide
is handed back to you.

The countdown length lives in the microscope YAML so it can differ per scope
(default 10 seconds when the key is absent):

```yaml
acquisition:
  multislide:
    auto_advance_seconds: 10
```

The mode is read when a driver starts, so changing it mid-batch takes effect at
the next **Set Up All Remaining** / **Acquire All Set-Up**. **Run Single** and
the other per-row buttons always stay manual.

**The live view is set up for you.** Both refinement dialogs (single- and multi-tile)
now prepare the microscope when they open: they start the Live Viewer if it is not
already streaming, and put the modality into its alignment reference state -- for PPM
that is the **uncrossed** angle with its calibrated exposure and gain, because the
near-extinction angles are dark by design and SIFT finds nothing in them; for
channel-based modalities it is the channel autofocus prefers. A status line reports
what was applied, and both dialogs now carry the focus/exposure reminder that the
other SIFT dialogs already had.

If that state cannot be reached -- not connected, live view will not start, or the
uncrossed exposure is not calibrated for this objective -- the dialog says so in red.
In **manual** mode you can still proceed (you may know something the check does not).
In an **automatic** mode the run stops instead: nobody is watching, and four silently
mis-aligned slides is a worse outcome than a batch that refuses to start.

**Autofocus skips are now visible.** Autofocus before an alignment step used to be
skipped silently in several cases -- not connected, no objective resolvable, or the
Live Viewer not streaming. All of these now warn. Without a live stream, the stepped wide
search runs instead of the streaming scan, so focus on a fresh slide can still be found.

**Green box detection counts down like the rest.** Until now it did not, and that was
a hard stall: the "Use This Detection" button is created disabled and only enables once
detection finishes, so an unattended batch sat on a perfectly detected box with nothing
to press it. The countdown now attaches the moment detection enables the button.

It is gated on the detector's own confidence. At 30% or above the dialog counts down and
confirms. Below that -- or when no box is found, or the detector errors -- it stops and
notifies you instead, leaving the parameter controls and **Detect Again** available. The
green box is what the whole alignment is anchored on, so auto-confirming a detection the
detector itself is unsure of is exactly the silent-wrong-result these gates exist to
prevent.

**Every tile is picked for you.** In an automatic mode no "Alignment - Select tile" dialog appears at
all -- not for the first landmark of a slide, not for single-tile refinement, and not for
each multi-tile reference point. Tiles are chosen the way an operator would: only tiles
whose full ring of 8 neighbors is present and whose center is inside the annotation are
eligible (so the camera does not land half on background), those are ranked by how much
texture they contain (SIFT needs structure), and well-separated ones are taken so the fit
is well conditioned.

This mattered more than it sounds. That selection dialog's Confirm button is created
*disabled* and only enables once it sees a tile selected in the QuPath viewer -- so no
countdown could ever have driven it. Picking the tile is what removes the stop, not
counting down on it. The multi-tile refinement panel now also drives its own **Select
tile** and **Solve & Save**, so the whole panel runs without presses.

**Where an automatic batch still stops -- and how you find out.** Two situations hand a
slide back on purpose, because proceeding would mis-align it:

| Situation | What happens |
|---|---|
| No tile qualifies (tissue thinner than three tiles across) | You are asked to pick by hand, rather than a poor tile being chosen silently |
| SIFT comes back below the confidence threshold | The refinement panel waits for you to nudge and capture; the position is never accepted unverified |

A third case is the advisory dialogs that fire when a saved alignment does not add up --
built at a different objective, flip frame unknown, source scanner unreachable from this
microscope, or an orphaned image entry. Those ask you to decide whether to continue. With
nobody there, an automatic batch does **not** count them down to "Continue" -- accepting an
unverified alignment unwatched is exactly the silent-wrong-result this feature exists to
avoid. It refuses that slide, flags it, and moves to the next one. Three slides acquired and
one flagged beats a run that stopped at slide two.

All of these send a push notification, as does a setup slot that makes no progress for 20
minutes. What happens next differs, and it is worth knowing which is which:

| Case | What the batch does |
|---|---|
| An advisory about a saved alignment | The slide is **refused** and the batch **moves on** to the next slot, which is left "In progress" for you |
| No qualifying tile, or SIFT below threshold | The slide's dialog **waits for you**. The batch does NOT advance past it -- the slide is unfinished, and finishing it is a human decision |

The second row is the one to plan around: in `AUTOMATIC_WITH_OVERRIDE` that is the intended
behavior, since the mode exists so you can take a slide over. In `FULLY_AUTOMATIC` nobody
is coming, so the run stops there until you return -- the 20-minute notification tells you,
but the remaining slides wait. Another reason to prove a batch in `AUTOMATIC_WITH_OVERRIDE`
first. Configure one under *Notifications* in preferences, or an unattended run will
wait silently. Before **Set Up All Remaining** starts, an automatic batch also checks
every pending slot for annotations and lists any that have none, since each of those
would otherwise stop the pass waiting for you to draw a region.

**The first measured point of each slide looks for tissue before focusing.** The base
transform puts that point a median 600 um from where it aimed (worst case 1.5 mm), which
often leaves the camera over blank glass -- and a focus scan there finds coverslip
contrast, or nothing, and the alignment that follows is done out of focus. Before
focusing, the microscope now checks whether it is actually on tissue and, if not, steps
outward toward the tissue in FOV-sized hops until it is. It only has to find tissue, not
the right tile: SIFT handles the rest, and has matched from 1.5 mm away.

Only the FIRST point does this -- refinement point 1 on the usual green-box route, or
landmark 1 when a slide falls back to 3-point manual alignment. The second point, corrected
by the first, lands within 26 um, so searching again would just cost time. If nothing is
found nearby, the stage goes back where it started and focusing proceeds anyway -- the
search is a help, not a gate, so failing to find tissue does not by itself stop the batch.
A small section can defeat the search while autofocus and SIFT both work fine; if they do
not, they hand the slide back themselves.

> **Still not validated for real work.** An auto-confirmed alignment accepts whatever
> position the base transform predicted, with nobody comparing it to the live view, and
> the tissue search above has **not yet been run on a microscope** -- only its geometry is
> tested. It also needs a command server new enough to know the `FINDTISS` command: update
> the server alongside the extension. If it is older, the extension notices the missing
> reply, stops asking, reconnects, and focuses from the predicted position as it did before
> -- but that costs one read timeout and a reconnect on the first slide.
> Leave `MANUAL` for real acquisition, and run a batch in `AUTOMATIC_WITH_OVERRIDE` --
> where any click hands the slide back -- before trusting `FULLY_AUTOMATIC`.

### Manual, one slot at a time

Use the **Status** dropdown to mark a slot **Done** (acquired outside the batch)
or **Skipped**, or to set a **Skipped** slot back to **Pending**. **Open**
switches to that slot's macro entry. Right-click a slot's entry name for
**Run Single**, which launches the regular workflow on that slot.

### Control buttons

- **Stop after current slide** -- halts the driver cleanly once the running
  slide finishes (an in-flight acquisition is never interrupted).
- **Abort All** (red, footer) -- stops the driver immediately and prevents
  further slides from starting. With no acquisition in flight it closes the
  panel; during an acquisition it confirms, then cancels the running acquisition
  (tiles already captured are kept, current tile discarded). The refinement
  dialog carries an equivalent **Abort Batch** button so it stays reachable when
  the refinement window covers the panel. During the alignment check before a
  slide, it ends the check before its next point.
- **Collapse / Expand** -- shrink the panel to a thin bar during alignment so it
  does not cover the Stage Map or refinement views. The panel also auto-collapses
  when you click another window during setup, and stays expanded during the
  unattended acquire pass so progress stays visible.

### Finishing

A slot advances to **Done** on a successful acquisition, or stays **In
Progress** / **Set up** if a run is canceled at a gate or hits a handled error
(so you can retry or mark it Skipped). Once every slot is **Done** or
**Skipped**, click **Finish**. A combined saturation summary is shown if any
tiles had concerning saturation during the run.

![Saturation summary for a multi-slide run: three flagged acquisitions expanded worst-first, clean ones collapsed](../images/Docs_SaturationSummary.png)

The summary covers the **whole run**, not one slide. The red banner names every
acquisition that had concerning saturation, worst-first; below it each
acquisition gets its own section, expanded for the flagged ones and collapsed
for the clean ones (here, three of seven). Within a section the tiles are sorted
by **Worst %** descending, so the first row is the worst tile in that
acquisition.

Two things are worth reading carefully:

- **The Role column separates "concerning" from "normal".** A `Low signal` row
  means saturation turned up on an image the microscope expected to be *dim* --
  on PPM, the low-transmission angles -- which is where saturation actually
  indicates a defect. Tiles that are bright because the modality expects them to
  be bright are counted separately in the collapsed **Expected bright tiles**
  row (1105 of them in the top acquisition), and are not a problem.
- **Double-click any row to drive the stage to that tile** and look at it. This
  needs a live microscope connection; the Stage X / Stage Y columns are the
  coordinates it will move to.

**Worst %** is the percentage of pixels at or above the sensor's saturation
threshold (250 for 8-bit, 64000 for 16-bit data), taken from the worst single
channel of that tile. A few percent on a handful of tiles is common; the banner
exists to make a *systematic* exposure problem obvious. Sustained high values
mean the sample exposure or illumination should come down -- see
[AUTOFOCUS.md](../AUTOFOCUS.md) for why saturation also degrades focus, and why
the automatic exposure reduction there is a stopgap rather than a fix.

After the run finishes, if the microscope configuration declares a safe Z for the
insert/modality combination used in this run, a **Safe-Z Clearance** notification
may appear. This is a maintenance signal about the stage insert, not a data
problem. It reports when:
- **Focus positions on both sides of the safe Z** — the retraction point sits
  inside the range of sample planes (serious case). The sample plane may have
  drifted past the retraction point, so the objective risks collision on future
  runs.
- **Closest focus within 50 µm of the safe Z** — clearance is shrinking. The
  sample plane is drifting toward the retraction point.

Both conditions recommend re-measuring the safe Z for this insert before running
unattended focus on subsequent batches. See [PREFERENCES > Safe Z](../PREFERENCES.md#safe-z-retraction-point)
for configuration details.

## Alignment during multi-slide runs

By default, **every slide is aligned fresh** on each batch pass -- a saved
per-slide alignment is never reused, because a slide's position in a holder
depends on its current mount and a prior single-slide alignment is meaningless
for the holder. Fresh alignment works one of two ways:

- **Primary path:** re-detect tissue with the green-box + scanner-preset path.
  The scanner preset supplies optical orientation/scale (calibrated at setup),
  and the holder's per-slot center calibration provides a rough auto-move near
  the first tile.
- **Fallback path:** if no usable scanner preset exists, fall back to the full
  3-point manual landmark alignment (which establishes position AND rotation).

A **refinement** step then corrects the per-slot position and captures focus Z
for unattended acquisition:

- **Single-tile** corrects the offset only (fast; cannot fix a slide sitting
  rotated in its slot).
- **Multi-tile** captures 2+ spread reference tiles and solves a rotation +
  scale correction, keeping alignment accurate across the whole slide. For a
  vertical holder (e.g. `quad_v`) slides sit loosely and can rotate, so the
  dialog **defaults to Multi-tile** for these holders; horizontal inserts and
  single vertical slides default to single-tile. If acquisition is accurate near
  one spot but drifts with distance after a single-tile refine, switch that slot
  to multi-tile.

  ![Multi-tile refinement panel with numbered SIFT steps](../images/Docs_MultiTileRefinement.png)

- **Autofocus on slot jump** (Advanced / SIFT settings, default on) autofocuses
  after the stage jumps to each refinement tile, before the capture pane
  appears. This is a full focus search, not a drift check, because a slot jump can
  land far from the previous slide's focus. If it finds no focus, the status
  reads "Focus failed -- align manually", Z goes back to where the search started,
  and that Z is not kept as this slide's focus. While slot-jump autofocus is running, the Live Viewer's
  stage-movement controls (arrows, joystick, go-to-centroid) are locked to
  prevent accidental stage bumps mid-scan; the Autofocus button becomes a
  "Cancel Autofocus" toggle (red background) so you can abort the scan if needed
  (Z is restored to the pre-scan position on cancel). Single-tile refinement runs
  the same autofocus before its dialog opens. Every such scan also opens a small
  **Autofocus** window with the live focus curve and a **Cancel autofocus** button,
  so it can be canceled even with the Live Viewer closed. Either Cancel stops the whole
  autofocus, including a cancel pressed while it is still searching for tissue: the
  focus then does not start. Both buttons then read "Canceling..." until it has stopped.
  The refocus after **Auto-Align** moves the stage at a refinement point has the same
  two Cancels. Until the sweep ends the
  window shows "Scanning... stage at Z ..." with the stage's current Z, updated about
  twice a second, because the focus curve appears only when each sweep finishes (on
  a slide change the approach sweep can take about 40 s).

The setup pass writes a fresh per-slide alignment JSON specific to that slide's
position in the current holder, and records which stage insert it was made on.
If you switch stage inserts, an old alignment from a different insert is detected
and treated as invalid, and the dialog recommends fresh refinement.

> **TEST-ONLY alignment reuse.** The preference **Reuse saved alignment (TESTING
> ONLY)** makes the batch reuse each slot's saved alignment instead of
> re-deriving it. This is **UNSAFE for real acquisition** -- it assumes every
> slide is still mounted exactly as when its alignment was captured. Slots with
> no valid saved alignment fall back to fresh alignment, and so does a slot whose
> saved alignment places the slide in a different slot. See
> [Preferences](../PREFERENCES.md) for when to enable it.

## Stage limits and stopped slides

During **Set Up All**, once a slide's alignment is saved, its tile grid is checked against the
stage limits (`stage.limits`). If a region reaches past them, a dialog names it and asks whether
to continue; **Cancel** leaves that slot to fix (move or shrink the annotation). A slot near the
end of the stage can be partly unreachable: on the PPM quad_v holder, slot 4 extends to stage X
-60207 um while the stage stops at -56723 um. The acquire pass repeats the check without a
dialog and only logs and notifies.

If a slide still stops part way, the batch moves on to the next slide and the stopped region's
tiles are held, not deleted: a notification and a **Held tiles** window ask whether to stitch
them like a normal acquisition or delete them. See TROUBLESHOOTING, "Tiles held after a run
stopped".

## Estimated run time

The panel shows a live whole-batch time estimate. Before setup it reads "set up
slides to see an estimate"; after **Step 1** it shows total slides and tiles with
a "(measured timing)" or "(rough -- no measured timing yet)" qualifier; during
**Step 2** it updates live with a "Remaining ~Xs of ~Ys" line. The estimate is
**annotation-aware** -- each region incurs a startup overhead (~6 s for a region
move + focus pass), so many small regions cost more than one large region at
equal tile count. It uses the learned per-file wall-clock cost when available
(self-calibrating after every run) and a conservative fallback otherwise. Tiles
are counted the way the tiler makes them, only those touching each annotation's
shape rather than a grid over its bounding box, from the annotations as last
saved in the project.

## Alerts

Per-slide completion alerts (system beep + toast) are sent as each slide
finishes, and a batch-complete push notification is sent once all stitching is
done. If the run stops early (an alignment check fails or the stage position is
not trustworthy), an urgent push, "Multi-Slide Run Stopped", is sent at once. A
batch that did not acquire every slide reports "Finished Early" instead of "Run
Complete". Push notifications require ntfy.sh configured in
[Communication Settings](server-connection.md); see
[Alerts](../PREFERENCES.md#alerts-qupath-scope-alerts).

### Stage position alert: "Stage position is not trustworthy"

A batch that halts with this alert has detected that the stage's reported
position and the coordinates in use disagree: the stage was reported well
outside the region being acquired, for several samples running. The region's
acquisition is canceled and the rest of the pass is halted.

**What it means.** A Prior controller has no absolute reference and nothing to
home to. One that restarts resumes with position 0,0 wherever it is standing,
and from then on moves exactly where commanded and reports exactly that -- so no
check that compares a commanded position against the position reported after the
move can see it. That is the most likely explanation; a stage that physically
failed to reach a commanded position looks the same from here.

The check uses the region's own bounding box rather than the slide's, because a
slide box can straddle the stage origin -- slot 2 of the PPM quad holder does --
which would make a re-zeroed controller reporting 0,0 look like it was sitting
legally on the slide. It allows a 2 mm margin for the autofocus tissue search,
and ignores the first 30 seconds after a region starts, which is when the stage
is still traveling to it. It also accepts the stage within 2 mm of where the
run's background was collected (`context.stage_xy_um` in its
`background_settings.yml`), where the LC-PolScope background drift correction
goes during the run.

The same check runs in a single-slide Acquire from Existing Image. There the
progress window, the error dialog and the **Held tiles** window give this
reason, not "canceled by user".

**Why the whole pass stops.** Every slide's alignment was measured against the
old origin, so acquiring the remaining ones would image the wrong part of each.

**To recover.** Re-establish the origin at the calibration fiducial (the full
procedure is in [Troubleshooting](../TROUBLESHOOTING.md)), then run **Set Up All
Remaining** to re-measure every alignment against the corrected origin. Do not
reach for **Acquire All Set-Up**: those alignments are the ones measured against
the old origin.

The alert is re-armed whenever you start a pass, so a second alert is a second
detection rather than an echo of the first.

### Alignment verification alert: "Alignment could not be confirmed"

Before each slide in the acquire pass, the system verifies the stored alignment
by matching the camera against the macro image, to confirm the slide is still
positioned where its alignment says it is. If verification fails, the batch stops.

**Why this check exists.** A Prior stage is open-loop: it reports the step count
it was given, so a commanded position and the reported position always agree
whether or not the stage actually traveled that far. Logging shows a provably
clean counter over 34 hours while three of four slides came out offset by
millimetres. Nothing that asks the controller where it is can see that; only
matching against the sample can.

**Four outcomes:**

| Outcome | Meaning | Action |
|---------|---------|--------|
| **Confirmed** | Matched within one camera field diagonal | Acquire normally |
| **Misaligned** | Matched, but further than one field diagonal away | Stop the batch; the sample is not where this alignment says it is |
| **Unconfirmed** | Could not match at any of three points | Stop the batch; nothing recognizable is under the objective (consistent with a large displacement, but also with a blank or badly defocused field) |
| **Not checked** | The check failed with an error at every point before it measured anything (for example, the microscope stopped answering) | Stop the batch; this says nothing about the alignment. Get the microscope answering again and run **Acquire All Set-Up** again. The slides do not need setting up again |

**Empty points.** The check refocuses at each point it measures, with a short
search around the slide's focus from set-up. If that search finds nothing to
focus on, the point is usually blank glass: the check matches there at the
slide's focus Z and moves on to the next point. It does not run the long
retract-and-approach scan, which is kept for a slide whose focus is not known
yet.

**Canceling the check.** While each point's focus runs,
the Live Viewer's Autofocus button reads **Cancel Autofocus**,
and a small **Autofocus** window with a **Cancel autofocus** button is open. Canceling the
focus stops the search and the check matches at the Z the stage is at; it does
not start the longer retract-and-approach scan. **Abort All** during the check
stops it before its next point and ends the run, with no slide's focus saved.

The tolerance is one camera field diagonal, computed from the FOV the microscope
config declares for the objective in use -- about 446 µm at 20x on PPM. Beyond one
diagonal the field the acquisition would image does not overlap the field the
alignment intended, so the tissue is not there at all; and it scales with the
objective, where a fixed number tuned at 20x would be wrong at 10x. For scale, a
refined alignment's residual on that run was 20-40 µm.

**When the batch stops.** Both MISALIGNED and UNCONFIRMED stop the run, because
every slide in the batch was aligned in the same frame. One slide failing to
confirm means the rest are suspect too. A stopped batch does not resume.

**If you would rather see the numbers before it stops anything.** The preference
**Check alignment against the sample before acquiring** (Edit > Preferences > QuPath SCope Multi-Slide) has three modes:

- **`halt`** (default) -- Stop the batch on confirmation failure.
- **`warn`** -- Measure and report, but acquire anyway. Use this for the first
  few runs if you want to see what the numbers look like on your rig before the
  check stops anything.
- **`off`** -- No check.

**How to recover.** Check the live image:

- If it is in focus and on tissue, the stage is not where it reports, or the
  alignment was measured in the wrong frame. Set the slides up again before
  acquiring.
- If the live image is blank or badly defocused, check the stage and objective,
  then re-run alignment. The verification alert will distinguish a measured
  disagreement (MISALIGNED) from a failure to match (UNCONFIRMED) so you know
  which to check first.

Costs about a minute per slide, against acquisitions of several hours. Only the
first region of each slide is checked, not every region. See [PREFERENCES >
Check alignment against the sample before acquiring](../PREFERENCES.md#check-alignment-against-the-sample-before-acquiring)
for the full technical details and tolerance rationale.

## Provenance and recovery

Each assigned entry gets `slide_position`, `slide_carrier`, and `ms_run_id`
metadata so a run is auditable and partial runs are recoverable after a crash.

## See Also

- [Existing Image Acquisition](existing-image-acquisition.md) -- the per-slide
  workflow this batches over
- [Stage Map](stage-map.md) -- live placement preview and slot calibration
- [Stage carrier schema](../developer/CARRIER_SCHEMA.md) -- defining a
  multi-slide holder
- [Workflows Guide](../WORKFLOWS.md) -- the full narrative version of this
  workflow
