"""Makes crystalgraphics:ui/fonts/emoji/Twemoji.ttf, a COLR v0 font, from the Twemoji SVGs.

    pip install nanoemoji==0.16.0      (it brings fontTools and ninja; put its Scripts or bin folder on PATH)
    python tools/fonts/twemoji_font.py <twemoji>/assets/svg core/src/main/resources/assets/crystalgraphics/ui/fonts/emoji/Twemoji.ttf

The SVGs are https://github.com/jdecked/twemoji at v17.0.3, the maintained Twemoji that Discord ships (graphics CC BY
4.0, code MIT). twitter/twemoji stopped at 14.0.2. nanoemoji (Apache 2.0) turns each SVG into COLR v0 layers:

- 1,024 units an em; the 36 x 36 drawing fills one em, from 128 below the baseline to 896 above it
- each emoji is one em wide, so two touch, as Discord draws them
- U+FE0F is taken out of every sequence's name: HarfBuzz skips it when it matches a sequence, so text with or
  without it draws the same emoji
- a space a quarter em wide: nanoemoji's is a whole em, and text in Twemoji alone draws its spaces from it
"""
import os
import shutil
import subprocess
import sys
import tempfile

FE0F = "fe0f"
CONFIG = """family = "Twemoji"
output_file = "Twemoji.ttf"
color_format = "glyf_colr_0"
upem = 1024
width = 1024
ascender = 896
descender = -128

[axis.wght]
name = "Weight"
default = 400

[master.regular.position]
wght = 400

[master.regular]
style_name = "Regular"
"""


def narrow_space(built, out):
    """Gives nanoemoji's em-wide space a quarter em, about a text font's: removed instead, a space fell to .notdef, an em wide too."""
    from fontTools.ttLib import TTFont
    font = TTFont(built)
    space = font.getBestCmap()[0x20]
    font["hmtx"][space] = (font["head"].unitsPerEm // 4, 0)
    font.save(out)


def main(svg_dir, out):
    names = {}
    for file in sorted(os.listdir(svg_dir)):
        if not file.endswith(".svg"):
            continue
        points = [p for p in file[:-4].split("-") if p != FE0F]
        # The name with FE0F wins over the one without, when both exist: it's the emoji presentation
        key = "_".join(points)
        if key not in names or FE0F in file:
            names[key] = file
    with tempfile.TemporaryDirectory() as work:
        src = os.path.join(work, "svg")
        os.mkdir(src)
        for key, file in names.items():
            shutil.copyfile(os.path.join(svg_dir, file), os.path.join(src, "emoji_u" + key + ".svg"))
        svgs = sorted("svg/" + f for f in os.listdir(src))
        # Too many paths for one command line on Windows, so they go in nanoemoji's config file
        config = os.path.join(work, "twemoji.toml")
        with open(config, "w", encoding="utf-8", newline="\n") as f:
            f.write(CONFIG + "srcs = [" + ", ".join('"' + s + '"' for s in svgs) + "]\n")
        subprocess.run(["nanoemoji", "twemoji.toml"], cwd=work, check=True)
        narrow_space(os.path.join(work, "build", "Twemoji.ttf"), out)
    print(f"{len(names)} emoji -> {out}")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
