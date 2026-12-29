package com.crystalgraphics.api.emoji;

import com.crystalgraphics.asset.codec.CgAssetVersions;
import com.crystalgraphics.asset.codec.CgAssetYaml;
import com.crystalgraphics.asset.load.CgAssetCompiler;
import com.crystalgraphics.asset.tree.CgAssetData;
import com.crystalgraphics.asset.tree.CgAssetException;
import com.crystalgraphics.media.image.frames.CgImageTimeline;
import com.crystalgraphics.media.image.cache.CgWebpConversions;
import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgFrameReader;
import com.crystalgraphics.media.image.codec.CgImageCaps;
import com.crystalgraphics.media.image.codec.CgImageCodecs;
import com.crystalgraphics.media.image.codec.CgImageFormat;
import com.crystalgraphics.media.image.codec.CgImageInfo;
import com.crystalgraphics.object.validate.CgValidation;
import com.crystalgraphics.util.io.CgTextureIO;
import com.crystalgraphics.util.io.CgTextureIO.CgImageData;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** The {@code emoji_pack} kind's compiler: the manifest and the pictures beside it, decoded, on a worker. */
final class CgEmojiPackCompiler implements CgAssetCompiler<CgEmojiPack> {

    private static final Logger LOGGER = LogManager.getLogger("CrystalGraphics");

    private static final String ICON_FILE = "icon.png";
    /** What an icon over it is shrunk to. */
    private static final int ICON_SIDE = 128;
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{2,32}");

    @Override
    public CgEmojiPack compile(CgAssetData asset, Dependencies deps) {
        Path file = deps.file();
        if (file == null) throw new CgAssetException(asset.id() + ": a pack is read from its folder, and has none");
        if (Files.isDirectory(file)) {
            // A folder with no manifest of its own in the registry: a mod's bare ui/emoji, or a player's
            Path folder = unwrap(file);
            return read(asset, folder, manifestIn(asset, folder));
        }
        if (!file.toString().toLowerCase(Locale.ROOT).endsWith(".zip")) return read(asset, file.getParent(), asset.resolved());
        // Open only while it is read, so the player can replace or delete it
        try (FileSystem zip = FileSystems.newFileSystem(file, (ClassLoader) null)) {
            Path folder = unwrap(zip.getPath("/"));
            return read(asset, folder, manifestIn(asset, folder));
        } catch (IOException e) {
            throw new CgAssetException(asset.id() + ": cannot read " + file + ": " + e);
        }
    }

    /** A zip or folder made of the folder rather than its files: its one top folder is the pack. */
    private static Path unwrap(Path root) {
        Path only = null;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(root)) {
            for (Path entry : entries) {
                if (only != null || !Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) return root;
                only = entry;
            }
        } catch (IOException e) {
            throw new CgAssetException("cannot list " + root + ": " + e);
        }
        return only == null ? root : only;
    }

    /** {@code folder}'s {@code pack.yaml}, checked as the asset it is; empty where it has none. */
    private static Map<?, ?> manifestIn(CgAssetData asset, Path folder) {
        Path manifest = folder.resolve(CgEmojiPacks.PACK + ".yaml");
        if (!Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS)) return asset.resolved();
        CgAssetData read;
        try {
            String text = new String(Files.readAllBytes(manifest), StandardCharsets.UTF_8);
            read = CgAssetData.of(asset.id(), asset.kind(),
                    CgAssetVersions.upgrade((Map<?, ?>) CgAssetYaml.read(text), asset.kind()), null);
        } catch (IOException | RuntimeException e) {
            throw new CgAssetException(asset.id() + ": " + CgEmojiPacks.PACK + ".yaml does not read: " + e.getMessage());
        }
        CgValidation v = read.validate(CgValidation.Usecase.LOAD);
        if (!v.valid()) throw new CgAssetException(asset.id() + ": " + v.issues().get(0));
        return read.resolved();
    }

    private static CgEmojiPack read(CgAssetData asset, Path folder, Map<?, ?> manifest) {
        String namespace = asset.id().substring(0, asset.id().indexOf(':'));
        String heading = manifest.get("name") instanceof String s && !s.isEmpty() ? s : namespace;

        // name -> file, in the pack's order
        Map<String, String> listed = new LinkedHashMap<>();
        if (manifest.get("emoji") instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) listed.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
        }
        if (listed.isEmpty()) listed = byFileName(namespace, folder);

        long[] total = {0};
        List<CgEmoji> emoji = new ArrayList<>(listed.size());
        Set<String> taken = new HashSet<>();
        for (Map.Entry<String, String> e : listed.entrySet()) {
            String name = e.getKey().replace(' ', '_').replace('-', '_');
            if (!NAME.matcher(name).matches()) {
                LOGGER.warn("[crystalgraphics] emoji: {}: '{}' is not a name (2-32 letters, digits, _), left out",
                        namespace, e.getKey());
                continue;
            }
            if (!taken.add(name.toLowerCase(Locale.ROOT))) {
                LOGGER.warn("[crystalgraphics] emoji: {}: a second '{}', left out", namespace, name);
                continue;
            }
            if (emoji.size() == CgEmojiPack.MAX_EMOJI) {
                LOGGER.warn("[crystalgraphics] emoji: {}: only the first {} are taken", namespace, CgEmojiPack.MAX_EMOJI);
                break;
            }
            CgEmoji picture = picture(namespace, name, folder, e.getValue(), total, false);
            if (picture != null) emoji.add(picture);
        }
        if (emoji.isEmpty()) throw new CgAssetException(asset.id() + ": no usable emoji in " + folder);

        String iconFile = manifest.get("icon") instanceof String s && !s.isEmpty() ? s
                : Files.isRegularFile(folder.resolve(ICON_FILE)) ? ICON_FILE : null;
        CgEmoji icon = iconFile == null ? null : picture(namespace, CgEmojiPack.ICON, folder, iconFile, total, true);
        return new CgEmojiPack(namespace, heading, icon != null ? icon : emoji.get(0), emoji);
    }

    private static Map<String, String> byFileName(String namespace, Path folder) {
        TreeSet<String> files = new TreeSet<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(folder)) {
            for (Path entry : entries) {
                String name = entry.getFileName().toString();
                if (isPicture(name) && !name.equalsIgnoreCase(ICON_FILE)) files.add(name);
            }
        } catch (IOException e) {
            throw new CgAssetException("cannot list " + folder + ": " + e);
        }
        Map<String, String> listed = new LinkedHashMap<>();
        for (String name : files) {
            if (listed.putIfAbsent(name.substring(0, name.lastIndexOf('.')), name) != null) {
                LOGGER.warn("[crystalgraphics] emoji: {}: {} repeats a name, left out", namespace, name);
            }
        }
        return listed;
    }

    static boolean isPicture(String name) {
        CgImageFormat format = CgImageFormat.ofExtension(name.substring(name.lastIndexOf('.') + 1));
        // A BMP has no transparency worth the name
        return format != null && format != CgImageFormat.BMP;
    }

    /** The picture at {@code path} inside {@code folder}; null, logged, where it is not usable. */
    @Nullable
    private static CgEmoji picture(String namespace, String name, Path folder, String path, long[] total, boolean icon) {
        try {
            byte[] bytes = read(folder, path);
            total[0] += bytes.length;
            if (total[0] > CgEmojiPack.MAX_PACK_BYTES) {
                throw new CgAssetException(namespace + ": more than " + CgEmojiPack.MAX_PACK_BYTES + " bytes of pictures");
            }
            return decoded(namespace, name, path, bytes, icon);
        } catch (CgAssetException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[crystalgraphics] emoji: {}: {} left out: {}", namespace, path, e.getMessage());
            return null;
        }
    }

    /** Checked against its caps, a moving GIF converted where that is smaller, and every frame read once for its timeline. */
    private static CgEmoji decoded(String namespace, String name, String path, byte[] bytes, boolean icon)
            throws IOException {
        CgImageCaps caps = icon ? CgImageCaps.strict().withMaxSide(CgEmojiPack.MAX_ICON_SIDE) : CgImageCaps.emoji();
        CgDecodeRequest request = CgDecodeRequest.of(namespace + ":" + path)
                .caps(caps.withMaxEncodedBytes(CgEmojiPack.MAX_FILE_BYTES));
        CgImageInfo info = CgImageCodecs.info(bytes, request);
        if (info.format() == CgImageFormat.BMP || info.format() == CgImageFormat.ICO
                || info.format() == CgImageFormat.JXL) {
            throw new IOException("a " + info.format().title() + ", not PNG, APNG, JPEG, GIF, WebP or AVIF");
        }
        if (info.format() == CgImageFormat.GIF && info.frames() > 1) {
            byte[] webp = CgWebpConversions.of(bytes, request);
            // Lossless WebP is sometimes the larger, which must not refuse a GIF that was within the cap
            if (webp.length < bytes.length) bytes = webp;
        }
        if (!icon && bytes.length > caps.maxEncodedBytes()) {
            throw new IOException(bytes.length + " bytes, over " + caps.maxEncodedBytes());
        }
        CgImageData first = null;
        int[] durations = new int[Math.max(1, info.frames())];
        int count = 0, plays;
        try (CgFrameReader frames = CgImageCodecs.open(bytes, request)) {
            plays = frames.info().loopCount();
            while (count < durations.length && frames.next()) {
                if (first == null) {
                    first = kept(frames.pixels(), frames.info().width(), frames.info().height(), icon);
                }
                durations[count++] = frames.durationMs();
            }
            if (first == null) {
                String problem = frames.problem();
                throw new IOException(problem == null ? "no frames" : problem);
            }
        }
        // A cut file plays the frames that arrived
        CgImageTimeline timeline = count > 1 ? CgImageTimeline.of(Arrays.copyOf(durations, count), plays) : null;
        return new CgEmoji(namespace, name, first, bytes, timeline);
    }

    /** {@code path}'s bytes, a file inside {@code folder} reached through no link, up to the picture cap. */
    private static byte[] read(Path folder, String path) throws IOException {
        Path file = folder;
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..") || segment.indexOf('\\') >= 0
                    || segment.indexOf(':') >= 0) {
                throw new IOException("not a path inside the pack");
            }
            file = file.resolve(segment);
            if (Files.isSymbolicLink(file)) throw new IOException("a link");
        }
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("the pack has no such picture");
        try (InputStream in = Files.newInputStream(file)) {
            byte[] bytes = in.readNBytes(CgEmojiPack.MAX_FILE_BYTES + 1);
            if (bytes.length > CgEmojiPack.MAX_FILE_BYTES) {
                throw new IOException("over " + CgEmojiPack.MAX_FILE_BYTES + " bytes");
            }
            return bytes;
        }
    }

    /** A copy of the first frame's pixels, read-only; an icon over {@value #ICON_SIDE} a side shrunk to it. */
    private static CgImageData kept(byte[] rgba, int width, int height, boolean icon) {
        ByteBuffer pixels = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder());
        pixels.put(rgba, 0, width * height * 4).flip();
        CgImageData image = new CgImageData(pixels, width, height, 4);
        int side = Math.max(width, height);
        if (icon && side > ICON_SIDE) {
            float ratio = ICON_SIDE / (float) side;
            image = CgTextureIO.resize(image, Math.max(1, Math.round(width * ratio)),
                    Math.max(1, Math.round(height * ratio)), false);
        }
        return new CgImageData(image.pixels().asReadOnlyBuffer().order(ByteOrder.nativeOrder()), image.width(),
                image.height(), 4);
    }
}
