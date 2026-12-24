"""make_qc_cityhall.py - low-poly Quezon City Hall for the Quezon City level (our own model, from Mark's dashcam drive).

Run: python3 make_qc_cityhall.py [out_dir]   ->  qc_cityhall.fpvsim.bin (+ .glb), same FPVC v2 format as the city.
Placed in level coordinates (metres, X east, Z south, same origin as qc_circle). Wikipedia gives the hall at
14.6468 N, 121.0500 E, which is about 85 m past the south edge of Mark's OpenStreetMap export, so it stands
on open ground just outside the mapped area, south of the QC Public Library and Community Center.

What it has (from the video): the 14-storey slab with an orange core and a ring on top, a green glass column at
one end, the low white building in front with its sloping wall (the mural wall, left plain here) over a row of
dark arches, the yellow covered walkways with a taller gateway, three flagpoles, and the paved plaza.
Building walls carry emit 2, so the app's shader draws windows on them.
"""
import math, os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from osm_city import Mesh, write_fpvsim, write_glb, WALL_EMIT

OUT = sys.argv[1] if len(sys.argv) > 1 else os.path.dirname(os.path.abspath(__file__))
WHITE, ORANGE, GLASS = 0xE4E3DE, 0xC9773F, 0x3F7F72
YELLOW, DARK, PAVING, LAWN, POLE = 0xE4C46E, 0x3A3530, 0xBDB6A8, 0x6FA352, 0xC8C8C8
m = Mesh(); ground = Mesh(); cols = []


def box(x0, y0, z0, x1, y1, z1, col, walls=0.0, collide=True, mesh=None):
    mm = mesh or m
    A, B, C, D = (x0, z0), (x1, z0), (x1, z1), (x0, z1)
    for a, b in ((A, B), (B, C), (C, D), (D, A)):        # walls, facing out
        mm.quad((a[0], y0, a[1]), (a[0], y1, a[1]), (b[0], y1, b[1]), (b[0], y0, b[1]), col, walls)
    mm.quad((x0, y1, z0), (x0, y1, z1), (x1, y1, z1), (x1, y1, z0), col)      # top
    if y0 > 0.05: mm.quad((x0, y0, z0), (x1, y0, z0), (x1, y0, z1), (x0, y0, z1), col)
    if collide: cols.append((x0, y0, z0, x1, y1, z1))


def flat(x0, z0, x1, z1, y, col):
    ground.quad((x0, y, z0), (x0, y, z1), (x1, y, z1), (x1, y, z0), col)


# plaza and lawns (the mapped city ends at z = 442)
flat(-150, 443, 70, 610, 0.04, PAVING)
flat(-145, 545, -15, 600, 0.06, LAWN)
flat(-140, 470, -100, 510, 0.06, LAWN)

# main tower: 64 x 18 m slab, 14 floors, roof slab overhanging all round
TX0, TX1, TZ0, TZ1, TH = -92, -28, 517, 535, 50
box(TX0, 0, TZ0, TX1, TH, TZ1, WHITE, WALL_EMIT)
box(TX0 - 2, TH, TZ0 - 2, TX1 + 2, TH + 1.2, TZ1 + 2, WHITE, collide=False)
cols.append((TX0 - 2, TH, TZ0 - 2, TX1 + 2, TH + 1.2, TZ1 + 2))
# orange core standing proud of both faces and above the roof
box(-65, 0, TZ0 - 1.2, -55, TH + 5, TZ1 + 1.2, ORANGE)
# ring on top of the core, facing north (12 pieces)
cx, cy, r0, r1 = -60.0, TH + 11.0, 4.2, 5.2
for i in range(12):
    a, b = i * math.pi / 6, (i + 1) * math.pi / 6
    p = [(cx + rr * math.cos(t), cy + rr * math.sin(t)) for rr, t in ((r0, a), (r1, a), (r1, b), (r0, b))]
    for z, flip in ((TZ0 + 7.5, False), (TZ0 + 10.5, True)):
        q = [(x, y, z) for x, y in p]
        m.quad(*(q[::-1] if flip else q), WHITE)
    for (x0, y0), (x1, y1) in ((p[1], p[2]), (p[3], p[0])):
        m.quad((x0, y0, TZ0 + 7.5), (x1, y1, TZ0 + 7.5), (x1, y1, TZ0 + 10.5), (x0, y0, TZ0 + 10.5), WHITE)
cols.append((cx - r1, cy - r1, TZ0 + 7.5, cx + r1, cy + r1, TZ0 + 10.5))
# green glass column at the east end
box(TX1, 0, TZ0 + 6, TX1 + 5, TH - 3, TZ1 - 6, GLASS, WALL_EMIT)

# low white building in front: dark arcade of arches at the bottom, sloping (mural) wall above, flat roof
BX0, BX1, BZ0, BZ1 = -86, -34, 478, 500
box(BX0, 0, BZ0 + 2, BX1, 5, BZ1, DARK)                                   # arches level (dark, set back)
for x in range(BX0, BX1 + 1, 4):                                          # piers between the arches
    box(x - 0.5, 0, BZ0, x + 0.5, 5, BZ0 + 2, WHITE, collide=False)
cols.append((BX0, 0, BZ0, BX1, 5, BZ0 + 2))
# sloping wall: from the front edge at 5 m back to z = BZ0 + 9 at 17 m
yb, yt, zt = 5.0, 17.0, BZ0 + 9
m.quad((BX0, yb, BZ0), (BX0, yt, zt), (BX1, yt, zt), (BX1, yb, BZ0), WHITE)
m.quad((BX0 + 6, yb + 2.0, BZ0 + 1.6), (BX0 + 6, yt - 2.5, zt - 1.9), (BX1 - 6, yt - 2.5, zt - 1.9), (BX1 - 6, yb + 2.0, BZ0 + 1.6), 0xB9B3A8)  # plain grey panel where the mural is
for x in (BX0, BX1):                                                      # side walls (trapezoids)
    m.quad((x, yb, BZ0), (x, yb, BZ1), (x, yt, BZ1), (x, yt, zt), WHITE, WALL_EMIT)
m.quad((BX0, yb, BZ1), (BX1, yb, BZ1), (BX1, yt, BZ1), (BX0, yt, BZ1), WHITE, WALL_EMIT)
m.quad((BX0, yt, zt), (BX0, yt, BZ1), (BX1, yt, BZ1), (BX1, yt, zt), WHITE)
cols.append((BX0, yb, BZ0 + 3, BX1, yt, BZ1)); cols.append((BX0, yb, BZ0, BX1, 11, BZ0 + 3))

# yellow covered walkways: along the front of the plaza, and up to the tower, with a taller gateway
def walkway(x0, z0, x1, z1, gate=None):
    L = math.dist((x0, z0), (x1, z1)); ux, uz = (x1 - x0) / L, (z1 - z0) / L; px, pz = -uz * 2.5, ux * 2.5
    k = 0.0
    while k <= L:
        x, z = x0 + ux * k, z0 + uz * k
        for s in (-1, 1):
            box(x + px * s - 0.25, 0, z + pz * s - 0.25, x + px * s + 0.25, 3.6, z + pz * s + 0.25, YELLOW, collide=False)
        k += 5.0
    box(min(x0, x1) - abs(px) - 0.4, 3.6, min(z0, z1) - abs(pz) - 0.4, max(x0, x1) + abs(px) + 0.4, 4.2, max(z0, z1) + abs(pz) + 0.4, YELLOW)
walkway(-135, 462, -15, 462)
walkway(5, 462, 55, 462)
walkway(-128, 467, -128, 512)
box(-15, 0, 458, -13, 7, 466, YELLOW); box(3, 0, 458, 5, 7, 466, YELLOW)      # gateway legs
box(-16, 7, 457, 6, 8.2, 467, YELLOW)                                       # gateway top

# three flagpoles with flags (blue, yellow, Philippine colours)
for i, (fx, fz, h, colr) in enumerate(((18, 450, 20, 0x1F3F99), (24, 448, 22, None), (30, 446, 20, 0xF0C020))):
    box(fx - 0.12, 0, fz - 0.12, fx + 0.12, h, fz + 0.12, POLE)
    x0, x1, y0, y1 = fx + 0.15, fx + 3.4, h - 2.3, h - 0.2
    if colr is None:     # blue over red with a white triangle at the hoist
        ym = (y0 + y1) / 2
        m.quad((x0, ym, fz), (x0, y1, fz), (x1, y1, fz), (x1, ym, fz), 0x1C3FAA)
        m.quad((x0, y0, fz), (x0, ym, fz), (x1, ym, fz), (x1, y0, fz), 0xC8202E)
        m.tri((x0, y0, fz - 0.01), (x0, y1, fz - 0.01), (x0 + 1.6, ym, fz - 0.01), 0xF4F4F0)
    else:
        m.quad((x0, y0, fz), (x0, y1, fz), (x1, y1, fz), (x1, y0, fz), colr)

layers = {"ground": ground, "hall": m}
info = {"model": "Quezon City Hall (own low-poly model, Gabriel FPV Sim)", "position_source": "Wikipedia 14.6468 N 121.0500 E"}
write_fpvsim(os.path.join(OUT, "qc_cityhall.fpvsim.bin"), layers, cols, info)
write_glb(os.path.join(OUT, "qc_cityhall.glb"), layers)
print("city hall:", sum(len(l.v) for l in layers.values()), "vertices,", len(cols), "colliders")
