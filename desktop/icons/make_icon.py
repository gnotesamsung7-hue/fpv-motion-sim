"""Gabriel FPV Sim icon: a top view of the DJI Neo (from the app's own Neo scan) in neon, on a hexagon badge with speed streaks,
lettered GABRIEL / FPV / SIM / ver.G (sizes 32 px and below leave the lettering off).
Run: python3 make_icon.py  ->  gabriel.png (1024), icon-{16..256}.png, gabriel.ico"""
import math, cairocffi as cairo, os
from PIL import Image
S = 1024; HERE = os.path.dirname(os.path.abspath(__file__))
surf = cairo.ImageSurface(cairo.FORMAT_ARGB32, S, S); c = cairo.Context(surf)
CY = (0x2D/255, 0xE2/255, 0xFF/255); GR = (0x3D/255, 0xFF/255, 0xB0/255)
def hexpath(r, cx=S/2, cy=S/2, rot=math.pi/6):
    for i in range(6):
        a = rot + i * math.pi / 3; x, y = cx + r * math.cos(a), cy + r * math.sin(a)
        (c.move_to if i == 0 else c.line_to)(x, y)
    c.close_path()
# badge: dark hexagon with a deep navy gradient
hexpath(480); g = cairo.LinearGradient(0, 0, 0, S); g.add_color_stop_rgb(0, 0.05, 0.08, 0.16); g.add_color_stop_rgb(1, 0.01, 0.02, 0.05)
c.set_source(g); c.fill_preserve(); c.set_line_width(26); c.set_source_rgb(*CY); c.stroke()
hexpath(436); c.set_line_width(6); c.set_source_rgba(*CY, 0.35); c.stroke()
# speed streaks, clipped to the badge
c.save(); hexpath(470); c.clip()
for i, (x0, w, a) in enumerate([(120, 10, .55), (200, 6, .35), (300, 14, .7), (700, 12, .6), (800, 7, .4), (880, 10, .5)]):
    lg = cairo.LinearGradient(x0, 1000, x0 + 260, 120); lg.add_color_stop_rgba(0, *GR, 0); lg.add_color_stop_rgba(1, *GR, a)
    c.set_source(lg); c.set_line_width(w); c.move_to(x0, 1000); c.line_to(x0 + 260, 120); c.stroke()
c.restore()
# the DJI Neo seen from straight above, drawn from the app's own Neo 3D scan (assets/neo.json)
import json, base64, numpy as np
from PIL import ImageFilter
def stl(b64):
    b = base64.b64decode(b64); n = int(np.frombuffer(b[80:84], '<u4')[0])
    return np.frombuffer(b[84:84 + n * 50], dtype=np.dtype([('n', '<f4', 3), ('v', '<f4', (3, 3)), ('x', '<u2')]))['v'].copy()
neo = json.load(open(os.path.join(HERE, "..", "..", "app", "src", "main", "assets", "neo.json")))
parts = [(stl(neo["stl"]), False)] + [(stl(p["stl"]), True) for p in neo["props"]]
lo = np.min([t.reshape(-1, 3).min(0) for t, _ in parts], axis=0); hi = np.max([t.reshape(-1, 3).max(0) for t, _ in parts], axis=0)
k = 640 / max(hi[0] - lo[0], hi[1] - lo[1]); mx, my = (lo[0] + hi[0]) / 2, (lo[1] + hi[1]) / 2
def to_px(v): return S / 2 + (v[0] - mx) * k, S / 2 + 10 - (v[1] - my) * k
tris = []
for t, prop in parts:
    nrm = np.cross(t[:, 1] - t[:, 0], t[:, 2] - t[:, 0]); nrm /= np.linalg.norm(nrm, axis=1, keepdims=True) + 1e-9
    for v, nz in zip(t, nrm[:, 2]):
        if nz > 0: tris.append((v[:, 2].mean(), v, nz, prop))
tris.sort(key=lambda e: e[0])
model = cairo.ImageSurface(cairo.FORMAT_ARGB32, S, S); m = cairo.Context(model)
NAVY = np.array([0.05, 0.09, 0.17])
for _, v, nz, prop in tris:
    rim = (1 - nz) ** 1.6                          # edges facing sideways light up neon
    col = NAVY * (0.6 + 0.5 * nz) + np.array(GR if prop else CY) * min(1, rim * 1.3)
    if nz > 0.93 and not prop: col = NAVY * 1.25   # flat top shell stays plain (no markings)
    for i, p in enumerate(v): (m.move_to if i == 0 else m.line_to)(*to_px(p))
    m.close_path(); m.set_source_rgb(*np.clip(col, 0, 1)); m.fill_preserve(); m.set_line_width(1.2); m.stroke()
# spinning props: faint green discs over each rotor
for p in neo["props"]:
    x, y = to_px(p["c"]); m.new_sub_path(); m.arc(x, y, 30 * k, 0, 2 * math.pi)
    m.set_source_rgba(*GR, 0.10); m.fill_preserve(); m.set_line_width(3); m.set_source_rgba(*GR, 0.35); m.stroke()
model.write_to_png("/tmp/_neo_model.png")
surf.write_to_png("/tmp/_neo_badge.png")
base = Image.open("/tmp/_neo_badge.png").convert("RGBA"); mdl = Image.open("/tmp/_neo_model.png").convert("RGBA")
a = mdl.split()[3]; glow = Image.new("RGBA", (S, S), (0x2D, 0xE2, 0xFF, 0))
glow.putalpha(a.filter(ImageFilter.GaussianBlur(22)).point(lambda v: int(v * 0.8)))
base.alpha_composite(glow); base.alpha_composite(mdl)
plain = base.copy()   # no lettering: used for the tiny sizes, where text can't be read
# lettering over the drone (Orbitron, SIL Open Font License: OFL-Orbitron.txt)
from PIL import ImageDraw, ImageFont
def font(w, size): return ImageFont.truetype(os.path.join(HERE, f"Orbitron-{w}.ttf"), size)
LINES = [("GABRIEL", font(900, 118), S / 2, 330), ("FPV", font(900, 290), S / 2, 575),
         ("SIM", font(900, 118), S / 2, 790), ("ver.G", font(700, 54), 750, 722)]
def draw_text(img, fill, stroke, sw):
    d = ImageDraw.Draw(img)
    for t, f, x, y in LINES: d.text((x, y), t, font=f, anchor="mm", fill=fill, stroke_width=sw, stroke_fill=stroke)
shadow = Image.new("RGBA", (S, S), (0, 0, 0, 0)); draw_text(shadow, (2, 6, 14, 160), (2, 6, 14, 160), 14)
base.alpha_composite(shadow.filter(ImageFilter.GaussianBlur(10)))
tglow = Image.new("RGBA", (S, S), (0, 0, 0, 0)); draw_text(tglow, (0x2D, 0xE2, 0xFF, 255), (0x2D, 0xE2, 0xFF, 255), 8)
base.alpha_composite(tglow.filter(ImageFilter.GaussianBlur(14)))
draw_text(base, (255, 255, 255, 255), (0x2D, 0xE2, 0xFF, 255), 5)
base.save(os.path.join(HERE, "gabriel.png"))

sizes = [16, 24, 32, 48, 64, 128, 256]
icons = [(base if s >= 48 else plain).resize((s, s), Image.LANCZOS) for s in sizes]
for s, im in zip(sizes, icons): im.save(os.path.join(HERE, f"icon-{s}.png"))
icons[-1].save(os.path.join(HERE, "gabriel.ico"), sizes=[(s, s) for s in sizes], append_images=icons[:-1])
print("icon written")
