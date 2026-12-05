#!/usr/bin/env python3
"""Accent back to Telegram blue: the coral (red-orange) accent of the default VibeGram themes becomes Telegram's
blue (#3390EC family), keeping how light or dark each colour is. Warm neutrals (cream / warm grey backgrounds)
and colours with a meaning of their own (red for delete, avatar and name palettes, premium, stories…) stay.

Usage:
  tg_blue_palette.py path/to/ThemeColors.java
  tg_blue_palette.py path/to/darkblue.attheme
Rewrites the file in place; running it again changes nothing.
"""
import colorsys
import importlib.util
import os
import sys

here = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("liora_palette", os.path.join(here, "liora_palette.py"))
lp = importlib.util.module_from_spec(spec)
spec.loader.exec_module(lp)

TG_BLUE_HUE = 211 / 360.0


def recolor(n):
    a = n >> 24
    r, g, b = ((n >> 16) & 255) / 255, ((n >> 8) & 255) / 255, (n & 255) / 255
    h, s, v = colorsys.rgb_to_hsv(r, g, b)
    deg = h * 360
    if not (deg >= 335 or deg <= 20) or s < 0.30 or v < 0.35:
        return n
    h, s, v = TG_BLUE_HUE, min(1.0, s * 1.3), v * 0.93
    r, g, b = colorsys.hsv_to_rgb(h, s, v)
    return (a << 24) | (round(r * 255) << 16) | (round(g * 255) << 8) | round(b * 255)


lp.recolor = recolor

if __name__ == "__main__":
    p = sys.argv[1]
    lp.do_java(p) if p.endswith(".java") else lp.do_attheme(p)
