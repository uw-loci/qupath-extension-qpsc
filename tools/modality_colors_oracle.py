#!/usr/bin/env python3
"""Writes the test oracle for ModalityColors.java from the Python color rule.

The rule itself is NOT copied here: it is imported from the GUI-redesign mock-up's
modality_colors.py (which in turn loads its color math from the instrument-panel-ui skill's
cvd_check.py), so the Java port is checked against the code the design was approved on.
The only addition is suggest_with_taken(): the same farthest-point loop as suggest(), with
extra occupied colors (the primary accent), which the approved design asked for.

Usage:
  python3 tools/modality_colors_oracle.py [path/to/modality_colors.py]
Writes src/test/resources/qupath/ext/qpsc/ui/style/modality_colors_oracle.json.
"""
import importlib.util
import json
import os
import sys

DEFAULT = os.path.expanduser("~/QPSC_Project/qupath-work/gui_redesign_2026-12-12/src/modality_colors.py")
OUT = os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    "..",
    "src/test/resources/qupath/ext/qpsc/ui/style/modality_colors_oracle.json",
)

# The primary accent of qpsc.css (-q-accent), per theme. Counted as taken by Suggest.
ACCENT = {"light": "#2D5AA0", "dark": "#7FB0F5"}


def load(path):
    spec = importlib.util.spec_from_file_location("modality_colors", path)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def suggest_with_taken(mc, existing, taken, tones=(0, 1), step=2):
    occupied = [mc.NEUTRAL] + list(taken) + [mc.colors_of(s) for s in existing]
    best = None
    for tone in tones:
        for hue in range(0, 360, step):
            cand = mc.colors_of((hue, tone))
            score = min(mc.pair_score(cand, o) for o in occupied)
            if best is None or score > best[0] + 1e-9:
                best = (score, (hue, tone))
    return best[1], best[0]


def main():
    path = sys.argv[1] if len(sys.argv) > 1 else DEFAULT
    mc = load(path)
    themes = list(mc.THEMES)

    derive = []
    for hue in range(360):
        for kind in (0, 1, "band"):
            for t in themes:
                derive.append([hue, str(kind), t, mc.derive(hue, kind, t)])

    text_on = {}
    for _, _, _, hx in derive:
        text_on[hx] = mc.text_on(hx)

    # Rule 2 exactly as the mock-up ran it: seed hue 330 tone 0, then suggestions, no accent.
    stored = [(330, 0)]
    while len(stored) < 9:
        s, _ = mc.suggest(stored, (0, 1))
        stored.append(s)
    mock_rows = []
    for i, s in enumerate(stored):
        c = mc.colors_of(s)
        mock_rows.append(
            dict(
                name="M%d" % (i + 1),
                hue=s[0],
                tone=s[1],
                light=c["light"],
                dark=c["dark"],
                contrast_light=mc.surface_contrast(c["light"], "light"),
                contrast_dark=mc.surface_contrast(c["dark"], "dark"),
            )
        )
    worst = {}
    for n in (3, 5, 7, 9):
        _, w = mc.report(stored[:n], ["M%d" % (i + 1) for i in range(n)])
        worst[str(n)] = {t: {k: [v[0], v[1]] for k, v in w[t].items()} for t in w}

    # Production sequence: nothing stored yet, neutral and accent taken.
    prod = []
    scores = []
    while len(prod) < 9:
        s, sc = suggest_with_taken(mc, prod, [ACCENT])
        prod.append(s)
        scores.append(sc)

    # Pair separations for a few fixed pairs (all four vision types).
    pairs = []
    for a, b in [("#B054AA", "#479226"), ("#738800", "#479226"), ("#2F3339", "#005887"), ("#F5F9FF", "#9ED5FF")]:
        pairs.append([a, b, mc.separation(a, b)])

    worst_band = None
    for theme in themes:
        for tone in (0, 1):
            for hue in range(360):
                fill = mc.band(hue, tone, theme)
                c = mc.contrast(mc.text_on(fill), fill)
                if worst_band is None or c < worst_band[0]:
                    worst_band = (c, theme, hue, tone, fill)
    worst_line = None
    for theme in themes:
        for tone in (0, 1):
            for hue in range(360):
                hx = mc.derive(hue, tone, theme)
                c = mc.surface_contrast(hx, theme)
                if worst_line is None or c < worst_line[0]:
                    worst_line = (c, theme, hue, tone, hx)

    out = dict(
        source=os.path.abspath(path),
        neutral=mc.NEUTRAL,
        accent=ACCENT,
        derive=derive,
        text_on=text_on,
        mock_rule2=dict(rows=mock_rows, worst=worst),
        production=dict(stored=prod, scores=scores),
        pairs=pairs,
        worst_band=list(worst_band),
        worst_line=list(worst_line),
    )
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w") as f:
        json.dump(out, f, indent=0)
    print("wrote", os.path.normpath(OUT))
    print("production sequence:", prod)
    print("worst band text %.2f, worst line %.2f" % (worst_band[0], worst_line[0]))


if __name__ == "__main__":
    main()
