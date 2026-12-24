"""
Ships for the Death Star stage, from Mark's STL files, at real size.
Run:  python3 make_ships.py -- <uploads_dir> <out_dir>
Per ship: ship_<name>.fpvsim.bin (FPVC v2, app axes, metres, centred, nose toward -Z, up +Y), .glb, .blend.
Sizes: Millennium Falcon 34.75 m long, TIE fighter 7.24 m, X-wing (T-65B) 13.4 m (starwars.com databank / Wikipedia),
DeLorean time machine 4.30 m overall (DMC-12 body 4.216 m, plus the rear vents).
"""
import bpy, bmesh, sys, os, math, struct, json
from mathutils import Matrix, Vector

args = sys.argv[sys.argv.index("--") + 1:]
UP, OUT = args[0], args[1]
os.makedirs(OUT, exist_ok=True)

def rgb(h): return ((h >> 16) & 255, (h >> 8) & 255, h & 255)

def falcon(c, n, b):        # light hull, blue engine glow across the back edge
    if c.y < b[0][1] + 0.06 * (b[1][1] - b[0][1]) and n.y < -0.6: return rgb(0x8FD8FF), 1
    return rgb(0xC2BEB4), 0
def tie(c, n, b):           # dark solar wing panels, grey ball and pylons
    half = (b[1][0] - b[0][0]) / 2
    if abs(c.x) > half * 0.86 and abs(n.x) > 0.8: return rgb(0x24272D), 0
    if abs(c.x) > half * 0.86: return rgb(0x5C6168), 0
    return rgb(0x9DA2A8), 0
def xwing(c, n, b):         # off-white, red engine glow at the four engine backs
    if c.y < b[0][1] + 0.05 * (b[1][1] - b[0][1]) and n.y < -0.7: return rgb(0xFF6A5A), 1
    return rgb(0xD9D6CF), 0
def delorean(c, n, b):      # stainless body, dark hover wheels glowing blue underneath
    if abs(c.x) > 0.98:
        return (rgb(0x9AD8FF), 1) if n.z < -0.7 else (rgb(0x2B2B2E), 0)
    return rgb(0xBABEC2), 0

# file, rotation that puts nose on Blender +Y and top on +Z, real length (m), colour rule, triangle budget
SHIPS = {
    "falcon":   ("MilleniumFalcon2.STL", Matrix.Rotation(math.pi, 4, 'Z'), 34.75, falcon, 5000),
    "tie":      ("tie_fighter__1_.stl", Matrix.Rotation(math.pi, 4, 'Z'), 7.24, tie, 2000),
    "xwing":    ("xwing_Rescaled0.008_Rescaled1.5.stl",
                 Matrix.Rotation(math.pi, 4, 'Z') @ Matrix.Rotation(math.pi / 2, 4, 'X'), 13.4, xwing, 4000),
    "delorean": ("delorian.stl", Matrix.Rotation(math.pi / 2, 4, 'Z'), 4.30, delorean, 3200),
}

def find(name):
    for f in os.listdir(UP):
        if f.endswith(name): return os.path.join(UP, f)
    raise FileNotFoundError(name)

def to_app(v): return (v[0], v[2], -v[1])

for key, (fname, rot, length, rule, budget) in SHIPS.items():
    bpy.ops.wm.read_factory_settings(use_empty=True)
    bpy.ops.wm.stl_import(filepath=find(fname))
    o = bpy.context.selected_objects[0]; o.name = key
    bpy.context.view_layer.objects.active = o
    bm = bmesh.new(); bm.from_mesh(o.data)        # drop loose vertices so they don't skew the size
    bmesh.ops.delete(bm, geom=[v for v in bm.verts if not v.link_faces], context='VERTS')
    bmesh.ops.remove_doubles(bm, verts=bm.verts, dist=max(o.dimensions) * 2e-5)   # weld split seams before cutting down
    bm.to_mesh(o.data); bm.free()
    o.data.transform(rot)
    bpy.ops.object.origin_set(type='ORIGIN_GEOMETRY', center='BOUNDS'); o.location = (0, 0, 0)
    k = length / o.dimensions.y; o.scale = (k, k, k)
    bpy.ops.object.transform_apply(location=True, rotation=True, scale=True)
    if key == "delorean":    # many loose, open parts: make one closed skin first so cutting down keeps the shape
        r = o.modifiers.new("vox", 'REMESH'); r.mode = 'VOXEL'; r.voxel_size = 0.022
        bpy.ops.object.modifier_apply(modifier="vox")
    if len(o.data.polygons) > budget:
        d = o.modifiers.new("dec", 'DECIMATE'); d.ratio = budget / len(o.data.polygons)
        bpy.ops.object.modifier_apply(modifier="dec")
    bm = bmesh.new(); bm.from_mesh(o.data); bmesh.ops.triangulate(bm, faces=bm.faces[:])
    bmesh.ops.delete(bm, geom=[v for v in bm.verts if not v.link_faces], context='VERTS'); bm.to_mesh(o.data); bm.free()
    bpy.ops.object.shade_smooth_by_angle(angle=math.radians(40))   # smooth curves, crisp edges (no blocky facets)
    me = o.data
    lo = Vector([min(v.co[i] for v in me.vertices) for i in range(3)])
    hi = Vector([max(v.co[i] for v in me.vertices) for i in range(3)])
    ca = me.color_attributes.new("Col", 'BYTE_COLOR', 'CORNER')
    verts = []
    for p in me.polygons:
        col, emit = rule(p.center, p.normal, (lo, hi))
        for li, vi in zip(p.loop_indices, p.vertices):
            nrm = to_app(me.corner_normals[li].vector)
            ca.data[li].color = (col[0] / 255, col[1] / 255, col[2] / 255, 1)
            verts.append(struct.pack("<3f3b3BBB", *to_app(me.vertices[vi].co),
                                     *(max(-127, min(127, round(q * 127))) for q in nrm), *col, emit, 0))
    mat = bpy.data.materials.new(key + "_mat"); mat.use_nodes = True
    vc = mat.node_tree.nodes.new("ShaderNodeVertexColor"); vc.layer_name = "Col"
    mat.node_tree.links.new(vc.outputs["Color"], mat.node_tree.nodes["Principled BSDF"].inputs["Base Color"])
    me.materials.append(mat)
    size = hi - lo
    info = json.dumps({"ship": key, "len": round(size.y, 3), "width": round(size.x, 3), "height": round(size.z, 3)}).encode()
    path = os.path.join(OUT, f"ship_{key}.fpvsim.bin")
    with open(path, "wb") as f:
        f.write(b"FPVC" + struct.pack("<IIII", 2, len(verts), 0, len(info))); f.write(b"".join(verts)); f.write(info)
    bpy.ops.export_scene.gltf(filepath=os.path.join(OUT, f"ship_{key}.glb"), export_format='GLB', export_apply=True)
    bpy.ops.wm.save_as_mainfile(filepath=os.path.join(OUT, f"ship_{key}.blend"))
    print("SHIP", key, len(me.polygons), "tris", "L %.2f W %.2f H %.2f m" % (size.y, size.x, size.z), os.path.getsize(path), "bytes")
