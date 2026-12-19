"""
DJI Avata 360 - low-poly model for Gabriel FPV Sim.
Built from DJI's published size (246 x 199 x 55.5 mm, L x W x H) and product photos:
four ducted props with built-in guards, a body on top, battery at the back,
and the twisting dual-lens gimbal at the nose (360 mode: lenses up/down; Single Lens: one lens forward).

Run:  python3 make_avata360.py <out_dir>
Makes: avata360.glb, avata360.blend, avata360.json (app asset), preview PNGs.
Blender units = meters, Z up, nose toward +Y, origin at the base center.
"""
import base64, json, math, os, struct, sys

import bpy
import bmesh
from mathutils import Matrix, Vector

OUT = sys.argv[-1] if len(sys.argv) > 1 and not sys.argv[-1].endswith(".py") else "."
os.makedirs(OUT, exist_ok=True)
bpy.ops.wm.read_factory_settings(use_empty=True)
scene = bpy.context.scene

# ------------------------------------------------------------------ sizes (m)
L, W, H = 0.246, 0.199, 0.0555
DUCT_RO, DUCT_RI = 0.044, 0.039          # duct outer / inner radius (3-inch props)
DX = W / 2 - DUCT_RO                       # 0.0555
DY_FRONT, DY_REAR = 0.036, -(L / 2 - DUCT_RO)   # front ducts sit back so the gimbal fits ahead of them
DUCT_Z0, DUCT_Z1 = 0.002, 0.030
PROP_R, PROP_Z = 0.036, 0.021
POD_Y, POD_Z, POD_R, POD_HALF = 0.100, 0.030, 0.019, 0.017

# ------------------------------------------------------------------ palette (graphite drone + app accent)
COLORS = {
    "Frame":    (0x3A4047, 0.0, 0.55, 0.0),   # hex, metallic, roughness, emission
    "Body":     (0x4C535B, 0.0, 0.45, 0.0),
    "Battery":  (0x7C848D, 0.0, 0.50, 0.0),
    "Accent":   (0x00F0FF, 0.0, 0.30, 1.0),   # app accent: status lights + lens rings
    "Gimbal":   (0x2A2F35, 0.2, 0.35, 0.0),
    "Lens":     (0x0E1216, 0.6, 0.08, 0.0),
    "Prop":     (0x5A6168, 0.0, 0.50, 0.0),
}


def srgb(h):
    c = [((h >> s) & 255) / 255 for s in (16, 8, 0)]
    return [x / 12.92 if x <= 0.04045 else ((x + 0.055) / 1.055) ** 2.4 for x in c]


MATS = {}
for name, (hx, met, rough, emit) in COLORS.items():
    m = bpy.data.materials.new(name)
    m.use_nodes = True
    bsdf = m.node_tree.nodes["Principled BSDF"]
    bsdf.inputs["Base Color"].default_value = (*srgb(hx), 1)
    bsdf.inputs["Metallic"].default_value = met
    bsdf.inputs["Roughness"].default_value = rough
    if emit > 0:
        bsdf.inputs["Emission Color"].default_value = (*srgb(hx), 1)
        bsdf.inputs["Emission Strength"].default_value = 3.0 * emit
    m.diffuse_color = (*srgb(hx), 1)       # workbench preview colour
    MATS[name] = m


# ------------------------------------------------------------------ helpers
def lathe(bm, profile, segs, mat_index=0, center=(0, 0, 0), axis="Z", closed=False):
    """Revolve a polyline of (r, h) points around an axis through center. Returns the new faces."""
    cx, cy, cz = center
    rings = []
    for i in range(segs):
        a = 2 * math.pi * i / segs
        ring = []
        for r, h in profile:
            if axis == "Z":
                p = (cx + r * math.cos(a), cy + r * math.sin(a), cz + h)
            else:  # X axis
                p = (cx + h, cy + r * math.cos(a), cz + r * math.sin(a))
            ring.append(bm.verts.new(p))
        rings.append(ring)
    faces = []
    n = len(profile)
    for i in range(segs):
        r0, r1 = rings[i], rings[(i + 1) % segs]
        for j in range(n - 1 + (1 if closed else 0)):
            j1 = (j + 1) % n
            f = bm.faces.new((r0[j], r1[j], r1[j1], r0[j1]))
            f.material_index = mat_index
            faces.append(f)
    return faces


def box(bm, x0, y0, z0, x1, y1, z1, mat_index=0, taper_top=1.0):
    """Axis box, top face optionally scaled about its center (taper)."""
    cxm, cym = (x0 + x1) / 2, (y0 + y1) / 2
    def top(x, y):
        return (cxm + (x - cxm) * taper_top, cym + (y - cym) * taper_top, z1)
    v = [bm.verts.new(p) for p in [(x0, y0, z0), (x1, y0, z0), (x1, y1, z0), (x0, y1, z0),
                                   top(x0, y0), top(x1, y0), top(x1, y1), top(x0, y1)]]
    for q in [(0, 3, 2, 1), (4, 5, 6, 7), (0, 1, 5, 4), (1, 2, 6, 5), (2, 3, 7, 6), (3, 0, 4, 7)]:
        f = bm.faces.new([v[i] for i in q]); f.material_index = mat_index
    return v


def make_object(name, build, mat_names, bevel=0.0, origin=(0, 0, 0), parent=None):
    me = bpy.data.meshes.new(name)
    bm = bmesh.new()
    build(bm)
    bmesh.ops.remove_doubles(bm, verts=bm.verts, dist=1e-6)
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    if bevel > 0:
        bmesh.ops.bevel(bm, geom=list(bm.edges), offset=bevel, segments=1, affect="EDGES", clamp_overlap=True)
    bm.to_mesh(me); bm.free()
    for mn in mat_names:
        me.materials.append(MATS[mn])
    ob = bpy.data.objects.new(name, me)
    scene.collection.objects.link(ob)
    if parent:
        ob.parent = parent
    # move the origin to `origin` (mesh is built in world coords)
    me.transform(Matrix.Translation(-Vector(origin)))
    ob.location = Vector(origin) - (parent.location if parent else Vector())
    return ob


root = bpy.data.objects.new("Avata360", None)
scene.collection.objects.link(root)

DUCTS = [  # name, center, spin dir (+1 = counter-clockwise seen from above)
    ("FL", (-DX, DY_FRONT), 1), ("FR", (DX, DY_FRONT), -1),
    ("RL", (-DX, DY_REAR), -1), ("RR", (DX, DY_REAR), 1),
]


# ------------------------------------------------------------------ frame: ducts, motor mounts, arms
def build_frame(bm):
    for _, (x, y), _ in DUCTS:
        # duct wall: flared intake lip on top, straight wall, small bottom lip (closed profile = solid tube)
        prof = [(DUCT_RI, DUCT_Z0 + 0.003), (DUCT_RI, DUCT_Z1 - 0.006), (DUCT_RI + 0.0035, DUCT_Z1),
                (DUCT_RO, DUCT_Z1), (DUCT_RO, DUCT_Z0 + 0.004), (DUCT_RO - 0.002, DUCT_Z0), (DUCT_RI + 0.001, DUCT_Z0)]
        lathe(bm, prof, 32, 0, (x, y, 0), closed=True)
        # motor bell mount under the prop
        lathe(bm, [(0, DUCT_Z0 + 0.004), (0.011, DUCT_Z0 + 0.004), (0.011, PROP_Z - 0.003), (0, PROP_Z - 0.003)], 12, 0, (x, y, 0))
        # three struts from motor to duct wall
        for k in range(3):
            a = math.pi / 2 + k * 2 * math.pi / 3 + (0.3 if y > 0 else -0.3)
            ca, sa = math.cos(a), math.sin(a)
            r0, r1, hw = 0.010, DUCT_RI + 0.001, 0.0022
            p = [(x + ca * r0 - sa * hw, y + sa * r0 + ca * hw), (x + ca * r1 - sa * hw, y + sa * r1 + ca * hw),
                 (x + ca * r1 + sa * hw, y + sa * r1 - ca * hw), (x + ca * r0 + sa * hw, y + sa * r0 - ca * hw)]
            v = [bm.verts.new((px, py, z)) for z in (DUCT_Z0 + 0.004, DUCT_Z0 + 0.008) for px, py in p]
            for q in [(0, 3, 2, 1), (4, 5, 6, 7), (0, 1, 5, 4), (1, 2, 6, 5), (2, 3, 7, 6), (3, 0, 4, 7)]:
                bm.faces.new([v[i] for i in q])
    # side bridges joining front and rear ducts, and the centre deck the body sits on
    for sx in (-1, 1):
        box(bm, sx * DX - 0.006, DY_REAR + DUCT_RO - 0.004, DUCT_Z0 + 0.006, sx * DX + 0.006, DY_FRONT - DUCT_RO + 0.004, DUCT_Z1 - 0.004)
    box(bm, -0.030, DY_REAR + 0.010, DUCT_Z0 + 0.004, 0.030, DY_FRONT + 0.030, 0.016)


frame = make_object("Frame", build_frame, ["Frame"], parent=root)


# ------------------------------------------------------------------ body shell, battery, lights, gimbal yoke
def build_body(bm):
    # main shell: tapered top, sits over the inner duct rims
    box(bm, -0.034, -0.050, 0.014, 0.034, 0.072, 0.048, 0, taper_top=0.82)
    # nose chin under the gimbal (holds the forward LiDAR window)
    box(bm, -0.022, 0.060, 0.012, 0.022, 0.084, 0.030, 0, taper_top=0.9)
    # gimbal yoke arms either side of the pod
    for sx in (-1, 1):
        box(bm, sx * (POD_HALF + 0.0015) - 0.0025, 0.066, POD_Z - 0.006, sx * (POD_HALF + 0.0015) + 0.0025, POD_Y + 0.004, POD_Z + 0.006)
    # GPS bump on top
    box(bm, -0.014, 0.010, 0.048, 0.014, 0.040, 0.0525, 0, taper_top=0.7)


def build_battery(bm):
    # slide-in battery at the back, standing proud of the shell, with a grip lip
    box(bm, -0.029, -0.112, 0.016, 0.029, -0.046, 0.050, 0, taper_top=0.94)
    box(bm, -0.024, -0.118, 0.022, 0.024, -0.110, 0.044)


def build_accents(bm):
    # status light bars on the rear ducts + forward LiDAR window strip
    for sx in (-1, 1):
        box(bm, sx * DX - 0.010, DY_REAR - DUCT_RO - 0.0008, 0.012, sx * DX + 0.010, DY_REAR - DUCT_RO + 0.0015, 0.016)
    box(bm, -0.012, 0.0838, 0.016, 0.012, 0.0852, 0.022)


body = make_object("Body", build_body, ["Body"], bevel=0.0015, parent=root)
battery = make_object("Battery", build_battery, ["Battery"], bevel=0.0015, parent=root)
accents = make_object("Accents", build_accents, ["Accent"], parent=root)

# ------------------------------------------------------------------ gimbal (twists about X at the pivot)
gimbal = bpy.data.objects.new("Gimbal", None)
scene.collection.objects.link(gimbal)
gimbal.parent = root
gimbal.location = (0, POD_Y, POD_Z)
PIVOT = (0, POD_Y, POD_Z)


def build_pod(bm):
    # rounded drum along X
    prof = [(0.0, -POD_HALF), (POD_R * 0.75, -POD_HALF), (POD_R, -POD_HALF + 0.004), (POD_R, POD_HALF - 0.004),
            (POD_R * 0.75, POD_HALF), (0.0, POD_HALF)]
    lathe(bm, prof, 20, 0, PIVOT, axis="X")


def lens_dome(bm, up, glass):
    """Lens on the pod's top (up=+1) or bottom (-1): dark glass dome, or the accent ring around it."""
    x, y, z = PIVOT
    if glass:
        prof = [(0.0105, 0.0), (0.0095, 0.003), (0.006, 0.0055), (0.0, 0.0065)]
    else:
        prof = [(0.0125, -0.001), (0.0125, 0.0008), (0.0105, 0.0008), (0.0105, -0.001)]
    base = POD_R - 0.0015
    for i, (r, h) in enumerate(prof):
        prof[i] = (r, up * (base + h))
    faces = lathe(bm, prof, 20, 0, (x, y, z), closed=not glass)
    if up < 0:
        bmesh.ops.reverse_faces(bm, faces=faces)


pod = make_object("GimbalPod", build_pod, ["Gimbal"], origin=PIVOT, parent=gimbal)
lenses = make_object("Lenses", lambda bm: (lens_dome(bm, 1, True), lens_dome(bm, -1, True)), ["Lens"], origin=PIVOT, parent=gimbal)
rings = make_object("LensRings", lambda bm: (lens_dome(bm, 1, False), lens_dome(bm, -1, False)), ["Accent"], origin=PIVOT, parent=gimbal)


# ------------------------------------------------------------------ props (3 blades), origin at the hub
def build_prop(bm, cx, cy, d):
    lathe(bm, [(0, PROP_Z - 0.001), (0.0055, PROP_Z - 0.001), (0.0055, PROP_Z + 0.004), (0.003, PROP_Z + 0.006), (0, PROP_Z + 0.006)], 10, 0, (cx, cy, 0))
    for k in range(3):
        a0 = k * 2 * math.pi / 3
        pts = []
        # blade outline from root to tip; leading edge raised a little (pitch), swept back
        for r, chord, sweep in [(0.005, 0.010, 0.0), (0.020, 0.012, 0.10), (0.033, 0.009, 0.22), (PROP_R, 0.005, 0.28)]:
            a = a0 + d * sweep
            ca, sa = math.cos(a), math.sin(a)
            tx, ty = -sa * d, ca * d   # tangent in spin direction
            lead = (cx + ca * r + tx * chord / 2, cy + sa * r + ty * chord / 2, PROP_Z + 0.0025)
            trail = (cx + ca * r - tx * chord / 2, cy + sa * r - ty * chord / 2, PROP_Z)
            pts.append((lead, trail))
        top = [(bm.verts.new(l), bm.verts.new(t)) for l, t in pts]
        bot = [(bm.verts.new((l[0], l[1], l[2] - 0.0008)), bm.verts.new((t[0], t[1], t[2] - 0.0008))) for l, t in pts]
        for i in range(len(pts) - 1):
            bm.faces.new((top[i][0], top[i + 1][0], top[i + 1][1], top[i][1]))
            bm.faces.new((bot[i][1], bot[i + 1][1], bot[i + 1][0], bot[i][0]))
            bm.faces.new((top[i][0], bot[i][0], bot[i + 1][0], top[i + 1][0]))
            bm.faces.new((top[i + 1][1], bot[i + 1][1], bot[i][1], top[i][1]))
        bm.faces.new((top[-1][0], bot[-1][0], bot[-1][1], top[-1][1]))
        bm.faces.new((top[0][1], bot[0][1], bot[0][0], top[0][0]))


props = []
for name, (x, y), d in DUCTS:
    p = make_object("Prop_" + name, lambda bm, x=x, y=y, d=d: build_prop(bm, x, y, d), ["Prop"], origin=(x, y, 0), parent=root)
    props.append((p, d))

# ------------------------------------------------------------------ animations (named actions)
scene.render.fps = 30
for p, d in props:
    p.rotation_mode = "XYZ"
    p.rotation_euler = (0, 0, 0); p.keyframe_insert("rotation_euler", index=2, frame=1)
    p.rotation_euler = (0, 0, d * 2 * math.pi); p.keyframe_insert("rotation_euler", index=2, frame=13)
    act = p.animation_data.action; act.name = "Spin_" + p.name[5:]
gimbal.rotation_mode = "XYZ"
for f, ang in [(1, 0), (30, 0), (45, -90), (75, -90), (90, 0)]:
    gimbal.rotation_euler = (math.radians(ang), 0, 0); gimbal.keyframe_insert("rotation_euler", index=0, frame=f)
gimbal.animation_data.action.name = "GimbalTwist"


def set_linear(ob):
    act = ob.animation_data.action
    try:
        curves = act.fcurves
    except AttributeError:  # Blender 5 layered actions
        curves = [fc for layer in act.layers for strip in layer.strips for cb in strip.channelbags for fc in cb.fcurves]
    for fc in curves:
        for k in fc.keyframe_points:
            k.interpolation = "LINEAR"


for p, _ in props:
    set_linear(p)
scene.frame_start, scene.frame_end = 1, 90
scene.frame_set(1)

# ------------------------------------------------------------------ stats + export
bpy.context.view_layer.update()
deps = bpy.context.evaluated_depsgraph_get()
tri_total = 0
for ob in scene.objects:
    if ob.type == "MESH":
        me = ob.evaluated_get(deps).to_mesh()
        me.calc_loop_triangles()
        tri_total += len(me.loop_triangles)
        ob.evaluated_get(deps).to_mesh_clear()
print("TRIANGLES", tri_total)

bpy.ops.export_scene.gltf(filepath=os.path.join(OUT, "avata360.glb"), export_format="GLB", export_animations=True,
                          export_animation_mode="ACTIONS")
bpy.ops.wm.save_as_mainfile(filepath=os.path.join(OUT, "avata360.blend"))


# ------------------------------------------------------------------ app asset: binary STL in mm (scan format)
def stl_b64(objs):
    tris = []
    for ob in objs:
        ev = ob.evaluated_get(deps)
        me = ev.to_mesh(); me.calc_loop_triangles()
        mw = ob.matrix_world
        for t in me.loop_triangles:
            vs = [mw @ me.vertices[i].co for i in t.vertices]
            tris.append([(v.x * 1000, v.y * 1000, v.z * 1000) for v in vs])
        ev.to_mesh_clear()
    out = bytearray(80) + struct.pack("<I", len(tris))
    for t in tris:
        a, b, c = (Vector(p) for p in t)
        n = (b - a).cross(c - a)
        n = n.normalized() if n.length > 0 else n
        out += struct.pack("<12fH", *n, *t[0], *t[1], *t[2], 0)
    return base64.b64encode(bytes(out)).decode()


def hexcol(name):
    return COLORS[name][0]


scene.frame_set(1)
for p, _ in props:
    p.rotation_euler = (0, 0, 0)
gimbal.rotation_euler = (0, 0, 0)
bpy.context.view_layer.update()
deps = bpy.context.evaluated_depsgraph_get()
asset = {
    "model": "DJI Avata 360 (modelled from DJI's published size and photos)",
    "format": "binary STL, base64, mm, Z up, nose +Y; parts carry colour (pcol) and glow (pemit); pg=1 parts twist with the gimbal about X through gc",
    "stl": stl_b64([frame]),
    "color": hexcol("Frame"),
    "parts": [
        {"pstl": stl_b64([body]), "pcol": hexcol("Body"), "pemit": 0, "pg": 0},
        {"pstl": stl_b64([battery]), "pcol": hexcol("Battery"), "pemit": 0, "pg": 0},
        {"pstl": stl_b64([accents]), "pcol": hexcol("Accent"), "pemit": 1, "pg": 0},
        {"pstl": stl_b64([pod]), "pcol": hexcol("Gimbal"), "pemit": 0, "pg": 1},
        {"pstl": stl_b64([lenses]), "pcol": hexcol("Lens"), "pemit": 0, "pg": 1},
        {"pstl": stl_b64([rings]), "pcol": hexcol("Accent"), "pemit": 1, "pg": 1},
    ],
    "gc": [PIVOT[0] * 1000, PIVOT[1] * 1000, PIVOT[2] * 1000],
    "props": [{"stl": stl_b64([p]), "c": [p.location.x * 1000, p.location.y * 1000, 0.0], "dir": d} for p, d in props],
}
with open(os.path.join(OUT, "avata360.json"), "w") as f:
    json.dump(asset, f, separators=(",", ":"))
print("JSON bytes", os.path.getsize(os.path.join(OUT, "avata360.json")))
print("GLB bytes", os.path.getsize(os.path.join(OUT, "avata360.glb")))


# ------------------------------------------------------------------ previews (workbench, material colours)
def preview(tag, bg, loc, gimbal_deg=0.0):
    scene.frame_set(50 if gimbal_deg else 1)   # frame 50 = Single Lens in the GimbalTwist action
    scene.render.engine = "BLENDER_WORKBENCH"
    sh = scene.display.shading
    sh.light = "STUDIO"; sh.color_type = "MATERIAL"; sh.show_cavity = True; sh.show_object_outline = True
    sh.background_type = "VIEWPORT"; sh.background_color = bg
    scene.display.render_aa = "8"
    scene.render.resolution_x, scene.render.resolution_y = 800, 600
    scene.view_settings.view_transform = "Standard"
    cam = bpy.data.objects.get("Cam") or bpy.data.objects.new("Cam", bpy.data.cameras.new("Cam"))
    if cam.name not in scene.collection.objects:
        scene.collection.objects.link(cam)
    cam.data.lens = 60
    cam.location = loc
    d = Vector((0, 0.0, 0.026)) - Vector(loc)
    cam.rotation_euler = d.to_track_quat("-Z", "Y").to_euler()
    scene.camera = cam
    scene.render.filepath = os.path.join(OUT, f"preview_{tag}.png")
    bpy.ops.render.render(write_still=True)


views = {"front": (0.0, 0.62, 0.12), "three_quarter": (0.42, 0.42, 0.28), "top": (0.0, 0.001, 0.68)}
for vname, loc in views.items():
    preview(vname + "_light", (0.93, 0.95, 0.96), loc)
    preview(vname + "_dark", (0.03, 0.04, 0.06), loc)
preview("single_lens_dark", (0.03, 0.04, 0.06), (0.36, 0.48, 0.10), gimbal_deg=-90)
print("DONE")
