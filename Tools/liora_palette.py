#!/usr/bin/env python3
"""Make the Liora themes coherent: Telegram-blue leftovers become Liora coral.

The Liora light theme (default colors in ThemeColors.java) and the Liora dark
theme (assets/darkblue.attheme) were coral on cream / warm brown, but more than
a hundred keys (links, checks, switches, progress, reply lines…) were still
Telegram blue. This moves every such blue to the coral hue, keeping its
lightness, and blue-grey neutrals to warm grey. Colors with a meaning of their
own (avatar and name palettes, charts, code, red/green, attach menu, stories,
premium) are left as they are.

Usage:
  liora_palette.py path/to/ThemeColors.java
  liora_palette.py path/to/darkblue.attheme
Rewrites the file in place; running it again changes nothing.
"""
import colorsys
import re
import sys

CORAL_HUE = 1.5 / 360.0   # #FF6662
WARM_GREY_HUE = 20 / 360.0

SKIP = (
    "avatar_", "statisticChart", "color_", "code_", "Red", "Green",
    "Orange", "Yellow", "Pink", "Cyan", "Violet", "Saved",
    "chat_attach", "stories_circle", "premium", "Premium", "gift_", "starGift", "Star",
    "voip", "calls_", "location_", "undo_", "chats_secret", "table_", "emojiStatus",
    "chat_recordedVoiceDot", "chats_onlineCircle", "Online", "online", "Gold", "Silver",
    "chats_menuTopBackgroundCats", "chats_archive", "returnToCall",
)


def recolor(n):
    a = n >> 24
    r, g, b = ((n >> 16) & 255) / 255, ((n >> 8) & 255) / 255, (n & 255) / 255
    h, s, v = colorsys.rgb_to_hsv(r, g, b)
    deg = h * 360
    if not (165 <= deg <= 245) or s < 0.06:
        return n
    if s < 0.33 or v < 0.30:
        h, s = WARM_GREY_HUE, s * 0.7          # blue-grey -> warm grey
    else:
        h, s = CORAL_HUE, min(s, 0.75)          # accent blue -> coral
    r, g, b = colorsys.hsv_to_rgb(h, s, v)
    return (a << 24) | (round(r * 255) << 16) | (round(g * 255) << 8) | round(b * 255)


def keep(key):
    return any(t in key for t in SKIP)


def do_java(path):
    src = open(path, encoding="utf-8").read()
    count = 0

    def sub(m):
        nonlocal count
        key, val = m.group(1), m.group(2)
        if keep(key):
            return m.group(0)
        n = int(val, 16)
        r = recolor(n)
        if r == n:
            return m.group(0)
        count += 1
        return "defaultColors[key_%s] = 0x%08x;" % (key, r)

    src = re.sub(r"defaultColors\[key_(\w+)\]\s*=\s*0x([0-9a-fA-F]{8});", sub, src)
    open(path, "w", encoding="utf-8").write(src)
    print(f"{path}: {count} changed")


def do_attheme(path):
    data = open(path, "rb").read()
    cut = data.find(b"WPS\n")
    head, tail = (data, b"") if cut < 0 else (data[:cut], data[cut:])
    out, count = [], 0
    for line in head.decode("utf-8").split("\n"):
        if "=" in line:
            k, v = line.split("=", 1)
            try:
                if v.startswith("#"):
                    n, kind = int(v[1:], 16) & 0xFFFFFFFF, "hex"
                else:
                    n, kind = int(v) & 0xFFFFFFFF, "int"
            except ValueError:
                out.append(line)
                continue
            if not keep(k):
                m = recolor(n)
                if m != n:
                    count += 1
                    v = ("#%08X" % m) if kind == "hex" else str(m - (1 << 32) if m & 0x80000000 else m)
                    line = k + "=" + v
        out.append(line)
    open(path, "wb").write("\n".join(out).encode("utf-8") + tail)
    print(f"{path}: {count} changed")


if __name__ == "__main__":
    p = sys.argv[1]
    do_java(p) if p.endswith(".java") else do_attheme(p)
