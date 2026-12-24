"""
Death Star practice stage for Gabriel FPV Sim, from Mark's STL (deathstar_1_5_10_5.stl, full sphere).
Run:  python3 make_deathstar.py <deathstar.stl> <out_dir>
Makes:
  deathstar.fpvsim.bin  app mesh (FPVC v2, app axes x east, y up, z south), 1,000 m across, centred on (0,0,0),
                        with a square hole on +X (east, equator) for the reactor tunnel built in Scenarios.kt
  deathstar_r.bin       surface radius map for the physics: "FPVR", u16 cols, u16 rows, f32 step (deg),
                        then rows x cols u16 radius in decimetres; row j = latitude -90 + j*step,
                        col i = longitude i*step, longitude = atan2(z, x) in app axes
  deathstar_band.bin    fine radius map of the trench band for the physics: "FPVB", u16 cols, u16 rows, f32 step,
                        f32 first latitude (deg), then rows x cols u16 radius in decimetres (0.1 deg = 0.8 m cells)
  deathstar.glb / .blend, previews
The trench round the equator is built here (our own design): 40 m wide, floor at r 455 (about 45 m deep),
block walls stacked from the floor like a film trench, towers on the rims, lit windows; the tunnel mouth is a
hole in the trench floor on +X.
"""
import bpy, bmesh, sys, os, math, struct, random, json
from mathutils import Vector
from mathutils.bvhtree import BVHTree

args = sys.argv[sys.argv.index("--") + 1:]
SRC, OUT = args[0], args[1]
os.makedirs(OUT, exist_ok=True)
DIAM = 1000.0
TARGET_TRIS = 30000
BAND = 35.0                     # |y| < BAND (about +-4 deg) is the trench band, rebuilt here
FLOOR, HALF_W = 455.0, 20.0     # trench floor radius and half width
HOLE_Y, HOLE_DEG = 13.5, 2.0    # tunnel mouth in the floor: |y| < 13.5, |longitude| < 2 deg (+-15.9 m); tunnel inside is 24 x 30 m
FINE, FINE_LAT = 0.1, 4.2       # fine radius map of the band: step and latitude range (deg)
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

# ---- cut down for phones, then cut out the band
d = ds.modifiers.new("dec", 'DECIMATE'); d.ratio = TARGET_TRIS / len(ds.data.polygons)
bpy.ops.object.modifier_apply(modifier="dec")
bm = bmesh.new(); bm.from_mesh(ds.data)
for sgn in (1, -1):
    bmesh.ops.bisect_plane(bm, geom=bm.verts[:] + bm.edges[:] + bm.faces[:], plane_co=(0, 0, sgn * BAND), plane_no=(0, 0, 1))
bmesh.ops.delete(bm, geom=[f for f in bm.faces if abs(f.calc_center_median().z) < BAND], context='FACES')
bmesh.ops.triangulate(bm, faces=bm.faces[:])
L_RGB = bm.faces.layers.int.new("rgb"); L_EMIT = bm.faces.layers.int.new("emit"); L_BAND = bm.faces.layers.int.new("band")
for f in bm.faces: f[L_RGB] = -1

def rmap_at(lat, lon):  # coarse map, bilinear, degrees
    fj = (lat + 90) / STEP; fi = (lon % 360) / STEP
    j = int(math.floor(fj)); i = int(math.floor(fi)); tj = fj - j; ti = fi - i
    def a(ii, jj): return rmap[max(0, min(rows - 1, jj)) * cols + ii % cols] / 10.0
    return (a(i, j) * (1 - ti) + a(i + 1, j) * ti) * (1 - tj) + (a(i, j + 1) * (1 - ti) + a(i + 1, j + 1) * ti) * tj
def P(th, y, r):        # app point at longitude th (deg), height y, distance r from the centre -> Blender vector
    rho = math.sqrt(max(r * r - y * y, 0.0)); t = math.radians(th)
    return Vector((rho * math.cos(t), -rho * math.sin(t), y))
def rim_r(th):          # station radius where its surface meets the band edge |y| = BAND
    la = math.degrees(math.asin(BAND / 500))
    for _ in range(3): la = math.degrees(math.asin(BAND / rmap_at(la, th)))
    return rmap_at(la, th)
def hexc(h): return ((h >> 16) & 255, (h >> 8) & 255, h & 255)
def face(vs, rgb, emit=0, flip=False):
    vv = [bm.verts.new(v) for v in (reversed(vs) if flip else vs)]
    f = bm.faces.new(vv); f[L_RGB] = (rgb[0] << 16) | (rgb[1] << 8) | rgb[2]; f[L_EMIT] = emit; f[L_BAND] = 1
    return f
def box(t0, t1, y0, y1, r0, r1, rgb, skip=()):   # curved box: longitude t0..t1, y0..y1, radius r0..r1; skip faces by name
    c = {(a, b, e): P(t, y, r) for a, t in ((0, t0), (1, t1)) for b, y in ((0, y0), (1, y1)) for e, r in ((0, r0), (1, r1))}
    q = {"top": [(0, 0, 1), (1, 0, 1), (1, 1, 1), (0, 1, 1)], "bot": [(0, 0, 0), (0, 1, 0), (1, 1, 0), (1, 0, 0)],
         "y0": [(0, 0, 0), (1, 0, 0), (1, 0, 1), (0, 0, 1)], "y1": [(0, 1, 0), (0, 1, 1), (1, 1, 1), (1, 1, 0)],
         "t0": [(0, 0, 0), (0, 0, 1), (0, 1, 1), (0, 1, 0)], "t1": [(1, 0, 0), (1, 1, 0), (1, 1, 1), (1, 0, 1)]}
    for n, ks in q.items():
        if n not in skip: face([c[k] for k in ks], rgb)
rnd = random.Random(1977)
SEG = 1.0
nseg = int(360 / SEG)
WALL, FLOORC, RIM, STRIP = hexc(0x6C6F74), hexc(0x4C4F54), hexc(0x8E9196), hexc(0x7A7D82)
rims = [rim_r(i * SEG) for i in range(nseg + 1)]
for i in range(nseg):
    t0, t1 = i * SEG, (i + 1) * SEG; ra, rb = rims[i], rims[i + 1]
    tm = (t0 + t1) / 2; tmw = ((tm + 180) % 360) - 180
    in_hole = abs(tmw) < HOLE_DEG
    # floor: three strips across, the middle one left open over the tunnel mouth
    for y0, y1 in ((-HALF_W, -HOLE_Y), (-HOLE_Y, HOLE_Y), (HOLE_Y, HALF_W)):
        if in_hole and y0 == -HOLE_Y: continue
        face([P(t0, y0, FLOOR), P(t0, y1, FLOOR), P(t1, y1, FLOOR), P(t1, y0, FLOOR)], FLOORC)
    if abs(tmw) > 2.6:
        for ys in (-9.0, 9.0):
            face([P(t0, ys - 0.3, FLOOR + 0.02), P(t0, ys + 0.3, FLOOR + 0.02), P(t1, ys + 0.3, FLOOR + 0.02), P(t1, ys - 0.3, FLOOR + 0.02)], STRIP)
    for s in (-1, 1):
        y = s * HALF_W
        # wall (faces the trench), rim (station surface out to the band edge), skirt under the edge
        face([P(t0, y, FLOOR), P(t1, y, FLOOR), P(t1, y, rb), P(t0, y, ra)], WALL, flip=(s < 0))
        face([P(t0, y, ra), P(t1, y, rb), P(t1, s * BAND, rb), P(t0, s * BAND, ra)], RIM, flip=(s < 0))
        face([P(t0, s * BAND, ra), P(t1, s * BAND, rb), P(t1, s * BAND, rb - 6), P(t0, s * BAND, ra - 6)], RIM, flip=(s < 0))
# block walls: stacked from the floor, sticking out 0.8-5 m, 5-16 m long, some with a shorter wider block in front
blocks = 0; wins = 0
for s in (-1, 1):
    t = 0.0
    while t < 360.0:
        L = rnd.uniform(5, 16); dt = math.degrees(L / 470.0); t1 = min(t + dt, 360.0)
        rr = min(rims[int(t) % nseg], rims[int(t1) % nseg])
        if rnd.random() < 0.82:
            p = rnd.uniform(0.8, 5.0); h = rnd.uniform(10, rr - FLOOR - 1.5)
            sh = rnd.randint(0x76, 0xB8); col = (sh, sh + 2 if sh < 253 else sh, min(255, sh + 5))
            y0, y1 = (s * HALF_W, s * (HALF_W - p)) if s < 0 else (s * (HALF_W - p), s * HALF_W)
            box(t, t1, min(y0, y1), max(y0, y1), FLOOR, FLOOR + h, col, skip=("bot", "y0" if s < 0 else "y1"))
            blocks += 1
            yin = s * (HALF_W - p) - s * 0.06
            for _ in range(rnd.randint(0, 3)):      # lit windows on the block's face
                wt = rnd.uniform(t, t1 - (t1 - t) * 0.15); wr = rnd.uniform(FLOOR + 2, FLOOR + h - 1.5)
                wd = math.degrees(0.9 / 470.0)
                face([P(wt, yin, wr), P(wt + wd, yin, wr), P(wt + wd, yin, wr + 0.5), P(wt, yin, wr + 0.5)],
                     hexc(rnd.choice([0xFFE2A8, 0xBFEFFF, 0xFFF4DA])), emit=1, flip=(s > 0)); wins += 1
            if rnd.random() < 0.35:
                p2 = p + rnd.uniform(1.0, 3.0); h2 = rnd.uniform(3, h * 0.55); sh2 = max(0x60, sh - 18)
                ya, yb = (s * HALF_W, s * (HALF_W - p2))
                box(t + dt * 0.15, t1 - dt * 0.15, min(ya, yb), max(ya, yb), FLOOR, FLOOR + h2, (sh2, sh2, sh2 + 4),
                    skip=("bot", "y0" if s < 0 else "y1")); blocks += 1
        t = t1
# towers on the rims and low blocks along the floor edges (centre lane left clear)
t = 0.0
while t < 360.0:
    L = rnd.uniform(6, 14); dt = math.degrees(L / 497.0); t1 = min(t + dt, 360.0)
    for s in (-1, 1):
        if rnd.random() < 0.3:
            w = rnd.uniform(3, 8); y0 = s * rnd.uniform(HALF_W + 1.5, BAND - w - 1.0); r0 = min(rims[int(t) % nseg], rims[int(t1) % nseg]) - 0.5
            sh = rnd.randint(0x80, 0xB0); box(t, t1, min(y0, y0 + s * w), max(y0, y0 + s * w), r0, r0 + rnd.uniform(3, 10), (sh, sh, sh + 4), skip=("bot",)); blocks += 1
        tw = ((t + 180) % 360) - 180
        if rnd.random() < 0.18 and abs(tw) > 3.0:
            y0 = s * rnd.uniform(12.5, 14.0); box(t, t1, min(y0, y0 + s * 2.5), max(y0, y0 + s * 2.5), FLOOR, FLOOR + rnd.uniform(0.8, 2.2), hexc(0x5E6166), skip=("bot",)); blocks += 1
    t = t1
bmesh.ops.triangulate(bm, faces=[f for f in bm.faces if len(f.verts) > 3])
bm.normal_update()
print("TRENCH", blocks, "blocks", wins, "windows")
bm.to_mesh(ds.data); bm.free()
print("DEATH STAR", len(ds.data.polygons), "triangles")

# ---- fine radius map of the band from the finished mesh (what you see is what you hit)
bm = bmesh.new(); bm.from_mesh(ds.data); bvh2 = BVHTree.FromBMesh(bm); bm.free()
fcols = int(round(360 / FINE)); frows = int(round(2 * FINE_LAT / FINE)) + 1
fmap = []
for j in range(frows):
    lat = math.radians(-FINE_LAT + j * FINE)
    for i in range(fcols):
        lon = math.radians(i * FINE)
        dv = Vector((math.cos(lat) * math.cos(lon), -math.cos(lat) * math.sin(lon), math.sin(lat)))
        hit = bvh2.ray_cast(dv * 620.0, -dv)
        r = 620.0 - hit[3] if hit[0] is not None else FLOOR
        if r < 400.0: r = FLOOR          # down the tunnel mouth: no floor there (the tunnel's own walls take over)
        fmap.append(max(0, min(65535, round(r * 10))))
with open(os.path.join(OUT, "deathstar_band.bin"), "wb") as f:
    f.write(b"FPVB" + struct.pack("<HHff", fcols, frows, FINE, -FINE_LAT))
    f.write(struct.pack("<%dH" % len(fmap), *fmap))
print("BAND MAP", fcols, "x", frows)

# ---- colours: station panels by depth with a few lit windows; band faces carry their own colour
LIGHT, DARK, WIN = (0xA6, 0xA9, 0xAE), (0x50, 0x53, 0x58), (0xFF, 0xE2, 0xA8)
random.seed(7)
me = ds.data
bm = bmesh.new(); bm.from_mesh(me)
L_RGB = bm.faces.layers.int["rgb"]; L_EMIT = bm.faces.layers.int["emit"]; L_BAND = bm.faces.layers.int["band"]
face_info = []
for fc in bm.faces:
    if fc[L_BAND] == 1:
        v = fc[L_RGB]; face_info.append((((v >> 16) & 255, (v >> 8) & 255, v & 255), fc[L_EMIT], True)); continue
    c = fc.calc_center_median(); r = c.length
    shade = max(0.0, min(1.0, (r - 488.0) / 12.0))
    lon = math.atan2(-c.y, c.x); lat = math.asin(max(-1, min(1, c.z / max(r, 1e-6))))
    h = (int(math.floor(lon * 14)) * 73856093 ^ int(math.floor(lat * 14)) * 19349663) & 0xFFFF
    n = 0.88 + 0.22 * (h / 65535.0)
    rgb = tuple(min(255, int((DARK[t] + (LIGHT[t] - DARK[t]) * shade) * n)) for t in range(3))
    emit = 0
    if shade < 0.55 and random.random() < 0.006: rgb, emit = WIN, 1
    face_info.append((rgb, emit, False))
bm.free()
col_attr = me.color_attributes.new("Col", 'BYTE_COLOR', 'CORNER')
for p, (rgb, emit, band) in zip(me.polygons, face_info):
    for li in p.loop_indices: col_attr.data[li].color = (rgb[0] / 255, rgb[1] / 255, rgb[2] / 255, 1)
mat = bpy.data.materials.new("DeathStarGrey"); mat.use_nodes = True
vc = mat.node_tree.nodes.new("ShaderNodeVertexColor"); vc.layer_name = "Col"
mat.node_tree.links.new(vc.outputs["Color"], mat.node_tree.nodes["Principled BSDF"].inputs["Base Color"])
me.materials.append(mat)

# ---- app asset (FPVC v2): station shell lit smooth, trench blocks flat (crisp edges)
verts = []
for p, (rgb, emit, band) in zip(me.polygons, face_info):
    for vi in p.vertices:
        nrm = to_app(p.normal if band else me.vertices[vi].normal)
        verts.append(struct.pack("<3f3b3BBB", *to_app(me.vertices[vi].co), *(max(-127, min(127, round(q * 127))) for q in nrm), *rgb, emit, 0))
info = json.dumps({"model": "Death Star from Mark's STL, 1000 m across; trench and tunnel mouth: own design",
                   "radius": DIAM / 2, "rmin": round(rmin, 1), "rmax": round(rmax, 1), "floor": FLOOR, "halfWidth": HALF_W}).encode()
with open(os.path.join(OUT, "deathstar.fpvsim.bin"), "wb") as f:
    f.write(b"FPVC" + struct.pack("<IIII", 2, len(verts), 0, len(info)))
    f.write(b"".join(verts)); f.write(info)
print("APP", len(verts), "vertices", os.path.getsize(os.path.join(OUT, "deathstar.fpvsim.bin")), "bytes")

bpy.ops.export_scene.gltf(filepath=os.path.join(OUT, "deathstar.glb"), export_format='GLB', export_apply=True)
bpy.ops.wm.save_as_mainfile(filepath=os.path.join(OUT, "deathstar.blend"))
