"""Generates the potaReader icon (SVG + Android adaptive-icon vectors) from one set of shapes.

Style follows the sibling swollDerp icon: dark rounded square, flat tan potato with two eyes,
white/grey prop in front, and a clear band clipping the potato around the prop. Here the prop
is an open book the potato is reading.

usage: python3 art/gen_icon.py
Writes art/icon.svg, art/icon-mono.svg and the two launcher vectors in app/src/main/res/drawable.
The launcher background colour is @color/ic_bg (#1C1C1E) in res/values/colors.xml.
"""
import os

ART = os.path.dirname(os.path.abspath(__file__))
DRAWABLE = os.path.join(ART, "..", "app", "src", "main", "res", "drawable")
EYE_DY = 6.0           # eyes sit a little lower than swollDerp's, looking down at the page

BG, POTATO, EYE, PAGE, INK = "#1c1c1e", "#d9b184", "#1d1612", "#f2f2f7", "#8e8e93"
SHIFT_Y = -14          # whole drawing moves up so potato+book are optically centred
BAND = 14              # clear band between the potato and the book's top edge

POTATO_D = ("M256,140.68 C310.08,138.6 347.52,176.04 351.68,228.04 C354.8,263.4 343.36,284.2 349.6,313.32 "
            "C355.84,352.84 318.4,369.48 260.16,369.48 C201.92,369.48 154.08,348.68 156.16,298.76 "
            "C158.24,267.56 176.96,253 174.88,221.8 C170.72,173.96 206.08,142.76 256,140.68 Z")

def eyes_d(dy):
    y = 221 + dy
    return (f"M216.4,{y:g} A11,14.3 0 1 0 238.4,{y:g} A11,14.3 0 1 0 216.4,{y:g} Z "
            f"M273.6,{y:g} A11,14.3 0 1 0 295.6,{y:g} A11,14.3 0 1 0 273.6,{y:g} Z")

# Left page top edge, spine -> outer corner. Right page is the mirror image.
TOP = [(250, 300), (214, 280), (160, 272), (106, 280)]
PAGE_H = 92

def mirror(pts):
    return [(512 - x, y) for x, y in pts]

def sh(pts, dy):
    return [(x, y + dy) for x, y in pts]

def fmt(p):
    return f"{p[0]:.2f},{p[1]:.2f}".replace(".00", "")

def page_d(top):
    bot = sh(top, PAGE_H)
    # top edge spine->outer, straight outer edge, bottom edge outer->spine (bottom curve bows up less)
    b = [bot[3], (bot[2][0], bot[2][1] - 8), (bot[1][0], bot[1][1] - 0), bot[0]]
    return (f"M{fmt(top[0])} C{fmt(top[1])} {fmt(top[2])} {fmt(top[3])} "
            f"L{fmt(b[0])} C{fmt(b[1])} {fmt(b[2])} {fmt(b[3])} Z")

def split(p, t0, t1):
    """Exact sub-curve of cubic p on [t0, t1] (de Casteljau)."""
    def at(p, t):
        a = [((1 - t) * p[i][0] + t * p[i + 1][0], (1 - t) * p[i][1] + t * p[i + 1][1]) for i in range(3)]
        b = [((1 - t) * a[i][0] + t * a[i + 1][0], (1 - t) * a[i][1] + t * a[i + 1][1]) for i in range(2)]
        c = ((1 - t) * b[0][0] + t * b[1][0], (1 - t) * b[0][1] + t * b[1][1])
        return [p[0], a[0], b[0], c], [c, b[1], a[2], p[3]]
    _, right = at(p, t0)
    t = (t1 - t0) / (1 - t0)
    left, _ = at(right, t)
    return left

LINE_W = 10
# (offset below top edge, t-range along the edge); t=0 at spine
# Text is left-to-right: on the left page a short last line hugs the outer edge (high t), on the
# right page it hugs the spine (low t).
LINES_L = [(24, 0.13, 0.86), (46, 0.13, 0.86), (68, 0.44, 0.86)]
LINES_R = [(24, 0.13, 0.86), (46, 0.13, 0.86), (68, 0.13, 0.55)]

def band_d(curve, w):
    """Closed band of thickness w hanging below a gentle cubic, with round ends (fillable/cut-able)."""
    a = curve
    b = sh(curve, w)
    r = w / 2
    # along top a0->a3, round cap down to b3, back along bottom b3->b0, round cap up to a0
    return (f"M{fmt(a[0])} C{fmt(a[1])} {fmt(a[2])} {fmt(a[3])} "
            f"A{r:g},{r:g} 0 0 {0 if a[3][0] < a[0][0] else 1} {fmt(b[3])} "
            f"C{fmt(b[2])} {fmt(b[1])} {fmt(b[0])} "
            f"A{r:g},{r:g} 0 0 {0 if a[3][0] < a[0][0] else 1} {fmt(a[0])} Z")

def lines_d(top, spec):
    out = []
    for off, t0, t1 in spec:
        c = sh(split(top, t0, t1), off - LINE_W / 2)
        out.append(band_d(c, LINE_W))
    return " ".join(out)

L_TOP, R_TOP = TOP, mirror(TOP)
PAGES_D = page_d(L_TOP) + " " + page_d(R_TOP)
LINES_D = lines_d(L_TOP, LINES_L) + " " + lines_d(R_TOP, LINES_R)

# Hard cover peeking out around the pages (sides and bottom). Its top is hidden behind the pages.
COVER_D = ("M96,290 L96,384 C156,374 210,384 256,404 C302,384 356,374 416,384 L416,290 "
           "C356,282 302,290 256,312 C210,290 156,282 96,290 Z")

# Potato is kept only above the book's top edge, lifted by BAND.
c = sh(TOP, -BAND)
cr = sh(R_TOP, -BAND)
CLIP_D = (f"M0,0 H512 V{c[3][1]:g} H{cr[3][0]:g} C{fmt(cr[2])} {fmt(cr[1])} {fmt(cr[0])} "
          f"H{c[0][0]:g} C{fmt(c[1])} {fmt(c[2])} {fmt(c[3])} H0 Z")

EYES_D = eyes_d(EYE_DY)

svg = f"""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 512 512">
  <rect width="512" height="512" rx="112" fill="{BG}"/>
  <!-- A potato reading an open book. The potato is clipped to leave a clear band above the book. -->
  <clipPath id="k"><path d="{CLIP_D}"/></clipPath>
  <g transform="translate(0 {SHIFT_Y})">
    <g clip-path="url(#k)">
      <path fill="{POTATO}" d="{POTATO_D}"/>
      <path fill="{EYE}" d="{EYES_D}"/>
    </g>
    <path fill="{INK}" d="{COVER_D}"/>
    <path fill="{PAGE}" d="{PAGES_D}"/>
    <path fill="{INK}" d="{LINES_D}"/>
  </g>
</svg>
"""
open(os.path.join(ART, "icon.svg"), "w").write(svg)

# Monochrome preview SVG (what Android themed icons do: everything one colour, holes stay holes).
mono_svg = f"""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 512 512">
  <clipPath id="k"><path d="{CLIP_D}"/></clipPath>
  <g transform="translate(0 {SHIFT_Y})">
    <path clip-path="url(#k)" fill="#fff" fill-rule="evenodd" d="{POTATO_D} {EYES_D}"/>
    <path fill="#fff" fill-rule="evenodd" d="{PAGES_D} {LINES_D}"/>
  </g>
</svg>
"""
open(os.path.join(ART, "icon-mono.svg"), "w").write(mono_svg)

# Android vectors: the 512 artwork scaled into the 108dp layer, same transform as swollDerp.
S = 0.16
T = (108 - 512 * S) / 2

def vector(body, comment):
    return f"""<?xml version="1.0" encoding="utf-8"?>
<!-- {comment} -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">
  <group android:translateX="{T:g}" android:translateY="{T:g}" android:scaleX="{S:g}" android:scaleY="{S:g}">
    <group android:translateY="{SHIFT_Y}">
{body}
    </group>
  </group>
</vector>
"""

fg = f"""      <group>
        <!-- Keeps the potato above the book's top edge, leaving a clear band. -->
        <clip-path android:pathData="{CLIP_D}" />
        <path android:fillColor="{POTATO.upper()}" android:pathData="{POTATO_D}" />
        <path android:fillColor="{EYE.upper()}" android:pathData="{EYES_D}" />
      </group>
      <path android:fillColor="{INK.upper()}" android:pathData="{COVER_D}" />
      <path android:fillColor="{PAGE.upper()}" android:pathData="{PAGES_D}" />
      <path android:fillColor="{INK.upper()}" android:pathData="{LINES_D}" />"""

mono = f"""      <group>
        <clip-path android:pathData="{CLIP_D}" />
        <path android:fillColor="#FFFFFFFF" android:fillType="evenOdd" android:pathData="{POTATO_D} {EYES_D}" />
      </group>
      <path android:fillColor="#FFFFFFFF" android:fillType="evenOdd" android:pathData="{PAGES_D} {LINES_D}" />"""

open(os.path.join(DRAWABLE, "ic_launcher_foreground.xml"), "w").write(
    vector(fg, "Generated from art/icon.svg: a potato reading an open book, inside the adaptive icon's safe zone."))
open(os.path.join(DRAWABLE, "ic_launcher_monochrome.xml"), "w").write(
    vector(mono, "Generated from art/icon.svg: one colour for themed icons; eyes and text lines are cut out."))
print("wrote art/icon.svg, art/icon-mono.svg and res/drawable/ic_launcher_{foreground,monochrome}.xml")
