"""Gabriel FPV Sim icon (original design): a neon quad diving out of a hexagon badge, with speed streaks.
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
# the quad: X frame, four rotor rings, body, camera, seen from above and tilted toward you
c.save(); c.translate(S / 2, S / 2 + 20); c.rotate(-0.32)
def glow(fn, col, width):
    for w, a in ((width * 3.2, .12), (width * 1.8, .25), (width, 1)):
        fn(); c.set_line_width(w); c.set_source_rgba(*col, a); c.stroke()
arm = 200
for sx, sy in ((1, 1), (1, -1), (-1, 1), (-1, -1)):
    glow(lambda sx=sx, sy=sy: (c.move_to(0, 0), c.line_to(sx * arm, sy * arm)), CY, 26)
for sx, sy in ((1, 1), (1, -1), (-1, 1), (-1, -1)):
    glow(lambda sx=sx, sy=sy: (c.new_sub_path(), c.arc(sx * arm, sy * arm, 92, 0, 2 * math.pi)), CY, 16)
    c.new_sub_path(); c.arc(sx * arm, sy * arm, 30, 0, 2 * math.pi); c.set_source_rgb(*GR); c.fill()
c.rectangle(-78, -120, 156, 240); c.set_source_rgb(0.04, 0.07, 0.13); c.fill_preserve(); c.set_line_width(14); c.set_source_rgb(*CY); c.stroke()
c.new_sub_path(); c.arc(0, -150, 46, 0, 2 * math.pi); c.set_source_rgb(0.02, 0.03, 0.06); c.fill_preserve(); c.set_line_width(12); c.set_source_rgb(*GR); c.stroke()
c.new_sub_path(); c.arc(-12, -162, 12, 0, 2 * math.pi); c.set_source_rgba(1, 1, 1, .9); c.fill()
c.restore()
surf.write_to_png(os.path.join(HERE, "gabriel.png"))
im = Image.open(os.path.join(HERE, "gabriel.png")).convert("RGBA")
sizes = [16, 24, 32, 48, 64, 128, 256]
for s in sizes: im.resize((s, s), Image.LANCZOS).save(os.path.join(HERE, f"icon-{s}.png"))
im.resize((256, 256), Image.LANCZOS).save(os.path.join(HERE, "gabriel.ico"), sizes=[(s, s) for s in sizes])
print("icon written")
