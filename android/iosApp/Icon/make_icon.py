#!/usr/bin/env python3
"""Renders the iOS app icon and About logo from the Android launcher icon (one drawing for both platforms).

    python3 iosApp/Icon/make_icon.py        # from android/, on a Mac (uses Quick Look to render SVG)

Reads app/src/main/res/drawable/ic_launcher_foreground.xml and the brand colours, writes an SVG per image and
renders it to PNG into iosApp/iosApp/Assets.xcassets. Handles what that drawable uses: nested groups (translate,
scale about a pivot), fill/stroke colours (#RRGGBB or @color/…), fillAlpha, fillType, strokeWidth, strokeLineCap.
Stdlib only.
"""
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

ANDROID = Path(__file__).resolve().parents[2]
RES = ANDROID / "app/src/main/res"
ASSETS = ANDROID / "iosApp/iosApp/Assets.xcassets"
NS = "{http://schemas.android.com/apk/res/android}"

# (output PNG, size in px, visible part of the 108-unit canvas). The app icon shows what an Android launcher shows
# (the middle 72); the About logo leaves more yellow around the bus, as Android's About screen does.
OUTPUTS = [
    (ASSETS / "AppIcon.appiconset/AppIcon.png", 1024, (18, 72)),
    (ASSETS / "Logo.imageset/Logo.png", 512, (9, 90)),
]


def colors():
    root = ET.parse(RES / "values/colors.xml").getroot()
    return {c.get("name"): c.text.strip() for c in root.iter("color")}


def color(value, palette):
    v = value.strip()
    if v.startswith("@color/"):
        v = palette[v[len("@color/"):]]
    if len(v) == 9:  # #AARRGGBB → colour + opacity
        return "#" + v[3:], int(v[1:3], 16) / 255
    return v, 1.0


def to_svg(el, palette, depth=0):
    tag = el.tag
    pad = "  " * (depth + 1)
    if tag == "group":
        a = lambda k, d: float(el.get(NS + k, d))
        tx, ty = a("translateX", 0), a("translateY", 0)
        sx, sy = a("scaleX", 1), a("scaleY", 1)
        px, py = a("pivotX", 0), a("pivotY", 0)
        # Android: translate, then scale about the pivot.
        tf = "translate(%g,%g) translate(%g,%g) scale(%g,%g) translate(%g,%g)" % (tx, ty, px, py, sx, sy, -px, -py)
        inner = "".join(to_svg(c, palette, depth + 1) for c in el)
        return '%s<g transform="%s">\n%s%s</g>\n' % (pad, tf, inner, pad)
    if tag == "path":
        attrs = ['d="%s"' % " ".join(el.get(NS + "pathData").split())]
        fill = el.get(NS + "fillColor")
        if fill:
            c, alpha = color(fill, palette)
            alpha *= float(el.get(NS + "fillAlpha", 1))
            attrs += ['fill="%s"' % c, 'fill-opacity="%g"' % alpha]
            if el.get(NS + "fillType") == "evenOdd":
                attrs.append('fill-rule="evenodd"')
        else:
            attrs.append('fill="none"')
        stroke = el.get(NS + "strokeColor")
        if stroke:
            c, alpha = color(stroke, palette)
            attrs += ['stroke="%s"' % c, 'stroke-opacity="%g"' % alpha,
                      'stroke-width="%s"' % el.get(NS + "strokeWidth", "1"),
                      'stroke-linecap="%s"' % el.get(NS + "strokeLineCap", "butt")]
        return "%s<path %s/>\n" % (pad, " ".join(attrs))
    return ""


def svg(origin, extent, palette):
    vector = ET.parse(RES / "drawable/ic_launcher_foreground.xml").getroot()
    body = "".join(to_svg(c, palette) for c in vector)
    return ('<svg xmlns="http://www.w3.org/2000/svg" width="1024" height="1024" viewBox="%g %g %g %g">\n'
            '  <rect x="0" y="0" width="108" height="108" fill="%s"/>\n%s</svg>\n'
            % (origin, origin, extent, extent, palette["brand"], body))


def render(svg_text, out, size, tmp):
    src = Path(tmp) / (out.stem + ".svg")
    src.write_text(svg_text)
    subprocess.run(["qlmanage", "-t", "-s", str(size), "-o", tmp, str(src)], check=True,
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    png = Path(tmp) / (src.name + ".png")
    # App icons must not have an alpha channel: through JPEG (no alpha) at full quality, back to PNG.
    jpg = Path(tmp) / (out.stem + ".jpg")
    subprocess.run(["sips", "-s", "format", "jpeg", "-s", "formatOptions", "100", str(png), "--out", str(jpg)],
                   check=True, stdout=subprocess.DEVNULL)
    out.parent.mkdir(parents=True, exist_ok=True)
    subprocess.run(["sips", "-s", "format", "png", str(jpg), "--out", str(out)], check=True, stdout=subprocess.DEVNULL)
    print(out.relative_to(ANDROID))


def main():
    if not shutil.which("qlmanage"):
        sys.exit("needs macOS (qlmanage)")
    palette = colors()
    with tempfile.TemporaryDirectory() as tmp:
        for out, size, (origin, extent) in OUTPUTS:
            render(svg(origin, extent, palette), out, size, tmp)


if __name__ == "__main__":
    main()
