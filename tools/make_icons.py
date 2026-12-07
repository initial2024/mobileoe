#!/usr/bin/env python3
"""Generates the launcher icon (adaptive vector layers + 512px PNG), the notification icon, the small UI
vector icons and the colour / string resources. Re-run after changing the design:  python3 tools/make_icons.py"""
import os

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
RES = os.path.join(ROOT, "app", "src", "main", "res")
HEAD = '<?xml version="1.0" encoding="utf-8"?>\n'


def g(v):
    return "%g" % v


def circle(cx, cy, r):
    return "M%s,%sa%s,%s 0 1,0 %s,0a%s,%s 0 1,0 -%s,0" % (g(cx - r), g(cy), g(r), g(r), g(2 * r), g(r), g(r), g(2 * r))


def write(rel, text):
    p = os.path.join(RES, rel)
    os.makedirs(os.path.dirname(p), exist_ok=True)
    with open(p, "w", encoding="utf-8") as f:
        f.write(text)


# ---------------------------------------------------------------- launcher icon geometry (108 x 108 viewport)
CHIP = "M44,31H64A13,13 0 0 1 77,44V64A13,13 0 0 1 64,77H44A13,13 0 0 1 31,64V44A13,13 0 0 1 44,31Z"
PINS = "M44,24V31M54,24V31M64,24V31M44,77V84M54,77V84M64,77V84M24,44H31M24,54H31M24,64H31M77,44H84M77,54H84M77,64H84"
EDGES = "M54,66L41,45M54,66L54,41M54,66L67,45"
ROUTER = (54, 66, 4.4)
EXPERTS = [(41, 45, 4.8, "#FF38BDF8"), (54, 41, 4.8, "#FF34D399"), (67, 45, 4.8, "#FFFBBF24")]
GLOW = (54, 41, 8)


def foreground(mono):
    white = "#FF000000" if mono else "#FFFFFFFF"
    s = HEAD + ('<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
                '    android:width="108dp"\n    android:height="108dp"\n'
                '    android:viewportWidth="108"\n    android:viewportHeight="108">\n')

    def stroke(path, width, color, alpha=None):
        a = '\n        android:strokeAlpha="%s"' % alpha if alpha is not None else ""
        return ('    <path\n        android:pathData="%s"\n        android:strokeColor="%s"\n'
                '        android:strokeWidth="%s"\n        android:strokeLineCap="round"\n'
                '        android:strokeLineJoin="round"%s />\n' % (path, color, g(width), a))

    def fill(path, color, alpha=None):
        a = '\n        android:fillAlpha="%s"' % alpha if alpha is not None else ""
        return '    <path\n        android:pathData="%s"\n        android:fillColor="%s"%s />\n' % (path, color, a)

    s += stroke(PINS, 3, white)
    if not mono:
        s += fill(CHIP, "#FFFFFFFF", "0.08")
    s += stroke(CHIP, 3.2, white)
    s += stroke(EDGES, 2, white, None if mono else "0.85")
    if not mono:
        s += stroke(circle(*GLOW), 1.6, "#FFFFFFFF", "0.35")
    s += fill(circle(*ROUTER), white)
    for cx, cy, r, col in EXPERTS:
        s += fill(circle(cx, cy, r), "#FF000000" if mono else col)
    return s + "</vector>\n"


def background():
    dots = "".join(
        '    <path\n        android:pathData="%s"\n        android:fillColor="#22FFFFFF" />\n' % circle(x, y, r)
        for x, y, r in [(14, 20, 2), (92, 16, 1.6), (90, 92, 2), (17, 88, 1.6), (96, 54, 1.2), (10, 56, 1.2)]
    )
    return HEAD + (
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        '    xmlns:aapt="http://schemas.android.com/aapt"\n'
        '    android:width="108dp"\n    android:height="108dp"\n'
        '    android:viewportWidth="108"\n    android:viewportHeight="108">\n'
        '    <path android:pathData="M0,0h108v108h-108z">\n'
        '        <aapt:attr name="android:fillColor">\n'
        '            <gradient\n                android:startX="0"\n                android:startY="0"\n'
        '                android:endX="108"\n                android:endY="108"\n                android:type="linear">\n'
        '                <item android:color="#FF0B1230" android:offset="0.0" />\n'
        '                <item android:color="#FF1E3A8A" android:offset="0.55" />\n'
        '                <item android:color="#FF2563EB" android:offset="1.0" />\n'
        '            </gradient>\n'
        '        </aapt:attr>\n'
        '    </path>\n' + dots + '</vector>\n')


ADAPTIVE = HEAD + (
    '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
    '    <background android:drawable="@drawable/ic_launcher_background" />\n'
    '    <foreground android:drawable="@drawable/ic_launcher_foreground" />\n'
    '    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />\n'
    '</adaptive-icon>\n')

write("drawable/ic_launcher_background.xml", background())
write("drawable/ic_launcher_foreground.xml", foreground(False))
write("drawable/ic_launcher_monochrome.xml", foreground(True))
write("mipmap-anydpi-v26/ic_launcher.xml", ADAPTIVE)
write("mipmap-anydpi-v26/ic_launcher_round.xml", ADAPTIVE)

# ---------------------------------------------------------------- notification icon (white only, 24dp)
STAT_CHIP = "M8,5h8a3,3 0 0 1 3,3v8a3,3 0 0 1 -3,3H8a3,3 0 0 1 -3,-3V8a3,3 0 0 1 3,-3z"
stat = HEAD + ('<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
               '    android:width="24dp"\n    android:height="24dp"\n    android:viewportWidth="24"\n    android:viewportHeight="24">\n')
stat += ('    <path\n        android:pathData="%s"\n        android:strokeColor="#FFFFFFFF"\n        android:strokeWidth="1.6"\n'
         '        android:strokeLineJoin="round" />\n' % STAT_CHIP)
stat += ('    <path\n        android:pathData="M12,15.2L9,10.2M12,15.2L12,9.2M12,15.2L15,10.2"\n        android:strokeColor="#FFFFFFFF"\n'
         '        android:strokeWidth="1.2"\n        android:strokeLineCap="round" />\n')
for cx, cy, r in [(12, 15.2, 1.5), (9, 10.2, 1.3), (12, 9.2, 1.3), (15, 10.2, 1.3)]:
    stat += '    <path\n        android:pathData="%s"\n        android:fillColor="#FFFFFFFF" />\n' % circle(cx, cy, r)
write("drawable/ic_stat_moe.xml", stat + "</vector>\n")

# ---------------------------------------------------------------- small UI icons (24dp, black: tint them with Icon(...))
UI_ICONS = {
    "ic_mic": [("fill", "M12,3a3,3 0 0 0 -3,3v6a3,3 0 0 0 6,0V6a3,3 0 0 0 -3,-3z"),
               ("stroke", "M6.5,11a5.5,5.5 0 0 0 11,0"), ("stroke", "M12,16.5V20M9,20H15")],
    "ic_stop": [("fill", "M7,7h10v10H7z")],
    "ic_speaker": [("fill", "M4,9v6h4l5,4V5L8,9H4z"), ("stroke", "M16,9.5a3.5,3.5 0 0 1 0,5"),
                   ("stroke", "M18.5,7a7,7 0 0 1 0,10")],
    "ic_voice_wave": [("stroke", "M4,10V14M8,7V17M12,4V20M16,7V17M20,10V14")],
    "ic_play": [("fill", "M8,5V19L19,12z")],
    "ic_speed": [("stroke", "M4.5,17a8,8 0 1 1 15,0"), ("stroke", "M12,16L16.5,10.5"), ("fill", circle(12, 16, 1.7))],
    "ic_copy": [("stroke", "M9,9h10v11H9z"), ("stroke", "M5,15V4h10")],
}
for name, parts in UI_ICONS.items():
    s = HEAD + ('<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
                '    android:width="24dp"\n    android:height="24dp"\n    android:viewportWidth="24"\n    android:viewportHeight="24">\n')
    for kind, path in parts:
        if kind == "fill":
            s += '    <path\n        android:pathData="%s"\n        android:fillColor="#FF000000" />\n' % path
        else:
            s += ('    <path\n        android:pathData="%s"\n        android:strokeColor="#FF000000"\n        android:strokeWidth="1.8"\n'
                  '        android:strokeLineCap="round"\n        android:strokeLineJoin="round" />\n' % path)
    write("drawable/%s.xml" % name, s + "</vector>\n")

# ---------------------------------------------------------------- colours and strings
write("values/colors.xml", HEAD + """<resources>
    <color name="window_bg">#FFFFFBFE</color>
    <color name="ic_launcher_background">#FF0B1230</color>

    <!-- brand palette (same as the launcher icon) -->
    <color name="brand_navy">#FF0B1230</color>
    <color name="brand_blue">#FF2563EB</color>
    <color name="brand_cyan">#FF38BDF8</color>
    <color name="brand_green">#FF34D399</color>
    <color name="brand_amber">#FFFBBF24</color>
</resources>
""")
write("values-night/colors.xml", HEAD + """<resources>
    <color name="window_bg">#FF141218</color>
    <color name="ic_launcher_background">#FF0B1230</color>
</resources>
""")
write("values/strings.xml", HEAD + """<resources>
    <string name="app_name">MobileMoE Chat</string>
    <string name="app_tagline">在手机本地运行的 MoE 聊天</string>
</resources>
""")

# ---------------------------------------------------------------- 512px PNG preview of the same design
try:
    from PIL import Image, ImageDraw

    SIZE, SS = 512, 3
    N = SIZE * SS
    k = N / 108.0
    bg = Image.new("RGBA", (N, N))
    px = bg.load()
    c0, c1, c2 = (0x0B, 0x12, 0x30), (0x1E, 0x3A, 0x8A), (0x25, 0x63, 0xEB)
    for y in range(N):
        for x in range(N):
            t = (x + y) / (2.0 * (N - 1))
            if t < 0.55:
                u, a, b = t / 0.55, c0, c1
            else:
                u, a, b = (t - 0.55) / 0.45, c1, c2
            px[x, y] = (int(a[0] + (b[0] - a[0]) * u), int(a[1] + (b[1] - a[1]) * u), int(a[2] + (b[2] - a[2]) * u), 255)

    layer = Image.new("RGBA", (N, N), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)

    def hexc(h, a=255):
        return (int(h[3:5], 16), int(h[5:7], 16), int(h[7:9], 16), a)

    def line(p0, p1, w, col):
        d.line([(p0[0] * k, p0[1] * k), (p1[0] * k, p1[1] * k)], fill=col, width=int(w * k))
        for p in (p0, p1):
            r = w * k / 2
            d.ellipse([p[0] * k - r, p[1] * k - r, p[0] * k + r, p[1] * k + r], fill=col)

    def dot(cx, cy, r, col, outline=None, width=0):
        d.ellipse([(cx - r) * k, (cy - r) * k, (cx + r) * k, (cy + r) * k], fill=col, outline=outline, width=int(width * k))

    white = (255, 255, 255, 255)
    for x in (44, 54, 64):
        line((x, 24), (x, 31), 3, white)
        line((x, 77), (x, 84), 3, white)
    for y in (44, 54, 64):
        line((24, y), (31, y), 3, white)
        line((77, y), (84, y), 3, white)
    box = [31 * k, 31 * k, 77 * k, 77 * k]
    d.rounded_rectangle(box, radius=13 * k, fill=(255, 255, 255, 20))
    d.rounded_rectangle(box, radius=13 * k, outline=white, width=int(3.2 * k))
    for e in ((41, 45), (54, 41), (67, 45)):
        line((54, 66), e, 2, (255, 255, 255, 217))
    dot(54, 41, 8, None, outline=(255, 255, 255, 90), width=1.6)
    dot(ROUTER[0], ROUTER[1], ROUTER[2], white)
    for cx, cy, r, col in EXPERTS:
        dot(cx, cy, r, hexc(col))

    img = Image.alpha_composite(bg, layer)
    mask = Image.new("L", (N, N), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, N - 1, N - 1], radius=int(0.22 * N), fill=255)
    out = Image.new("RGBA", (N, N), (0, 0, 0, 0))
    out.paste(img, (0, 0), mask)
    out = out.resize((SIZE, SIZE), Image.LANCZOS)
    os.makedirs(os.path.join(ROOT, "docs"), exist_ok=True)
    out.save(os.path.join(ROOT, "docs", "icon-512.png"))
    print("PNG written: docs/icon-512.png")
except ImportError:
    print("Pillow not installed: skipped docs/icon-512.png")
print("icons + resources generated")
