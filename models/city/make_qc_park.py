"""make_qc_park.py - life inside Quezon Memorial Circle for the Quezon City level (from Mark's walking-tour video).

Run: python3 make_qc_park.py [out_dir]  ->  qc_park.fpvsim.bin (+ .glb), FPVC v2, in level coordinates.
Uses the same OpenStreetMap export and build settings as the city (so the trees match), then adds, inside
Elliptical Road:
  - lampposts along the park paths (their lanterns light up at golden hour and night)
  - low hedges lining the promenades
  - fairy-light strings between the trees, light-wrapped trunks near the plazas, glowing heart arches
  - rows of food stalls with coloured tarps, umbrellas and white tents along the park roads, with bulb strings
  - Liwasang Aurora: red-tile plaza, a 35 m flagpole with the Philippine flag, a statue on a pedestal (generic figure)
Night lights carry emit 3: the app's shader makes them glow with the scene's night level (off by day).
Map data (c) OpenStreetMap contributors, ODbL (positions of paths and plazas).
"""
import math, os, random, sys
import numpy as np
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import osm_city as oc

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = sys.argv[1] if len(sys.argv) > 1 else HERE
NIGHT = 3.0                                    # emit marker: glows at night only
BULB, LANTERN, HEART = 0xFFD98A, 0xFFE7B0, 0xFF7A3A
LAMP, HEDGE, STONE, BRONZE, TILE = 0x23272B, 0x3F7A38, 0xCFC9BC, 0x5B4B3B, 0x9A4B3F
TARPS = [0xC8352E, 0x2E62B8, 0x3E9B52, 0xE0782A, 0xE8C33A, 0xB8336A]
STALL_WALLS = [0xD9D2C3, 0x7FA6C8, 0xE8E0CC, 0xC9B79A]

SKIP = "w5137720,w582383884,w582383885,w582383886,w582383887,w582383888".split(",")
layers, colliders, info = oc.build(os.path.join(HERE, "qc_circle.osm"), skip=SKIP, clear=[(-253.7, 83.8, 72.0)],
                                   paths=["Elliptical Road"], carriageways=[])
trees = info["tree_spots"]
city_boxes = np.array([(c[0], c[2], c[3], c[5]) for c in colliders if c[4] > 2.5])   # x0 z0 x1 z1 of tall things
nodes, ntags, ways, rels, bounds = oc.load(os.path.join(HERE, "qc_circle.osm"))
proj = oc.Proj(bounds)
loop = np.array(info["paths"]["Elliptical Road"]["points"])
rnd = random.Random(11)
m = oc.Mesh(); glow = oc.Mesh(); cols = []


def inside_park(p, margin=20.0):
    if not oc.inside(tuple(p), [tuple(q) for q in loop]): return False
    a, b = loop, np.roll(loop, -1, axis=0); d = b - a
    t = np.clip(((p[0] - a[:, 0]) * d[:, 0] + (p[1] - a[:, 1]) * d[:, 1]) / np.maximum((d ** 2).sum(1), 1e-9), 0, 1)
    return float(np.min(np.hypot(a[:, 0] + t * d[:, 0] - p[0], a[:, 1] + t * d[:, 1] - p[1]))) > margin


def blocked(x, z, pad=0.6):
    return bool(len(city_boxes) and ((city_boxes[:, 0] - pad < x) & (x < city_boxes[:, 2] + pad) &
                                     (city_boxes[:, 1] - pad < z) & (z < city_boxes[:, 3] + pad)).any())


def obox(cx, cz, ux, uz, length, depth, y0, y1, col, mesh=None, collide=True, emit=0.0):
    """Box centred at (cx, cz), long side along (ux, uz)."""
    mm = mesh or m; hx, hz = ux * length / 2, uz * length / 2; px, pz = -uz * depth / 2, ux * depth / 2
    c = [(cx - hx - px, cz - hz - pz), (cx + hx - px, cz + hz - pz), (cx + hx + px, cz + hz + pz), (cx - hx + px, cz - hz + pz)]
    for i in range(4):
        a, b = c[i], c[(i + 1) % 4]
        mm.quad((a[0], y0, a[1]), (a[0], y1, a[1]), (b[0], y1, b[1]), (b[0], y0, b[1]), col, emit)
    mm.quad((c[0][0], y1, c[0][1]), (c[3][0], y1, c[3][1]), (c[2][0], y1, c[2][1]), (c[1][0], y1, c[1][1]), col, emit)
    if collide:
        xs, zs = [q[0] for q in c], [q[1] for q in c]
        cols.append((min(xs), y0, min(zs), max(xs), y1, max(zs)))


def ribbon(pts, width, col, emit=NIGHT, mesh=None):
    """String of lights / thin strip along points, tilted 45 degrees so it shows from the side and above."""
    mm = mesh or glow
    for p, q in zip(pts, pts[1:]):
        dx, dz = q[0] - p[0], q[2] - p[2]; L = math.hypot(dx, dz) or 1.0
        ox, oy, oz = -dz / L * width / 2, width / 2, dx / L * width / 2
        mm.quad((p[0] - ox, p[1] - oy, p[2] - oz), (q[0] - ox, q[1] - oy, q[2] - oz), (q[0] + ox, q[1] + oy, q[2] + oz), (p[0] + ox, p[1] + oy, p[2] + oz), col, emit)


def catenary(a, b, sag, n=8):
    return [(a[0] + (b[0] - a[0]) * k / n, a[1] + (b[1] - a[1]) * k / n - sag * 4 * (k / n) * (1 - k / n), a[2] + (b[2] - a[2]) * k / n) for k in range(n + 1)]


# ---------------------------------------------------------------- park paths inside the circle
PATHS = {"pedestrian", "footway", "service", "cycleway", "path", "living_street"}
segs = []        # (ax, az, bx, bz, class, half width, way id)
for wid, (nds, t) in ways.items():
    hw = t.get("highway")
    if hw not in PATHS or t.get("area") == "yes": continue
    w = oc.ROAD.get(hw, (4,))[0]
    pts = [proj(*nodes[r]) for r in nds if r in nodes]
    for a, b in zip(pts, pts[1:]):
        if math.dist(a, b) > 0.5 and inside_park(((a[0] + b[0]) / 2, (a[1] + b[1]) / 2)):
            segs.append((a[0], a[1], b[0], b[1], hw, w / 2, wid))
centre = (-137.0, 12.0)                       # Liwasang Aurora, the middle of the circle
shrine = (-253.7, 83.8)


def walk(seg_list, spacing, start=0.0):
    """Yield (x, z, ux, uz, seg) every `spacing` metres along consecutive segments."""
    carry = start
    for s in seg_list:
        ax, az, bx, bz = s[:4]; L = math.hypot(bx - ax, bz - az); ux, uz = (bx - ax) / L, (bz - az) / L
        k = carry
        while k < L:
            yield ax + ux * k, az + uz * k, ux, uz, s
            k += spacing
        carry = k - L


# ---------------------------------------------------------------- lampposts (lantern lights at night)
def lamppost(x, z):
    oc.tube(m, (x, 0, z), (x, 4.0, z), 0.09, 0.06, LAMP, sides=4)
    obox(x, z, 1, 0, 0.5, 0.5, 3.95, 4.15, LAMP, collide=False)
    obox(x, z, 1, 0, 0.42, 0.42, 4.15, 4.7, LANTERN, mesh=glow, collide=False, emit=NIGHT)
    obox(x, z, 1, 0, 0.5, 0.5, 4.65, 4.75, LAMP, collide=False)
    cols.append((x - 0.12, 0, z - 0.12, x + 0.12, 4.75, z + 0.12))


n_lamps = 0
lamp_segs = [s for s in segs if s[4] in ("pedestrian", "footway", "service")]
for i, (x, z, ux, uz, s) in enumerate(walk(lamp_segs, 26.0, 6.0)):
    if n_lamps >= 260: break
    side = 1 if i % 2 else -1; off = s[5] + 1.0
    lx, lz = x - uz * off * side, z + ux * off * side
    if blocked(lx, lz) or not inside_park((lx, lz), 15): continue
    lamppost(lx, lz); n_lamps += 1

# ---------------------------------------------------------------- hedges along the promenades
hedge_len = 0.0
near_plaza = lambda s: min(math.dist(((s[0] + s[2]) / 2, (s[1] + s[3]) / 2), c) for c in (centre, shrine)) < 230
for s in [s for s in segs if s[4] in ("pedestrian", "footway") and near_plaza(s)]:
    ax, az, bx, bz, _, hw, _ = s; L = math.hypot(bx - ax, bz - az); ux, uz = (bx - ax) / L, (bz - az) / L
    n = max(1, int(L / 9)); piece = L / n
    for k in range(n):
        if hedge_len > 2600: break
        mx, mz = ax + ux * piece * (k + 0.5), az + uz * piece * (k + 0.5)
        for side in (-1, 1):
            hx, hz = mx - uz * (hw + 0.7) * side, mz + ux * (hw + 0.7) * side
            if blocked(hx, hz, 0.3): continue
            obox(hx, hz, ux, uz, piece - 0.4, 0.7, 0, 0.8, oc.shade(HEDGE, 0.9 + 0.2 * rnd.random()))
            hedge_len += piece

# ---------------------------------------------------------------- fairy lights in the trees
park_trees = [t for t in trees if inside_park((t[0], t[1]), 5)]
pairs, used = [], set()
for i, (x, z, h, cr) in enumerate(park_trees):
    best, bd = None, 34.0
    for j, (x2, z2, h2, cr2) in enumerate(park_trees):
        d = math.hypot(x2 - x, z2 - z)
        if j != i and 6 < d < bd and (min(i, j), max(i, j)) not in used: best, bd = j, d
    if best is not None and len(pairs) < 320:
        used.add((min(i, best), max(i, best))); pairs.append((i, best))
for i, j in pairs:
    a, b = park_trees[i], park_trees[j]
    ribbon(catenary((a[0], a[2] * 0.47, a[1]), (b[0], b[2] * 0.47, b[1]), 1.1), 0.2, BULB)
# light-wrapped trunks near the two plazas
wrapped = sorted(park_trees, key=lambda t: min(math.dist(t[:2], centre), math.dist(t[:2], shrine)))[:70]
for x, z, h, cr in wrapped:
    r = 0.32 + 0.022 * h + 0.05; top = h * 0.28; turns = 4; n = turns * 6
    ribbon([(x + r * math.cos(k * 2 * math.pi / 6), 0.6 + (top - 0.6) * k / n, z + r * math.sin(k * 2 * math.pi / 6)) for k in range(n + 1)], 0.16, BULB)


def heart(cx, cz, yaw, size=5.0):
    """Glowing heart arch standing on the ground (the walk-through photo frames in the video)."""
    ca, sa = math.cos(yaw), math.sin(yaw); pts = []
    for k in range(33):
        t = k / 32 * 2 * math.pi
        hx = 16 * math.sin(t) ** 3; hy = 13 * math.cos(t) - 5 * math.cos(2 * t) - 2 * math.cos(3 * t) - math.cos(4 * t)
        u, y = hx / 34 * size, (hy + 17) / 30 * size
        pts.append((cx + ca * u, y, cz + sa * u))
    for p, q in zip(pts, pts[1:]):           # flat strip in the heart's plane, both sides lit
        glow.quad((p[0], p[1] - 0.14, p[2]), (q[0], q[1] - 0.14, q[2]), (q[0], q[1] + 0.14, q[2]), (p[0], p[1] + 0.14, p[2]), HEART, NIGHT)


for k, (hx, hz, yaw) in enumerate(((-170, 60, 0.4), (-104, -30, 1.2), (-95, 40, -0.5), (-185, -35, 2.2))):
    if not blocked(hx, hz, 2): heart(hx, hz, yaw)

# ---------------------------------------------------------------- food stalls, umbrellas, tents
def stall(x, z, ux, uz, i):
    body = rnd.choice(STALL_WALLS); tarp = rnd.choice(TARPS)
    obox(x, z, ux, uz, 2.6, 2.0, 0, 2.2, body)
    # sloping tarp roof, overhanging toward the road (front = -perpendicular side)
    px, pz = -uz, ux; L2, D = 1.5, 1.35
    f, b_ = (-1.0, 2.75), (1.0, 2.35)
    q = [(x - ux * L2 + px * D * f[0], f[1], z - uz * L2 + pz * D * f[0]), (x + ux * L2 + px * D * f[0], f[1], z + uz * L2 + pz * D * f[0]),
         (x + ux * L2 + px * D * b_[0], b_[1], z + uz * L2 + pz * D * b_[0]), (x - ux * L2 + px * D * b_[0], b_[1], z - uz * L2 + pz * D * b_[0])]
    m.quad(*q, tarp)


def umbrella(x, z):
    col = rnd.choice(TARPS)
    oc.tube(m, (x, 0, z), (x, 2.4, z), 0.05, 0.04, 0xDDDDDD, sides=3)
    ring = [(x + 1.6 * math.cos(k * math.pi / 3), 2.15, z + 1.6 * math.sin(k * math.pi / 3)) for k in range(6)]
    top = (x, 2.75, z)
    for k in range(6):
        m.tri(top, ring[(k + 1) % 6], ring[k], col)
    cols.append((x - 1.6, 2.1, z - 1.6, x + 1.6, 2.75, z + 1.6)); cols.append((x - 0.06, 0, z - 0.06, x + 0.06, 2.1, z + 0.06))


def tent(x, z, ux, uz):
    obox(x, z, ux, uz, 3.0, 3.0, 0, 2.0, 0xF2F2EE)
    hx, hz, px, pz = ux * 1.6, uz * 1.6, -uz * 1.6, ux * 1.6
    c = [(x - hx - px, z - hz - pz), (x + hx - px, z + hz - pz), (x + hx + px, z + hz + pz), (x - hx + px, z - hz + pz)]
    apex = (x, 3.2, z)
    for k in range(4):
        a, b = c[k], c[(k + 1) % 4]
        m.tri((a[0], 2.0, a[1]), apex, (b[0], 2.0, b[1]), oc.shade(0xF2F2EE, 0.95 if k % 2 else 1.0))
    cols.append((min(q[0] for q in c), 2.0, min(q[1] for q in c), max(q[0] for q in c), 3.2, max(q[1] for q in c)))


stall_ways = {}
for s in segs:
    if s[4] in ("service", "pedestrian"): stall_ways.setdefault(s[6], []).append(s)
order = sorted(stall_ways.values(), key=lambda ss: min(math.dist(((s[0] + s[2]) / 2, (s[1] + s[3]) / 2), centre) for s in ss))
n_stalls = n_umb = n_tent = 0
for ss in order:
    if n_stalls >= 80: break
    row = []
    for i, (x, z, ux, uz, s) in enumerate(walk(ss, 3.3, 2.0)):
        off = s[5] + 2.2; sx, sz = x + uz * off, z - ux * off            # right side of the path
        if blocked(sx, sz, 1.6) or not inside_park((sx, sz), 18):
            if len(row) > 1: ribbon([(p[0], 2.55, p[1]) for p in row], 0.15, BULB)
            row = []; continue
        if i % 7 == 6: tent(sx, sz, ux, uz); n_tent += 1
        elif i % 4 == 3: umbrella(sx, sz); n_umb += 1
        else: stall(sx, sz, ux, uz, i); n_stalls += 1
        row.append((sx - uz * 1.4, sz + ux * 1.4))
        if n_stalls >= 80: break
    if len(row) > 1: ribbon([(p[0], 2.55, p[1]) for p in row], 0.15, BULB)

# ---------------------------------------------------------------- Liwasang Aurora: red tiles, flagpole, statue
for wid, (nds, t) in ways.items():
    if t.get("name") == "Liwasang Aurora":
        oc.flat_poly(m, oc.ring_xy(nds, nodes, proj), [], 0.095, TILE)
fx, fz = centre
oc.tube(m, (fx, 0, fz), (fx, 35, fz), 0.26, 0.12, 0xE6E6E6, sides=5)
cols.append((fx - 0.3, 0, fz - 0.3, fx + 0.3, 35, fz + 0.3))
x0, x1, y0, y1, ym = fx + 0.15, fx + 6.2, 30.5, 34.0, 32.25
m.quad((x0, ym, fz), (x0, y1, fz), (x1, y1, fz), (x1, ym, fz), 0x1C3FAA)
m.quad((x0, y0, fz), (x0, ym, fz), (x1, ym, fz), (x1, y0, fz), 0xC8202E)
m.tri((x0, y0, fz - 0.02), (x0, y1, fz - 0.02), (x0 + 3.0, ym, fz - 0.02), 0xF4F4F0)
sx, sz = -156.0, 30.0                                # statue on its pedestal, on the lawn by the plaza
obox(sx, sz, 1, 0, 2.6, 2.6, 0, 0.5, STONE)
obox(sx, sz, 1, 0, 2.0, 2.0, 0.5, 3.8, STONE)
for dx in (-0.22, 0.22):                             # a generic standing figure, bronze
    oc.tube(m, (sx + dx, 3.8, sz), (sx + dx * 0.8, 5.0, sz), 0.16, 0.14, BRONZE, sides=4)
oc.tube(m, (sx, 4.95, sz), (sx, 6.0, sz), 0.34, 0.3, BRONZE, sides=5)
oc.tube(m, (sx - 0.36, 5.9, sz), (sx - 0.45, 5.0, sz + 0.1), 0.09, 0.08, BRONZE, sides=4)
oc.tube(m, (sx + 0.36, 5.9, sz), (sx + 0.55, 6.6, sz - 0.2), 0.09, 0.08, BRONZE, sides=4)   # raised arm
oc.tube(m, (sx, 6.0, sz), (sx, 6.12, sz), 0.1, 0.1, BRONZE, sides=4)
oc.tube(m, (sx, 6.1, sz), (sx, 6.45, sz), 0.15, 0.12, BRONZE, sides=5)
cols.append((sx - 1.3, 0, sz - 1.3, sx + 1.3, 6.5, sz + 1.3))

out_layers = {"park": m, "lights": glow}
oc.write_fpvsim(os.path.join(OUT, "qc_park.fpvsim.bin"), out_layers, cols,
                {"model": "Quezon Memorial Circle park details (own models, Gabriel FPV Sim)",
                 "credit": "Map data (c) OpenStreetMap contributors, ODbL"})
oc.write_glb(os.path.join(OUT, "qc_park.glb"), out_layers)
print(f"park: {sum(len(l.v) for l in out_layers.values())} vertices, {len(cols)} colliders, {n_lamps} lamps, "
      f"{hedge_len:.0f} m hedges, {len(pairs)} light strings, {len(wrapped)} wrapped trunks, "
      f"{n_stalls} stalls, {n_umb} umbrellas, {n_tent} tents")
