#!/usr/bin/env python3
"""Trace civil.ist's braces from the reference PNG into the master SVG.

docs/civilist-fork.md, D13's fallback: until the designer's vector exists, the master is a
trace of docs/brand/civilist-braces-1024.png. When the vector arrives, it replaces
docs/brand/civilist-braces.svg and this script is no longer run.

    docs/scripts/trace-icon.py            writes docs/brand/civilist-braces.svg
    docs/scripts/trace-icon.py --check    exits 1 if the committed SVG differs from a fresh trace

How. The PNG is white braces on #2563EB, anti-aliased. Its red channel runs from 37 (blue)
to 255 (white), so (R - 37) / 218 is coverage, 0 to 1. Marching squares at coverage 0.5,
with linear interpolation along each cell edge, puts the outline where the anti-aliasing
says the edge is -- to a fraction of a pixel, which is what keeps a trace of a 1024 px
raster smooth at 1024 px. Ramer-Douglas-Peucker then drops points the outline does not
need, within 0.2 px. The result is polygons, not curves: at the sizes an icon is drawn,
0.2 px at 1024 is never visible.

Needs Python 3 and ImageMagick's `convert`, like app-icons.py. Deterministic.
"""
import os
import subprocess
import sys

REPO = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..'))
SOURCE = os.path.join(REPO, 'docs', 'brand', 'civilist-braces-1024.png')
MASTER = os.path.join(REPO, 'docs', 'brand', 'civilist-braces.svg')
BLUE, WHITE = 37, 255
EPSILON = 0.2


def coverage():
    raw = subprocess.run(['convert', SOURCE, '-channel', 'R', '-separate', '-depth', '8', 'gray:-'],
                         check=True, capture_output=True).stdout
    size = int(len(raw) ** 0.5)
    assert size * size == len(raw), 'expected a square image'
    # One pixel of padding on every side, so every outline closes.
    grid = [[0.0] * (size + 2) for _ in range(size + 2)]
    for y in range(size):
        row = raw[y * size:(y + 1) * size]
        for x in range(size):
            grid[y + 1][x + 1] = min(1.0, max(0.0, (row[x] - BLUE) / (WHITE - BLUE)))
    return grid, size


def contours(grid, level=0.5):
    """Closed outlines at `level`, in pixel-centre coordinates of the unpadded image."""
    h, w = len(grid), len(grid[0])
    links = {}

    def point(edge):
        (x0, y0), (x1, y1) = edge
        v0, v1 = grid[y0][x0], grid[y1][x1]
        t = (level - v0) / (v1 - v0)
        # -0.5 + ... moves sample (i, j) to pixel centre i + 0.5, then the padding comes off.
        return (x0 + t * (x1 - x0) - 0.5, y0 + t * (y1 - y0) - 0.5)

    def link(a, b):
        links.setdefault(a, []).append(b)
        links.setdefault(b, []).append(a)

    for y in range(h - 1):
        for x in range(w - 1):
            tl, tr = (x, y), (x + 1, y)
            br, bl = (x + 1, y + 1), (x, y + 1)
            inside = [grid[p[1]][p[0]] >= level for p in (tl, tr, br, bl)]
            if all(inside) or not any(inside):
                continue
            top, right, bottom, left = (tl, tr), (tr, br), (bl, br), (tl, bl)
            case = inside[0] * 8 + inside[1] * 4 + inside[2] * 2 + inside[3]
            centre = sum(grid[p[1]][p[0]] for p in (tl, tr, br, bl)) / 4 >= level
            pairs = {
                1: [(left, bottom)], 2: [(bottom, right)], 3: [(left, right)],
                4: [(top, right)], 6: [(top, bottom)], 7: [(left, top)],
                8: [(left, top)], 9: [(top, bottom)], 11: [(top, right)],
                12: [(left, right)], 13: [(bottom, right)], 14: [(left, bottom)],
                5: [(left, top), (bottom, right)] if not centre else [(left, bottom), (top, right)],
                10: [(left, bottom), (top, right)] if not centre else [(left, top), (bottom, right)],
            }[case]
            for a, b in pairs:
                link(a, b)

    seen, loops = set(), []
    for start in sorted(links):
        if start in seen:
            continue
        loop, prev, cur = [], None, start
        while cur not in seen:
            seen.add(cur)
            loop.append(point(cur))
            nxt = [n for n in links[cur] if n != prev and n not in seen]
            if not nxt:
                break
            prev, cur = cur, nxt[0]
        if len(loop) > 8:
            loops.append(loop)
    return loops


def simplify(points, epsilon):
    """Ramer-Douglas-Peucker on a closed loop, split at its two farthest-apart points."""
    def rdp(pts):
        if len(pts) < 3:
            return pts
        (x0, y0), (x1, y1) = pts[0], pts[-1]
        dx, dy = x1 - x0, y1 - y0
        norm = (dx * dx + dy * dy) ** 0.5 or 1e-12
        far, at = -1.0, 0
        for i in range(1, len(pts) - 1):
            d = abs(dy * (pts[i][0] - x0) - dx * (pts[i][1] - y0)) / norm
            if d > far:
                far, at = d, i
        if far <= epsilon:
            return [pts[0], pts[-1]]
        return rdp(pts[:at + 1])[:-1] + rdp(pts[at:])

    first = min(range(len(points)), key=lambda i: points[i])
    pts = points[first:] + points[:first]
    x0, y0 = pts[0]
    half = max(range(len(pts)), key=lambda i: (pts[i][0] - x0) ** 2 + (pts[i][1] - y0) ** 2)
    return rdp(pts[:half + 1])[:-1] + rdp(pts[half:] + [pts[0]])[:-1]


def svg(loops, size):
    d =''.join('M' + ' L'.join('%s,%s' % (fmt(x), fmt(y)) for x, y in loop) + 'Z'
                for loop in sorted(loops, key=lambda l: min(p[0] for p in l)))
    return ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 %d %d">\n'
            '  <!-- Traced from civilist-braces-1024.png by docs/scripts/trace-icon.py.\n'
            '       Replace with the designer\'s vector when it exists (docs/civilist-fork.md, D13). -->\n'
            '  <path fill="#FFFFFF" d="%s"/>\n'
            '</svg>\n') % (size, size, d)


def fmt(v):
    s = '%.2f' % v
    return s.rstrip('0').rstrip('.') if '.' in s else s


def main():
    grid, size = coverage()
    loops = [simplify(l, EPSILON) for l in contours(grid)]
    out = svg(loops, size)
    if '--check' in sys.argv:
        same = os.path.exists(MASTER) and open(MASTER, encoding='utf-8').read() == out
        print('trace-icon: %s' % ('matches' if same else 'differs from a fresh trace'))
        sys.exit(0 if same else 1)
    open(MASTER, 'w', encoding='utf-8').write(out)
    print('trace-icon: %d outlines, %d points -> %s' % (
        len(loops), sum(len(l) for l in loops), os.path.relpath(MASTER, REPO)))


if __name__ == '__main__':
    main()
