package com.crystalgraphics.media.party;

import com.crystalgraphics.media.CgMediaRef;
import com.crystalgraphics.platform.service.CgGameDirectory;
import com.crystalgraphics.serialization.CgCodec;
import com.crystalgraphics.serialization.CgCodecs;
import com.crystalgraphics.storage.config.CgLocalConfigStorage;
import com.crystalgraphics.storage.web.CgWebUrl;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import javax.annotation.Nullable;

/**
 * What a server lets its parties play, from {@code config/crystalgraphics/media.toml}. Written with its defaults the
 * first time it is looked for.
 *
 * <p><b>Serving files of your own: use a mirror.</b> Every viewer the server streams to takes the video's whole bitrate
 * out of its upload. Put the media folder on a web host or CDN and name it here, and players fetch from there:</p>
 * <pre>{@code
 * mirror = "https://media.example.com/wolfserver/"   # hosted:movies/x.mp4 plays from <mirror>movies/x.mp4
 * }</pre>
 *
 * <ul>
 *   <li>With no mirror the server streams from {@code folder} itself, up to {@code upload_mbit} in all.</li>
 *   <li>{@code hosts} empty allows a link to any site; each player is still asked.</li>
 * </ul>
 *
 * @param web        links each player fetches for themselves
 * @param youtube    YouTube links, and the other kinds that are looked up
 * @param relay      links the server fetches and sends on
 * @param hosted     files in {@code folder}
 * @param folder     the media folder, under the game's directory
 * @param mirror     a web address holding the same files, or empty
 * @param uploadMbit what streaming may use in all, in megabits a second
 * @param hosts      the sites a link may name, or empty for any
 */
public record CgMediaConfig(boolean web, boolean youtube, boolean relay, boolean hosted, String folder, String mirror,
                            int uploadMbit, List<String> hosts, int partiesPerPlayer) {

    public static final CgMediaConfig DEFAULTS = new CgMediaConfig(true, true, false, true, "media", "", 20,
            List.of(), 4);

    static final CgCodec<CgMediaConfig> CODEC = CgCodecs.record(
            CgCodecs.optionalField("web", CgCodecs.BOOL, CgMediaConfig::web, true),
            CgCodecs.optionalField("youtube", CgCodecs.BOOL, CgMediaConfig::youtube, true),
            CgCodecs.optionalField("relay", CgCodecs.BOOL, CgMediaConfig::relay, false),
            CgCodecs.optionalField("hosted", CgCodecs.BOOL, CgMediaConfig::hosted, true),
            CgCodecs.optionalField("folder", CgCodecs.STRING, CgMediaConfig::folder, "media"),
            CgCodecs.optionalField("mirror", CgCodecs.STRING, CgMediaConfig::mirror, ""),
            CgCodecs.optionalField("upload_mbit", CgCodecs.INT, CgMediaConfig::uploadMbit, 20),
            CgCodecs.optionalField("hosts", CgCodecs.listOf(CgCodecs.STRING), CgMediaConfig::hosts, List.of()),
            CgCodecs.optionalField("parties_per_player", CgCodecs.INT, CgMediaConfig::partiesPerPlayer, 4),
            CgMediaConfig::new);

    private static final Logger LOG = LogManager.getLogger("CrystalGraphics");
    private static final String FILE = "media.toml";
    @Nullable
    private static volatile CgMediaConfig current;

    public static CgMediaConfig current() {
        CgMediaConfig config = current;
        if (config == null) current = config = load();
        return config;
    }

    /** Settles it in code, as a mod with settings of its own or a test does; null reads the file again. */
    public static void use(@Nullable CgMediaConfig config) {
        current = config;
    }

    private static CgMediaConfig load() {
        try {
            CgLocalConfigStorage storage = new CgLocalConfigStorage(
                    CgGameDirectory.game().resolve("config").resolve("crystalgraphics"));
            CgMediaConfig read = storage.read(FILE, CODEC);
            if (read != null) return read;
            if (storage.isWritable()) storage.write(FILE, CODEC, DEFAULTS);
        } catch (RuntimeException unreadable) {
            LOG.warn("{} does not read, so the defaults hold: {}", FILE, unreadable.getMessage());
        }
        return DEFAULTS;
    }

    public Path mediaFolder() {
        return CgGameDirectory.game().resolve(folder);
    }

    public CgMediaConfig withMirror(String address) {
        return new CgMediaConfig(web, youtube, relay, hosted, folder, address, uploadMbit, hosts, partiesPerPlayer);
    }

    public CgMediaConfig withRelay(boolean on) {
        return new CgMediaConfig(web, youtube, on, hosted, folder, mirror, uploadMbit, hosts, partiesPerPlayer);
    }

    public CgMediaConfig withUpload(int mbit, String mediaFolder) {
        return new CgMediaConfig(web, youtube, relay, hosted, mediaFolder, mirror, mbit, hosts, partiesPerPlayer);
    }

    /** The mirror's address of a hosted file, or null with no mirror. */
    @Nullable
    String mirrored(String path) {
        if (mirror.isBlank()) return null;
        String base = mirror.endsWith("/") ? mirror : mirror + "/";
        return base + encoded(path);
    }

    /** Why this server does not play {@code ref}, or null where it does. */
    @Nullable
    public String refuses(CgMediaRef ref) {
        return switch (ref.kind()) {
            case NONE, ASSET -> null;
            case WEB -> !web ? "web links are turned off" : unlisted(ref.value());
            case RELAYED -> !relay ? "relaying is turned off (relay in " + FILE + ")" : unlisted(ref.value());
            case YOUTUBE, CUSTOM -> !youtube ? "looked-up links are turned off" : null;
            case HOSTED -> !hosted ? "server files are turned off" : null;
        };
    }

    @Nullable
    private String unlisted(String url) {
        if (hosts.isEmpty()) return null;
        try {
            String host = CgWebUrl.parse(url).host().toLowerCase(Locale.ROOT);
            for (String allowed : hosts) {
                String name = allowed.toLowerCase(Locale.ROOT);
                if (host.equals(name) || host.endsWith("." + name)) return null;
            }
            return host + " is not one of this server's sites";
        } catch (Exception bad) {
            return "not a web address";
        }
    }

    private static String encoded(String path) {
        StringBuilder out = new StringBuilder();
        for (char c : path.toCharArray()) {
            switch (c) {
                case ' ' -> out.append("%20");
                case '#' -> out.append("%23");
                case '?' -> out.append("%3F");
                case '%' -> out.append("%25");
                default -> out.append(c);
            }
        }
        return out.toString();
    }
}
