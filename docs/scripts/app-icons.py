#!/usr/bin/env python3
"""Render every app icon from the one master SVG.

The master is docs/brand/civilist-braces.svg: the braces as one white path, with nothing
behind it (docs/civilist-fork.md, Phase 5). Everything written here is that path, its white,
and civil.ist's blue, composed per platform:

  android  composeApp/src/androidMain/res/drawable/ic_launcher_{foreground,monochrome}.xml,
           res/values/ic_launcher_background.xml, and the mipmap-*/ic_launcher{,_round}.webp
           that nothing reads at minSdk 26 but which are kept current anyway
  ios      iosApp/iosApp/Assets.xcassets/AppIcon.appiconset/AppIcon-{light,dark,tinted}.png
  desktop  composeApp/desktop-icons/civilist.{icns,ico,png}
  xml      composeApp/src/commonMain/composeResources/drawable/compose-multiplatform.xml

Giza's generator, which this was, wrote everything but Android, whose sphinx layers were
drawn by hand first. Generating Android too keeps one path, two colours, every platform.

Needs Python 3 and ImageMagick's `convert` (6 or 7) and `montage` (for --sheet). Nothing
else: ImageMagick's own SVG renderer draws the master correctly, and the .icns is written
here because `iconutil` exists only on macOS.

The output is deterministic -- PNGs are written without their date and time chunks -- so a
second run over an unchanged master leaves the tree clean.

Usage: app-icons.py [--only android|ios|desktop|xml ...] [--root DIR] [--sheet FILE]

  --root   where to write, as a repository root (default: this repository). Point it at a
           scratch directory to look at the output without touching the tree.
  --sheet  also write a contact sheet of every output at the sizes it is shown at.
"""
import argparse, os, re, shutil, struct, subprocess, sys, tempfile

REPO = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..'))
MASTER = os.path.join(REPO, 'docs', 'brand', 'civilist-braces.svg')

# The brand's two colours, read off the designer's 1024 px icon: white braces on this blue.
ART = '#FFFFFF'
BACKGROUND = '#2563EB'
# iOS draws a dark icon over its own dark backdrop, where the blue plate is dropped. The
# braces then take the dark theme's primary (Color.kt, primaryDark: tone 80 of the brand
# hue), so the icon stays recognisably blue rather than turning into white on grey.
DARK_ART = '#C1C1FF'

# The art's bounding box in the 1024 viewport is x 279-745, y 299-725: centred exactly.
ART_CENTRE = (512.0, 512.0)

# The designer composed the icon for a square that is all visible: the braces are 45.5 %
# of its width. Android's adaptive canvas is 108 dp of which the mask shows the inner 72, so
# the same proportion there is a scale of 72/108. (At 1:1 they would still fit the 66 dp
# safe circle, but look half again as large as on every other platform.)
ANDROID_ART = 72 / 108
ANDROID_MIPMAPS = {'mdpi': 48, 'hdpi': 72, 'xhdpi': 96, 'xxhdpi': 144, 'xxxhdpi': 192}

# macOS: Apple's Big Sur grid, an 824 px rounded square centred in 1024 (giza-app-icon.md,
# I3), with the art scaled with the plate so the proportion is the designer's.
MAC_PLATE, MAC_RADIUS, MAC_ART = 824, 185, 824 / 1024
# Windows and Linux: a plate filling the canvas, gently rounded, the art as composed.
DESK_RADIUS, DESK_ART = 123, 1.0

IOS_DIR = os.path.join('iosApp', 'iosApp', 'Assets.xcassets', 'AppIcon.appiconset')
DESK_DIR = os.path.join('composeApp', 'desktop-icons')
XML_PATH = os.path.join('composeApp', 'src', 'commonMain', 'composeResources', 'drawable',
                        'compose-multiplatform.xml')

ICO_SIZES = [256, 64, 48, 40, 32, 24, 20, 16]
# ICNS chunk types with PNG payloads, and the pixel size of each.
ICNS_CHUNKS = [(b'ic07', 128), (b'ic08', 256), (b'ic09', 512), (b'ic10', 1024),
               (b'ic11', 32), (b'ic12', 64), (b'ic13', 256), (b'ic14', 512)]

# Written without timestamps, so reruns are byte-identical.
PNG_STABLE = ['-strip', '-define', 'png:exclude-chunks=date,time']


def master_path():
    svg = open(MASTER, encoding='utf-8').read()
    paths = re.findall(r'\sd="([^"]+)"', svg)
    if len(paths) != 1:
        sys.exit(f'{MASTER}: expected one path')
    return paths[0]


def art(d, fill, scale=1.0):
    if scale == 1.0:
        transform = ''
    else:
        cx, cy = ART_CENTRE
        transform = (f' transform="translate({512 - scale * cx:.4f} {512 - scale * cy:.4f})'
                     f' scale({scale})"')
    return f'<path d="{d}" fill="{fill}" fill-rule="evenodd"{transform}/>'


def svg(*body):
    return ('<svg xmlns="http://www.w3.org/2000/svg" width="1024" height="1024" '
            'viewBox="0 0 1024 1024">' + ''.join(body) + '</svg>')


def plate(size, radius, fill=BACKGROUND):
    o = (1024 - size) / 2
    return (f'<rect x="{o}" y="{o}" width="{size}" height="{size}" rx="{radius}" '
            f'ry="{radius}" fill="{fill}"/>')


def convert(*args):
    subprocess.run(['convert', *args], check=True)


def render(tmp, name, document):
    """Rasterise an SVG document to a 1024 RGBA PNG and return its path."""
    src = os.path.join(tmp, name + '.svg')
    out = os.path.join(tmp, name + '.png')
    with open(src, 'w', encoding='utf-8') as f:
        f.write(document)
    # msvg: ImageMagick's built-in renderer, so the result does not depend on whether an
    # rsvg delegate happens to be installed.
    convert('-background', 'none', 'msvg:' + src, *PNG_STABLE, 'PNG32:' + out)
    return out


def resized(src, size, out):
    convert(src, '-filter', 'Lanczos', '-resize', f'{size}x{size}', *PNG_STABLE,
            'PNG32:' + out)
    return out


def write_ios(d, root, tmp):
    out = os.path.join(root, IOS_DIR)
    os.makedirs(out, exist_ok=True)
    full = plate(1024, 0)

    # Light: no alpha channel at all, which App Store Connect requires of the 1024 icon.
    light = render(tmp, 'ios-light', svg(full, art(d, ART)))
    convert(light, '-background', BACKGROUND, '-alpha', 'remove', '-alpha', 'off',
            *PNG_STABLE, 'PNG24:' + os.path.join(out, 'AppIcon-light.png'))

    # Dark: the art alone; iOS draws its own dark backdrop behind a dark icon.
    dark = render(tmp, 'ios-dark', svg(art(d, DARK_ART)))
    shutil.copyfile(dark, os.path.join(out, 'AppIcon-dark.png'))

    # Tinted: grayscale, since iOS tints by luminance -- white art takes the full tint, and
    # the plate is black so it takes none. (Giza's background was black already; the blue
    # in grayscale is a mid grey, which iOS would tint at half strength.)
    tinted = render(tmp, 'ios-tinted', svg(plate(1024, 0, '#000000'), art(d, '#FFFFFF')))
    convert(tinted, '-background', '#000000', '-alpha', 'remove', '-alpha', 'off',
            '-colorspace', 'Gray', '-define', 'png:color-type=0', *PNG_STABLE,
            os.path.join(out, 'AppIcon-tinted.png'))
    return [os.path.join(out, n) for n in ('AppIcon-light.png', 'AppIcon-dark.png',
                                           'AppIcon-tinted.png')]


def write_icns(master, path, tmp):
    chunks = b''
    for kind, size in ICNS_CHUNKS:
        png = resized(master, size, os.path.join(tmp, f'icns-{size}.png'))
        data = open(png, 'rb').read()
        chunks += kind + struct.pack('>I', 8 + len(data)) + data
    with open(path, 'wb') as f:
        f.write(b'icns' + struct.pack('>I', 8 + len(chunks)) + chunks)


def write_desktop(d, root, tmp):
    out = os.path.join(root, DESK_DIR)
    os.makedirs(out, exist_ok=True)

    mac = render(tmp, 'mac', svg(plate(MAC_PLATE, MAC_RADIUS), art(d, ART, MAC_ART)))
    write_icns(mac, os.path.join(out, 'civilist.icns'), tmp)

    desk = render(tmp, 'desk', svg(plate(1024, DESK_RADIUS), art(d, ART, DESK_ART)))
    resized(desk, 512, os.path.join(out, 'civilist.png'))

    # One resize per entry from the 1024 render, rather than letting the ico writer scale.
    entries = [resized(desk, s, os.path.join(tmp, f'ico-{s}.png')) for s in ICO_SIZES]
    convert(*entries, *PNG_STABLE, os.path.join(out, 'civilist.ico'))
    return [mac, desk]


def write_xml(d, root):
    path = os.path.join(root, XML_PATH)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    xml = f'''<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by docs/scripts/app-icons.py from docs/brand/civilist-braces.svg. Edit those. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="512dp"
    android:height="512dp"
    android:viewportWidth="1024"
    android:viewportHeight="1024">
  <path
      android:fillColor="{BACKGROUND}"
      android:pathData="M0,0h1024v1024h-1024z"/>
  <path
      android:fillColor="{ART}"
      android:pathData="{vector_path(d)}"/>
</vector>
'''
    with open(path, 'w', encoding='utf-8') as f:
        f.write(xml)


def vector_path(d):
    """SVG path data as an Android vector's pathData: commas between numbers, no spaces."""
    return re.sub(r'\s+', ',', d.strip()).replace(',L', 'L').replace('L,', 'L').replace(',Z', 'Z').replace('Z,', 'Z')


def write_android(d, root, tmp):
    res = os.path.join(root, 'composeApp', 'src', 'androidMain', 'res')
    os.makedirs(os.path.join(res, 'drawable'), exist_ok=True)
    offset = 512 * (1 - ANDROID_ART)
    group = (f'  <group android:scaleX="{ANDROID_ART:.8f}"\n'
             f'      android:scaleY="{ANDROID_ART:.8f}"\n'
             f'      android:translateX="{offset:.5f}"\n'
             f'      android:translateY="{offset:.5f}">\n')
    for name, fill, note in (
            ('ic_launcher_foreground', ART, 'The braces, over ic_launcher_background.'),
            ('ic_launcher_monochrome', '#000000',
             'Themed icons (Android 13+) take only the shape; the system picks the colour.')):
        xml = (f'<?xml version="1.0" encoding="utf-8"?>\n'
               f'<!-- Generated by docs/scripts/app-icons.py from docs/brand/civilist-braces.svg.\n'
               f'     {note} Edit those, not this. -->\n'
               f'<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
               f'    android:width="108dp"\n'
               f'    android:height="108dp"\n'
               f'    android:viewportWidth="1024"\n'
               f'    android:viewportHeight="1024">\n'
               f'{group}'
               f'    <path\n'
               f'        android:fillColor="{fill}"\n'
               f'        android:pathData="{vector_path(d)}"/>\n'
               f'  </group>\n'
               f'</vector>\n')
        with open(os.path.join(res, 'drawable', name + '.xml'), 'w', encoding='utf-8') as f:
            f.write(xml)
    with open(os.path.join(res, 'values', 'ic_launcher_background.xml'), 'w', encoding='utf-8') as f:
        f.write('<?xml version="1.0" encoding="utf-8"?>\n'
                '<!-- Generated by docs/scripts/app-icons.py. Edit BACKGROUND there. -->\n'
                '<resources>\n'
                f'    <color name="ic_launcher_background">{BACKGROUND}</color>\n'
                '</resources>\n')

    # The legacy launcher icons: the adaptive composition, square and round. Nothing reads
    # them at minSdk 26, so they only have to be right, not tuned.
    square = render(tmp, 'android-square', svg(plate(1024, 0), art(d, ART)))
    outputs = []
    for density, size in ANDROID_MIPMAPS.items():
        folder = os.path.join(res, f'mipmap-{density}')
        os.makedirs(folder, exist_ok=True)
        for name, shape in (('ic_launcher', 'roundrectangle 0,0 {s},{s} {r},{r}'),
                            ('ic_launcher_round', 'circle {h},{h} {h},0')):
            px = resized(square, size, os.path.join(tmp, f'{density}-{name}.png'))
            mask = os.path.join(tmp, f'{density}-{name}-mask.png')
            convert('-size', f'{size}x{size}', 'xc:none', '-fill', 'white', '-draw',
                    shape.format(s=size - 1, r=size // 6, h=(size - 1) / 2), mask)
            out = os.path.join(folder, name + '.webp')
            convert(px, mask, '-compose', 'DstIn', '-composite', '-strip',
                    '-define', 'webp:lossless=true', out)
            outputs.append(out)
    return outputs


def write_sheet(path, ios, desktop, tmp):
    """Every output at the sizes it is seen at, on a mid grey so plates and cutouts show."""
    tiles = []
    for src in ios + desktop:
        for size in (180, 64, 32, 16):
            tiles.append(resized(src, size, os.path.join(tmp, f'sheet-{len(tiles)}.png')))
    subprocess.run(['montage', *tiles, '-background', '#808080', '-geometry', '+8+8',
                    '-tile', '4x', '-gravity', 'center', path], check=True)


def main():
    ap = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    ap.add_argument('--only', nargs='+', choices=['android', 'ios', 'desktop', 'xml'])
    ap.add_argument('--root', default=REPO)
    ap.add_argument('--sheet')
    a = ap.parse_args()
    if shutil.which('convert') is None:
        sys.exit('ImageMagick `convert` is not on the PATH')
    only = set(a.only or ['android', 'ios', 'desktop', 'xml'])
    d = master_path()

    with tempfile.TemporaryDirectory() as tmp:
        if 'android' in only:
            write_android(d, a.root, tmp)
        ios = write_ios(d, a.root, tmp) if 'ios' in only else []
        desktop = write_desktop(d, a.root, tmp) if 'desktop' in only else []
        if 'xml' in only:
            write_xml(d, a.root)
        if a.sheet:
            write_sheet(a.sheet, ios, desktop, tmp)


if __name__ == '__main__':
    main()
