#!/usr/bin/env python3
"""Turn a Discord server's custom emoji into a CrystalGraphics emoji pack (a zip). Python 3.8+, nothing to install.

    python discord_pack.py server 123456789012345678          # a bot in that server lists them (README.md)
    python discord_pack.py list emojis.txt --name "My Server"   # from a pasted <:name:id> list

The bot's token is read from DISCORD_BOT_TOKEN, else asked for without echoing; it goes to discord.com only.
"""
import argparse
import collections
import concurrent.futures
import getpass
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request
import zipfile

API = "https://discord.com/api/v10"
CDN = "https://cdn.discordapp.com"
AGENT = "DiscordBot (crystal-emoji-pack, 1.0)"

# The engine's limits (CgEmojiPack, CgImageCaps.emoji()): an emoji's, as kept, and the largest file read, which a GIF
# may be before the engine converts it to a smaller WebP
EMOJI_BYTES = 256 * 1024
MAX_PICTURE_BYTES = 2 * 1024 * 1024
MAX_EMOJI = 2000
MAX_PACK_BYTES = 64 * 1024 * 1024

TOKEN = re.compile(r"<(a?):([A-Za-z0-9_]{1,32}):(\d{5,25})>")
# The server's icon, where the browser script put its address in the list
ICON_URL = re.compile(r"https://cdn\.discordapp\.com/icons/\d+/\w+\.png(?:\?size=\d+)?")
MAGIC = {"png": (b"\x89PNG\r\n\x1a\n",), "gif": (b"GIF87a", b"GIF89a")}

Emoji = collections.namedtuple("Emoji", "name id animated")


def fetch(url, token=None, limit=8 * 1024 * 1024):
    """The bytes at url; retries a rate limit or a server error."""
    headers = {"User-Agent": AGENT}
    if token:
        headers["Authorization"] = "Bot " + token
    for attempt in range(5):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=30) as response:
                return response.read(limit)
        except urllib.error.HTTPError as e:
            if e.code != 429 and e.code < 500 or attempt == 4:
                raise
            time.sleep(float(e.headers.get("Retry-After") or 2 * (attempt + 1)))
        except urllib.error.URLError:
            if attempt == 4:
                raise
            time.sleep(2 * (attempt + 1))


def from_list(path):
    """(the server icon's address or None, the emoji)."""
    with open(path, encoding="utf-8-sig") as f:
        text = f.read()
    found, icon = TOKEN.findall(text), ICON_URL.search(text)
    unique = {}
    for animated, name, emoji_id in found:
        unique.setdefault(emoji_id, Emoji(name, emoji_id, bool(animated)))
    return icon and icon.group(0), list(unique.values())


def from_server(guild, token):
    """(server name, icon bytes or None, its emoji sorted by name, as Discord's picker lists them)."""
    try:
        info = json.loads(fetch(f"{API}/guilds/{guild}", token))
        listed = json.loads(fetch(f"{API}/guilds/{guild}/emojis", token))
    except urllib.error.HTTPError as e:
        reasons = {401: "the bot token is wrong", 403: "the bot is not in that server",
                   404: "no such server, or the bot is not in it"}
        sys.exit(f"Discord refused ({e.code}): {reasons.get(e.code, e.reason)}")
    icon = fetch(f"{CDN}/icons/{guild}/{info['icon']}.png?size=256") if info.get("icon") else None
    emoji = [Emoji(e["name"], e["id"], bool(e.get("animated"))) for e in listed]
    return info["name"], icon, sorted(emoji, key=lambda e: e.name)


def shortcodes(emoji):
    """(shortcode, emoji): 2 to 32 letters, digits and _, no two alike whatever their capitals."""
    taken, rows = set(), []
    for e in emoji:
        base = re.sub(r"[^A-Za-z0-9_]", "_", e.name)[:32]
        base = base if len(base) >= 2 else base + "_x"
        name, n = base, 2
        while name.lower() in taken:
            name, n = base[:32 - len(str(n))] + str(n), n + 1
        if name != e.name:
            print(f"renamed {e.name} -> {name}")
        taken.add(name.lower())
        rows.append((name, e))
    return rows


def namespace_for(name):
    """CgEmojiPack.namespaceFor, with runs of punctuation folded: "Pakacord!" -> "pakacord"."""
    return re.sub(r"[^a-z0-9.-]+", "_", name.lower()).strip("_.")[:64]


def picture(e):
    """(bytes, extension) or (None, why not)."""
    ext = "gif" if e.animated else "png"
    try:
        data = fetch(f"{CDN}/emojis/{e.id}.{ext}?size=128")
    except (urllib.error.URLError, OSError) as error:
        return None, str(error)
    if not data.startswith(MAGIC[ext]):
        return None, "not a " + ext
    limit = MAX_PICTURE_BYTES if e.animated else EMOJI_BYTES
    if len(data) > limit:
        return None, f"{len(data) // 1024} KB, over the {limit // 1024} KB limit"
    return data, ext


def quoted(text):
    """A YAML scalar for text; JSON's strings are YAML's."""
    return json.dumps(text, ensure_ascii=False)


def build(emoji, name, namespace, icon, out):
    if len(emoji) > MAX_EMOJI:
        print(f"only the first {MAX_EMOJI} of {len(emoji)}: a pack holds no more")
        emoji = emoji[:MAX_EMOJI]
    rows = shortcodes(emoji)
    print(f"downloading {len(rows)} pictures...")
    entries, files, total, skipped = [], {}, 0, []
    with concurrent.futures.ThreadPoolExecutor(6) as pool:
        for done, ((code, e), (data, ext)) in enumerate(zip(rows, pool.map(lambda r: picture(r[1]), rows)), 1):
            if data is None:
                skipped.append(f"{code}: {ext}")
            elif total + len(data) > MAX_PACK_BYTES:
                skipped.append(f"{code}: the pack is full")
            else:
                total += len(data)
                files[f"art/{code}.{ext}"] = data
                entries.append((code, f"art/{code}.{ext}"))
            if done % 50 == 0:
                print(f"  {done}/{len(rows)}")
    if not entries:
        sys.exit("nothing downloaded: " + "; ".join(skipped[:5]))

    manifest = ["_v: 1", "name: " + quoted(name)]
    if icon:
        files["art/~icon.png"] = icon
        manifest.append('icon: "art/~icon.png"')
    manifest.append("emoji:")
    manifest += [f"  {quoted(code)}: {quoted(path)}" for code, path in entries]

    os.makedirs(out, exist_ok=True)
    path = os.path.join(out, namespace + ".zip")
    # Written aside and moved in, so a game watching the folder never reads half of it
    with zipfile.ZipFile(path + ".part", "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("pack.yaml", "\n".join(manifest) + "\n")
        for entry, data in files.items():
            z.writestr(entry, data)
    os.replace(path + ".part", path)

    for line in skipped:
        print("skipped " + line)
    print(f"{path}: {len(entries)} emoji, written in text as <{namespace}:{entries[0][0]}>")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("source", choices=("server", "list"))
    parser.add_argument("what", help="a server's ID, or a file of <:name:id> entries")
    parser.add_argument("--name", help="the pack's heading (the server's name by default)")
    parser.add_argument("--namespace", help="what its emoji are written under, and the zip's name")
    parser.add_argument("--icon", help="a PNG file for the pack's icon (the server's by default)")
    parser.add_argument("--out", default=".", help="where the zip goes")
    args = parser.parse_args(argv)

    icon = None
    if args.source == "server":
        if not args.what.isdigit():
            parser.error("a server ID is a number: Settings > Advanced > Developer Mode, then Copy Server ID")
        token = os.environ.get("DISCORD_BOT_TOKEN") or getpass.getpass("Bot token (not shown): ").strip()
        name, icon, emoji = from_server(args.what, token)
        name = args.name or name
    else:
        if not args.name:
            parser.error("list needs --name")
        name, (url, emoji) = args.name, from_list(args.what)
        icon = fetch(url) if url and not args.icon else None
    if args.icon:
        with open(args.icon, "rb") as f:
            icon = f.read()
    if icon and (not icon.startswith(MAGIC["png"]) or len(icon) > MAX_PICTURE_BYTES):
        sys.exit("the icon must be a PNG under 2 MB")
    if not emoji:
        sys.exit("no custom emoji found")

    namespace = args.namespace or namespace_for(name)
    if not re.fullmatch(r"[a-z0-9_.-]{2,64}", namespace) or namespace == "..":
        sys.exit(f"give --namespace: 2 to 64 of a-z 0-9 _ . - (got {namespace!r})")
    build(emoji, name, namespace, icon, args.out)


if __name__ == "__main__":
    main()
