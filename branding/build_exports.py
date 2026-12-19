#!/usr/bin/env python3
"""ProCam identity: one-colour exports and web icons, from build_logo.py's construction.

Writes the SVGs of branding/export/ and branding/export/web/, then rasterises them with the
Chromium that Playwright drives (node branding/rasterize.mjs) and packs favicon.ico with
ImageMagick.

Run after build_logo.py:  python3 branding/build_exports.py
"""
import json
import os
import subprocess

import build_logo as L

ROOT = os.path.dirname(os.path.abspath(__file__))
EXPORT = os.path.join(ROOT, "export")
WEB = os.path.join(EXPORT, "web")


def tile(mark, scale, rounded):
    rx = ' rx="56"' if rounded else ""
    return (f'<rect width="256" height="256"{rx} fill="#000000"/>'
            f'<g transform="translate(128 128) scale({scale}) translate(-128 -128)">{mark.body(L.PAPER, L.PEAKING)}</g>')


def main():
    jobs = []

    def out(path, text, *pngs):
        L.write(path, text)
        for size, png in pngs:
            jobs.append({"svg": path, "png": png, "size": size})

    # One colour: black, white, the accent and its deep shade (no black or white tile).
    for name, colour in [("black", "#000000"), ("white", "#ffffff"), (f"mono-{L.PEAKING[1:].lower()}", L.PEAKING),
                         (f"mono-{L.PEAKING_DEEP[1:].lower()}", L.PEAKING_DEEP)]:
        base = f"{EXPORT}/procam-symbol-{name}"
        out(f"{base}.svg", L.svg(256, 256, L.MASTER.body(colour, colour), "ProCam symbol"),
            (512, f"{base}-512.png"), (64, f"{base}-64.png"))
    # Web: square tiles on black (the platforms round them), the maskable one with room to crop.
    out(f"{WEB}/icon.svg", L.svg(256, 256, tile(L.REVERSED, 0.66, False), "ProCam icon"),
        (512, f"{WEB}/icon-512.png"), (192, f"{WEB}/icon-192.png"), (180, f"{WEB}/apple-touch-icon.png"))
    out(f"{WEB}/maskable.svg", L.svg(256, 256, tile(L.REVERSED, 0.53, False), "ProCam maskable icon"),
        (512, f"{WEB}/maskable-512.png"))
    out(f"{WEB}/favicon.svg", L.svg(256, 256, tile(L.SMALL, 0.8, True), "ProCam favicon"),
        (16, f"{WEB}/favicon-16.png"), (32, f"{WEB}/favicon-32.png"), (48, f"{WEB}/favicon-48.png"))

    job_file = os.path.join(ROOT, ".raster-jobs.json")
    with open(job_file, "w") as fh:
        json.dump(jobs, fh)
    try:
        subprocess.run(["node", os.path.join(ROOT, "rasterize.mjs"), job_file], check=True)
    finally:
        os.remove(job_file)
    for f in ("icon.svg", "maskable.svg"):
        os.remove(os.path.join(WEB, f))
    subprocess.run(["convert", f"{WEB}/favicon-16.png", f"{WEB}/favicon-32.png", f"{WEB}/favicon-48.png", f"{WEB}/favicon.ico"], check=True)
    # apple-touch-icon has no transparency.
    subprocess.run(["convert", f"{WEB}/apple-touch-icon.png", "-background", "black", "-alpha", "remove", "-alpha", "off",
                    f"{WEB}/apple-touch-icon.png"], check=True)
    print("ok")


if __name__ == "__main__":
    main()
