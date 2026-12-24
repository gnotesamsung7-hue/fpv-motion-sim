"""
Death Star practice stage for Gabriel FPV Sim, from Mark's STL (deathstar_1_5_10_5.stl, full sphere).
Run:  python3 make_deathstar.py <deathstar.stl> <out_dir>
Makes:
  deathstar.fpvsim.bin  app mesh (FPVC v2, app axes x east, y up, z south), 1,000 m across, centred on (0,0,0),
                        with a square hole on +X (east, equator) for the reactor tunnel built in Scenarios.kt
  deathstar_r.bin       surface radius map for the physics: "FPVR", u16 cols, u16 rows, f32 step (deg),
                        then rows x cols u16 radius in decimetres; row j = latitude -90 + j*step,
                        col i = longitude i*step, longitude = atan2(z, x) in app axes
  deathstar.glb / .blend, previews
"""
import bpy, bmesh, sys, os, math, struct, random, json
from mathutils import Vector
from mathutils.bvhtree import BVHTree

args = sys.argv[sys.argv.index("--") + 1:]
SRC, OUT = args[0], args[1]
os.makedirs(OUT, exist_ok=True)
DIAM = 1000.0
TARGET_TRIS = 40000
BAND = 21.8                     # the equator band |y| < BAND (about +-2.5 deg) is rebuilt from the radius map: trench as the physics sees it
BAND_LON = 0.75                 # band columns (deg)
HOLE_Y, HOLE_Z = 13.5, 16.5     # half sizes of the hole; the tunnel inside is 24 m tall, 30 m wide; collar covers the edge
STEP = 0.5                      # radius map resolution in degrees (4.4 m at the equator)

bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.wm.stl_import(filepath=SRC)
ds = bpy.context.selected_objects[0]; ds.name = "DeathStar"
bpy.context.view_layer.objects.active = ds
bpy.ops.object.origin_set(type='ORIGIN_GEOMETRY', center='BOUNDS'); ds.location = (0, 0, 0)
k = DIAM / max(ds.dimensions); ds.scale = (k, k, k)
bpy.ops.object.transform_apply(location=True, rotation=True, scale=True)

def to_app(v):   # Blender (x, y, z) -> app (x, z, -y)
    return (v[0], v[2], -v[1])

# ---- radius map from the full-detail mesh
bm = bmesh.new(); bm.from_mesh(ds.data)
bvh = BVHTree.FromBMesh(bm)
cols, rows = int(round(360 / STEP)), int(round(180 / STEP)) + 1
rmap = []
rmin, rmax = 1e9, 0
for j in range(rows):
    lat = math.radians(-90 + j * STEP)
    for i in range(cols):
        lon = math.radians(i * STEP)
        ax, ay, az = math.cos(lat) * math.cos(lon), math.sin(lat), math.cos(lat) * math.sin(lon)
        d = Vector((ax, -az, ay))                       # app -> Blender
        hit = bvh.ray_cast(d * 620.0, -d)
        r = 620.0 - hit[3] if hit[0] is not None else 500.0
        rmin, rmax = min(rmin, r), max(rmax, r)
        rmap.append(max(0, min(65535, round(r * 10))))
bm.free()
with open(os.path.join(OUT, "deathstar_r.bin"), "wb") as f:
    f.write(b"FPVR" + struct.pack("<HHf", cols, rows, STEP))
    f.write(struct.pack("<%dH" % len(rmap), *rmap))
print("RADIUS MAP", cols, "x", rows, "r min %.1f max %.1f" % (rmin, rmax))

# ---- cut down for phones, then the tunnel hole
d = ds.modifiers.new("dec", 'DECIMATE'); d.ratio = TARGET_TRIS / len(ds.data.polygons)
bpy.ops.object.modifier_apply(modifier="dec")
bm = bmesh.new(); bm.from_mesh(ds.data)
for sgn in (1, -1):     # cut the decimated shell at the band edges, then drop the band
    bmesh.ops.bisect_plane(bm, geom=bm.verts[:] + bm.edges[:] + bm.faces[:], plane_co=(0, 0, sgn * BAND), plane_no=(0, 0, 1))
bmesh.ops.delete(bm, geom=[f for f in bm.faces if abs(f.calc_center_median().z) < BAND], context='FACES')

def rmap_at(lat, lon):  # bilinear, degrees
    fj = (lat + 90) / STEP; fi = (lon % 360) / STEP
    j = int(math.floor(fj)); i = int(math.floor(fi)); tj = fj - j; ti = fi - i
    def a(ii, jj): return rmap[max(0, min(rows - 1, jj)) * cols + ii % cols] / 10.0
    return (a(i, j) * (1 - ti) + a(i + 1, j) * ti) * (1 - tj) + (a(i, j + 1) * (1 - ti) + a(i + 1, j + 1) * ti) * tj
def app_pt(lat, lon, r):
    la, lo = math.radians(lat), math.radians(lon)
    ax, ay, az = r * math.cos(la) * math.cos(lo), r * math.sin(la), r * math.cos(la) * math.sin(lo)
    return Vector((ax, -az, ay))   # app -> Blender
NB = int(round(360 / BAND_LON)); lat_edge = math.degrees(math.asin(BAND / 500))
lats = [-lat_edge] + [x * 0.5 for x in range(-4, 5)] + [lat_edge]
grid = []
for jj, lat in enumerate(lats):
    row = []
    for ii in range(NB):
        lon = ii * BAND_LON
        if jj in (0, len(lats) - 1):          # edge rows sit exactly on the cut planes
            la = lat
            for _ in range(3): la = math.copysign(math.degrees(math.asin(BAND / rmap_at(la, lon))), lat)
            p = app_pt(la, lon, rmap_at(la, lon))
        else:
            p = app_pt(lat, lon, rmap_at(lat, lon))
        row.append(bm.verts.new(p))
    grid.append(row)
added = 0
for jj in range(len(lats) - 1):
    for ii in range(NB):
        a, b, c, d = grid[jj][ii], grid[jj][(ii + 1) % NB], grid[jj + 1][(ii + 1) % NB], grid[jj + 1][ii]
        cen = (a.co + b.co + c.co + d.co) / 4
        x, y, z = to_app(cen)
        if x > 0 and abs(y) < HOLE_Y and abs(z) < HOLE_Z: continue      # tunnel mouth
        bm.faces.new((a, b, c, d)); added += 1
for jj, sgn in ((0, 1), (len(lats) - 1, -1)):   # skirt hides hairline cracks against the decimated shell
    for ii in range(NB):
        a, b = grid[jj][ii], grid[jj][(ii + 1) % NB]
        a2 = bm.verts.new(a.co * (1 - 6 / a.co.length)); b2 = bm.verts.new(b.co * (1 - 6 / b.co.length))
        bm.faces.new((a, b, b2, a2) if sgn > 0 else (b, a, a2, b2))
bmesh.ops.triangulate(bm, faces=bm.faces[:])
bm.normal_update()
kill = []
print("BAND", added, "quads")
bm.to_mesh(ds.data); bm.free()
print("DEATH STAR", len(ds.data.polygons), "triangles, hole removed", len(kill))

# ---- colours: grey panels, recessed parts darker (trench, dish, panel lines), a few lit windows
LIGHT, DARK, WIN = (0xA6, 0xA9, 0xAE), (0x50, 0x53, 0x58), (0xFF, 0xE2, 0xA8)
random.seed(7)
me = ds.data
col_attr = me.color_attributes.new("Col", 'BYTE_COLOR', 'CORNER')
face_rgb, face_emit = [], []
for p in me.polygons:
    c = p.center; r = c.length
    shade = max(0.0, min(1.0, (r - 488.0) / 12.0))
    lon = math.atan2(-c.y, c.x); lat = math.asin(max(-1, min(1, c.z / max(r, 1e-6))))
    h = (int(math.floor(lon * 14)) * 73856093 ^ int(math.floor(lat * 14)) * 19349663) & 0xFFFF
    n = 0.88 + 0.22 * (h / 65535.0)
    rgb = tuple(min(255, int((DARK[t] + (LIGHT[t] - DARK[t]) * shade) * n)) for t in range(3))
    emit = 0
    if shade < 0.55 and random.random() < 0.006: rgb, emit = WIN, 1
    face_rgb.append(rgb); face_emit.append(emit)
    for li in p.loop_indices:
        col_attr.data[li].color = (rgb[0] / 255, rgb[1] / 255, rgb[2] / 255, 1)
mat = bpy.data.materials.new("DeathStarGrey"); mat.use_nodes = True
vc = mat.node_tree.nodes.new("ShaderNodeVertexColor"); vc.layer_name = "Col"
mat.node_tree.links.new(vc.outputs["Color"], mat.node_tree.nodes["Principled BSDF"].inputs["Base Color"])
me.materials.append(mat)

# ---- app asset (FPVC v2)
verts = []
for p, rgb, emit in zip(me.polygons, face_rgb, face_emit):
    for vi in p.vertices:
        pos = to_app(me.vertices[vi].co)
        nrm = to_app(me.vertices[vi].normal)    # smooth light across the cut-down shell
        verts.append(struct.pack("<3f3b3BBB", *pos, *(max(-127, min(127, round(q * 127))) for q in nrm), *rgb, emit, 0))
info = json.dumps({"model": "Death Star from Mark's STL, 1000 m across, tunnel hole on +X",
                   "radius": DIAM / 2, "rmin": round(rmin, 1), "rmax": round(rmax, 1)}).encode()
with open(os.path.join(OUT, "deathstar.fpvsim.bin"), "wb") as f:
    f.write(b"FPVC" + struct.pack("<IIII", 2, len(verts), 0, len(info)))
    f.write(b"".join(verts)); f.write(info)
print("APP", len(verts), "vertices", os.path.getsize(os.path.join(OUT, "deathstar.fpvsim.bin")), "bytes")

bpy.ops.export_scene.gltf(filepath=os.path.join(OUT, "deathstar.glb"), export_format='GLB', export_apply=True)
bpy.ops.wm.save_as_mainfile(filepath=os.path.join(OUT, "deathstar.blend"))
