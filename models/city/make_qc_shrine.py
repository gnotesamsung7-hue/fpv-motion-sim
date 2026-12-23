"""
Quezon Memorial Shrine + plaza + "QC" letters sign, for Gabriel FPV Sim's Quezon City level.
Shapes and colours from Mark's drone video and park walk-through; position, height (66 m pylons) and
pylon layout from OpenStreetMap (ways 582383884-88, map data (c) OpenStreetMap contributors).

Run:  python3 make_qc_shrine.py <out_dir>
Makes: qc_shrine.glb, qc_shrine.blend, qc_shrine.fpvsim.bin (app asset: vertices + colliders), previews.
Blender units = metres, Z up, north = +Y, origin on the ground at the middle of the three pylons.
In the app (x east, y up, z south) the model goes at x -253.7, z 83.83.
"""
import json, math, os, struct, sys

import bpy
import bmesh
from mathutils import Matrix, Vector

OUT = sys.argv[-1] if len(sys.argv) > 1 and not sys.argv[-1].endswith(".py") else "."
os.makedirs(OUT, exist_ok=True)
bpy.ops.wm.read_factory_settings(use_empty=True)
sc = bpy.context.scene

# OSM pylon centres relative to their middle, as (east, north) metres
PYLONS = [(-5.60, 1.73), (0.10, -5.37), (5.50, 3.63)]
PYLON_H = 66.0          # OSM height of each pylon
TIERS = [(30.0, 0.0, 1.2), (23.0, 1.2, 2.4), (16.0, 2.4, 3.4)]   # circumradius, bottom, top
SIGN_AT = (2.7, -32.2)  # QC sign, 19 m in front of the start, facing south

COLORS = {"White": 0xECEBE4, "Shade": 0xD6D4CB, "Bronze": 0xC9A86A, "Dark": 0x2E3236, "Brick": 0xB4574B,
          "Grass": 0x9E9265, "Water": 0x7FB8D6, "Blue": 0x2F6FD0, "Red": 0xE0442E, "Path": 0xD9D4C7}


def srgb(h):
    c = [((h >> s) & 255) / 255 for s in (16, 8, 0)]
    return [x / 12.92 if x <= 0.04045 else ((x + 0.055) / 1.055) ** 2.4 for x in c]


MATS = {}
for name, hx in COLORS.items():
    m = bpy.data.materials.new(name); m.use_nodes = True
    b = m.node_tree.nodes["Principled BSDF"]
    b.inputs["Base Color"].default_value = (*srgb(hx), 1)
    b.inputs["Roughness"].default_value = {"Bronze": 0.35, "Water": 0.1, "Dark": 0.3}.get(name, 0.6)
    b.inputs["Metallic"].default_value = {"Bronze": 0.7}.get(name, 0.0)
    m.diffuse_color = (*srgb(hx), 1)
    MATS[name] = m

COLLIDE = []   # objects whose bounding boxes become colliders
EXTRA_COLLIDERS = []   # hand-made boxes (blender coords): x0, y0, z0, x1, y1, z1


def obj(name, bm, mat, collide=False):
    me = bpy.data.meshes.new(name); bm.to_mesh(me); bm.free()
    me.materials.append(MATS[mat])
    o = bpy.data.objects.new(name, me); sc.collection.objects.link(o)
    if collide: COLLIDE.append(o)
    return o


def box(bm, cx, cy, z0, sx, sy, sz, yaw=0.0):
    r = bmesh.ops.create_cube(bm, size=1.0)
    bmesh.ops.scale(bm, vec=(sx, sy, sz), verts=r["verts"])
    bmesh.ops.rotate(bm, verts=r["verts"], cent=(0, 0, 0), matrix=Matrix.Rotation(yaw, 3, "Z"))
    bmesh.ops.translate(bm, vec=(cx, cy, z0 + sz / 2), verts=r["verts"])
    return r["verts"]


def prism(bm, pts, z0, z1, top=True):
    """Vertical prism from a 2D outline (counter-clockwise)."""
    lo = [bm.verts.new((x, y, z0)) for x, y in pts]; hi = [bm.verts.new((x, y, z1)) for x, y in pts]
    n = len(pts)
    for i in range(n):
        j = (i + 1) % n
        bm.faces.new((lo[i], lo[j], hi[j], hi[i]))
    if top: bm.faces.new(hi)
    return hi


def tri_pts(r, offset=0.0):
    """Equilateral triangle with corners toward the pylons (offset rotates it)."""
    out = []
    for px, py in PYLONS:
        a = math.atan2(py, px) + offset
        out.append((r * math.cos(a), r * math.sin(a)))
    out.sort(key=lambda p: math.atan2(p[1], p[0]))
    return out


def disc(bm, cx, cy, r, z, n=40):
    vs = [bm.verts.new((cx + r * math.cos(2 * math.pi * i / n), cy + r * math.sin(2 * math.pi * i / n), z)) for i in range(n)]
    bm.faces.new(vs)


# ------------------------------------------------------------------ plaza: dry grass, red-brick six-point star, fountains
bm = bmesh.new(); disc(bm, 0, 0, 60, 0.04); obj("PlazaGrass", bm, "Grass")
bm = bmesh.new()
for off in (0.0, math.pi / 3):
    t = tri_pts(70, off); bm.faces.new([bm.verts.new((x, y, 0.08)) for x, y in t])
obj("PlazaStar", bm, "Brick")
bm = bmesh.new(); bmw = bmesh.new()
for i, (px, py) in enumerate(PYLONS):
    a = math.atan2(py, px) + math.pi / 3
    fx, fy = 40 * math.cos(a), 40 * math.sin(a)
    rim = [(fx + 2.6 * math.cos(2 * math.pi * k / 16), fy + 2.6 * math.sin(2 * math.pi * k / 16)) for k in range(16)]
    prism(bm, rim, 0, 0.6)
    disc(bmw, fx, fy, 2.2, 0.62, 16)
obj("FountainRims", bm, "White"); obj("FountainWater", bmw, "Water")

# ------------------------------------------------------------------ stepped triangular platform, stairs, dark plaques
bm = bmesh.new()
for r, z0, z1 in TIERS:
    prism(bm, tri_pts(r), z0, z1)
    EXTRA_COLLIDERS.append((-r / 2, -r / 2, z0, r / 2, r / 2, z1))      # in-circle square: corners stay open
obj("Platform", bm, "White")
bm = bmesh.new(); bmd = bmesh.new()
corners = tri_pts(30)
for i in range(3):
    a, b = Vector((*corners[i], 0)), Vector((*corners[(i + 1) % 3], 0))
    mid = (a + b) / 2; out = mid.normalized(); side = (b - a).normalized()
    yaw = math.atan2(side.y, side.x)
    inr = 30 / 2     # inradius of the bottom tier
    for k in range(6):     # stairs from the plaza up to the top tier, 6 steps
        depth = 1.1; h = 3.4 * (k + 1) / 6
        c = out * (inr + 1.6 - k * 1.25)
        box(bm, c.x, c.y, 0, 7.0, depth + 0.02, h, yaw)
    # dark plaques on the middle tier, either side of the stairs
    for s in (-1, 1):
        p = out * 9.8 + side * s * 6.5
        box(bmd, p.x, p.y, 2.4, 4.2, 1.6, 0.04, yaw)
obj("Stairs", bm, "White"); obj("Plaques", bmd, "Dark")

# ------------------------------------------------------------------ drum (mausoleum / museum) at the foot of the pylons
bm = bmesh.new()
ring = lambda r, n=24: [(r * math.cos(2 * math.pi * k / n), r * math.sin(2 * math.pi * k / n)) for k in range(n)]
prism(bm, ring(5.6), 3.4, 4.4); prism(bm, ring(5.0), 4.4, 17.0); prism(bm, ring(5.4), 17.0, 18.0)
obj("Drum", bm, "White", collide=True)
bm = bmesh.new()
for k in range(8):   # tall slit windows
    a = 2 * math.pi * (k + 0.5) / 8
    box(bm, 5.02 * math.cos(a), 5.02 * math.sin(a), 6.0, 0.7, 0.12, 8.5, a + math.pi / 2)
obj("DrumWindows", bm, "Dark")

# ------------------------------------------------------------------ pylons: open frames (two legs + cross bars), slightly tapered
for i, (px, py) in enumerate(PYLONS):
    radial = Vector((px, py, 0)).normalized(); tang = Vector((-radial.y, radial.x, 0))
    yaw = math.atan2(tang.y, tang.x)
    bm = bmesh.new()
    for s in (-1, 1):
        # leg: tapered box from 3.4 m to the top (wider at the base)
        base = Vector((px, py, 0)) + tang * s * 1.75
        top = Vector((px, py, 0)) + tang * s * 1.45
        lo = [(-0.65, -0.9), (0.65, -0.9), (0.65, 0.9), (-0.65, 0.9)]
        hi = [(-0.5, -0.75), (0.5, -0.75), (0.5, 0.75), (-0.5, 0.75)]
        rot = lambda p, c: (c.x + p[0] * tang.x + p[1] * radial.x, c.y + p[0] * tang.y + p[1] * radial.y)
        L = [bm.verts.new((*rot(p, base), 3.4)) for p in lo]; Hh = [bm.verts.new((*rot(p, top), PYLON_H)) for p in hi]
        for k in range(4):
            j = (k + 1) % 4; bm.faces.new((L[k], L[j], Hh[j], Hh[k]))
        bm.faces.new(Hh)
        legc = (base + top) / 2
        EXTRA_COLLIDERS.append((legc.x - 1.0, legc.y - 1.0, 3.4, legc.x + 1.0, legc.y + 1.0, PYLON_H))
    # cross bars every ~11 m (the open "windows") and a solid cap block on top
    z = 12.0
    while z < PYLON_H - 6:
        w = 3.5 - 0.3 * z / PYLON_H
        box(bm, px, py, z, w + 0.9, 1.3, 1.2, yaw)
        z += 11.0
    box(bm, px, py, PYLON_H - 4.0, 4.0, 1.7, 4.0, yaw)
    obj(f"Pylon{i + 1}", bm, "White")
    EXTRA_COLLIDERS.append((px - 2.2, py - 2.2, PYLON_H - 4.0, px + 2.2, py + 2.2, PYLON_H))

# ring beam joining the pylons at 55-60 m (OSM building:part 582383884)
bm = bmesh.new()
for i in range(3):
    a, b = Vector((*PYLONS[i], 0)), Vector((*PYLONS[(i + 1) % 3], 0))
    c = (a + b) / 2; d = b - a
    box(bm, c.x, c.y, 55.0, d.length - 1.0, 1.0, 5.0, math.atan2(d.y, d.x))
    EXTRA_COLLIDERS.append((min(a.x, b.x), min(a.y, b.y), 55.0, max(a.x, b.x), max(a.y, b.y), 60.0))
obj("RingBeam", bm, "Shade")


# ------------------------------------------------------------------ angels on top: robed figure, head, raised wings, wreath
def angel(px, py, facing):
    bm = bmesh.new(); z0 = PYLON_H
    rob = [(1.1, 0.0), (0.85, 3.4), (0.55, 5.6)]           # robe radii up the body
    prev = None
    for (r, h) in rob:
        cur = [bm.verts.new((px + r * math.cos(2 * math.pi * k / 10), py + r * math.sin(2 * math.pi * k / 10), z0 + h)) for k in range(10)]
        if prev:
            for k in range(10):
                j = (k + 1) % 10; bm.faces.new((prev[k], prev[j], cur[j], cur[k]))
        prev = cur
    bm.faces.new(prev)
    s = bmesh.ops.create_uvsphere(bm, u_segments=8, v_segments=6, radius=0.55)
    bmesh.ops.translate(bm, vec=(px, py, z0 + 6.2), verts=s["verts"])
    fwd = Vector((math.cos(facing), math.sin(facing), 0)); side = Vector((-fwd.y, fwd.x, 0))
    for sgn in (-1, 1):    # wings: flat tapered blades sweeping up and back
        root = Vector((px, py, z0 + 4.6)) - fwd * 0.5 + side * sgn * 0.4
        tip = root + side * sgn * 1.6 - fwd * 0.9 + Vector((0, 0, 4.2))
        mid = root + side * sgn * 1.9 - fwd * 0.6 + Vector((0, 0, 1.2))
        low = root - fwd * 0.4 + Vector((0, 0, -2.2)) + side * sgn * 0.6
        th = fwd * 0.12
        f1 = [bm.verts.new(p + th) for p in (root, mid, tip)]; f2 = [bm.verts.new(p - th) for p in (root, mid, tip)]
        g1 = [bm.verts.new(p + th) for p in (root, low, mid)]; g2 = [bm.verts.new(p - th) for p in (root, low, mid)]
        for a, b in ((f1, f2), (g1, g2)):
            bm.faces.new(a); bm.faces.new(b[::-1])
            for k in range(3):
                j = (k + 1) % 3; bm.faces.new((a[k], a[j], b[j], b[k]))
    t = bmesh.ops.create_cone(bm, cap_ends=True, segments=10, radius1=0.6, radius2=0.6, depth=0.18)   # wreath held up front
    bmesh.ops.rotate(bm, verts=t["verts"], cent=(0, 0, 0), matrix=Matrix.Rotation(math.pi / 2, 3, "X") @ Matrix.Rotation(-facing, 3, "Z"))
    bmesh.ops.translate(bm, vec=tuple(Vector((px, py, z0 + 5.0)) + fwd * 1.0), verts=t["verts"])
    return bm


for i, (px, py) in enumerate(PYLONS):
    obj(f"Angel{i + 1}", angel(px, py, math.atan2(py, px)), "Bronze")
    EXTRA_COLLIDERS.append((px - 1.8, py - 1.8, PYLON_H, px + 1.8, py + 1.8, PYLON_H + 7.0))

# ------------------------------------------------------------------ "QC" letters sign (blue Q, red C) on a white base
def letter(ch, x, mat):
    cu = bpy.data.curves.new(ch, "FONT"); cu.body = ch; cu.size = 4.2; cu.extrude = 0.55
    cu.align_x = "CENTER"; cu.resolution_u = 3
    try:
        cu.font = bpy.data.fonts.load(os.path.join(bpy.utils.system_resource("DATAFILES"), "fonts", "DejaVuSans-Bold.ttf"))
    except Exception:
        pass
    o = bpy.data.objects.new("Letter" + ch, cu); sc.collection.objects.link(o)
    o.rotation_euler = (math.pi / 2, 0, 0)               # stand it up, facing -Y (south)
    o.location = (SIGN_AT[0] + x, SIGN_AT[1], 0.7)
    bpy.context.view_layer.objects.active = o
    o.select_set(True); bpy.ops.object.convert(target="MESH"); o.select_set(False)
    o.data.materials.clear(); o.data.materials.append(MATS[mat])
    return o


bm = bmesh.new(); box(bm, SIGN_AT[0], SIGN_AT[1], 0, 8.4, 1.8, 0.7); obj("SignBase", bm, "White", collide=True)
lq = letter("Q", -1.6, "Blue"); lc = letter("C", 1.6, "Red")
bm = bmesh.new()      # a bold tail so the Q reads as a Q from the drone
r = bmesh.ops.create_cube(bm, size=1.0)
bmesh.ops.scale(bm, vec=(1.5, 0.6, 0.45), verts=r["verts"])
bmesh.ops.rotate(bm, verts=r["verts"], cent=(0, 0, 0), matrix=Matrix.Rotation(math.radians(-40), 3, "Y"))
bmesh.ops.translate(bm, vec=(SIGN_AT[0] - 0.6, SIGN_AT[1] - 0.3, 1.15), verts=r["verts"])
obj("QTail", bm, "Red")
COLLIDE += [lq, lc]

# apply all transforms
for o in sc.objects:
    if o.type == "MESH":
        o.data.transform(o.matrix_world); o.matrix_world = Matrix.Identity(4)

meshes = [o for o in sc.objects if o.type == "MESH"]
tri = 0
for o in meshes:
    o.data.calc_loop_triangles(); tri += len(o.data.loop_triangles)
print("TRIANGLES", tri)

bpy.ops.object.select_all(action="SELECT")
bpy.ops.export_scene.gltf(filepath=os.path.join(OUT, "qc_shrine.glb"), export_format="GLB", use_selection=True)
bpy.ops.wm.save_as_mainfile(filepath=os.path.join(OUT, "qc_shrine.blend"))


# ------------------------------------------------------------------ app asset: FPVC v2 (same as osm_city.py), app axes x east, y up, z south
def to_app(v):
    return (v.x, v.z, -v.y)


verts = []
for o in meshes:
    me = o.data; me.calc_loop_triangles()
    hx = COLORS[me.materials[0].name.split(".")[0]]
    rgb = ((hx >> 16) & 255, (hx >> 8) & 255, hx & 255)
    for t in me.loop_triangles:
        ps = [to_app(me.vertices[i].co) for i in t.vertices]
        a, b, c = (Vector(p) for p in ps)
        n = (b - a).cross(c - a)
        if n.length < 1e-9: continue
        n.normalize()
        for p in ps:
            verts.append(struct.pack("<3f3b3BBB", *p, *(max(-127, min(127, round(k * 127))) for k in n), *rgb, 0, 0))
cols = []
for o in COLLIDE:
    vs = [to_app(v.co) for v in o.data.vertices]
    cols.append(tuple(f(v[i] for v in vs) for f, i in ((min, 0), (min, 1), (min, 2), (max, 0), (max, 1), (max, 2))))
for x0, y0, z0, x1, y1, z1 in EXTRA_COLLIDERS:
    cols.append((min(x0, x1), z0, -max(y0, y1), max(x0, x1), z1, -min(y0, y1)))
info = json.dumps({"model": "Quezon Memorial Shrine, plaza and QC sign", "credit": "Position and heights: (c) OpenStreetMap contributors, ODbL",
                   "place_at_app_xz": [-253.7, 83.83], "triangles": tri}).encode()
with open(os.path.join(OUT, "qc_shrine.fpvsim.bin"), "wb") as f:
    f.write(b"FPVC" + struct.pack("<IIII", 2, len(verts), len(cols), len(info)))
    f.write(b"".join(verts))
    for c in cols: f.write(struct.pack("<6f", *c))
    f.write(info)
print("APP", len(verts), "vertices", len(cols), "colliders", os.path.getsize(os.path.join(OUT, "qc_shrine.fpvsim.bin")), "bytes")

# ------------------------------------------------------------------ previews (workbench, material colours)
sc.render.engine = "BLENDER_WORKBENCH"
sh = sc.display.shading
sh.light = "STUDIO"; sh.color_type = "MATERIAL"; sh.show_cavity = True; sh.background_type = "VIEWPORT"
sc.display.render_aa = "8"; sc.view_settings.view_transform = "Standard"
sc.render.resolution_x, sc.render.resolution_y = 800, 600
cam = bpy.data.objects.new("Cam", bpy.data.cameras.new("Cam")); sc.collection.objects.link(cam); sc.camera = cam
cam.data.lens = 35; cam.data.clip_end = 2000
views = {"three_quarter": ((95, -110, 80), (0, 0, 28)), "front": ((0, -150, 22), (0, 0, 30)),
         "top": ((0, -1, 190), (0, 0, 0)), "angels": ((18, -22, 74), (0, 0, 64)), "sign": ((8, -60, 5), (0, -20, 14))}
for vname, (loc, tgt) in views.items():
    cam.location = loc; cam.rotation_euler = (Vector(tgt) - Vector(loc)).to_track_quat("-Z", "Y").to_euler()
    for bgname, bg in (("light", (0.93, 0.95, 0.96)), ("dark", (0.03, 0.04, 0.06))):
        sh.background_color = bg
        sc.render.filepath = os.path.join(OUT, f"preview_{vname}_{bgname}.png")
        bpy.ops.render.render(write_still=True)
print("DONE")
