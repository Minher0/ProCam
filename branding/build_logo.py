#!/usr/bin/env python3
"""ProCam identity: builds every logo master from one construction (no dependencies).

The mark, "Bord net": a subject in focus (solid disk) whose sharp edge is lit by a
peaking arc, the way ProCam's focus peaking draws it.

Construction, on a 256 grid:
  disk r 70 · gap 16 · arc 24 thick (ri 86, ro 110) · arc from 240° to 15° (screen angles,
  clockwise) with round caps · whole mark centred on its bounding box, lifted 2 units
  (optical centre). Small-size cut (<= 32 px): disk r 64 · gap 22 · arc 30.
  Reversed (on dark): disk r 69, arc 23 thick, to offset irradiation.

Run:  python3 branding/build_logo.py      (writes branding/svg/ and the app's vector drawables)
"""
import math
import os

ROOT = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(ROOT, "..", "app", "src", "main", "res", "drawable")

INK = "#111111"          # on light backgrounds
PAPER = "#F5F5F7"        # on dark backgrounds
PEAKING = "#9FE870"       # the arc, on dark: the colour of an edge lit by focus peaking (14.3:1 on black)
PEAKING_DEEP = "#427C1D"  # the arc, on light (5.1:1 on white)

A0, A1 = 240.0, 375.0


def f(v):
    return f"{v:.2f}".rstrip("0").rstrip(".")


def pt(cx, cy, r, a):
    t = math.radians(a)
    return cx + r * math.cos(t), cy + r * math.sin(t)


def circle(cx, cy, r, cw=True):
    s = 1 if cw else 0
    return (f"M{f(cx - r)} {f(cy)}A{f(r)} {f(r)} 0 1 {s} {f(cx + r)} {f(cy)}"
            f"A{f(r)} {f(r)} 0 1 {s} {f(cx - r)} {f(cy)}Z")


def ring(cx, cy, ro, ri):
    return circle(cx, cy, ro) + circle(cx, cy, ri, cw=False)


def rect(x0, y0, x1, y1):
    return f"M{f(x0)} {f(y0)}H{f(x1)}V{f(y1)}H{f(x0)}Z"


def band(cx, cy, ro, ri, a0, a1, round_caps=False):
    """Thick arc, clockwise on screen from a0 to a1 (degrees)."""
    large = 1 if (a1 - a0) % 360 > 180 else 0
    ox0, oy0 = pt(cx, cy, ro, a0)
    ox1, oy1 = pt(cx, cy, ro, a1)
    ix0, iy0 = pt(cx, cy, ri, a0)
    ix1, iy1 = pt(cx, cy, ri, a1)
    c = (ro - ri) / 2
    cap1 = f"A{f(c)} {f(c)} 0 0 1 {f(ix1)} {f(iy1)}" if round_caps else f"L{f(ix1)} {f(iy1)}"
    cap0 = f"A{f(c)} {f(c)} 0 0 1 {f(ox0)} {f(oy0)}" if round_caps else ""
    return (f"M{f(ox0)} {f(oy0)}A{f(ro)} {f(ro)} 0 {large} 1 {f(ox1)} {f(oy1)}{cap1}"
            f"A{f(ri)} {f(ri)} 0 {large} 0 {f(ix0)} {f(iy0)}{cap0}Z")


class Mark:
    """The mark's geometry in a 256 box: disk centre, radii, and its two paths."""

    def __init__(self, r=70.0, gap=16.0, th=24.0, size=256.0, lift=2.0):
        ri = r + gap
        ro = ri + th
        pts = [(math.cos(math.radians(a)) * r, math.sin(math.radians(a)) * r) for a in range(0, 360, 2)]
        a = A0
        while a <= A1:
            pts.append(pt(0, 0, ro, a))
            a += 1
        for a in (A0, A1):  # round caps
            x, y = pt(0, 0, ri + th / 2, a)
            pts += [(x + th / 2 * math.cos(math.radians(k)), y + th / 2 * math.sin(math.radians(k))) for k in range(0, 360, 10)]
        xs = [p[0] for p in pts]
        ys = [p[1] for p in pts]
        self.cx = size / 2 - (min(xs) + max(xs)) / 2
        self.cy = size / 2 - (min(ys) + max(ys)) / 2 - lift
        self.r, self.ri, self.ro = r, ri, ro
        self.points = [(x + self.cx, y + self.cy) for x, y in pts]

    @property
    def disk(self):
        return circle(self.cx, self.cy, self.r)

    @property
    def arc(self):
        return band(self.cx, self.cy, self.ro, self.ri, A0, A1, round_caps=True)

    def body(self, ink, accent):
        return f'<path fill="{ink}" d="{self.disk}"/><path fill="{accent}" d="{self.arc}"/>'


MASTER = Mark()
SMALL = Mark(r=64.0, gap=22.0, th=30.0)
REVERSED = Mark(r=69.0, gap=17.0, th=23.0)

# ---- Wordmark "procam": geometric lowercase built from the same circles -------------------
H, S, RO = 120.0, 24.0, 61.5   # x-height, stem, round outer radius (1.5 overshoot)
RI = RO - 25.0                 # round strokes a touch heavier than stems
DESC = 44.0


def _p(x):
    return rect(x, 0, x + S, H + DESC) + ring(x + RO, H / 2, RO, RI), 2 * RO


def _r(x):
    return rect(x, 0, x + S, H) + band(x + RO, H / 2, RO, RI, 180, 300), RO + RO * math.cos(math.radians(300))


def _o(x):
    return ring(x + RO, H / 2, RO, RI), 2 * RO


def _c(x):
    return band(x + RO, H / 2, RO, RI, 48, 312), RO + RO * math.cos(math.radians(48))


def _a(x):
    return ring(x + RO, H / 2, RO, RI) + rect(x + 2 * RO - S, 0, x + 2 * RO, H), 2 * RO


def _m(x):
    ra = 44.0
    d = rect(x, ra, x + S, H) + band(x + ra, ra, ra, ra - S, 180, 360)
    x2 = x + 2 * ra - S
    d += rect(x2, ra, x2 + S, H) + band(x2 + ra, ra, ra, ra - S, 180, 360)
    x3 = x2 + 2 * ra - S
    d += rect(x3, ra, x3 + S, H)
    return d, x3 + S - x


def wordmark():
    """Path of "procam" on y 0..120 (x-height), p descender to 164. Returns (d, width)."""
    gaps = {"p": 16, "r": 8, "o": 14, "c": 12, "a": 18}
    fns = {"p": _p, "r": _r, "o": _o, "c": _c, "a": _a, "m": _m}
    x, parts = 0.0, []
    for ch in "procam":
        d, w = fns[ch](x)
        parts.append(d)
        x += w + gaps.get(ch, 0)
    return "".join(parts), x


def svg(w, h, body, title):
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {f(w)} {f(h)}" width="{f(w)}" '
            f'height="{f(h)}" role="img" aria-labelledby="title"><title id="title">{title}</title>{body}</svg>\n')


def horizontal(mark, ink, accent):
    """Symbol, then the wordmark with its x-height centred on the disk; equal 8-unit side margins."""
    wm, ww = wordmark()
    k, gap, pad = 0.8, 40.0, 8.0
    left = min(x for x, _ in mark.points)
    right = max(x for x, _ in mark.points)
    sx = pad - left
    tx, ty = sx + right + gap, mark.cy - H * k / 2
    width = math.ceil(tx + ww * k + pad)
    body = (f'<g id="symbol" transform="translate({f(sx)} 0)">{mark.body(ink, accent)}</g>'
            f'<g id="wordmark" transform="translate({f(tx)} {f(ty)}) scale({k})"><path fill="{ink}" d="{wm}"/></g>')
    return svg(width, 256, body, "ProCam logo")


def stacked(mark, ink, accent):
    """Symbol above the wordmark, both centred; 16-unit margins all round."""
    wm, ww = wordmark()
    k, pad, gap = 0.6, 16.0, 36.0
    top = min(y for _, y in mark.points)
    bottom = max(y for _, y in mark.points)
    w = float(math.ceil(max(256.0, ww * k + 2 * pad)))
    sx, sy = (w - 256) / 2, pad - top
    ty = sy + bottom + gap
    body = (f'<g id="symbol" transform="translate({f(sx)} {f(sy)})">{mark.body(ink, accent)}</g>'
            f'<g id="wordmark" transform="translate({f((w - ww * k) / 2)} {f(ty)}) scale({k})"><path fill="{ink}" d="{wm}"/></g>')
    return svg(w, math.ceil(ty + (H + DESC) * k + pad), body, "ProCam logo")


def word(ink):
    wm, ww = wordmark()
    return svg(math.ceil(ww + 16), H + DESC + 16, f'<g transform="translate(8 8)"><path fill="{ink}" d="{wm}"/></g>', "ProCam wordmark")


# ---- Android vector drawables ------------------------------------------------------------
def android_vector(paths, size_dp, viewport, comment):
    body = "".join(
        f'\n    <path android:fillColor="{c}"\n        android:pathData="{d}" />' for c, d in paths)
    return (f'<?xml version="1.0" encoding="utf-8"?>\n<!-- {comment} Generated by branding/build_logo.py. -->\n'
            f'<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            f'    android:width="{size_dp}dp" android:height="{size_dp}dp"\n'
            f'    android:viewportWidth="{f(viewport)}" android:viewportHeight="{f(viewport)}">{body}\n</vector>\n')


def fitted(mark, viewport, radius):
    """Mark scaled so every point lies within `radius` of the viewport centre (adaptive-icon safe zone)."""
    c = viewport / 2
    far = max(math.hypot(x - 128, y - 128) for x, y in mark.points)
    k = radius / far
    m = Mark.__new__(Mark)
    m.cx = c + (mark.cx - 128) * k
    m.cy = c + (mark.cy - 128) * k
    m.r, m.ri, m.ro = mark.r * k, mark.ri * k, mark.ro * k
    m.points = []
    return m


def write(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w") as fh:
        fh.write(text)


def main():
    out = os.path.join(ROOT, "svg")
    write(f"{out}/procam-symbol.svg", svg(256, 256, MASTER.body(INK, PEAKING_DEEP), "ProCam symbol"))
    write(f"{out}/procam-symbol-dark.svg", svg(256, 256, REVERSED.body(PAPER, PEAKING), "ProCam symbol, on dark"))
    write(f"{out}/procam-symbol-small.svg", svg(256, 256, SMALL.body(INK, PEAKING_DEEP), "ProCam symbol, small sizes"))
    write(f"{out}/procam-symbol-small-dark.svg", svg(256, 256, SMALL.body(PAPER, PEAKING), "ProCam symbol, small sizes, on dark"))
    write(f"{out}/procam-symbol-black.svg", svg(256, 256, MASTER.body(INK, INK), "ProCam symbol, one colour"))
    write(f"{out}/procam-horizontal.svg", horizontal(MASTER, INK, PEAKING_DEEP))
    write(f"{out}/procam-horizontal-dark.svg", horizontal(REVERSED, PAPER, PEAKING))
    write(f"{out}/procam-stacked.svg", stacked(MASTER, INK, PEAKING_DEEP))
    write(f"{out}/procam-stacked-dark.svg", stacked(REVERSED, PAPER, PEAKING))
    write(f"{out}/procam-wordmark.svg", word(INK))
    write(f"{out}/procam-wordmark-dark.svg", word(PAPER))
    # App icon master: reversed mark on black, 66 % of the tile.
    tile = (f'<rect width="256" height="256" rx="56" fill="#000000"/>'
            f'<g transform="translate(128 128) scale(0.66) translate(-128 -128)">{REVERSED.body(PAPER, PEAKING)}</g>')
    write(f"{out}/procam-app-icon.svg", svg(256, 256, tile, "ProCam app icon"))
    # Favicon: the small-size cut, larger on its tile, so it reads on light and dark tabs alike.
    fav = (f'<rect width="256" height="256" rx="56" fill="#000000"/>'
           f'<g transform="translate(128 128) scale(0.8) translate(-128 -128)">{SMALL.body(PAPER, PEAKING)}</g>')
    write(f"{out}/procam-favicon.svg", svg(256, 256, fav, "ProCam favicon"))

    # Adaptive icon: 108 dp canvas, the mark inside the 66 dp safe circle (radius 24: the 48 dp keyline circle).
    fg = fitted(REVERSED, 108, 24.0)
    write(f"{RES}/ic_launcher_foreground.xml", android_vector(
        [(PAPER, fg.disk), (PEAKING, fg.arc)], 108, 108, "ProCam mark: a sharp edge lit by focus peaking."))
    write(f"{RES}/ic_launcher_monochrome.xml", android_vector(
        [("#FFFFFF", fg.disk), ("#FFFFFF", fg.arc)], 108, 108, "ProCam mark, one colour (themed icons)."))
    # The mark on its own, for in-app use (24 dp grid, full bleed).
    inapp = fitted(REVERSED, 24, 11.5)
    write(f"{RES}/procam_mark.xml", android_vector(
        [(PAPER, inapp.disk), (PEAKING, inapp.arc)], 24, 24, "ProCam mark."))
    print("ok")


if __name__ == "__main__":
    main()
