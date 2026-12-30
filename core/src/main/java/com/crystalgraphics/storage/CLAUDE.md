# storage — a product's own files, caches and downloads

The plumbing every consumer shares; each product (CrystalGraphics, a mod on it) has its own tree and its own
locations file. Layout of the tree is `platform`'s `CgStorageLayout`.

```java
CgConfigStorage config = new CgLocalConfigStorage(CgStorageLayout.of("mymod").configIn(CgGameDirectory.game()));
config.scoped("editor").write("settings.toml", Settings.CODEC, settings);

CgDownloads.located(MY_LOCATIONS, "jdk-sources/17").named("JDK sources").reporting(progress).into(target);
```

| Package | Owns |
|---|---|
| `config/` | `CgConfigStorage` (named bytes, text and codec values by extension through `CgFiles`; `scoped` corners) over a directory (`CgLocalConfigStorage`), a key prefix (`CgScopedConfigStorage`) or a map (`CgInMemoryConfigStorage`). Atomic writes are `CgFiles.writeAtomic`, shared with every format |
| `cache/` | `CgCacheFiles` (verified, atomic installs; digests `sha1:`, `md5:`, `gitblob:`), `CgTarArchive` (forward-only `.tar.gz`) |
| `web/` | `CgDataUrl` (`data:`, Fetch's processor), `CgWebUrl` (http(s), WHATWG), `CgWebCache` and `CgWebEntry` (RFC 9111 private cache under `<cache>/web`, not under `images`, whose prune would delete it; methods read files: never on the frame thread), `CgWebPolicy` (schemes, redirects, a server's public addresses only), `CgWebTransport` (one GET: redirects, gzip, caps, cancel, no cookies; its truncation check is for Java 8, which the tests on 25 cannot reach), `CgWebTrust` (the JVM's roots plus the shipped Mozilla list), `CgWeb` → `CgWebResource` (the front door, one fetch per URL for every `url()`), `CgWebScheduler` (cache, then network on its own `crystalgraphics-web-*` threads, never the job pool; priorities, six a host, sixteen in all, cancel; listeners posted to the asking thread's loop) and `CgWebFailures` (backoff, offline). `CgWebRoute` is a server's UIs' door: the client sends nothing to a site, the server fetches only URLs it has `allow`ed that player, from its own cache (`web-served`; the client's copies are in `web-routed`, shown only once this connection's server has answered for them). `CgByteSource` reads a path, id or URL from anywhere in it (media): one stream, 32 KB blocks under one budget (`CgBlockCache`), a range request on a far seek, through the server's `crystalgraphics:web/range` for a server's UI. `CgWeb.ofServer` marks an address `server+https://`, so every fetch of that string routes, however it was kept. Player settings: `CgGraphicsSettings.WEB_FILE` (`config/crystalgraphics/web.toml`) |
| `download/` | `CgDownloads` (a described transfer: named, reported, cancellable, resumed, retried, verified), `CgDownload`, `CgDownloadLocations` (a `download/locations.json` per product: the jar's pins, master's addresses, an override), `CgDownloadTool` (the build's check, verify and mirror staging over that reader; `cgbuildlogic.registerDownloadTasks`) |

- CrystalGraphics' own locations file is `assets/crystalgraphics/download/locations.json`, `CgDownloads.LOCATIONS`.
- A consumer registers its own with `CgDownloadLocations.of(Source)`; nothing here names a product.
- Master's copy can move an artifact, never change what a jar accepts: digests come from the jar's copy only.

Also loaded with this folder:

@../../../../../../../docs/STORAGE.md
