package com.crystalgraphics.storage.web;

import com.crystalgraphics.platform.io.CgAtomicFile;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * Web files kept on disk: an index of {@link CgWebEntry} by URL, and each body once under its SHA-256, however many
 * URLs hold those bytes.
 *
 * <pre>{@code
 * CgWebCache cache = CgWebCache.open(directory);
 * CgWebEntry entry = cache.store(url, response);              // a 200
 * entry = cache.renew(entry, notModified);                    // a 304
 * byte[] body = cache.body(entry);                            // null if it has gone or been damaged
 * cache.flush();                                              // the index, if it has changed
 * }</pre>
 *
 * <ul>
 *   <li>Every method may read or write a file: never call one on the frame thread.</li>
 *   <li>A {@code no-store} answer is held in memory, for this session only.</li>
 *   <li>The index is written at most once a second as entries change, by {@link #flush} and on exit. A process killed
 *       between writes loses the newest entries; their bodies are found by hash when fetched again.</li>
 *   <li>Past its limit, bodies no entry names go first, then the least recently used.</li>
 * </ul>
 */
public final class CgWebCache {

    private static final Logger LOG = LogManager.getLogger("CrystalGraphics");

    /** "CGWI", and the index's version. */
    private static final int MAGIC = 0x43475749, VERSION = 1;
    private static final long FLUSH_EVERY_MILLIS = 1000;
    /** The most bytes of {@code no-store} answers held. */
    private static final long MOST_IN_MEMORY = 32L << 20;

    @Nullable
    private final Path directory;
    private final LongSupplier clock;
    /** What is on disk, by URL. */
    private final Map<String, CgWebEntry> kept = new HashMap<>();
    /** {@code no-store} answers, oldest first. */
    private final LinkedHashMap<String, Held> session = new LinkedHashMap<>();
    /** Decoded sizes by URL, read without the lock a write of the index holds. */
    private final Map<String, int[]> sizes = new ConcurrentHashMap<>();
    private long limit;
    private long sessionBytes;
    private boolean dirty;
    private long flushed;

    private record Held(CgWebEntry entry, byte[] body) {
    }

    private CgWebCache(@Nullable Path directory, LongSupplier clock) {
        this.directory = directory;
        this.clock = clock;
        limit = directory == null ? MOST_IN_MEMORY : shareOfDisk(directory);
    }

    /** The cache in {@code directory}, reading what is there. */
    public static CgWebCache open(Path directory) {
        return open(directory, System::currentTimeMillis);
    }

    /** One that keeps nothing past the session, for where there is no cache directory. */
    public static CgWebCache inMemory() {
        return new CgWebCache(null, System::currentTimeMillis);
    }

    static CgWebCache open(Path directory, LongSupplier clock) {
        CgWebCache cache = new CgWebCache(directory, clock);
        cache.load();
        return cache;
    }

    /** A tenth of the free space, at least 64 MB and at most 1 GB. */
    private static long shareOfDisk(Path directory) {
        try {
            Files.createDirectories(directory);
            FileStore store = Files.getFileStore(directory);
            return Math.max(64L << 20, Math.min(1L << 30, store.getUsableSpace() / 10));
        } catch (IOException | SecurityException e) {
            return 64L << 20;
        }
    }

    /** Lowers or raises the most bytes kept on disk; takes effect at once. */
    public synchronized void limit(long bytes) {
        limit = bytes;
        evict(null);
    }

    public synchronized long limit() {
        return limit;
    }

    /** The bytes of body kept for the entries, each distinct body once. */
    public synchronized long size() {
        Map<String, Long> bodies = new HashMap<>();
        for (CgWebEntry entry : kept.values()) bodies.put(entry.hash(), entry.size());
        long total = 0;
        for (long each : bodies.values()) total += each;
        return total;
    }

    /** What is held for {@code url}, now marked used, or null. */
    @Nullable
    public synchronized CgWebEntry get(CgWebUrl url) {
        String key = url.toString();
        Held held = session.get(key);
        if (held != null) return held.entry;
        CgWebEntry entry = kept.get(key);
        if (entry == null) return null;
        entry = entry.used(clock.getAsLong());
        kept.put(key, entry);
        dirty = true;
        return entry;
    }

    /** The entry's bytes, or null if they have gone or no longer hash to it, in which case the entry is dropped. */
    @Nullable
    public byte[] body(CgWebEntry entry) {
        synchronized (this) {
            Held held = session.get(entry.url());
            if (held != null && held.entry.hash().equals(entry.hash())) return held.body;
        }
        if (directory == null) return null;
        try {
            byte[] bytes = Files.readAllBytes(bodyPath(entry.hash()));
            if (bytes.length == entry.size() && sha256(bytes).equals(entry.hash())) return bytes;
            LOG.warn("Web cache: the body of {} is damaged", entry.url());
            Files.deleteIfExists(bodyPath(entry.hash()));
        } catch (NoSuchFileException gone) {
            // Deleted from under us
        } catch (IOException e) {
            LOG.warn("Web cache: the body of {} will not read ({})", entry.url(), e.toString());
        }
        synchronized (this) {
            CgWebEntry now = kept.get(entry.url());
            if (now != null && now.hash().equals(entry.hash())) {
                kept.remove(entry.url());
                dirty = true;
            }
        }
        return null;
    }

    /** Keeps a 200: on disk, or in memory only where it says {@code no-store} or the disk will not take it. */
    public CgWebEntry store(CgWebUrl url, CgWebResponse response) {
        byte[] body = response.body();
        String hash = sha256(body);
        CgWebEntry entry = new CgWebEntry(url.toString(), response.url().toString(), hash, body.length,
                response.status(), response.headers(), response.requestMillis(), response.responseMillis(),
                clock.getAsLong(), 0, 0, 0);
        boolean onDisk = directory != null && CgWebEntry.storable(response.headers());
        if (onDisk) {
            try {
                Path file = bodyPath(hash);
                // The same bytes under another URL, or left by a lost index, are already there
                if (!Files.isRegularFile(file) || Files.size(file) != body.length) CgAtomicFile.write(file, body);
            } catch (IOException e) {
                LOG.warn("Web cache: {} not kept ({})", url, e.toString());
                onDisk = false;
            }
        }
        synchronized (this) {
            forget(entry.url(), hash);
            if (onDisk) {
                kept.put(entry.url(), entry);
                dirty = true;
                evict(entry.url());
            } else {
                session.put(entry.url(), new Held(entry, body));
                sessionBytes += body.length;
                for (Iterator<Held> it = session.values().iterator(); sessionBytes > MOST_IN_MEMORY && it.hasNext(); ) {
                    Held oldest = it.next();
                    if (oldest.entry.url().equals(entry.url())) break;
                    sessionBytes -= oldest.body.length;
                    it.remove();
                }
            }
        }
        flushIfDue();
        return entry;
    }

    /** A 304: the held body is current. Its headers are updated by those the answer carries (RFC 9111 section 4.3.4). */
    public CgWebEntry renew(CgWebEntry entry, CgWebResponse notModified) {
        Map<String, String> headers = new LinkedHashMap<>(entry.headers());
        // An Age or Date from the first answer says nothing about this one
        headers.remove("age");
        headers.remove("date");
        notModified.headers().forEach((name, value) -> {
            if (!name.equals("content-length")) headers.put(name, value);
        });
        CgWebEntry renewed = new CgWebEntry(entry.url(), entry.answeredBy(), entry.hash(), entry.size(),
                entry.status(), Collections.unmodifiableMap(headers), notModified.requestMillis(),
                notModified.responseMillis(), clock.getAsLong(), entry.width(), entry.height(), entry.frames());
        synchronized (this) {
            Held held = session.get(entry.url());
            if (held != null) {
                session.put(entry.url(), new Held(renewed, held.body));
            } else if (kept.containsKey(entry.url())) {
                if (CgWebEntry.storable(headers)) {
                    kept.put(entry.url(), renewed);
                    dirty = true;
                } else {
                    forget(entry.url(), null);
                }
            }
        }
        flushIfDue();
        return renewed;
    }

    /** Records what a picture's bytes turned out to be, so a layout can size it before decoding it again. */
    public void picture(CgWebUrl url, int width, int height, int frames) {
        sizes.put(url.toString(), new int[] {width, height, frames});
        synchronized (this) {
            String key = url.toString();
            Held held = session.get(key);
            if (held != null) {
                session.put(key, new Held(held.entry.picture(width, height, frames), held.body));
                return;
            }
            CgWebEntry entry = kept.get(key);
            if (entry == null) return;
            kept.put(key, entry.picture(width, height, frames));
            dirty = true;
        }
        flushIfDue();
    }

    /** {@code {width, height, frames}} as {@link #picture} last said, or null. Reads no file and takes no lock. */
    @Nullable
    int[] size(String url) {
        int[] size = sizes.get(url);
        return size == null ? null : size.clone();
    }

    /** Deletes everything but the URLs {@code inUse} answers true for. */
    public synchronized void clear(Predicate<String> inUse) {
        for (String url : new ArrayList<>(kept.keySet())) {
            if (!inUse.test(url)) forget(url, null);
        }
        for (Iterator<Held> it = session.values().iterator(); it.hasNext(); ) {
            Held held = it.next();
            if (inUse.test(held.entry.url())) continue;
            sessionBytes -= held.body.length;
            it.remove();
        }
        sizes.keySet().removeIf(url -> !inUse.test(url));
        for (Path orphan : orphans()) delete(orphan);
        dirty = true;
        write();
    }

    /** Writes the index now if anything has changed. */
    public synchronized void flush() {
        if (dirty) write();
    }

    private synchronized void flushIfDue() {
        if (dirty && clock.getAsLong() - flushed >= FLUSH_EVERY_MILLIS) write();
    }

    /** Drops the entry for {@code url}, and its body once no other names it. */
    private void forget(String url, @Nullable String keeping) {
        Held held = session.remove(url);
        if (held != null) sessionBytes -= held.body.length;
        CgWebEntry old = kept.remove(url);
        if (old == null) return;
        dirty = true;
        if (old.hash().equals(keeping)) return;
        for (CgWebEntry other : kept.values()) {
            if (other.hash().equals(old.hash())) return;
        }
        delete(bodyPath(old.hash()));
    }

    /** Down to the limit: unnamed bodies, then the least recently used entries, never {@code newest}. */
    private void evict(@Nullable String newest) {
        if (directory == null) return;
        long total = size();
        if (total <= limit) return;
        for (Path orphan : orphans()) delete(orphan);
        List<CgWebEntry> oldest = new ArrayList<>(kept.values());
        oldest.sort(Comparator.comparingLong(CgWebEntry::usedMillis));
        Map<String, Integer> names = new HashMap<>();
        for (CgWebEntry entry : oldest) names.merge(entry.hash(), 1, Integer::sum);
        // A tenth under the limit, so one more file does not evict again
        long target = limit - limit / 10;
        for (CgWebEntry entry : oldest) {
            if (total <= target) break;
            if (entry.url().equals(newest)) continue;
            forget(entry.url(), null);
            if (names.merge(entry.hash(), -1, Integer::sum) == 0) total -= entry.size();
        }
    }

    private List<Path> orphans() {
        List<Path> out = new ArrayList<>();
        if (directory == null) return out;
        HashSet<String> named = new HashSet<>();
        for (CgWebEntry entry : kept.values()) named.add(entry.hash());
        try (DirectoryStream<Path> bodies = Files.newDirectoryStream(directory.resolve("bodies"))) {
            for (Path body : bodies) {
                if (!named.contains(String.valueOf(body.getFileName()))) out.add(body);
            }
        } catch (IOException none) {
            // No bodies yet
        }
        return out;
    }

    private static void delete(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // In use or read-only: an orphan now, and tried again at the next eviction
        }
    }

    private Path bodyPath(String hash) {
        return directory.resolve("bodies").resolve(hash);
    }

    private void write() {
        dirty = false;
        flushed = clock.getAsLong();
        if (directory == null) return;
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeInt(MAGIC);
            out.writeInt(VERSION);
            List<CgWebEntry> entries = new ArrayList<>(kept.values());
            // writeUTF takes 65535 bytes; a URL near that is not worth keeping
            entries.removeIf(e -> e.url().length() + e.answeredBy().length() > 16_000
                    || e.headers().values().stream().anyMatch(v -> v.length() > 8_000));
            out.writeInt(entries.size());
            for (CgWebEntry e : entries) {
                out.writeUTF(e.url());
                out.writeUTF(e.answeredBy());
                out.writeUTF(e.hash());
                out.writeLong(e.size());
                out.writeInt(e.status());
                out.writeInt(e.headers().size());
                for (Map.Entry<String, String> header : e.headers().entrySet()) {
                    out.writeUTF(header.getKey());
                    out.writeUTF(header.getValue());
                }
                out.writeLong(e.requestMillis());
                out.writeLong(e.responseMillis());
                out.writeLong(e.usedMillis());
                out.writeInt(e.width());
                out.writeInt(e.height());
                out.writeInt(e.frames());
            }
            CgAtomicFile.write(directory.resolve("index.bin"), bytes.toByteArray());
        } catch (IOException e) {
            LOG.warn("Web cache: the index was not written ({})", e.toString());
        }
    }

    private void load() {
        Path index = directory.resolve("index.bin");
        try {
            if (!Files.readAttributes(index, BasicFileAttributes.class).isRegularFile()) return;
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(Files.readAllBytes(index)));
            if (in.readInt() != MAGIC || in.readInt() != VERSION) {
                LOG.info("Web cache: an index of another version is set aside");
                return;
            }
            Map<String, CgWebEntry> read = new HashMap<>();
            for (int n = in.readInt(); n > 0; n--) {
                String url = in.readUTF(), answeredBy = in.readUTF(), hash = in.readUTF();
                long size = in.readLong();
                int status = in.readInt();
                Map<String, String> headers = new LinkedHashMap<>();
                int count = in.readInt();
                if (count < 0 || count > 64) throw new IOException("a header count of " + count);
                for (int i = 0; i < count; i++) headers.put(in.readUTF(), in.readUTF());
                CgWebEntry entry = new CgWebEntry(url, answeredBy, hash, size, status,
                        Collections.unmodifiableMap(headers), in.readLong(), in.readLong(), in.readLong(),
                        in.readInt(), in.readInt(), in.readInt());
                // The hash names a file: nothing else may
                if (!isHash(hash) || size < 0 || size > Integer.MAX_VALUE) throw new IOException("a bad entry");
                read.put(url, entry);
            }
            kept.putAll(read);
            for (CgWebEntry entry : read.values()) {
                if (entry.width() > 0) {
                    sizes.put(entry.url(), new int[] {entry.width(), entry.height(), entry.frames()});
                }
            }
        } catch (NoSuchFileException fresh) {
            // Nothing kept yet
        } catch (IOException | RuntimeException e) {
            LOG.warn("Web cache: the index is unreadable and starts empty ({})", e.toString());
        }
    }

    private static boolean isHash(String hash) {
        if (hash.length() != 64) return false;
        for (int i = 0; i < 64; i++) {
            if (Character.digit(hash.charAt(i), 16) < 0) return false;
        }
        return true;
    }

    static String sha256(byte[] bytes) {
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required of every JVM", impossible);
        }
        StringBuilder hex = new StringBuilder(64);
        for (byte b : sha.digest(bytes)) {
            hex.append(Character.forDigit(b >> 4 & 15, 16)).append(Character.forDigit(b & 15, 16));
        }
        return hex.toString();
    }
}
