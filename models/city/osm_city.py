#!/usr/bin/env python3
"""
osm_city.py - turn an OpenStreetMap export (.osm XML) into a low-poly 3D city.

Buildings at real heights (height / building:levels / type defaults, building:part aware),
roads as ribbons sized by class (with centre dashes on main roads), parks, grass, forest,
water and parking as flat areas, trees, and tall man-made towers.

    python3 osm_city.py map.osm --out out/ --name qc_circle [--formats glb,fpvsim,json,png] [--skip w123,r456]

--skip leaves out OSM objects by id (w = way, r = relation), e.g. a landmark you rebuild by hand in the app.
--clear x,z,r[;x,z,r] keeps scattered trees out of circles (metres), e.g. the plaza around that landmark.
--paths "Road A;Road B" stores those roads' centre lines in the info JSON (in driving direction for one-way
roads, joined into one line or loop), so the app can drive traffic along them.

Outputs (in --out):
  <name>.glb          three.js / Godot / Blender (one mesh per layer, vertex colours)
  <name>.fpvsim.bin   Gabriel FPV Sim level asset (vertices + box colliders + info)
  <name>.json         summary: size in metres, counts, named landmarks with positions and heights
  <name>_top.png      top-down map picture to check the result

Coordinates: metres around the map centre, X = east, Y = up, Z = south (north is -Z), like three.js.
Needs: pip install mapbox-earcut numpy (and trimesh for .glb, pillow for .png).
Map data (c) OpenStreetMap contributors, ODbL: show that credit wherever the city appears.
"""
import argparse, json, math, os, random, struct, sys
import xml.etree.ElementTree as ET

import numpy as np
import mapbox_earcut as earcut

# ------------------------------------------------------------------ style (edit freely)
BUILDING_COLORS = {
    "house": 0xD9C7A7, "residential": 0xD9C7A7, "apartments": 0xCBBBA0, "terrace": 0xD2BC98,
    "commercial": 0xB9C2CC, "retail": 0xC9B9A9, "office": 0xA9B7C6, "industrial": 0xA7A39B, "warehouse": 0xA7A39B,
    "hospital": 0xE6E6E0, "school": 0xD8B48A, "university": 0xD8B48A, "public": 0xCFC8B8, "government": 0xCFC8B8,
    "church": 0xE8E2D0, "civic": 0xCFC8B8, "construction": 0x9A9690, "roof": 0x8E8A84, "garage": 0xA9A49B,
    "default": 0xCFC6B6,
}
DEFAULT_HEIGHT = {  # metres when OSM has no height or levels
    "house": 6, "residential": 7, "detached": 6, "apartments": 12, "terrace": 7, "commercial": 9, "retail": 6,
    "office": 15, "industrial": 8, "warehouse": 8, "hospital": 15, "school": 9, "university": 12, "public": 10,
    "government": 12, "civic": 10, "church": 11, "garage": 3.5, "shed": 3, "hut": 3, "roof": 4, "construction": 5,
    "kiosk": 3, "toilets": 3.5, "default": 7,
}
LEVEL_H = 3.2
ROAD = {  # class: (width m, colour, layer height)
    "motorway": (14, 0x3C3F44, 0.09), "trunk": (12, 0x3C3F44, 0.09), "primary": (11, 0x3E4146, 0.09),
    "secondary": (9, 0x404348, 0.085), "tertiary": (8, 0x43464B, 0.08), "busway": (4, 0x7A4A44, 0.09),
    "unclassified": (6, 0x46494E, 0.075), "residential": (6, 0x46494E, 0.075), "living_street": (5, 0x4A4D52, 0.075),
    "service": (4, 0x4D5055, 0.07), "pedestrian": (4, 0xB8B0A2, 0.07), "footway": (2, 0xC2B9A8, 0.065),
    "path": (1.6, 0xB8A98C, 0.065), "cycleway": (2, 0x8C6A5A, 0.065), "steps": (2, 0xB0A898, 0.065),
}
LINK_OF = {"motorway_link": "motorway", "trunk_link": "trunk", "primary_link": "secondary",
           "secondary_link": "tertiary", "tertiary_link": "tertiary"}
DASHED = {"motorway", "trunk", "primary", "secondary", "tertiary"}
WALKWAYS = {"footway", "path", "cycleway", "pedestrian", "steps"}
AREAS = {  # (tag, value): (colour, layer height)
    ("leisure", "park"): (0x76A957, 0.03), ("leisure", "garden"): (0x6FA352, 0.035), ("landuse", "grass"): (0x7DB05C, 0.035),
    ("landuse", "forest"): (0x4E7F3A, 0.04), ("natural", "wood"): (0x4E7F3A, 0.04), ("natural", "scrub"): (0x6A8F45, 0.04),
    ("leisure", "pitch"): (0x5DA04A, 0.045), ("leisure", "sports_centre"): (0x9DB27F, 0.032), ("leisure", "playground"): (0xC9A97A, 0.045),
    ("natural", "water"): (0x3B7DB8, 0.05), ("water", "pond"): (0x3B7DB8, 0.05), ("landuse", "reservoir"): (0x3B7DB8, 0.05),
    ("amenity", "parking"): (0x8E8F90, 0.04), ("landuse", "commercial"): (0xB8B3AA, 0.02), ("landuse", "retail"): (0xB8B3AA, 0.02),
    ("landuse", "construction"): (0xA48E6E, 0.025), ("leisure", "promenade"): (0xC8BEAA, 0.045), ("place", "square"): (0xC8BEAA, 0.045),
}
TREE_TRUNK, TREE_LEAF = 0x6B4E32, 0x3F7A34
MAX_TREES = 380           # park and wood trees (big rain trees with real branches, so fewer)
MAX_STREET_TREES = 380    # rain trees lining the big roads, crowns arching over them
RAIN_LEAF = [0x5C8C38, 0x6E9A40, 0x4F7F33, 0x7FA64A, 0x66913C]   # yellow-green acacia (rain tree) canopies
POLE_ROADS = {"primary", "secondary", "tertiary"}  # electric poles and overhead wires along these
POLE_SPACING = 38.0
POLE_COL, WIRE_COL = 0x9A968E, 0x1C1C1E
STREET_TREE_ROADS = {"trunk", "primary", "secondary", "tertiary"}
# walls get a random colour from these when OSM gives none (ordinary buildings), glass for tall ones
WALL_PALETTE = [0xE9E4DA, 0xDCCDB2, 0xC9CED3, 0xE3C9A8, 0xBFAE97, 0xCFD8CF, 0xD9BBA2, 0xE6DFC8]
GLASS_PALETTE = [0x5E7F99, 0x6C8FA3, 0x4F6E80, 0x7FA0A8, 0x6A7F8F]
PLAIN_KINDS = {"yes", "house", "residential", "detached", "apartments", "terrace", "commercial", "retail", "office", "default"}
NO_WINDOWS = {"roof", "shed", "garage", "hut", "kiosk", "toilets", "construction", "carport", "greenhouse"}
WALL_EMIT = 2.0           # marks building walls: the app's shader draws windows on them


# ------------------------------------------------------------------ OSM reading
def load(path):
    root = ET.parse(path).getroot()
    b = root.find("bounds")
    nodes, ntags = {}, {}
    for n in root.iter("node"):
        nodes[n.get("id")] = (float(n.get("lat")), float(n.get("lon")))
        t = {x.get("k"): x.get("v") for x in n.findall("tag")}
        if t:
            ntags[n.get("id")] = t
    ways = {}
    for w in root.iter("way"):
        ways[w.get("id")] = ([nd.get("ref") for nd in w.findall("nd")], {x.get("k"): x.get("v") for x in w.findall("tag")})
    rels = []
    for r in root.iter("relation"):
        rels.append(([(m.get("type"), m.get("ref"), m.get("role")) for m in r.findall("member")],
                     {x.get("k"): x.get("v") for x in r.findall("tag")}, r.get("id")))
    if b is not None:
        bounds = tuple(float(b.get(k)) for k in ("minlat", "minlon", "maxlat", "maxlon"))
    else:
        lats = [p[0] for p in nodes.values()]; lons = [p[1] for p in nodes.values()]
        bounds = (min(lats), min(lons), max(lats), max(lons))
    return nodes, ntags, ways, rels, bounds


class Proj:
    """Equirectangular projection around the map centre: metres, X east, Z south."""
    def __init__(self, bounds):
        self.lat0 = (bounds[0] + bounds[2]) / 2; self.lon0 = (bounds[1] + bounds[3]) / 2
        self.kx = 111320.0 * math.cos(math.radians(self.lat0)); self.kz = 110540.0

    def __call__(self, lat, lon):
        return ((lon - self.lon0) * self.kx, -(lat - self.lat0) * self.kz)


def num(v):
    if v is None:
        return None
    try:
        return float(str(v).replace("m", "").replace(",", ".").split(";")[0].strip())
    except ValueError:
        return None


def assemble_rings(segs):
    """Join way node lists that share end points into closed rings."""
    segs = [list(s) for s in segs if len(s) >= 2]
    rings = []
    while segs:
        ring = segs.pop(0)
        changed = True
        while ring[0] != ring[-1] and changed:
            changed = False
            for i, s in enumerate(segs):
                if s[0] == ring[-1]: ring += s[1:]
                elif s[-1] == ring[-1]: ring += s[::-1][1:]
                elif s[-1] == ring[0]: ring = s[:-1] + ring
                elif s[0] == ring[0]: ring = s[::-1][:-1] + ring
                else: continue
                segs.pop(i); changed = True; break
        if ring[0] == ring[-1] and len(ring) >= 4:
            rings.append(ring)
    return rings


def polygons(ways, rels, want):
    """Closed ways and multipolygon relations whose tags pass want(tags). Yields (outer, [holes], tags, id)."""
    used_as_outer = set()
    for members, tags, rid in rels:
        if tags.get("type") != "multipolygon" or not want(tags):
            continue
        outer = assemble_rings([ways[ref][0] for t, ref, role in members if t == "way" and ref in ways and role != "inner"])
        inner = assemble_rings([ways[ref][0] for t, ref, role in members if t == "way" and ref in ways and role == "inner"])
        for t, ref, role in members:
            if role != "inner": used_as_outer.add(ref)
        for o in outer:
            yield o, inner, tags, "r" + rid
    for wid, (nds, tags) in ways.items():
        if len(nds) >= 4 and nds[0] == nds[-1] and want(tags) and not (wid in used_as_outer and not tags):
            yield nds, [], tags, "w" + wid


# ------------------------------------------------------------------ mesh building
class Mesh:
    """Triangle soup: pos3 normal3 colour3 emit1 per vertex (Gabriel FPV Sim layout)."""
    def __init__(self):
        self.v = []

    def tri(self, a, b, c, col, emit=0.0, nrm=None, nrms=None):
        """nrm: one normal for the face; nrms: one per corner (smooth shading). Default: the face's own."""
        n = np.cross(np.subtract(b, a), np.subtract(c, a))
        l = np.linalg.norm(n)
        if l < 1e-9: return
        n = n / l if nrm is None else np.asarray(nrm) / np.linalg.norm(nrm)
        ns = [np.asarray(q, float) / max(np.linalg.norm(q), 1e-9) for q in nrms] if nrms else (n, n, n)
        r, g, bb = ((col >> 16) & 255) / 255, ((col >> 8) & 255) / 255, (col & 255) / 255
        for p, q in zip((a, b, c), ns):
            self.v.append((p[0], p[1], p[2], q[0], q[1], q[2], r, g, bb, emit))

    def quad(self, a, b, c, d, col, emit=0.0):
        self.tri(a, b, c, col, emit); self.tri(a, c, d, col, emit)

    def array(self):
        return np.array(self.v, dtype=np.float32).reshape(-1, 10) if self.v else np.zeros((0, 10), np.float32)


def shade(col, f):
    return (min(255, int(((col >> 16) & 255) * f)) << 16) | (min(255, int(((col >> 8) & 255) * f)) << 8) | min(255, int((col & 255) * f))


def ring_xy(ring, nodes, proj):
    pts = [proj(*nodes[r]) for r in ring if r in nodes]
    if len(pts) > 1 and pts[0] == pts[-1]: pts = pts[:-1]
    # drop repeated points
    out = []
    for p in pts:
        if not out or abs(p[0] - out[-1][0]) + abs(p[1] - out[-1][1]) > 0.05: out.append(p)
    return out


def area2(pts):
    return sum(pts[i][0] * pts[(i + 1) % len(pts)][1] - pts[(i + 1) % len(pts)][0] * pts[i][1] for i in range(len(pts)))


def flat_poly(mesh, outer, holes, y, col, emit=0.0):
    """Horizontal polygon with holes, facing up."""
    if len(outer) < 3: return
    verts = list(outer); rings = [len(outer)]
    for h in holes:
        if len(h) >= 3: verts += h; rings.append(len(verts))
    arr = np.array(verts, dtype=np.float64)
    try:
        idx = earcut.triangulate_float64(arr, np.array(rings, dtype=np.uint32))
    except Exception:
        return
    for i in range(0, len(idx), 3):
        a, b, c = (arr[idx[i + k]] for k in range(3))
        A, B, C = (a[0], y, a[1]), (b[0], y, b[1]), (c[0], y, c[1])
        # make it face up (+Y)
        if (B[2] - A[2]) * (C[0] - A[0]) - (B[0] - A[0]) * (C[2] - A[2]) < 0: B, C = C, B
        mesh.tri(A, B, C, col, emit)


def extrude(mesh, outer, holes, y0, y1, wall, roof, wall_emit=0.0):
    for ring in [outer] + holes:
        n = len(ring)
        ccw = area2(ring) > 0      # in X-east/Z-south space
        for i in range(n):
            a, b = ring[i], ring[(i + 1) % n]
            if not ccw: a, b = b, a
            # outward wall: for counter-clockwise rings in (x, z) the outside is on the left of a->b... pick by test
            A0, B0, B1, A1 = (a[0], y0, a[1]), (b[0], y0, b[1]), (b[0], y1, b[1]), (a[0], y1, a[1])
            mesh.quad(A0, A1, B1, B0, wall, wall_emit)
    flat_poly(mesh, outer, holes, y1, roof)


def inside(pt, ring):
    x, z = pt; c = False
    for i in range(len(ring)):
        x1, z1 = ring[i]; x2, z2 = ring[(i + 1) % len(ring)]
        if (z1 > z) != (z2 > z) and x < (x2 - x1) * (z - z1) / (z2 - z1 + 1e-12) + x1: c = not c
    return c


def boxes_for(outer, holes, y0, y1, cell=2.0):
    """Cover a footprint with axis-aligned boxes: rasterize to a grid, merge runs into rectangles."""
    xs = [p[0] for p in outer]; zs = [p[1] for p in outer]
    x0, x1, z0, z1 = min(xs), max(xs), min(zs), max(zs)
    if (x1 - x0) * (z1 - z0) < 4 * cell * cell:          # small: one box
        return [(x0, y0, z0, x1, y1, z1)]
    nx = max(1, int(math.ceil((x1 - x0) / cell))); nz = max(1, int(math.ceil((z1 - z0) / cell)))
    grid = np.zeros((nz, nx), bool)
    for j in range(nz):
        for i in range(nx):
            p = (x0 + (i + 0.5) * cell, z0 + (j + 0.5) * cell)
            grid[j, i] = inside(p, outer) and not any(inside(p, h) for h in holes)
    out = []
    used = np.zeros_like(grid)
    for j in range(nz):
        i = 0
        while i < nx:
            if grid[j, i] and not used[j, i]:
                i2 = i
                while i2 + 1 < nx and grid[j, i2 + 1] and not used[j, i2 + 1]: i2 += 1
                j2 = j
                while j2 + 1 < nz and grid[j2 + 1, i:i2 + 1].all() and not used[j2 + 1, i:i2 + 1].any(): j2 += 1
                used[j:j2 + 1, i:i2 + 1] = True
                out.append((x0 + i * cell, y0, z0 + j * cell, min(x1, x0 + (i2 + 1) * cell), y1, min(z1, z0 + (j2 + 1) * cell)))
                i = i2 + 1
            else:
                i += 1
    return out or [(x0, y0, z0, x1, y1, z1)]


def tube(mesh, p0, p1, r0, r1, col, sides=3, twist=0.0):
    """Tapered tube from p0 (radius r0) to p1 (radius r1), smooth shaded so a 3-5 sided tube reads as round."""
    ax = np.subtract(p1, p0); L = np.linalg.norm(ax)
    if L < 1e-6: return
    ax = ax / L
    u = np.cross(ax, (0, 1, 0) if abs(ax[1]) < 0.9 else (1, 0, 0)); u /= np.linalg.norm(u); v = np.cross(ax, u)
    dirs = [u * math.cos(twist + k * 2 * math.pi / sides) + v * math.sin(twist + k * 2 * math.pi / sides) for k in range(sides)]
    for k in range(sides):
        d0, d1 = dirs[k], dirs[(k + 1) % sides]
        a0, b0 = np.add(p0, d0 * r0), np.add(p0, d1 * r0); a1, b1 = np.add(p1, d0 * r1), np.add(p1, d1 * r1)
        mesh.tri(a0, a1, b1, col, nrms=(d0, d0, d1)); mesh.tri(a0, b1, b0, col, nrms=(d0, d1, d1))


def tree(mesh, x, z, h, cr, rnd, lean=None):
    """Rain tree (acacia) like the ones arching over QC Circle's roads, ~94 triangles, all smooth shaded:
    a 5-sided tapered trunk forking low into three distinct limbs that bend outward (two segments each),
    each carrying a rounded canopy lump (8-sided, ellipsoid normals) at its end, so branches read clearly
    under a broad crown. Street trees lean their first limb out over the road."""
    fork = h * rnd.uniform(0.28, 0.34)
    r0 = 0.32 + 0.022 * h; r1 = r0 * 0.72
    tx, tz = x + rnd.uniform(-0.4, 0.4), z + rnd.uniform(-0.4, 0.4)              # trunk top wanders a little
    tube(mesh, (x, 0, z), (tx, fork, tz), r0, r1, TREE_TRUNK, sides=5, twist=rnd.random())
    base = rnd.choice(RAIN_LEAF)
    a0 = lean if lean is not None else rnd.random() * 2 * math.pi
    for i in range(3):
        a = a0 + i * 2 * math.pi / 3 + rnd.uniform(-0.35, 0.35)
        reach = cr * (0.62 if (lean is not None and i == 0) else 0.48) * rnd.uniform(0.85, 1.1)
        ey = h * rnd.uniform(0.6, 0.7)
        ex, ez = tx + reach * math.cos(a), tz + reach * math.sin(a)
        mx, mz = tx + reach * 0.38 * math.cos(a), tz + reach * 0.38 * math.sin(a)   # bend: steep first, then out
        my = fork + (ey - fork) * 0.72
        rl = r1 * 0.62
        tube(mesh, (tx, fork * 0.96, tz), (mx, my, mz), rl, rl * 0.68, TREE_TRUNK, twist=a)
        tube(mesh, (mx, my, mz), (ex, ey, ez), rl * 0.68, rl * 0.38, TREE_TRUNK, twist=a)
        # canopy lump sitting on the limb end
        rr = cr * rnd.uniform(0.5, 0.6); ry = rr * rnd.uniform(0.52, 0.62)        # puffy, not a flat plate
        cx, cy, cz = ex, ey + ry * 0.45, ez
        leaf = shade(base, 0.9 + 0.2 * rnd.random()); under = shade(leaf, 0.78)
        ang = [k * math.pi / 4 + rnd.uniform(-0.12, 0.12) for k in range(8)]     # 8-sided: round outline
        ring = [(cx + rr * rnd.uniform(0.88, 1.08) * math.cos(t), cy + rnd.uniform(-0.15, 0.15) * ry, cz + rr * rnd.uniform(0.88, 1.08) * math.sin(t)) for t in ang]
        top = (cx, cy + ry, cz); bot = (cx, cy - ry * 0.75, cz)
        rn = [(math.cos(t), 0.25, math.sin(t)) for t in ang]           # rounded edge, a touch up (no black undersides)
        for k in range(8):
            p, q = ring[k], ring[(k + 1) % 8]
            mesh.tri(top, q, p, leaf, nrms=((0, 1, 0), rn[(k + 1) % 8], rn[k]))
            mesh.tri(bot, p, q, under, nrms=((0, 1, 0), rn[k], rn[(k + 1) % 8]))
    return base


TREE_TRIS, FAR_TREE_TRIS = 94, 20


def far_tree(mesh, x, z, h, cr, base):
    """The same tree seen from far away (over ~200 m), 20 triangles, no random numbers (so the near trees and
    everything after them stay exactly as they were): 4-sided trunk to the crown, one 6-sided rounded crown
    as wide as the three canopy lumps together, in the tree's own leaf colour."""
    tube(mesh, (x, 0, z), (x, h * 0.62, z), 0.32 + 0.022 * h, 0.2, TREE_TRUNK, sides=4)
    rr = cr * 0.98; ry = cr * 0.36
    cx, cy, cz = x, h * 0.65 + cr * 0.12, z
    leaf = shade(base, 1.0); under = shade(leaf, 0.78)
    ang = [k * math.pi / 3 for k in range(6)]
    ring = [(cx + rr * math.cos(t), cy, cz + rr * math.sin(t)) for t in ang]
    rn = [(math.cos(t), 0.25, math.sin(t)) for t in ang]
    top = (cx, cy + ry, cz); bot = (cx, cy - ry * 0.75, cz)
    for k in range(6):
        p, q = ring[k], ring[(k + 1) % 6]
        mesh.tri(top, q, p, leaf, nrms=((0, 1, 0), rn[(k + 1) % 6], rn[k]))
        mesh.tri(bot, p, q, under, nrms=((0, 1, 0), rn[k], rn[(k + 1) % 6]))


def poles_and_wires(mesh, colliders, ways, nodes, proj, on_road, cb, rnd):
    """Concrete electric poles along one side of the big roads with three wires on a cross-arm (9 m) and a
    sagging telecom bundle (6.8 m) between them. Wires are flying hazards: thin collider boxes along each span."""
    def post(x, z):
        s, h = 0.16, 9.6
        c = [(x - s, z - s), (x + s, z - s), (x + s, z + s), (x - s, z + s)]
        for i in range(4):
            a, b = c[i], c[(i + 1) % 4]
            mesh.quad((a[0], 0, a[1]), (a[0], h, a[1]), (b[0], h, b[1]), (b[0], 0, b[1]), POLE_COL)
        colliders.append((x - s, 0, z - s, x + s, h, z + s))
    def wire(a, b, sag):
        # 4 pieces, ribbon tilted 45 degrees so it shows from the side and from above
        L = math.dist((a[0], a[2]), (b[0], b[2]))
        if L < 1: return
        ux, uz = (b[0] - a[0]) / L, (b[2] - a[2]) / L
        w = 0.05; ox, oy, oz = -uz * w, w, ux * w
        pts = []
        for k in range(5):
            t = k / 4
            pts.append((a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t - sag * 4 * t * (1 - t), a[2] + (b[2] - a[2]) * t))
        for p, q in zip(pts, pts[1:]):
            mesh.quad((p[0] - ox, p[1] - oy, p[2] - oz), (q[0] - ox, q[1] - oy, q[2] - oz), (q[0] + ox, q[1] + oy, q[2] + oz), (p[0] + ox, p[1] + oy, p[2] + oz), WIRE_COL)
    n_poles = 0
    for wid, (nds, t) in ways.items():
        hw = t.get("highway"); cls = LINK_OF.get(hw, hw)
        if cls not in POLE_ROADS or t.get("tunnel") or t.get("bridge"): continue
        w = ROAD[cls][0]; lanes = num(t.get("lanes"))
        if lanes and cls in DASHED: w = max(w * 0.6, lanes * 3.3)
        pts = [proj(*nodes[r]) for r in nds if r in nodes]
        # walk the way, dropping a pole every POLE_SPACING metres: left side, or the outer (right) kerb of a one-way
        # carriageway, so poles don't land in the median of a dual road
        side = -1.0 if t.get("oneway") == "yes" else 1.0
        spots = []; carry = POLE_SPACING * 0.5
        for a, b in zip(pts, pts[1:]):
            L = math.dist(a, b)
            if L < 0.5: continue
            ux, uz = (b[0] - a[0]) / L, (b[1] - a[1]) / L
            k = carry
            while k < L:
                off = w / 2 + 1.8          # just outside on_road()'s kerb margin
                spots.append((a[0] + ux * k + uz * off * side, a[1] + uz * k - ux * off * side, ux, uz))
                k += POLE_SPACING
            carry = k - L
        prev = None
        for x, z, ux, uz in spots:
            ok = not on_road((x, z), True) and not (len(cb) and ((cb[:, 0] - 0.5 < x) & (x < cb[:, 2] + 0.5) & (cb[:, 1] - 0.5 < z) & (z < cb[:, 3] + 0.5)).any())
            if not ok: prev = None; continue
            post(x, z); n_poles += 1
            ax, az = -uz * 0.9, ux * 0.9          # cross-arm across the road direction
            mesh.quad((x - ax, 9.0, z - az), (x - ax, 9.12, z - az), (x + ax, 9.12, z + az), (x + ax, 9.0, z + az), POLE_COL)
            if prev and math.dist(prev[:2], (x, z)) < POLE_SPACING * 1.3:
                px, pz, pax, paz = prev
                for f in (-1, 0, 1):
                    wire((px + pax * f, 9.15, pz + paz * f), (x + ax * f, 9.15, z + az * f), 0.55)
                wire((px, 6.8, pz), (x, 6.8, z), 0.8)
                # collider boxes along the span (a box round the wire bundle every ~5 m)
                n = max(2, int(math.dist((px, pz), (x, z)) / 5))
                for k in range(n):
                    t0, t1 = k / n, (k + 1) / n
                    xa, za = px + (x - px) * t0, pz + (z - pz) * t0; xb, zb = px + (x - px) * t1, pz + (z - pz) * t1
                    sag = 0.55 * 4 * ((t0 + t1) / 2) * (1 - (t0 + t1) / 2)
                    colliders.append((min(xa, xb) - 0.5, 8.9 - sag, min(za, zb) - 0.5, max(xa, xb) + 0.5, 9.35 - sag, max(za, zb) + 0.5))
            prev = (x, z, ax, az)
    return n_poles


# ------------------------------------------------------------------ main build
def build(path, seed=7, skip=(), clear=(), paths=(), carriageways=()):
    nodes, ntags, ways, rels, bounds = load(path)
    skip = set(skip)
    proj = Proj(bounds)
    rnd = random.Random(seed)
    layers = {"buildings": Mesh(), "roads": Mesh(), "areas": Mesh(), "trees": Mesh(), "wires": Mesh()}
    far_trees = Mesh()          # simple versions of the same trees, same order (written by --split-trees)
    colliders, landmarks = [], []

    # areas first
    def is_area(t):
        return any((k, t.get(k)) in AREAS for k in ("leisure", "landuse", "natural", "amenity", "water", "place")) and "building" not in t
    tree_zones = []
    for outer, inner, tags, pid in polygons(ways, rels, is_area):
        o = ring_xy(outer, nodes, proj); hs = [ring_xy(h, nodes, proj) for h in inner]
        for k in ("leisure", "landuse", "natural", "amenity", "water", "place"):
            if (k, tags.get(k)) in AREAS:
                col, y = AREAS[(k, tags.get(k))]
                flat_poly(layers["areas"], o, hs, y, col)
                if tags.get(k) in ("park", "forest", "wood", "garden"):
                    tree_zones.append((o, hs, 13.0 if tags.get(k) in ("forest", "wood") else 17.0))
                break

    # buildings (building:part replaces its parent outline, like OSM 3D renderers)
    parts = list(polygons(ways, rels, lambda t: "building:part" in t and t.get("building:part") != "no"))
    part_cent = [np.mean(ring_xy(o, nodes, proj), axis=0) for o, _, _, _ in parts if len(ring_xy(o, nodes, proj)) >= 3]
    bld = list(polygons(ways, rels, lambda t: "building" in t and t.get("building") != "no"))
    count_b = 0
    for outer, inner, tags, pid in bld + [p for p in parts]:
        if pid in skip: continue
        is_part = "building:part" in tags
        if tags.get("location") == "underground" or (num(tags.get("layer")) or 0) < 0:
            continue
        o = ring_xy(outer, nodes, proj); hs = [ring_xy(h, nodes, proj) for h in inner]
        if len(o) < 3 or abs(area2(o)) < 2: continue
        if not is_part and part_cent and any(inside(tuple(c), o) for c in part_cent):
            continue       # drawn by its parts
        kind = tags.get("building") if not is_part else tags.get("building", "default")
        h = num(tags.get("height"))
        lv = num(tags.get("building:levels"))
        if h is None and lv is not None: h = lv * LEVEL_H + 1.0
        if h is None:
            base = DEFAULT_HEIGHT.get(kind, DEFAULT_HEIGHT["default"])
            h = base * (0.85 + 0.3 * random.Random(pid).random())
        y0 = num(tags.get("min_height")) or ((num(tags.get("building:min_level")) or 0) * LEVEL_H)
        if kind == "roof": y0 = max(y0, h - 0.6)
        col = tags.get("building:colour")
        r_c = random.Random(pid + "c")
        if col and col.startswith("#") and len(col) == 7: wall = int(col[1:], 16)
        elif h >= 24: wall = r_c.choice(GLASS_PALETTE)                    # towers: glass
        elif kind in PLAIN_KINDS or kind not in BUILDING_COLORS: wall = r_c.choice(WALL_PALETTE)
        else: wall = BUILDING_COLORS[kind]
        wall = shade(wall, 0.92 + 0.16 * r_c.random())
        windows = h - y0 >= 3.0 and kind not in NO_WINDOWS
        extrude(layers["buildings"], o, hs, y0, h, wall, shade(wall, 0.78), WALL_EMIT if windows else 0.0)
        colliders += boxes_for(o, hs, y0, h)
        count_b += 1
        if tags.get("name"):
            c = np.mean(o, axis=0)
            landmarks.append({"name": tags["name"], "x": round(float(c[0]), 1), "z": round(float(c[1]), 1), "height": round(h, 1)})

    # tall man-made structures with a height (towers, masts)
    for outer, inner, tags, pid in polygons(ways, rels, lambda t: t.get("man_made") in ("tower", "mast", "chimney") and "building" not in t):
        o = ring_xy(outer, nodes, proj); h = num(tags.get("height")) or 20
        if len(o) < 3 or pid in skip: continue
        if tags.get("tower:type") == "communication" or tags.get("man_made") == "mast":
            for b in range(7):      # red and white bands, like aviation-marked radio towers
                extrude(layers["buildings"], o, [], h * b / 7, h * (b + 1) / 7, 0xD8352A if b % 2 == 0 else 0xF2F2F2, 0xD8352A)
        else:
            extrude(layers["buildings"], o, [], 0, h, 0x9AA0A6, 0xD0D4D8)
        colliders += boxes_for(o, [], 0, h)
        landmarks.append({"name": tags.get("name", "Tower"), "x": round(float(np.mean(o, axis=0)[0]), 1), "z": round(float(np.mean(o, axis=0)[1]), 1), "height": h})

    # roads
    count_r = 0
    for wid, (nds, tags) in ways.items():
        hw = tags.get("highway")
        if not hw or tags.get("tunnel") in ("yes", "building_passage") or tags.get("area") == "yes": continue
        cls = LINK_OF.get(hw, hw)
        if cls not in ROAD: continue
        w, col, y = ROAD[cls]
        lanes = num(tags.get("lanes"))
        if lanes and cls in DASHED: w = max(w * 0.6, lanes * 3.3)
        pts = [proj(*nodes[r]) for r in nds if r in nodes]
        if len(pts) < 2: continue
        m = layers["roads"]
        for i in range(len(pts) - 1):
            (ax, az), (bx, bz) = pts[i], pts[i + 1]
            dx, dz = bx - ax, bz - az; L = math.hypot(dx, dz)
            if L < 0.01: continue
            nx, nz = -dz / L * w / 2, dx / L * w / 2
            m.quad((ax + nx, y, az + nz), (bx + nx, y, bz + nz), (bx - nx, y, bz - nz), (ax - nx, y, az - nz), col)
            if cls in DASHED:      # centre dashes, 4 m every 12 m
                s = 0.0
                while s + 4 < L:
                    px, pz = ax + dx * s / L, az + dz * s / L; qx, qz = ax + dx * (s + 4) / L, az + dz * (s + 4) / L
                    ex, ez = -dz / L * 0.08, dx / L * 0.08
                    m.quad((px + ex, y + 0.005, pz + ez), (qx + ex, y + 0.005, qz + ez), (qx - ex, y + 0.005, qz - ez), (px - ex, y + 0.005, pz - ez), 0xE8E4D8)
                    s += 12
        # round the joints at bends so they don't show gaps
        for i in range(1, len(pts) - 1):
            a1 = math.atan2(pts[i][1] - pts[i - 1][1], pts[i][0] - pts[i - 1][0])
            a2 = math.atan2(pts[i + 1][1] - pts[i][1], pts[i + 1][0] - pts[i][0])
            if abs(math.remainder(a2 - a1, 2 * math.pi)) < math.radians(8): continue
            px, pz = pts[i]; r = w / 2
            ring = [(px + r * math.cos(a), pz + r * math.sin(a)) for a in (k * math.pi / 3 for k in range(6))]
            flat_poly(m, ring, [], y - 0.002, col)
        count_r += 1

    # trees: OSM tree points, tree rows, then scattered in parks and woods
    spots = []
    for nid, t in ntags.items():
        if t.get("natural") == "tree": spots.append(proj(*nodes[nid]))
    for wid, (nds, tags) in ways.items():
        if tags.get("natural") == "tree_row":
            pts = [proj(*nodes[r]) for r in nds if r in nodes]
            for i in range(len(pts) - 1):
                L = math.dist(pts[i], pts[i + 1]); k = 0.0
                while k < L:
                    spots.append((pts[i][0] + (pts[i + 1][0] - pts[i][0]) * k / L, pts[i][1] + (pts[i + 1][1] - pts[i][1]) * k / L)); k += 8
    for o, hs, spacing in tree_zones:
        xs = [p[0] for p in o]; zs = [p[1] for p in o]
        x = min(xs)
        while x < max(xs):
            z = min(zs)
            while z < max(zs):
                p = (x + rnd.uniform(-3, 3), z + rnd.uniform(-3, 3))
                if inside(p, o) and not any(inside(p, h) for h in hs): spots.append(p)
                z += spacing
            x += spacing
    # keep trees off roads and out of buildings (use the collider boxes and road ribbons' centre lines)
    segs = []   # road ribbons as segments with half widths, to keep trees off the tarmac
    for wid, (nds, t) in ways.items():
        hw = t.get("highway"); cls = LINK_OF.get(hw, hw)
        if cls not in ROAD or t.get("tunnel") in ("yes", "building_passage"): continue
        w = ROAD[cls][0]; lanes = num(t.get("lanes"))
        if lanes and cls in DASHED: w = max(w * 0.6, lanes * 3.3)
        pts = [proj(*nodes[r]) for r in nds if r in nodes]
        walk = 1.0 if cls in WALKWAYS else 0.0
        segs += [(a[0], a[1], b[0], b[1], w / 2 + 1.5, walk) for a, b in zip(pts, pts[1:])]
    S6 = np.array(segs) if segs else np.zeros((0, 6))
    S = S6[:, :5]; SC = S6[S6[:, 5] == 0][:, :5]     # all ribbons / car roads only (street trees and poles may stand on footpaths)
    def on_road(p, cars_only=False):
        R = SC if cars_only else S
        if not len(R): return False
        ax, az, bx, bz, hw = R.T; dx, dz = bx - ax, bz - az
        t = np.clip(((p[0] - ax) * dx + (p[1] - az) * dz) / np.maximum(dx * dx + dz * dz, 1e-9), 0, 1)
        return bool((np.hypot(ax + t * dx - p[0], az + t * dz - p[1]) < hw).any())
    keep = []
    cb = np.array([(c[0], c[2], c[3], c[5]) for c in colliders]) if colliders else np.zeros((0, 4))
    for p in spots:
        if any(math.hypot(p[0] - cx, p[1] - cz) < cr for cx, cz, cr in clear): continue
        if len(cb) and ((cb[:, 0] - 1 < p[0]) & (p[0] < cb[:, 2] + 1) & (cb[:, 1] - 1 < p[1]) & (p[1] < cb[:, 3] + 1)).any(): continue
        if on_road(p): continue
        keep.append(p)
    rnd.shuffle(keep); keep = keep[:MAX_TREES]
    # street trees: both sides of the big roads, every ~14 m, just off the kerb
    street = []
    for wid, (nds, t) in ways.items():
        hw = t.get("highway"); cls = LINK_OF.get(hw, hw)
        if cls not in STREET_TREE_ROADS or t.get("tunnel") or t.get("bridge"): continue
        w = ROAD[cls][0]; lanes = num(t.get("lanes"))
        if lanes and cls in DASHED: w = max(w * 0.6, lanes * 3.3)
        pts = [proj(*nodes[r]) for r in nds if r in nodes]
        for a, b in zip(pts, pts[1:]):
            L = math.dist(a, b)
            if L < 1: continue
            ux, uz = (b[0] - a[0]) / L, (b[1] - a[1]) / L
            k = 7.0
            while k < L - 3:
                for side in (-1, 1):
                    off = w / 2 + 2.6
                    street.append((a[0] + ux * k - uz * off * side + rnd.uniform(-0.8, 0.8), a[1] + uz * k + ux * off * side + rnd.uniform(-0.8, 0.8),
                                   math.atan2(-ux * side, uz * side)))     # direction from the tree toward the road
                k += 19.0 * rnd.uniform(0.85, 1.15)
    placed = [(x, z) for x, z in keep]
    st = []
    for p in street:
        if any(math.hypot(p[0] - cx, p[1] - cz) < cr for cx, cz, cr in clear): continue
        if len(cb) and ((cb[:, 0] - 1.5 < p[0]) & (p[0] < cb[:, 2] + 1.5) & (cb[:, 1] - 1.5 < p[1]) & (p[1] < cb[:, 3] + 1.5)).any(): continue
        if on_road(p, True): continue
        st.append(p)
    rnd.shuffle(st)
    for p in st:                              # no two trees closer than 6 m
        if len(keep) >= MAX_TREES + MAX_STREET_TREES: break
        if any(math.hypot(p[0] - q[0], p[1] - q[1]) < 10 for q in placed): continue
        placed.append(p[:2]); keep.append(p)
    tree_spots = []
    for spot in keep:
        x, z = spot[0], spot[1]; lean = spot[2] if len(spot) > 2 else None
        h = rnd.uniform(12, 18)
        cr = h * rnd.uniform(0.55, 0.7)
        if len(cb):   # crowns stop short of building walls
            dx = np.maximum(np.maximum(cb[:, 0] - x, x - cb[:, 2]), 0); dz = np.maximum(np.maximum(cb[:, 1] - z, z - cb[:, 3]), 0)
            cr = float(max(3.5, min(cr, np.min(np.hypot(dx, dz)) + 1.5)))
        n0 = len(layers["trees"].v)
        base = tree(layers["trees"], x, z, h, cr, rnd, lean)
        far_tree(far_trees, x, z, h, cr, base)
        assert len(layers["trees"].v) - n0 == TREE_TRIS * 3 and len(far_trees.v) == FAR_TREE_TRIS * 3 * (len(tree_spots) + 1), "tree triangle count changed"
        tree_spots.append((round(x, 2), round(z, 2), round(h, 2), round(cr, 2)))
        colliders.append((x - cr * 0.75, h * 0.62, z - cr * 0.75, x + cr * 0.75, h, z + cr * 0.75))    # crown (you can fly under it)
        colliders.append((x - 0.4, 0, z - 0.4, x + 0.4, h * 0.62, z + 0.4))                            # trunk
    n_poles = poles_and_wires(layers["wires"], colliders, ways, nodes, proj, on_road, cb, rnd)

    # centre lines of named roads for traffic (one-way ways keep their driving direction)
    path_out = {}
    for name in paths:
        parts = [(nds, t) for wid, (nds, t) in ways.items() if t.get("name") == name and t.get("highway")]
        if not parts: continue
        loops = assemble_rings([nds for nds, t in parts])
        line = loops[0] if loops else max((nds for nds, t in parts), key=len)
        pts = [proj(*nodes[r]) for r in line if r in nodes]
        # keep the driving direction: compare with the first one-way piece's own order
        ow = next(((nds, t) for nds, t in parts if t.get("oneway") == "yes" and len(nds) > 1), None)
        if ow and ow[0][0] in line and ow[0][1] in line:
            i0, i1 = line.index(ow[0][0]), line.index(ow[0][1])
            if (i1 - i0) % len(line) > len(line) // 2: pts = pts[::-1]
        lanes = max((num(t.get("lanes")) or 0) for nds, t in parts) or None
        path_out[name] = {"closed": bool(loops), "lanes": lanes, "oneway": ow is not None,
                          "points": [[round(x, 1), round(z, 1)] for x, z in (pts[:-1] if loops else pts)]}

    # one-way carriageways of dual roads (avenues): each direction chained into its own driving line, "Name#1", "Name#2"...
    for name in carriageways:
        segs = []
        for wid, (nds, t) in ways.items():
            if t.get("name") != name or not t.get("highway") or t.get("oneway") not in ("yes", "-1"): continue
            segs.append(((nds[::-1] if t.get("oneway") == "-1" else list(nds)), num(t.get("lanes")) or 2))
        chains = []
        while segs:
            line, lanes = segs.pop(0); grew = True
            while grew:
                grew = False
                for i, (nds, ln) in enumerate(segs):
                    if nds[0] == line[-1]: line += nds[1:]; lanes = max(lanes, ln); segs.pop(i); grew = True; break
                    if nds[-1] == line[0]: line = nds[:-1] + line; lanes = max(lanes, ln); segs.pop(i); grew = True; break
            pts = [proj(*nodes[r]) for r in line if r in nodes]
            # keep the longest run inside the map area (ways run on past the export's edge, with no city there)
            ex0, ez0 = proj(bounds[0], bounds[1]); ex1, ez1 = proj(bounds[2], bounds[3])
            lox, hix, loz, hiz = min(ex0, ex1), max(ex0, ex1), min(ez0, ez1), max(ez0, ez1)
            runs, cur = [], []
            for q in pts:
                if lox <= q[0] <= hix and loz <= q[1] <= hiz: cur.append(q)
                else:
                    if cur: runs.append(cur)
                    cur = []
            if cur: runs.append(cur)
            if not runs: continue
            pts = max(runs, key=lambda r: sum(math.dist(a, b) for a, b in zip(r, r[1:])))
            L = sum(math.dist(a, b) for a, b in zip(pts, pts[1:]))
            if L >= 120: chains.append((L, pts, lanes))
        for i, (L, pts, lanes) in enumerate(sorted(chains, key=lambda c: -c[0])):
            path_out[f"{name}#{i + 1}"] = {"closed": False, "lanes": int(lanes), "oneway": True, "length": round(L, 1),
                                           "points": [[round(x, 1), round(z, 1)] for x, z in pts]}

    xs0, zs0 = proj(bounds[0], bounds[1]); xs1, zs1 = proj(bounds[2], bounds[3])
    info = {
        "source": os.path.basename(path), "credit": "Map data (c) OpenStreetMap contributors, ODbL",
        "bounds_latlon": bounds, "centre_latlon": [proj.lat0, proj.lon0],
        "size_m": [round(abs(xs1 - xs0), 1), round(abs(zs1 - zs0), 1)],
        "extent": [round(min(xs0, xs1), 1), round(min(zs0, zs1), 1), round(max(xs0, xs1), 1), round(max(zs0, zs1), 1)],
        "buildings": count_b, "roads": count_r, "trees": len(keep), "poles": n_poles, "colliders": len(colliders),
        "triangles": {k: len(m.v) // 3 for k, m in layers.items()},
        "landmarks": sorted(landmarks, key=lambda l: -l["height"])[:60],
        "paths": path_out,
        "far_trees": far_trees,        # dropped before writing (written by --split-trees)
        "tree_spots": tree_spots,      # x, z, height, crown radius (used by make_qc_park.py; dropped before writing)
    }
    return layers, colliders, info


# ------------------------------------------------------------------ writers
def write_fpvsim(path, layers, colliders, info):
    """FPVC v2 (little-endian): "FPVC", version, vertex count, collider count, info length;
    vertices, 20 bytes each: x y z float32, normal x y z int8 (x127), colour r g b uint8, emit uint8, pad;
    colliders: minX minY minZ maxX maxY maxZ float32; then the info JSON (utf-8)."""
    v = np.concatenate([m.array() for m in layers.values()])
    rec = np.zeros(len(v), dtype=[("p", "<f4", 3), ("n", "i1", 3), ("c", "u1", 3), ("e", "u1"), ("pad", "u1")])
    rec["p"] = v[:, 0:3]; rec["n"] = np.round(v[:, 3:6] * 127).astype(np.int8)
    rec["c"] = np.clip(np.round(v[:, 6:9] * 255), 0, 255).astype(np.uint8); rec["e"] = np.where(v[:, 9] > 2.5, 3, np.where(v[:, 9] > 1.5, 2, v[:, 9] > 0.5)).astype(np.uint8)   # 2 = building wall (windows), 3 = night light
    c = np.array(colliders, dtype=np.float32).reshape(-1, 6)
    js = json.dumps(info, separators=(",", ":")).encode()
    with open(path, "wb") as f:
        f.write(b"FPVC" + struct.pack("<IIII", 2, len(v), len(c), len(js)))
        f.write(rec.tobytes()); f.write(c.astype("<f4").tobytes()); f.write(js)


def write_glb(path, layers):
    import trimesh
    scene = trimesh.Scene()
    for name, m in layers.items():
        a = m.array()
        if not len(a): continue
        faces = np.arange(len(a)).reshape(-1, 3)
        mesh = trimesh.Trimesh(vertices=a[:, 0:3], faces=faces, process=False,
                               vertex_colors=np.hstack([np.clip(a[:, 6:9] * 255, 0, 255), np.full((len(a), 1), 255)]).astype(np.uint8))
        scene.add_geometry(mesh, node_name=name)
    scene.export(path)


def write_png(path, layers, info, px=1400):
    from PIL import Image, ImageDraw
    x0, z0, x1, z1 = info["extent"]; s = px / max(x1 - x0, z1 - z0)
    W, H = int((x1 - x0) * s), int((z1 - z0) * s)
    img = Image.new("RGB", (W, H), (214, 222, 200)); d = ImageDraw.Draw(img)
    for name in ("areas", "roads", "trees", "buildings"):
        a = layers[name].array()
        tris = a.reshape(-1, 3, 10)
        order = np.argsort(tris[:, :, 1].max(1))      # low first, tall last
        for t in tris[order]:
            if t[0, 4] < 0.5 and name == "buildings": continue      # roofs only from above
            col = tuple(int(c * 255) for c in t[0, 6:9])
            d.polygon([((p[0] - x0) * s, (p[2] - z0) * s) for p in t], fill=col)
    d.text((8, H - 18), info["credit"], fill=(40, 40, 40))
    img.save(path)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("osm"); ap.add_argument("--out", default="out"); ap.add_argument("--name", default="city")
    ap.add_argument("--formats", default="glb,fpvsim,json,png")
    ap.add_argument("--skip", default="", help="OSM ids to leave out, e.g. w5137720,r84614")
    ap.add_argument("--clear", default="", help="tree-free circles x,z,r;x,z,r in metres")
    ap.add_argument("--paths", default="", help='road names to export for traffic, e.g. "Elliptical Road;Quezon Avenue"')
    ap.add_argument("--split-trees", action="store_true", help="fpvsim without trees, plus <name>_trees and <name>_trees_far "
                    "(full and simple trees, same order) so the app draws simple trees far away")
    ap.add_argument("--carriageways", default="", help='dual roads: each one-way direction becomes "Name#1", "Name#2"... for traffic')
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    clear = [tuple(float(v) for v in c.split(",")) for c in a.clear.split(";") if c.strip()]
    layers, colliders, info = build(a.osm, skip=[x.strip() for x in a.skip.split(",") if x.strip()], clear=clear,
                                    paths=[x.strip() for x in a.paths.split(";") if x.strip()],
                                    carriageways=[x.strip() for x in a.carriageways.split(";") if x.strip()])
    info["skipped"] = a.skip; info["clear"] = clear; info.pop("tree_spots", None); far = info.pop("far_trees")
    f = a.formats.split(",")
    if "fpvsim" in f and a.split_trees:
        write_fpvsim(os.path.join(a.out, a.name + ".fpvsim.bin"), {k: m for k, m in layers.items() if k != "trees"}, colliders, info)
        write_fpvsim(os.path.join(a.out, a.name + "_trees.fpvsim.bin"), {"trees": layers["trees"]}, [], {"group_tris": TREE_TRIS})
        write_fpvsim(os.path.join(a.out, a.name + "_trees_far.fpvsim.bin"), {"trees": far}, [], {"group_tris": FAR_TREE_TRIS})
    elif "fpvsim" in f: write_fpvsim(os.path.join(a.out, a.name + ".fpvsim.bin"), layers, colliders, info)
    if "glb" in f: write_glb(os.path.join(a.out, a.name + ".glb"), layers)
    if "json" in f:
        with open(os.path.join(a.out, a.name + ".json"), "w") as fh: json.dump(info, fh, indent=1)
    if "png" in f: write_png(os.path.join(a.out, a.name + "_top.png"), layers, info)
    print(json.dumps({k: info[k] for k in ("size_m", "buildings", "roads", "trees", "colliders", "triangles")}))


if __name__ == "__main__":
    main()
