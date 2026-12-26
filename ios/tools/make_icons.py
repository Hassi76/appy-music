"""Draws the app icons from the Android app's own icon files. Needs Pillow and Chrome or Edge.  python make_icons.py <browser>"""
import json, pathlib, re, subprocess, sys, tempfile
import xml.etree.ElementTree as X
from PIL import Image

here = pathlib.Path(__file__).resolve().parent
res = here.parents[1] / "android/app/src/main/res"
out = here.parent / "AppyMusic/Assets.xcassets"
A = "{http://schemas.android.com/apk/res/android}"
AAPT = "{http://schemas.android.com/aapt}attr"

def colour(c):
    c = c.lstrip("#")
    return ("#" + c[-6:], int(c[:2], 16) / 255 if len(c) == 8 else 1)

def background(name):
    g = X.parse(res / f"drawable/icon_{name}_bg.xml").getroot().find("gradient")
    if g is None: g = X.parse(res / f"drawable/icon_{name}_bg.xml").getroot().find("solid"); stops = [g.get(A + "color")] * 2
    else: stops = [g.get(A + k) for k in ("startColor", "centerColor", "endColor") if g.get(A + k)]
    angle = int(float(g.get(A + "angle", "270")))
    x1, y1, x2, y2 = {270: (0, 0, 0, 1), 315: (0, 0, 1, 1), 0: (0, 0, 1, 0), 90: (0, 1, 0, 0), 225: (1, 0, 0, 1), 45: (0, 1, 1, 0)}.get(angle, (0, 0, 0, 1))
    s = "".join(f'<stop offset="{i/(len(stops)-1)}" stop-color="{colour(c)[0]}"/>' for i, c in enumerate(stops))
    return f'<defs><linearGradient id="b" x1="{x1}" y1="{y1}" x2="{x2}" y2="{y2}">{s}</linearGradient></defs><rect width="108" height="108" fill="url(#b)"/>'

def foreground(name):
    n = [0]
    def paint(e, kind):
        for a in e.findall(AAPT):
            if a.get("name") == f"android:{kind}Color":
                g = a.find("gradient"); n[0] += 1
                s = "".join('<stop offset="%s" stop-color="%s" stop-opacity="%.3f"/>' % (i.get(A + "offset"), *colour(i.get(A + "color"))) for i in g)
                return f'url(#g{n[0]})', 1, f'<linearGradient id="g{n[0]}" gradientUnits="userSpaceOnUse" x1="{g.get(A+"startX")}" y1="{g.get(A+"startY")}" x2="{g.get(A+"endX")}" y2="{g.get(A+"endY")}">{s}</linearGradient>'
        c = e.get(A + kind + "Color")
        return (*colour(c), "") if c else ("none", 1, "")
    def draw(e):
        if e.tag == "group":
            v = lambda k, d=0: float(e.get(A + k, d))
            px, py = v("pivotX"), v("pivotY")
            return f'<g transform="translate({v("translateX")+px} {v("translateY")+py}) scale({v("scaleX",1)} {v("scaleY",1)}) translate({-px} {-py})">' + "".join(map(draw, e)) + "</g>"
        if e.tag != "path": return ""
        f, fo, fd = paint(e, "fill"); s, so, sd = paint(e, "stroke")
        return f'<defs>{fd}{sd}</defs><path d="{e.get(A+"pathData")}" fill="{f}" fill-opacity="{fo}" stroke="{s}" stroke-opacity="{so}" stroke-width="{e.get(A+"strokeWidth","0")}"/>'
    return "".join(draw(e) for e in X.parse(res / f"drawable/icon_{name}_fg.xml").getroot())

def shoot(svg):
    with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as t:
        page, png = pathlib.Path(t) / "i.html", pathlib.Path(t) / "i.png"
        page.write_text(f"<body style='margin:0;background:#000'>{svg}</body>")
        subprocess.run([sys.argv[1], "--headless", "--disable-gpu", "--hide-scrollbars", f"--user-data-dir={t}/p", f"--screenshot={png}", "--window-size=1024,1200", page.as_uri()], check=True, capture_output=True)
        return Image.open(png).convert("RGB").crop((0, 0, 1024, 1024)).copy()

def put(folder, images, **more):
    folder.mkdir(parents=True, exist_ok=True)
    (folder / "Contents.json").write_text(json.dumps({"images": images, "info": {"author": "xcode", "version": 1}, **more}, indent=1))

out.mkdir(parents=True, exist_ok=True)
(out / "Contents.json").write_text('{"info":{"author":"xcode","version":1}}')
for name in "oil oilcalm classic red midnight gold prism ocean lime glass smoke mono".split():
    label = {"oil": "Oil", "oilcalm": "OilCalm"}.get(name, name.capitalize())
    if name.startswith("oil"): icon = Image.open(res / f"drawable-nodpi/icon_{name}_art.png").convert("RGB").resize((1024, 1024), Image.LANCZOS)
    else:
        # Android shows the middle 72 of 108 units; iPhone shows the whole square.
        icon = shoot(f'<svg xmlns="http://www.w3.org/2000/svg" width="1024" height="1024" viewBox="16 16 76 76">{background(name)}{foreground(name)}</svg>')
    folder = out / ("AppIcon.appiconset" if name == "oil" else f"Icon{label}.appiconset")
    put(folder, [{"filename": "icon.png", "idiom": "universal", "platform": "ios", "size": "1024x1024"}])
    icon.save(folder / "icon.png", optimize=True)
    folder = out / f"Preview{label}.imageset"
    put(folder, [{"filename": "p.png", "idiom": "universal"}])
    icon.resize((240, 240), Image.LANCZOS).save(folder / "p.png", optimize=True)

note = re.search(r'pathData="([^"]+)"', (res / "drawable/icon_red_fg.xml").read_text())[1]
for name, svg in {
    "Note": f'<svg xmlns="http://www.w3.org/2000/svg" width="50" height="54" viewBox="29 27 50 54"><g transform="translate(58.6 53) scale(1 -1) translate(-54 -54)"><path d="{note}" fill="#fff"/></g></svg>',
    "Automix": '<svg xmlns="http://www.w3.org/2000/svg" width="24" height="17" viewBox="0 0 24 17"><g fill="none" stroke="#000" stroke-width="2"><circle cx="8.5" cy="8.5" r="6.5"/><circle cx="15.5" cy="8.5" r="6.5"/></g></svg>',
}.items():
    put(out / f"{name}.imageset", [{"filename": "i.svg", "idiom": "universal"}], properties={"preserves-vector-representation": True, "template-rendering-intent": "template"})
    (out / f"{name}.imageset/i.svg").write_text(svg)
