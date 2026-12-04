package com.crystalgraphics.api.emoji;

import com.crystalgraphics.asset.codec.CgAssetVersions;
import com.crystalgraphics.asset.codec.CgAssetYaml;
import com.crystalgraphics.asset.load.CgAssetCompiler;
import com.crystalgraphics.asset.tree.CgAssetData;
import com.crystalgraphics.asset.tree.CgAssetException;
import com.crystalgraphics.object.validate.CgValidation;
import com.crystalgraphics.util.io.CgTextureIO;
import com.crystalgraphics.util.io.CgTextureIO.CgImageData;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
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
            CgEmoji picture = picture(namespace, name, folder, e.getValue(), total);
            if (picture != null) emoji.add(picture);
        }
        if (emoji.isEmpty()) throw new CgAssetException(asset.id() + ": no usable emoji in " + folder);

        String iconFile = manifest.get("icon") instanceof String s && !s.isEmpty() ? s
                : Files.isRegularFile(folder.resolve(ICON_FILE)) ? ICON_FILE : null;
        CgEmoji icon = iconFile == null ? null : picture(namespace, CgEmojiPack.ICON, folder, iconFile, total);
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
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".gif");
    }

    /** The picture at {@code path} inside {@code folder}; null, logged, where it is not usable. */
    @Nullable
    private static CgEmoji picture(String namespace, String name, Path folder, String path, long[] total) {
        try {
            byte[] bytes = read(folder, path);
            total[0] += bytes.length;
            if (total[0] > CgEmojiPack.MAX_PACK_BYTES) {
                throw new CgAssetException(namespace + ": more than " + CgEmojiPack.MAX_PACK_BYTES + " bytes of pictures");
            }
            // In memory: ImageIO's own streams may cache to a temporary file
            try (ImageInputStream in = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
                if (!readers.hasNext()) throw new IOException("not a picture");
                ImageReader reader = readers.next();
                try {
                    String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                    if (!format.equals("png") && !format.equals("jpeg") && !format.equals("gif")) {
                        throw new IOException("a " + format + ", not PNG, JPEG or GIF");
                    }
                    reader.setInput(in);
                    int width = reader.getWidth(0), height = reader.getHeight(0);
                    if (width <= 0 || height <= 0 || width > CgEmojiPack.MAX_SIDE || height > CgEmojiPack.MAX_SIDE) {
                        throw new IOException(width + "x" + height + ", over " + CgEmojiPack.MAX_SIDE + " a side");
                    }
                    int frames = format.equals("gif") ? Math.max(1, reader.getNumImages(true)) : 1;
                    return new CgEmoji(namespace, name, kept(reader.read(0)), frames);
                } finally {
                    reader.dispose();
                }
            }
        } catch (CgAssetException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[crystalgraphics] emoji: {}: {} left out: {}", namespace, path, e.getMessage());
            return null;
        }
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
            byte[] bytes = in.readNBytes(CgEmojiPack.MAX_PICTURE_BYTES + 1);
            if (bytes.length > CgEmojiPack.MAX_PICTURE_BYTES) {
                throw new IOException("over " + CgEmojiPack.MAX_PICTURE_BYTES + " bytes");
            }
            return bytes;
        }
    }

    /** Straight RGBA, rows top first, no side over {@link CgEmojiPack#KEPT_SIDE}, read-only. */
    private static CgImageData kept(BufferedImage image) {
        CgImageData full = CgTextureIO.rgba(image);
        int w = full.width(), h = full.height(), side = Math.max(w, h);
        if (side > CgEmojiPack.KEPT_SIDE) {
            float ratio = CgEmojiPack.KEPT_SIDE / (float) side;
            full = CgTextureIO.resize(full, Math.max(1, Math.round(w * ratio)), Math.max(1, Math.round(h * ratio)), false);
        }
        return new CgImageData(full.pixels().asReadOnlyBuffer().order(ByteOrder.nativeOrder()), full.width(),
                full.height(), 4);
    }
}
