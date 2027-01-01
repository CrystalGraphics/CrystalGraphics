package com.crystalgraphics.media.youtube;

import com.crystalgraphics.platform.service.CgGameDirectory;
import com.crystalgraphics.platform.service.CgStorageLayout;
import com.crystalgraphics.storage.config.CgConfigStorage;
import com.crystalgraphics.storage.config.CgLocalConfigStorage;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Look-ups kept across runs until their addresses near their end, and which yt-dlp last answered. The file is not
 * trusted: an address has to be one of YouTube's, and the program only says which of the ones found to ask first.
 */
final class CgYouTubeCache {

    private static final String FILE = "youtube.json";
    private static final int MOST = 200;
    /* Raised when an answer is asked for differently, so ones kept from before are asked again */
    private static final int FORMAT = 4;
    /* Left on an address when it is handed out, so a long video does not outlive it */
    private static final long SPARE_SECONDS = TimeUnit.HOURS.toSeconds(1);
    private static final Pattern EXPIRES = Pattern.compile("[/?&]expire[/=](\\d{1,12})(?!\\d)");
    private static final Pattern PICTURE = Pattern.compile("^https://yt3\\.(?:ggpht|googleusercontent)\\.com/.*");
    private static final Pattern YOUTUBE = Pattern.compile("^https://[A-Za-z0-9.-]+\\.(?:googlevideo|youtube)\\.com/.*");

    @Nullable
    private final CgConfigStorage storage;
    @Nullable
    private JsonObject data;

    CgYouTubeCache(@Nullable CgConfigStorage storage) {
        this.storage = storage;
    }

    /** The one in the game's cache; keeps nothing across runs where there is no game directory. */
    static CgYouTubeCache inCache() {
        try {
            return new CgYouTubeCache(new CgLocalConfigStorage(
                    CgStorageLayout.of("crystalgraphics").cacheIn(CgGameDirectory.game())));
        } catch (RuntimeException noGame) {
            return new CgYouTubeCache(null);
        }
    }

    @Nullable
    synchronized CgYouTubeVideo get(String id, long nowSeconds) {
        try {
            JsonObject kept = videos().has(id) ? videos().getAsJsonObject(id) : null;
            if (kept == null || kept.get("until").getAsLong() <= nowSeconds) return null;
            String stream = address(kept.get("stream").getAsString()), file = address(kept.get("file").getAsString());
            if (stream.isEmpty() && file.isEmpty()) return null;
            List<CgYouTubeVideo.Caption> captions = new ArrayList<>();
            for (JsonElement element : kept.getAsJsonArray("captions")) {
                JsonObject caption = element.getAsJsonObject();
                String url = address(caption.get("url").getAsString());
                if (!url.isEmpty()) {
                    captions.add(new CgYouTubeVideo.Caption(url, caption.get("language").getAsString(),
                            caption.get("label").getAsString()));
                }
            }
            return new CgYouTubeVideo(stream, file, kept.get("title").getAsString(),
                    kept.get("channel").getAsString(), picture(kept.get("avatar").getAsString()),
                    kept.get("live").getAsBoolean(), captions);
        } catch (RuntimeException damaged) {
            return null;
        }
    }

    synchronized void put(String id, CgYouTubeVideo video, long nowSeconds) {
        Matcher expires = EXPIRES.matcher(video.best());
        long until = expires.find() ? Long.parseLong(expires.group(1)) - SPARE_SECONDS : nowSeconds + SPARE_SECONDS;
        if (until <= nowSeconds) return;
        JsonObject kept = new JsonObject();
        kept.addProperty("stream", video.stream());
        kept.addProperty("file", video.file());
        kept.addProperty("title", video.title());
        kept.addProperty("channel", video.channel());
        kept.addProperty("avatar", video.avatar());
        kept.addProperty("live", video.live());
        kept.addProperty("until", until);
        JsonArray captions = new JsonArray();
        for (CgYouTubeVideo.Caption each : video.captions()) {
            JsonObject caption = new JsonObject();
            caption.addProperty("url", each.url());
            caption.addProperty("language", each.language());
            caption.addProperty("label", each.label());
            captions.add(caption);
        }
        kept.add("captions", captions);
        videos().add(id, kept);
        prune(nowSeconds);
        save();
    }

    synchronized void drop(String id) {
        if (videos().remove(id) != null) save();
    }

    /** The program that last answered with a playlist, or empty. */
    synchronized String program() {
        JsonObject all = data();
        return all.has("program") && all.get("program").isJsonPrimitive() ? all.get("program").getAsString() : "";
    }

    synchronized void program(String path) {
        if (path.equals(program())) return;
        data().addProperty("program", path);
        save();
    }

    private static String address(String url) {
        return YOUTUBE.matcher(url).matches() ? url : "";
    }

    private static String picture(String url) {
        return PICTURE.matcher(url).matches() ? url : "";
    }

    private void prune(long nowSeconds) {
        int left = videos().entrySet().size();
        for (Map.Entry<String, JsonElement> entry : new ArrayList<>(videos().entrySet())) {
            boolean dead;
            try {
                dead = entry.getValue().getAsJsonObject().get("until").getAsLong() <= nowSeconds;
            } catch (RuntimeException damaged) {
                dead = true;
            }
            // The oldest first: entries keep the order they were added in
            if (dead || left > MOST) {
                videos().remove(entry.getKey());
                left--;
            }
        }
    }

    private JsonObject videos() {
        JsonObject all = data();
        if (!all.has("videos") || !all.get("videos").isJsonObject()) all.add("videos", new JsonObject());
        return all.getAsJsonObject("videos");
    }

    private JsonObject data() {
        if (data != null) return data;
        data = new JsonObject();
        String text = storage == null ? null : storage.read(FILE);
        if (text != null) {
            try {
                data = new JsonParser().parse(text).getAsJsonObject();
            } catch (RuntimeException damaged) {
                data = new JsonObject();
            }
        }
        if (!data.has("format") || !data.get("format").toString().equals(String.valueOf(FORMAT))) {
            data.remove("videos");
            data.addProperty("format", FORMAT);
        }
        return data;
    }

    private void save() {
        // Indented, for whoever opens it
        if (storage != null && storage.isWritable()) {
            storage.write(FILE, new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(data()));
        }
    }
}
