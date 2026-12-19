"""
Suzuki Every-style kei van for Gabriel FPV Sim, modelled from Mark's reference pictures (no STL was supplied).
Size of the real van (DA17V high roof): 3.395 x 1.475 x 1.895 m, wheelbase 2.43 m, 12-inch wheels.
Cream paint, dark glass, black bumpers and grille, silver wheel centres, glowing head- and taillights.
No maker badge or number plate text.

Run:  python3 make_every.py <out_dir>
Makes: every.glb, every.blend, every.json (app asset, same format as the other chase cars), previews.
Blender units = meters, Z up, front toward +Y, origin on the ground under the van's centre.
"""
import base64, json, math, os, struct, sys

import bpy
import bmesh
from mathutils import Vector
from mathutils.bvhtree import BVHTree

OUT = sys.argv[-1] if len(sys.argv) > 1 and not sys.argv[-1].endswith(".py") else "."
os.makedirs(OUT, exist_ok=True)
bpy.ops.wm.read_factory_settings(use_empty=True)
sc = bpy.context.scene

L, W, H = 3.395, 1.475, 1.895
HL, HW = L / 2, W / 2
WB, FRONT_AXLE = 2.43, HL - 0.50          # front overhang ~0.5 m (semi cab-over)
REAR_AXLE = FRONT_AXLE - WB
R_TYRE, TYRE_W = 0.275, 0.165
FLOOR = 0.24                               # body underside height

COLORS = {"Paint": 0xE6DCC2, "Glass": 0x1B2530, "Trim": 0x1C1C1E, "Chrome": 0xB9BDC2, "Headlights": 0xFFF4D2, "Taillights": 0xFF2A2A}


def srgb(h):
    c = [((h >> s) & 255) / 255 for s in (16, 8, 0)]
    return [x / 12.92 if x <= 0.04045 else ((x + 0.055) / 1.055) ** 2.4 for x in c]


MATS = {}
for name, hx in COLORS.items():
    m = bpy.data.materials.new(name); m.use_nodes = True
    b = m.node_tree.nodes["Principled BSDF"]
    b.inputs["Base Color"].default_value = (*srgb(hx), 1)
    b.inputs["Roughness"].default_value = {"Glass": 0.05, "Chrome": 0.25}.get(name, 0.45)
    b.inputs["Metallic"].default_value = {"Chrome": 0.9, "Glass": 0.4}.get(name, 0.0)
    if name in ("Headlights", "Taillights"):
        b.inputs["Emission Color"].default_value = (*srgb(hx), 1); b.inputs["Emission Strength"].default_value = 4.0
    m.diffuse_color = (*srgb(hx), 1)
    MATS[name] = m


def new_object(name, bm, mat):
    me = bpy.data.meshes.new(name); bm.to_mesh(me); bm.free()
    me.materials.append(MATS[mat])
    ob = bpy.data.objects.new(name, me); sc.collection.objects.link(ob)
    return ob


# ------------------------------------------------------------------ body: side profile (y, z), extruded across the width
def arch(cy, n=7):
    """Wheel-arch points from rear to front over an axle at y = cy (arch radius 0.33, centre at axle height)."""
    r, cz = 0.335, R_TYRE
    return [(cy - r * math.cos(math.pi * i / n), cz + r * math.sin(math.pi * i / n)) for i in range(n + 1)]


profile = ([(-HL, FLOOR + 0.06), (-HL + 0.01, H - 0.06), (-HL + 0.07, H), (HL - 0.78, H), (HL - 0.62, H - 0.07),   # rear, roof
            (HL - 0.20, 1.06), (HL - 0.06, 1.00), (HL, 0.88), (HL, FLOOR + 0.10), (HL - 0.06, FLOOR)]                # windscreen, short nose
           + list(reversed(arch(FRONT_AXLE)))   # underside going back: front arch,
           + list(reversed(arch(REAR_AXLE)))    # rear arch
           + [(-HL + 0.05, FLOOR)])
# underside order must run front -> rear: arch() gives rear->front, reversed() gives front->rear
bm = bmesh.new()
verts = [bm.verts.new((-HW, y, z)) for y, z in profile]
face = bm.faces.new(verts)
r = bmesh.ops.extrude_face_region(bm, geom=[face])
bmesh.ops.translate(bm, vec=(W, 0, 0), verts=[v for v in r["geom"] if isinstance(v, bmesh.types.BMVert)])
bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
# tumblehome: the upper body leans in a little
for v in bm.verts:
    if v.co.z > 1.0:
        v.co.x *= 1.0 - 0.05 * (v.co.z - 1.0) / (H - 1.0)
bmesh.ops.bevel(bm, geom=list(bm.edges), offset=0.035, segments=2, affect="EDGES", clamp_overlap=True)
bmesh.ops.triangulate(bm, faces=bm.faces)
body = new_object("Body", bm, "Paint")

deps = bpy.context.evaluated_depsgraph_get()
bmt = bmesh.new(); bmt.from_mesh(body.data); tree = BVHTree.FromBMesh(bmt); bmt.free()


def on_body(p, d, off=0.006):
    """Point on the body surface hit by a ray from p in direction d, pushed out by off."""
    hit = tree.ray_cast(Vector(p), Vector(d).normalized())
    if hit[0] is None:
        return None
    return hit[0] - Vector(d).normalized() * off


def panel(bm, corners, d, off=0.006):
    """Thin overlay quad following the body: corners are points outside the body, d the ray direction."""
    pts = [on_body(c, d, off) for c in corners]
    if any(p is None for p in pts):
        return
    bm.faces.new([bm.verts.new(p) for p in pts])


def box(bm, x, y, z, sx, sy, sz):
    r = bmesh.ops.create_cube(bm, size=1.0)
    bmesh.ops.scale(bm, vec=(sx, sy, sz), verts=r["verts"])
    bmesh.ops.translate(bm, vec=(x, y, z), verts=r["verts"])


# ------------------------------------------------------------------ glass
bm = bmesh.new()
for s in (-1, 1):
    out = (s * 2.0, 0, 0); d = (-s, 0, 0)
    for y0, y1, z0, z1, slant in [(HL - 1.15, HL - 0.66, 1.20, 1.72, 0.10),     # front door (front edge follows the A-pillar)
                                  (HL - 2.00, HL - 1.22, 1.20, 1.74, 0.0),      # sliding door
                                  (-HL + 0.12, HL - 2.08, 1.22, 1.74, 0.0)]:    # rear quarter
        panel(bm, [(s * 2, y0, z0), (s * 2, y1, z0), (s * 2, y1 - slant, z1), (s * 2, y0, z1)][:: (1 if s > 0 else -1)], d)
# windscreen and rear window
wb, wt = Vector((HL - 0.20, 1.06)), Vector((HL - 0.62, H - 0.07))        # windscreen bottom / top in (y, z)
wn = Vector((wt.y - wb.y, -(wt.x - wb.x))).normalized()                 # outward normal (y, z)
def ws(x, f):
    q = wb.lerp(wt, f) + wn
    return (x, q.x, q.y)
panel(bm, [ws(-0.60, 0.07), ws(0.60, 0.07), ws(0.56, 0.93), ws(-0.56, 0.93)], (0, -wn.x, -wn.y))
panel(bm, [(0.58, -3, 1.20), (-0.58, -3, 1.20), (-0.55, -3, 1.76), (0.55, -3, 1.76)], (0, 1, 0))
glass = new_object("Glass", bm, "Glass")

# ------------------------------------------------------------------ black trim: bumpers, grille, rub strips, mirrors
bm = bmesh.new()
box(bm, 0, HL - 0.03, 0.37, W - 0.02, 0.12, 0.24)          # front bumper
box(bm, 0, HL - 0.015, 0.79, 0.66, 0.05, 0.12)             # upper grille between the headlights
box(bm, 0, HL + 0.035, 0.40, 0.70, 0.02, 0.10)             # lower grille in the bumper
box(bm, 0, -HL + 0.03, 0.40, W - 0.02, 0.12, 0.30)         # rear bumper
for s in (-1, 1):
    box(bm, s * (HW - 0.005), 0, 0.62, 0.03, L - 1.6, 0.05)            # rub strip
    box(bm, s * (HW + 0.09), HL - 0.70, 1.30, 0.16, 0.08, 0.14)        # mirror
    box(bm, s * (HW + 0.02), HL - 0.70, 1.26, 0.06, 0.05, 0.05)        # mirror arm
trim = new_object("Trim", bm, "Trim")

# ------------------------------------------------------------------ wheels: tyres + silver centres
bm = bmesh.new(); bmc = bmesh.new()
for y in (FRONT_AXLE, REAR_AXLE):
    for s in (-1, 1):
        x = s * (HW - TYRE_W / 2 - 0.02)
        t = bmesh.ops.create_cone(bm, cap_ends=True, segments=14, radius1=R_TYRE, radius2=R_TYRE, depth=TYRE_W)
        bmesh.ops.rotate(bm, verts=t["verts"], cent=(0, 0, 0), matrix=__import__("mathutils").Matrix.Rotation(math.pi / 2, 3, "Y"))
        bmesh.ops.translate(bm, vec=(x, y, R_TYRE), verts=t["verts"])
        c = bmesh.ops.create_cone(bmc, cap_ends=True, segments=10, radius1=0.17, radius2=0.15, depth=0.02)
        bmesh.ops.rotate(bmc, verts=c["verts"], cent=(0, 0, 0), matrix=__import__("mathutils").Matrix.Rotation(s * math.pi / 2, 3, "Y"))
        bmesh.ops.translate(bmc, vec=(x + s * (TYRE_W / 2 + 0.005), y, R_TYRE), verts=c["verts"])
tyres = new_object("Tyres", bm, "Trim")
hubs = new_object("Hubs", bmc, "Chrome")

# ------------------------------------------------------------------ lights (stuck onto the body)
def light_boxes(name, spots, end):
    bm = bmesh.new()
    for x, z, sx, sz in spots:
        p = on_body((x, end * 3, z), (0, -end, 0), 0.0)
        if p is not None:
            box(bm, p.x, p.y - end * (0.025 - 0.012), p.z, sx, 0.05, sz)   # sunk in, 12 mm proud
    return new_object(name, bm, name)


heads = light_boxes("Headlights", [(s * 0.53, 0.80, 0.32, 0.17) for s in (-1, 1)], 1)
tails = light_boxes("Taillights", [(s * (HW - 0.07), 0.80, 0.10, 0.34) for s in (-1, 1)], -1)

objs = [body, glass, trim, tyres, hubs, heads, tails]
for o in objs:
    o.parent = None
tri = 0
for o in objs:
    o.data.calc_loop_triangles(); tri += len(o.data.loop_triangles)

bpy.ops.object.select_all(action="DESELECT")
for o in objs:
    o.select_set(True)
bpy.ops.export_scene.gltf(filepath=os.path.join(OUT, "every.glb"), export_format="GLB", use_selection=True)
bpy.ops.wm.save_as_mainfile(filepath=os.path.join(OUT, "every.blend"))


# ------------------------------------------------------------------ app asset (same format as the STL chase cars)
def stl(objs_):
    tris = []
    for o in objs_:
        me = o.data; me.calc_loop_triangles()
        for t in me.loop_triangles:
            tris.append([me.vertices[i].co.copy() for i in t.vertices])
    out = bytearray(80) + struct.pack("<I", len(tris))
    for a, b, c in tris:
        n = (b - a).cross(c - a); n = n.normalized() if n.length > 0 else n
        out += struct.pack("<12fH", *n, *(a * 1000), *(b * 1000), *(c * 1000), 0)
    return base64.b64encode(bytes(out)).decode()


parts = [("Glass", [glass], 0), ("Trim", [trim, tyres], 0), ("Chrome", [hubs], 0), ("Headlights", [heads], 1), ("Taillights", [tails], 1)]
asset = {
    "model": "Suzuki Every-style kei van (modelled from reference pictures)",
    "format": "binary STL, base64, mm, Z up, front +Y; parts carry colour (pcol) and glow (pemit); len = real length in m",
    "len": L, "stl": stl([body]), "color": COLORS["Paint"],
    "parts": [{"pstl": stl(o), "pcol": COLORS[n], "pemit": e, "pg": 0} for n, o, e in parts],
}
with open(os.path.join(OUT, "every.json"), "w") as f:
    json.dump(asset, f, separators=(",", ":"))
print(f"CAR every: {tri} triangles, json {os.path.getsize(os.path.join(OUT, 'every.json')) // 1024} KB, glb {os.path.getsize(os.path.join(OUT, 'every.glb')) // 1024} KB")

# ------------------------------------------------------------------ previews
sc.render.engine = "BLENDER_WORKBENCH"
sh = sc.display.shading
sh.light = "STUDIO"; sh.color_type = "MATERIAL"; sh.show_cavity = True; sh.background_type = "VIEWPORT"
sc.display.render_aa = "8"; sc.view_settings.view_transform = "Standard"
sc.render.resolution_x, sc.render.resolution_y = 800, 600
cam = bpy.data.objects.new("Cam", bpy.data.cameras.new("Cam")); sc.collection.objects.link(cam); sc.camera = cam
cam.data.lens = 50
tgt = Vector((0, 0, 0.85))
for vname, d in {"front": (0.0, 1.0, 0.2), "three_quarter": (0.9, 0.8, 0.35), "side": (1.0, 0.0, 0.1), "rear": (0.5, -1.0, 0.3), "top": (0.0, 0.001, 1.0)}.items():
    cam.location = tgt + Vector(d).normalized() * 8.0
    cam.rotation_euler = (tgt - cam.location).to_track_quat("-Z", "Y").to_euler()
    for bgname, bg in (("light", (0.93, 0.95, 0.96)), ("dark", (0.03, 0.04, 0.06))):
        sh.background_color = bg
        sc.render.filepath = os.path.join(OUT, f"preview_every_{vname}_{bgname}.png")
        bpy.ops.render.render(write_still=True)
print("DONE")
