#!/usr/bin/env python3
"""Re-seed the primary family of ui/theme/Color.kt from civil.ist's blue, #2563EB.

docs/civilist-fork.md, D9 and Phase 5. Standard library only.

    docs/scripts/civilist-palette.py           rewrites Color.kt in place
    docs/scripts/civilist-palette.py --print   prints the table and changes nothing

The method is the one Color.kt already states for its pills and its gold: tone is CIE L*,
and a role's colour is the maximum in-gamut chroma at the source's Lab hue, at the role's
tone. It reproduces bluePillLight's #0060AB (tone 40, hue 277.0) byte for byte, which is
the check that this code and the file's earlier derivations agree.

Only the primary family moves: primary, its container and their content, inversePrimary,
and the four primary Fixed roles, in all six schemes. Secondary keeps its gold and tertiary
its neutral greys -- with primary gone blue, tertiary is the app's one dark accent, which is
what both were before. The surfaces are untouched.

One exception to the ramp: primaryLight is the brand colour itself, #2563EB (tone 46.1),
not the ramp's tone 40. It is the colour of the icon, and the app's filled buttons in the
light theme are the place a person sees the two together. White on it is 5.17:1.

ColorSchemeContrastTest decides whether the result passes, not this script.
"""
import math
import os
import re
import sys

REPO = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..'))
COLOR_KT = None
for root, _dirs, files in os.walk(os.path.join(REPO, 'composeApp', 'src', 'commonMain', 'kotlin')):
    if root.endswith(os.path.join('ui', 'theme')) and 'Color.kt' in files:
        COLOR_KT = os.path.join(root, 'Color.kt')

SEED = '2563EB'

# Role -> tone, per scheme. M3's role tones for a standard scheme, and for the two contrast
# levels the tones Material Theme Builder moves them to. 'seed' is primaryLight's exception.
TONES = {
    'Light':               dict(primary='seed', onPrimary=100, primaryContainer=90, onPrimaryContainer=10, inversePrimary=80),
    'LightMediumContrast': dict(primary=30, onPrimary=100, primaryContainer=40, onPrimaryContainer=100, inversePrimary=80),
    'LightHighContrast':   dict(primary=20, onPrimary=100, primaryContainer=30, onPrimaryContainer=100, inversePrimary=80),
    'Dark':                dict(primary=80, onPrimary=20, primaryContainer=30, onPrimaryContainer=90, inversePrimary=40),
    'DarkMediumContrast':  dict(primary=85, onPrimary=10, primaryContainer=60, onPrimaryContainer=0, inversePrimary=30),
    'DarkHighContrast':    dict(primary=95, onPrimary=0, primaryContainer=80, onPrimaryContainer=0, inversePrimary=30),
}
# The Fixed roles: containers hold across the contrast setting and the content darkens,
# tones 10/30, then 5/20, then 0/10 -- the rule Color.kt states for its other families.
FIXED = {
    'primaryFixed': 90, 'primaryFixedDim': 80,
    'onPrimaryFixed': 10, 'onPrimaryFixedVariant': 30,
    'onPrimaryFixedMediumContrast': 5, 'onPrimaryFixedVariantMediumContrast': 20,
    'onPrimaryFixedHighContrast': 0, 'onPrimaryFixedVariantHighContrast': 10,
}

XN, YN, ZN = 0.95047, 1.0, 1.08883


def to_linear(c):
    c /= 255
    return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4


def from_linear(c):
    return 12.92 * c if c <= 0.0031308 else 1.055 * c ** (1 / 2.4) - 0.055


def lab(hexrgb):
    r, g, b = (to_linear(int(hexrgb[i:i + 2], 16)) for i in (0, 2, 4))
    x = 0.4124 * r + 0.3576 * g + 0.1805 * b
    y = 0.2126 * r + 0.7152 * g + 0.0722 * b
    z = 0.0193 * r + 0.1192 * g + 0.9505 * b
    f = lambda t: t ** (1 / 3) if t > 216 / 24389 else (24389 / 27 * t + 16) / 116
    fx, fy, fz = f(x / XN), f(y / YN), f(z / ZN)
    return 116 * fy - 16, 500 * (fx - fy), 200 * (fy - fz)


def linear_rgb(l_star, a, b):
    fy = (l_star + 16) / 116
    fx, fz = fy + a / 500, fy - b / 200
    inv = lambda t: t ** 3 if t ** 3 > 216 / 24389 else (116 * t - 16) / (24389 / 27)
    x, y, z = XN * inv(fx), YN * inv(fy), ZN * inv(fz)
    return (3.2406 * x - 1.5372 * y - 0.4986 * z,
            -0.9689 * x + 1.8758 * y + 0.0415 * z,
            0.0557 * x - 0.2040 * y + 1.0570 * z)


def at_tone(tone, hue):
    """The most chromatic in-gamut colour at this L* and Lab hue."""
    rad = math.radians(hue)
    lo, hi = 0.0, 200.0
    for _ in range(60):
        mid = (lo + hi) / 2
        if all(-1e-9 <= c <= 1 + 1e-9 for c in linear_rgb(tone, mid * math.cos(rad), mid * math.sin(rad))):
            lo = mid
        else:
            hi = mid
    rgb = linear_rgb(tone, lo * math.cos(rad), lo * math.sin(rad))
    return ''.join('%02X' % round(max(0.0, min(1.0, from_linear(max(0.0, c)))) * 255) for c in rgb)


def main():
    if at_tone(40, 277.0) != '0060AB':
        sys.exit('the derivation no longer reproduces bluePillLight; stop')
    l_star, a, b = lab(SEED)
    hue = math.degrees(math.atan2(b, a)) % 360
    values = {}
    for scheme, roles in TONES.items():
        for role, tone in roles.items():
            values[role + scheme] = (SEED if tone == 'seed' else at_tone(tone, hue),
                                     'seed, tone %.1f' % l_star if tone == 'seed' else 'tone %d' % tone)
    for role, tone in FIXED.items():
        values[role] = (at_tone(tone, hue), 'tone %d' % tone)

    if '--print' in sys.argv:
        print('seed #%s: L* %.1f, Lab hue %.1f' % (SEED, l_star, hue))
        for name, (value, why) in values.items():
            print('  %-42s #%s  %s' % (name, value, why))
        return
    if COLOR_KT is None:
        sys.exit('ui/theme/Color.kt not found')
    text = open(COLOR_KT, encoding='utf-8').read()
    for name, (value, _why) in values.items():
        pattern = re.compile(r'^(val %s = Color\(0xFF)[0-9A-Fa-f]{6}(\))' % re.escape(name), re.M)
        text, n = pattern.subn(r'\g<1>%s\g<2>' % value, text)
        if n != 1:
            sys.exit('%s: expected one declaration, found %d' % (name, n))
    open(COLOR_KT, 'w', encoding='utf-8').write(text)
    print('civilist-palette: wrote %d roles to %s' % (len(values), os.path.relpath(COLOR_KT, REPO)))


if __name__ == '__main__':
    main()
