"""Makes crystalgraphics:ui/fonts/emoji/shortcodes.tsv: every emoji name Discord accepts, from Discord's web client.

    pip install fonttools uharfbuzz
    python -X utf8 tools/fonts/discord_shortcodes.py core/src/main/resources/assets/crystalgraphics/ui/fonts/emoji/shortcodes.tsv

Discord's client carries its emoji in a script named vnd-emoji.<hash>.js, the hash changing with each release: this
finds it from https://discord.com/app, or reads one given as a second argument. Each emoji there is a JSON object
({"names":["thumbsup","+1"],"surrogates":"...","hasDiversityParent":true,...}).

One line per emoji, in Discord's order (its picker's categories), tab-separated:

    <emoji>  <names, space-separated, the first Discord's own>  <1 for a skin-tone variant, else 0>

The emoji Twemoji.ttf beside it cannot draw as one colour glyph are refused, naming them: Discord's names and our
Twemoji must be of one Emoji version.
"""
import json
import os
import re
import sys
import urllib.request

AGENT = {"User-Agent": "Mozilla/5.0"}


def fetch(url):
    with urllib.request.urlopen(urllib.request.Request(url, headers=AGENT)) as response:
        return response.read().decode("utf-8")


def bundle():
    page = fetch("https://discord.com/app")
    for asset in sorted(set(re.findall(r"/assets/[A-Za-z0-9._-]+[.]js", page))):
        if "vnd-emoji" in asset:
            return fetch("https://discord.com" + asset)
    raise SystemExit("no vnd-emoji script on https://discord.com/app")


def entries(script):
    backslash = chr(92)
    script = script.replace(backslash + "x", backslash + "u00")   # JavaScript's \xHH (pi\xf1ata), JSON's \u00HH
    decoder = json.JSONDecoder()
    out = []
    at = script.find('{"names":')
    while at >= 0:
        entry, end = decoder.raw_decode(script, at)
        # a tone of one person, or of each of two (couple_with_heart_person_person_tone1_tone2): resolvable, not listed
        tone = bool(entry.get("hasDiversityParent") or entry.get("hasMultiDiversityParent"))
        out.append((entry["surrogates"], entry["names"], tone))
        at = script.find('{"names":', end)
    return out


def categories(script, found):
    """Each listed emoji's picker category: emojisByCategory's ranges index the listed emoji, in picker order."""
    at = script.find('"emojisByCategory":')
    ranges, _ = json.JSONDecoder().raw_decode(script, at + len('"emojisByCategory":'))
    listed = sum(1 for _, _, tone in found if not tone)
    by_index = [None] * listed
    for name, (start, end) in ranges.items():
        for i in range(start, end):
            by_index[i] = name
    if None in by_index:
        raise SystemExit(f"emojisByCategory leaves emoji {by_index.index(None)} of {listed} without a category")
    return by_index


def undrawn(found, font_path):
    import uharfbuzz as hb
    from fontTools.ttLib import TTFont
    font = TTFont(font_path)
    colr, order = font["COLR"].ColorLayers, font.getGlyphOrder()
    shaper = hb.Font(hb.Face(open(font_path, "rb").read()))
    bad = []
    for emoji, names, _ in found:
        buffer = hb.Buffer()
        buffer.add_str(emoji)
        buffer.guess_segment_properties()
        hb.shape(shaper, buffer)
        drawn = [order[i.codepoint] for i, p in zip(buffer.glyph_infos, buffer.glyph_positions) if p.x_advance > 0]
        if len(drawn) != 1 or drawn[0] not in colr:
            bad.append(names[0])
    return bad


def main(out, script_path=None):
    script = open(script_path, encoding="utf-8").read() if script_path else bundle()
    found = entries(script)
    bad = undrawn(found, os.path.join(os.path.dirname(out), "Twemoji.ttf"))
    if bad:
        raise SystemExit(f"{len(bad)} emoji Twemoji.ttf cannot draw as one glyph: {bad[:20]}")
    category = iter(categories(script, found))
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        for emoji, names, tone in found:
            # a tone variant has no category: the picker lists each emoji once, as Discord's does
            f.write(emoji + "\t" + " ".join(names) + "\t" + ("1\t" if tone else "0\t" + next(category)) + "\n")
    print(f"{len(found)} emoji, {sum(len(n) for _, n, _ in found)} names -> {out}")


if __name__ == "__main__":
    main(*sys.argv[1:3])
