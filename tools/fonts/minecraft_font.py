"""Makes crystalgraphics:ui/fonts/Minecraft.otf from Idrees Hassan's Minecraft-Font, with Minecraft's own spacing.

    pip install fonttools==4.62.0
    python tools/fonts/minecraft_font.py <the original Minecraft.otf> core/src/main/resources/assets/crystalgraphics/ui/fonts/Minecraft.otf

The original is https://github.com/IdreesInc/Minecraft-Font (SIL OFL 1.1). Its outlines are the game's, but each
character is half a game pixel too wide and starts half a pixel too far right. No outline's shape changes:

- 1,000 units an em, 100 to a game pixel, so font-size: 10px is one pixel to a game pixel
- every drawn character moves half a pixel left and loses half a pixel of width; a space keeps its 4 pixels,
  and a no-break space gets the same
- line metrics for 8 pixels above the baseline, 2 below and a gap of 2; an underline and strikeout with a thickness

The same original and fontTools version always write the same bytes.
"""
import hashlib
import sys

from fontTools.pens.boundsPen import BoundsPen
from fontTools.pens.t2CharStringPen import T2CharStringPen
from fontTools.pens.transformPen import TransformPen
from fontTools.ttLib import TTFont

# The SHA-256 of each original this was written for: Minecraft.otf and Minecraft-Bold.otf
ORIGINALS = {"ebc7a7be9f69479f02875af1fe79a2b93cc868b83be4f6369ecceb45fabe5ee6",
             "2a7216d047fd2991aa8a2fcbc002e0782a903d68de3cc248092ffa88aa941b4f"}
EM = 1000
PIXEL = EM // 10


def main(original, output):
    with open(original, "rb") as file:
        digest = hashlib.sha256(file.read()).hexdigest()
    if digest not in ORIGINALS:
        sys.exit("not the original this was written for: its SHA-256 is " + digest)

    font = TTFont(original, recalcTimestamp=False)
    scale = EM // 20  # the original has 2 units to a game pixel
    half = PIXEL // 2
    glyphs = font.getGlyphSet()
    widths = font["hmtx"]
    cmap = font.getBestCmap()
    top = font["CFF "].cff.topDictIndex[0]
    private = top.Private

    space = widths[cmap[0x20]][0] * scale
    drawn = {}
    for name in font.getGlyphOrder():
        bounds = BoundsPen(glyphs)
        glyphs[name].draw(bounds)
        width = widths[name][0] * scale
        shift = 0
        if bounds.bounds is not None:
            shift = -half
            width -= half
        elif name == cmap.get(0xA0):
            width = space
        left = 0 if bounds.bounds is None else round(bounds.bounds[0]) * scale + shift
        pen = T2CharStringPen(None, glyphs)
        glyphs[name].draw(TransformPen(pen, (scale, 0, 0, scale, shift, 0)))
        drawn[name] = (pen, width, left)

    # A charstring's width is relative to nominalWidthX, and is left out when it is defaultWidthX.
    private.defaultWidthX = 6 * PIXEL
    private.nominalWidthX = 0
    for name, (pen, width, left) in drawn.items():
        charstring = pen.getCharString(private, top.GlobalSubrs)
        if width != private.defaultWidthX:
            charstring.program.insert(0, width)
        top.CharStrings[name] = charstring
        widths[name] = (width, left)

    # Hints are in the old units.
    for hint in ("BlueValues", "OtherBlues", "FamilyBlues", "FamilyOtherBlues", "StdHW", "StdVW", "StemSnapH", "StemSnapV"):
        if hint in private.rawDict:
            del private.rawDict[hint]
        if hasattr(private, hint):
            delattr(private, hint)
    top.FontMatrix = [0.001, 0, 0, 0.001, 0, 0]
    top.UnderlinePosition = -100
    top.UnderlineThickness = 50
    top.recalcFontBBox()

    font["head"].unitsPerEm = EM
    hhea = font["hhea"]
    hhea.ascent, hhea.descent, hhea.lineGap = 10 * PIXEL, -2 * PIXEL, 0
    os2 = font["OS/2"]
    for field in ("ySubscriptXSize", "ySubscriptYSize", "ySubscriptXOffset", "ySubscriptYOffset", "ySuperscriptXSize",
                  "ySuperscriptYSize", "ySuperscriptXOffset", "ySuperscriptYOffset"):
        setattr(os2, field, round(getattr(os2, field) * EM / 18))
    os2.sxHeight, os2.sCapHeight = 5 * PIXEL, 7 * PIXEL
    os2.sTypoAscender, os2.sTypoDescender, os2.sTypoLineGap = 8 * PIXEL, -2 * PIXEL, 2 * PIXEL
    os2.usWinAscent, os2.usWinDescent = 10 * PIXEL, 2 * PIXEL
    os2.fsSelection |= 1 << 7  # USE_TYPO_METRICS
    os2.yStrikeoutSize, os2.yStrikeoutPosition = 50, 300
    os2.recalcAvgCharWidth(font)
    font["post"].underlinePosition, font["post"].underlineThickness = -75, 50

    for record in font["name"].names:
        if record.nameID == 5:
            record.string = record.toUnicode() + "; modified by CrystalGraphics: Minecraft's spacing"
    del font["FFTM"]  # FontForge's own timestamps
    font.save(output)
    with open(output, "rb") as file:
        print(output, hashlib.sha256(file.read()).hexdigest())


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2])
