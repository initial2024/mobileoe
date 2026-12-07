#!/usr/bin/env python3
"""Generate the notification and UI vector icons plus their colour and string resources."""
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
print("notification icons + UI resources generated")
