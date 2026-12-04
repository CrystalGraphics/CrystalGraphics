# A Discord server's emoji as an emoji pack

`discord_pack.py` makes `<namespace>.zip`: every custom emoji with its name, in Discord's order. Python 3.8 or newer,
nothing to install.

**Where the zip goes**

- A player: `<game folder>/crystalgraphics/emoji/`. It loads while the game runs.
- A mod: unzip it into `assets/<namespace>/ui/emoji/`.

Emoji are someone's artwork. Share a pack only where you have the right to.

## You manage the server: a bot (all of them, no browser script)

Once:

1. At <https://discord.com/developers/applications>, **New Application**, then **Bot** > **Reset Token** and copy the
   token. It is a password: never post or commit it.
2. **OAuth2** > **URL Generator**, tick **bot** (no permissions needed), open the URL it makes and add the bot to your
   server. This needs **Manage Server**.
3. In Discord, **Settings** > **Advanced** > **Developer Mode** on, then right-click the server > **Copy Server ID**.

Then, and again whenever the server's emoji change:

```bash
python discord_pack.py server <server id>
```

It asks for the token (or reads `DISCORD_BOT_TOKEN`). The server's name and icon become the pack's.

## You are only a member: copy the list from the browser

This reads the pictures on screen at discord.com and copies their names and IDs. It sends nothing and touches no
account data. Discord warns against pasting code into its console, rightly: paste only this, having read it.

1. Open discord.com in Chrome or Edge, open the emoji picker on the server.
2. Press **F12**, **Console**, paste this line (it may ask you to type `allow pasting` first):

```js
window.found = new Map(); window.timer = setInterval(() => { const before = found.size; document.querySelectorAll('img[src*="/emojis/"]').forEach(img => { const id = (img.src.match(/emojis\/(\d+)/) || [])[1]; const box = img.closest('[data-name]'); const name = ((box && box.dataset.name) || img.alt || img.getAttribute('aria-label') || '').split(':').join(''); const animated = /\.gif|animated=true/.test(img.src) || (box && box.dataset.animated === 'true'); if (id && name && !found.has(id)) found.set(id, '<' + (animated ? 'a' : '') + ':' + name + ':' + id + '>'); }); if (found.size !== before) console.log('collected ' + found.size); }, 100);
```

3. Scroll slowly from the server's first emoji to its last.
4. Still on that server, run this, then paste the clipboard into a text file **without copying anything else first**.
   It copies the list and the server icon's address:

```js
clearInterval(timer); const at = 'cdn.discordapp.com/icons/' + location.pathname.split('/')[2] + '/'; const rest = document.documentElement.innerHTML.split(at)[1]; copy([...found.values(), rest ? 'https://' + at + rest.split('.')[0] + '.png?size=256' : ''].join(' ')); found.size
```

5. Delete any entries before the server's first emoji or after its last (neighbouring servers'), then:

```bash
python discord_pack.py list emojis.txt --name "My Server"    # --icon icon.png to choose another
```

With Nitro there is a way without a script: send the emoji in a server of your own and use **Copy Text** on each
message.

If the count stays at nothing, Discord's page has changed and the script needs fixing.

## What it changes

- Names the engine cannot take are renamed and listed: two differing only in capitals become `name`, `name2`.
- A still over 256 KB or an animation over 2 MB, or past 2000 emoji or 64 MB a pack, is left out and listed.
- Animated emoji are saved as GIFs. The engine converts each to animated WebP once, keeps the smaller of the two,
  and leaves out one over 256 KB either way.

Options: `--name`, `--namespace` (what the emoji are written under), `--icon`, `--out`.
