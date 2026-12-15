"""Rebuild the Vox Motif icon as clean vector geometry (source image is 2048px)."""
import numpy as np, sys, os
from shapely.geometry import LineString, Point, box, Polygon, MultiPolygon
from shapely.ops import unary_union
from scipy.optimize import minimize

OUT = sys.argv[1]
LINE_SCALE = float(sys.argv[2]) if len(sys.argv) > 2 else 1.0

# --- measured from icon-final.jpg (2048 px) ---
BAR_W = 191.0
BARS = [  # (center x, top, bottom, color)
    (437.0, 704.0, 1343.0, '#FF6B4A'),
    (730.0, 475.0, 1572.0, '#FFC83D'),
    (1023.5, 583.0, 1464.0, '#6B3BFF'),
    (1317.0, 410.0, 1637.0, '#12C99A'),
    (1610.0, 647.0, 1400.0, '#2E9BFF'),
]
MID, AMP = 1027.0, 105.0
XS = [437.0 + 293.25 * i for i in range(5)]  # midline crossings (bar centers)
LINE_T = 53.0 * LINE_SCALE
NODE_R = 78.0 * (1 + (LINE_SCALE - 1) * 0.5)
GAP = 33.0
INK, CREAM = '#1B1530', '#FFF8F0'

# measured centerline samples, crest(590) -> trough(870)
samples = np.array([(600,924.5),(640,936),(660,948.5),(680,967),(700,990.5),(720,1016.5),
                    (740,1044.5),(760,1071),(780,1094),(800,1112),(820,1124.5),(840,1132),(860,1135)])

def half(c1, c2, x0, xe, y0, ye):
    """Bezier from crossing (x0,y0) to extremum (xe,ye); slope handle c1 (len along x), flat handle c2."""
    dx = xe - x0; sgn = np.sign(ye - y0)
    k = 1.35
    p0 = np.array([x0, y0]); p3 = np.array([xe, ye])
    p1 = p0 + np.array([np.sign(dx) * c1, sgn * k * c1])
    p2 = p3 - np.array([np.sign(dx) * c2, 0])
    return p0, p1, p2, p3

def bez(p, t):
    t = t[:, None]
    return ((1-t)**3)*p[0] + 3*((1-t)**2)*t*p[1] + 3*(1-t)*t*t*p[2] + t**3*p[3]

def segs(c1, c2):
    out = []
    for i in range(4):
        x0, x1 = XS[i], XS[i+1]; xm = (x0 + x1) / 2
        ye = MID - AMP if i % 2 == 0 else MID + AMP
        a = half(c1, c2, x0, xm, MID, ye)
        b = half(c1, c2, x1, xm, MID, ye)
        out.append(a); out.append(tuple(reversed(b)))
    return out

def err(v):
    c1, c2 = v
    pts = np.vstack([bez(s, np.linspace(0, 1, 200)) for s in segs(c1, c2)[1:3]])
    e = 0
    for x, y in samples:
        i = np.argmin(abs(pts[:, 0] - x)); e += (pts[i, 1] - y) ** 2
    return e
res = minimize(err, [40, 60], method='Nelder-Mead')
C1, C2 = res.x
print('fit', C1, C2, 'rms', (res.fun / len(samples)) ** .5)
SEGS = segs(C1, C2)

# --- geometry in source px ---
center = np.array([1024.0, 1024.0])
curve = np.vstack([bez(s, np.linspace(0, 1, 120)) for s in SEGS])
line = LineString(curve)
cream = unary_union([line.buffer(LINE_T / 2, quad_segs=32)] + [Point(x, MID).buffer(NODE_R, quad_segs=48) for x in (XS[0], XS[2], XS[4])])
cut = unary_union([line.buffer(LINE_T / 2 + GAP, quad_segs=32)] + [Point(x, MID).buffer(NODE_R + GAP, quad_segs=48) for x in (XS[0], XS[2], XS[4])])
def bar(cx, t, b):
    r = BAR_W / 2
    return unary_union([box(cx - r, t + r, cx + r, b - r), Point(cx, t + r).buffer(r, quad_segs=48), Point(cx, b - r).buffer(r, quad_segs=48)])
bars = [bar(cx, t, b) for cx, t, b, _ in BARS]
allart = unary_union(bars + [cream])
maxr = max(np.hypot(x - 1024, y - 1024) for x, y in allart.convex_hull.exterior.coords)
TARGET_R = 31.0   # dp from center; Android's safe zone is 33
S = TARGET_R / maxr
print('max radius px', maxr, 'scale dp/px', S, 'art width dp', (allart.bounds[2]-allart.bounds[0]) * S,
      'line dp', LINE_T * S, 'gap dp', GAP * S)

def T(p):  # source px -> dp in 108 viewport
    return (54 + (p[0] - 1024) * S, 54 + (p[1] - 1024) * S)
f = lambda v: ('%.2f' % v).rstrip('0').rstrip('.')
def pt(p): x, y = T(p); return f(x) + ',' + f(y)

# exact path data for the colored layer
def bar_path(cx, t, b):
    r = BAR_W / 2
    return (f'M{pt((cx-r,t+r))}A{f(r*S)},{f(r*S)} 0 0,1 {pt((cx+r,t+r))}L{pt((cx+r,b-r))}'
            f'A{f(r*S)},{f(r*S)} 0 0,1 {pt((cx-r,b-r))}Z')
def wave_path():
    d = 'M' + pt(SEGS[0][0])
    for s in SEGS:
        d += 'C' + ' '.join(pt(p) for p in s[1:])
    return d
def circle_path(x, y, r):
    return (f'M{pt((x-r,y))}A{f(r*S)},{f(r*S)} 0 1,1 {pt((x+r,y))}A{f(r*S)},{f(r*S)} 0 1,1 {pt((x-r,y))}Z')
nodes = (XS[0], XS[2], XS[4])

def poly_path(geom, tol):
    geom = geom.simplify(tol / S, preserve_topology=True)
    polys = geom.geoms if isinstance(geom, MultiPolygon) else [geom]
    d = ''
    for p in polys:
        for ring in [p.exterior] + list(p.interiors):
            cs = list(ring.coords)[:-1]
            d += 'M' + 'L'.join(pt(c) for c in cs) + 'Z'
    return d

mono = unary_union([unary_union(bars).difference(cut), cream])

header = '<?xml version="1.0" encoding="utf-8"?>\n'
def vd(body, comment):
    return (header + f'<!-- {comment} -->\n'
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    android:width="108dp" android:height="108dp"\n'
            '    android:viewportWidth="108" android:viewportHeight="108">\n' + body + '</vector>\n')
fg = ''
for cx, t, b, col in BARS:
    fg += f'    <path android:fillColor="{col}" android:pathData="{bar_path(cx, t, b)}" />\n'
fg += (f'    <!-- dark gap around the line and nodes (same color as the background) -->\n'
       f'    <path android:strokeColor="{INK}" android:strokeWidth="{f((LINE_T+2*GAP)*S)}" android:strokeLineCap="round" android:strokeLineJoin="round" android:pathData="{wave_path()}" />\n')
for x in nodes:
    fg += f'    <path android:fillColor="{INK}" android:pathData="{circle_path(x, MID, NODE_R+GAP)}" />\n'
fg += f'    <path android:strokeColor="{CREAM}" android:strokeWidth="{f(LINE_T*S)}" android:strokeLineCap="round" android:strokeLineJoin="round" android:pathData="{wave_path()}" />\n'
for x in nodes:
    fg += f'    <path android:fillColor="{CREAM}" android:pathData="{circle_path(x, MID, NODE_R)}" />\n'
os.makedirs(OUT, exist_ok=True)
open(f'{OUT}/ic_launcher_foreground.xml', 'w').write(vd(fg, 'Vox Motif app icon: five Voice Confetti bars with a cream wavy line and three nodes. Drawn on the ink background (colors.xml).'))
mono_body = f'    <path android:fillColor="#FFFFFFFF" android:pathData="{poly_path(mono, 0.015)}" />\n'
open(f'{OUT}/ic_launcher_monochrome.xml', 'w').write(vd(mono_body, 'One-color Vox Motif icon for Android themed icons: the gaps around the line are cut out, so the system tint reads like the full icon.'))

# --- SVG previews (same geometry) ---
def svg_fg(bg=True, mask='square'):
    s = '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108">'
    if mask == 'circle': s += '<clipPath id="m"><circle cx="54" cy="54" r="36"/></clipPath><g clip-path="url(#m)">'
    else: s += '<clipPath id="m"><rect x="18" y="18" width="72" height="72" rx="20"/></clipPath><g clip-path="url(#m)">'
    s += f'<rect width="108" height="108" fill="{INK}"/>'
    for cx, t, b, col in BARS: s += f'<path fill="{col}" d="{bar_path(cx,t,b)}"/>'
    s += f'<path fill="none" stroke="{INK}" stroke-width="{(LINE_T+2*GAP)*S}" stroke-linecap="round" d="{wave_path()}"/>'
    for x in nodes: s += f'<path fill="{INK}" d="{circle_path(x,MID,NODE_R+GAP)}"/>'
    s += f'<path fill="none" stroke="{CREAM}" stroke-width="{LINE_T*S}" stroke-linecap="round" d="{wave_path()}"/>'
    for x in nodes: s += f'<path fill="{CREAM}" d="{circle_path(x,MID,NODE_R)}"/>'
    return s + '</g></svg>'
def svg_mono():
    return ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108"><clipPath id="m"><circle cx="54" cy="54" r="36"/></clipPath>'
            '<g clip-path="url(#m)"><rect width="108" height="108" fill="#DCE4F5"/>'
            f'<path fill="#2B3A55" fill-rule="nonzero" d="{poly_path(mono, 0.015)}"/></g></svg>')
open(f'{OUT}/preview_square.svg','w').write(svg_fg(mask='square'))
open(f'{OUT}/preview_circle.svg','w').write(svg_fg(mask='circle'))
open(f'{OUT}/preview_mono.svg','w').write(svg_mono())
# safe zone check
safe = Point(54, 54).buffer(33)
from shapely.affinity import affine_transform
art_dp = affine_transform(allart, [S, 0, 0, S, 54 - 1024*S, 54 - 1024*S])
print('inside safe zone:', safe.contains(art_dp))
