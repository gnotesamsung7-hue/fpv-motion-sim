"""
Chase cars for Gabriel FPV Sim, from Mark's STL files:
  complete.stl (sports car), Asia_Towner.stl and Daihatsu_Hijet.stl (kei vans, body + 4 loose wheels).
Each car is cleaned up, given real size, coloured (paint, glass, dark trim/tyres, head- and taillights)
and cut down to phone size (about 6-7k triangles).

Run:  python3 make_chase_cars.py <stl_folder> <out_dir>
Makes per car: <name>.glb, <name>.blend, <name>.json (app asset, same format as the drone models), previews.
Blender units = meters, Z up, front of the car toward +Y, origin at the ground under the car's center.
"""
import base64, json, math, os, struct, sys

import bpy
import bmesh
from mathutils import Matrix, Vector
from mathutils.bvhtree import BVHTree

SRC, OUT = sys.argv[-2], sys.argv[-1]
os.makedirs(OUT, exist_ok=True)

CARS = {
    # name: file, real length (m), paint colour
    "sportscar": ("dcdb9299-complete.stl", 4.36, 0xD8231F),
    "towner":    ("abd61402-Asia_Towner.stl", 3.20, 0x4FA3D9),
    "hijet":     ("8dbb56d3-Daihatsu_Hijet.stl", 3.30, 0xECECE6),
}
GLASS, TRIM, HEAD, TAIL = 0x1B2530, 0x1C1C1E, 0xFFF4D2, 0xFF2A2A


def srgb(h):
    c = [((h >> s) & 255) / 255 for s in (16, 8, 0)]
    return [x / 12.92 if x <= 0.04045 else ((x + 0.055) / 1.055) ** 2.4 for x in c]


def material(name, hx, rough=0.4, metal=0.0, emit=0.0):
    m = bpy.data.materials.get(name) or bpy.data.materials.new(name)
    m.use_nodes = True
    b = m.node_tree.nodes["Principled BSDF"]
    b.inputs["Base Color"].default_value = (*srgb(hx), 1)
    b.inputs["Roughness"].default_value = rough
    b.inputs["Metallic"].default_value = metal
    if emit:
        b.inputs["Emission Color"].default_value = (*srgb(hx), 1)
        b.inputs["Emission Strength"].default_value = 4.0
    m.diffuse_color = (*srgb(hx), 1)
    return m


def import_parts(path):
    bpy.ops.wm.stl_import(filepath=path)
    ob = bpy.context.selected_objects[0]
    bpy.context.view_layer.objects.active = ob
    bpy.ops.object.mode_set(mode="EDIT"); bpy.ops.mesh.separate(type="LOOSE"); bpy.ops.object.mode_set(mode="OBJECT")
    return sorted([o for o in bpy.context.scene.objects if o.type == "MESH"], key=lambda o: -len(o.data.vertices))


def bbox(obs):
    vs = [o.matrix_world @ v.co for o in obs for v in o.data.vertices]
    return Vector([min(v[i] for v in vs) for i in range(3)]), Vector([max(v[i] for v in vs) for i in range(3)])


def join(obs, name):
    bpy.ops.object.select_all(action="DESELECT")
    for o in obs:
        o.select_set(True)
    bpy.context.view_layer.objects.active = obs[0]
    if len(obs) > 1:
        bpy.ops.object.join()
    ob = bpy.context.view_layer.objects.active
    ob.name = name
    return ob


def apply_matrix(ob, m):
    ob.data.transform(m @ ob.matrix_world)
    ob.matrix_world = Matrix.Identity(4)


def decimate(ob, tris):
    ob.data.calc_loop_triangles()
    n = len(ob.data.loop_triangles)
    if n > tris:
        mod = ob.modifiers.new("dec", "DECIMATE"); mod.ratio = tris / n
        bpy.context.view_layer.objects.active = ob
        bpy.ops.object.modifier_apply(modifier=mod.name)


def lights(bm, boxes, tree, length):
    """Small boxes (x, end, z, sx, sy, sz) in final metres, stuck onto the body: end=+1 front, -1 back.
    A ray from in front of (or behind) the car finds the body surface at (x, z)."""
    for x, end, z, sx, sy, sz in boxes:
        hit = tree.ray_cast(Vector((x, end * length, z)), Vector((0, -end, 0)))
        if hit[0] is None:
            continue
        y = hit[0].y - end * (sy / 2 - 0.012)       # sunk in, 12 mm proud of the surface
        r = bmesh.ops.create_cube(bm, size=1.0)
        bmesh.ops.scale(bm, vec=(sx, sy, sz), verts=r["verts"])
        bmesh.ops.translate(bm, vec=(x, y, z), verts=r["verts"])


def build(name, fname, length, paint):
    bpy.ops.wm.read_factory_settings(use_empty=True)
    parts = import_parts(os.path.join(SRC, fname))

    if name == "sportscar":
        # one piece; nose at -Y in the file, 3 exhaust tips are separate parts at the back
        body = join(parts, "Body")
        mn, mx = bbox([body])
        c = Vector(((mn.x + mx.x) / 2, (mn.y + mx.y) / 2, mn.z))
        k = length / (mx.y - mn.y)
        apply_matrix(body, Matrix.Scale(k, 4) @ Matrix.Rotation(math.pi, 4, "Z") @ Matrix.Translation(-c))
        # tyres: inside the wheel circles (axles found by ray-casting the side profile), on the outer sides
        axles = [(-8.0, 1.22), (0.25, 1.25)]   # file units: (y, z)
        wheels = [(-(y - c.y) * k, (z - mn.z) * k) for y, z in axles]
        r_tyre, half_w = 1.32 * k, (mx.x - mn.x) / 2 * k
        def colour(p, n):
            for wy, wz in wheels:
                if math.hypot(p.y - wy, p.z - wz) < r_tyre and abs(p.x) > half_w - 0.32:
                    return "Trim"
            zf = p.z / k; yf = -p.y / k + c.y      # back to file units for the cabin box
            if zf > 2.75 and -5.8 < yf < -0.5 and n.z < 0.92 and abs(p.x) < half_w * 0.8:
                return "Glass"
            if zf < 0.5:
                return "Trim"
            return "Paint"
        L, W = length, half_w * 2
        light_boxes = ([(sx * 0.62, 1, 0.45, 0.30, 0.06, 0.07) for sx in (-1, 1)],
                       [(sx * dx, -1, 0.80, 0.13, 0.06, 0.13) for sx in (-1, 1) for dx in (0.50, 0.72)])
        dec = 6000
    else:
        # kei van: body + 4 wheels lying flat on the print bed. Front is -X in the file.
        body, wheels = parts[0], parts[1:5]
        wells = [(-23.0, -1), (-23.0, 1), (25.0, -1), (25.0, 1)]    # wheel-well centres (x, side) found by ray-casting
        wheels.sort(key=lambda o: (bbox([o])[0].x, bbox([o])[0].y))
        for w, (wx, side) in zip(wheels, wells):
            mn, mx = bbox([w])
            cx, cy = (mn.x + mx.x) / 2, (mn.y + mx.y) / 2
            # lying wheel: its top face (z = 4) faces outward; axle along Y; centre at z = 0.5 (half below the floor)
            m = Matrix.Translation((wx, side * 15.0, 0.5)) @ Matrix(((1, 0, 0, 0), (0, 0, side, 0), (0, 1, 0, 0), (0, 0, 0, 1))) \
                @ Matrix.Translation((-cx, -cy, -2.0))
            apply_matrix(w, m)
            if side > 0:            # that matrix mirrors (determinant -1) on this side: turn the faces back out
                w.data.flip_normals()
        wheel_ob = join(wheels, "Wheels")
        mn, mx = bbox([body, wheel_ob])
        c = Vector(((mn.x + mx.x) / 2, (mn.y + mx.y) / 2, mn.z))
        k = length / (mx.x - mn.x)
        to_final = Matrix.Scale(k, 4) @ Matrix.Rotation(-math.pi / 2, 4, "Z") @ Matrix.Translation(-c)
        apply_matrix(body, to_final); apply_matrix(wheel_ob, to_final)
        decimate(wheel_ob, 1400)
        lift = -mn.z * k        # file z=0 (body floor) is this high in final metres
        # side windows, measured on the side view (file units): x ranges, between z 20.5 and 31
        WIN_X = [(-30.5, -11.5), (-8.2, 15.5), (20.0, 36.5)]
        WIN_Z = (20.5, 31.0)
        # cut the body along the window edges so the glass gets straight borders
        bm = bmesh.new(); bm.from_mesh(body.data)
        for zf in WIN_Z:
            g = bm.verts[:] + bm.edges[:] + bm.faces[:]
            bmesh.ops.bisect_plane(bm, geom=g, plane_co=(0, 0, zf * k + lift), plane_no=(0, 0, 1))
        for xs in WIN_X:
            for xf in xs:
                g = bm.verts[:] + bm.edges[:] + bm.faces[:]
                bmesh.ops.bisect_plane(bm, geom=g, plane_co=(0, -(xf - c.x) * k, 0), plane_no=(0, 1, 0))
        bm.to_mesh(body.data); bm.free()
        def colour(p, n):
            zf = (p.z - lift) / k            # file height above the body floor
            xf = -p.y / k + c.x              # file x (front = -44)
            if zf < 3.5:
                return "Trim"
            if WIN_Z[0] < zf < WIN_Z[1] and abs(n.x) > 0.5 and any(a < xf < b for a, b in WIN_X):
                return "Glass"                      # side windows
            if zf > 20.0 and n.y > 0.3 and xf < -30 and abs(p.x) < 15.5 * k:
                return "Glass"                      # windscreen (faces forward = +Y)
            if WIN_Z[0] < zf < WIN_Z[1] + 2 and n.y < -0.5 and xf > 38 and abs(p.x) < 15.0 * k:
                return "Glass"                      # rear window
            return "Paint"
        hb = 17.5 * k           # half width of the body (file sides at y = +-18)
        light_boxes = ([(sx * (hb - 0.22), 1, lift + 0.45, 0.24, 0.06, 0.15) for sx in (-1, 1)],
                       [(sx * (hb - 0.07), -1, lift + 0.55, 0.10, 0.06, 0.28) for sx in (-1, 1)])
        dec = 5200

    # split the body into colour parts (on the full-detail mesh, so the borders stay clean)
    mats = {"Paint": material(name + "_Paint", paint, 0.35, 0.3), "Glass": material("Glass", GLASS, 0.05, 0.5),
            "Trim": material("Trim", TRIM, 0.7)}
    body.data.materials.clear()
    for nme in ("Paint", "Glass", "Trim"):
        body.data.materials.append(mats[nme])
    idx = {"Paint": 0, "Glass": 1, "Trim": 2}
    for poly in body.data.polygons:
        poly.material_index = idx[colour(poly.center, poly.normal)]
    # flat panels first (keeps vans' sides smooth), then a normal cut-down if still too many
    bm = bmesh.new(); bm.from_mesh(body.data)
    bmesh.ops.dissolve_limit(bm, angle_limit=math.radians(4), verts=bm.verts, edges=bm.edges, delimit={"MATERIAL"})
    bmesh.ops.triangulate(bm, faces=bm.faces)
    bm.to_mesh(body.data); bm.free()
    decimate(body, dec)
    bm = bmesh.new(); bm.from_mesh(body.data); tree = BVHTree.FromBMesh(bm); bm.free()
    objs = [body]
    if name != "sportscar":
        wheel_ob.data.materials.clear(); wheel_ob.data.materials.append(mats["Trim"])
        objs.append(wheel_ob)
    for tag, boxes, hx in (("Headlights", light_boxes[0], HEAD), ("Taillights", light_boxes[1], TAIL)):
        me = bpy.data.meshes.new(tag); bm = bmesh.new(); lights(bm, boxes, tree, length); bm.to_mesh(me); bm.free()
        me.materials.append(material(tag, hx, 0.3, 0, 1))
        ob = bpy.data.objects.new(tag, me); bpy.context.scene.collection.objects.link(ob)
        objs.append(ob)

    # stats + export
    deps = bpy.context.evaluated_depsgraph_get()
    tri = 0
    for o in objs:
        o.data.calc_loop_triangles(); tri += len(o.data.loop_triangles)
    bpy.ops.object.select_all(action="DESELECT")
    for o in objs:
        o.select_set(True)
    bpy.ops.export_scene.gltf(filepath=os.path.join(OUT, name + ".glb"), export_format="GLB", use_selection=True)
    bpy.ops.wm.save_as_mainfile(filepath=os.path.join(OUT, name + ".blend"))

    # app asset: one STL per colour, in mm, plus the real length so the app can size it
    def stl(tris):
        out = bytearray(80) + struct.pack("<I", len(tris))
        for t in tris:
            a, b, cc = t
            nn = (b - a).cross(cc - a)
            nn = nn.normalized() if nn.length > 0 else nn
            out += struct.pack("<12fH", *nn, *(a * 1000), *(b * 1000), *(cc * 1000), 0)
        return base64.b64encode(bytes(out)).decode()

    groups = {}
    for o in objs:
        me = o.data; me.calc_loop_triangles()
        for t in me.loop_triangles:
            key = o.name if o.name in ("Headlights", "Taillights") else ("Trim" if o.name == "Wheels" else ("Paint", "Glass", "Trim")[t.material_index])
            groups.setdefault(key, []).append(tuple(me.vertices[i].co.copy() for i in t.vertices))
    colours = {"Paint": (paint, 0), "Glass": (GLASS, 0), "Trim": (TRIM, 0), "Headlights": (HEAD, 1), "Taillights": (TAIL, 1)}
    mn, mx = bbox(objs)
    asset = {
        "model": f"{name} chase car (from Mark's STL, cut down for phones)",
        "format": "binary STL, base64, mm, Z up, front +Y; parts carry colour (pcol) and glow (pemit); len = real length in m",
        "len": round(max(mx.x - mn.x, mx.y - mn.y), 4),
        "stl": stl(groups["Paint"]), "color": paint,
        "parts": [{"pstl": stl(groups[k2]), "pcol": colours[k2][0], "pemit": colours[k2][1], "pg": 0}
                  for k2 in ("Glass", "Trim", "Headlights", "Taillights") if k2 in groups],
    }
    with open(os.path.join(OUT, name + ".json"), "w") as f:
        json.dump(asset, f, separators=(",", ":"))
    print(f"CAR {name}: {tri} triangles, size {mx.x - mn.x:.2f} x {mx.y - mn.y:.2f} x {mx.z - mn.z:.2f} m, "
          f"json {os.path.getsize(os.path.join(OUT, name + '.json')) // 1024} KB, glb {os.path.getsize(os.path.join(OUT, name + '.glb')) // 1024} KB")

    # previews
    sc = bpy.context.scene
    sc.render.engine = "BLENDER_WORKBENCH"
    sh = sc.display.shading
    sh.light = "STUDIO"; sh.color_type = "MATERIAL"; sh.show_cavity = True
    sh.background_type = "VIEWPORT"
    sc.display.render_aa = "8"; sc.view_settings.view_transform = "Standard"
    sc.render.resolution_x, sc.render.resolution_y = 800, 600
    cam = bpy.data.objects.new("Cam", bpy.data.cameras.new("Cam")); sc.collection.objects.link(cam); sc.camera = cam
    cam.data.lens = 50
    tgt = Vector((0, 0, (mx.z - mn.z) * 0.4))
    for vname, d in {"front": (0.0, 1.0, 0.25), "three_quarter": (0.8, 0.9, 0.45), "top": (0.0, 0.001, 1.0)}.items():
        cam.location = tgt + Vector(d).normalized() * length * 2.2
        cam.rotation_euler = (tgt - cam.location).to_track_quat("-Z", "Y").to_euler()
        for bgname, bg in (("light", (0.93, 0.95, 0.96)), ("dark", (0.03, 0.04, 0.06))):
            sh.background_color = bg
            sc.render.filepath = os.path.join(OUT, f"preview_{name}_{vname}_{bgname}.png")
            bpy.ops.render.render(write_still=True)


for nm, (fn, ln, col) in CARS.items():
    build(nm, fn, ln, col)
print("DONE")
