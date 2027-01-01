package com.crystalgraphics.media.youtube;

import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.job.CgJobContext;
import com.crystalgraphics.media.demux.hls.CgHlsSource;
import com.crystalgraphics.storage.web.CgByteSource;
import com.crystalgraphics.variable.CgVar;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import javax.annotation.Nullable;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Set;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where a YouTube video plays from, asked of the <a href="https://github.com/yt-dlp/yt-dlp">yt-dlp</a> the player has
 * installed. Nothing of it is shipped or downloaded here: where it is absent, open the page in a browser instead.
 *
 * <pre>{@code
 * if (CgYouTube.plays(link) && CgYouTube.installed()) {
 *     CgYouTube.standBy();             // once a play button is in sight: the press skips yt-dlp's start
 *     CgYouTube.look(link)             // at the press
 *             .then(found -> video.src(found.best()))
 *             .onError(e -> say(e.detail()));
 * }
 * }</pre>
 *
 * <ul>
 *   <li>Client only, and only for a link the player chose to play: it runs a program and reaches YouTube.</li>
 *   <li>A look-up takes some seconds, and is quick: without yt-dlp's JavaScript step, which gives the playlist but
 *       no single file. {@link #lookAgain} where it would not play asks in full.</li>
 *   <li>Answers are kept across runs until their addresses near their end, some hours.</li>
 *   <li>{@code -Dcrystalgraphics.media.youtube.ytdlp} names the program where it is not found, or {@code off}.</li>
 * </ul>
 */
public final class CgYouTube {

    /** The command that installs what is needed on this system. */
    public static final String INSTALL = os("win") ? "winget install yt-dlp.yt-dlp"
            : os("mac") ? "brew install yt-dlp" : "pipx install \"yt-dlp[default]\"";

    private static final CgVar.Text PROGRAM = CgVar.text("crystalgraphics.media.youtube.ytdlp", "",
            "The yt-dlp that finds a YouTube video's streams: a path, 'off', or empty to look for it.");

    private static final Pattern LINK = Pattern.compile("^https?://(?:"
            + "(?:(?:www\\.|m\\.|music\\.)?youtube\\.com|www\\.youtube-nocookie\\.com)/(?:watch\\?(?:[^#]*&)?v=|shorts/|live/|embed/)"
            + "|youtu\\.be/)([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])");

    private static final long PATIENCE_NANOS = TimeUnit.SECONDS.toNanos(45);
    private static final long MOST_ANSWER = 32L << 20;

    private static volatile CgYouTubeCache cache;

    /* A yt-dlp already started, waiting on its input for the video to look up */
    private static final AtomicReference<Waiting> waiting = new AtomicReference<>();

    private record Waiting(Path program, Process process, Path out, Path err) {
        /* Its input closed with nothing on it, it ends by itself, and unpacks nothing it leaves behind */
        void discard() {
            try {
                process.getOutputStream().close();
            } catch (IOException gone) {
                process.destroyForcibly();
            }
            CgYouTube.discard(process, out, err);
        }
    }

    private static final CgVar.Int STANDBY_SECONDS = CgVar.integer("crystalgraphics.media.youtube.standbySeconds", 600,
            1, 86_400, "Seconds a yt-dlp waits unused before it is told to end.");

    /* A look-up of one video at a time: those behind it find its answer kept */
    private static final Map<String, ReentrantLock> asking = new ConcurrentHashMap<>();

    private CgYouTube() {
    }

    /** Whether {@code link} is a YouTube video's page. */
    public static boolean plays(String link) {
        return id(link) != null;
    }

    /** Whether there is a yt-dlp to ask. Looks at the disk each time, so one installed since shows. */
    public static boolean installed() {
        return !programs().isEmpty();
    }

    /**
     * Starts a yt-dlp that waits to be asked, so the next {@link #look} skips the second or so the program takes to
     * start. It asks YouTube nothing until then, and ends with this process. Does nothing where one waits already or
     * there is none to start. One unused for ten minutes is ended; call this again. Any thread.
     */
    public static void standBy() {
        Waiting one = waiting.get();
        if (one == null || !one.process.isAlive()) CgJob.run(context -> startWaiting());
    }

    private static synchronized Void startWaiting() {
        Waiting one = waiting.get();
        if (one != null && one.process.isAlive()) return null;
        List<Path> programs = programs();
        if (programs.isEmpty()) return null;
        sweep();
        try {
            Path out = Files.createTempFile("cg-youtube", ".json"), err = Files.createTempFile("cg-youtube", ".log");
            out.toFile().deleteOnExit();
            err.toFile().deleteOnExit();
            Waiting started = new Waiting(programs.get(0), start(programs.get(0), false, out, err, "-a", "-"), out, err);
            Waiting spent = waiting.getAndSet(started);
            if (spent != null) spent.discard();
            retireLater(started);
        } catch (IOException ignored) {
            // The look-up starts its own, and says why it cannot
        }
        return null;
    }

    private static void retireLater(Waiting one) {
        Thread thread = new Thread(() -> {
            try {
                one.process.waitFor(STANDBY_SECONDS.get(), TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                return;
            }
            // Still the one waiting: nobody asked it
            if (waiting.compareAndSet(one, null)) one.discard();
        }, "crystalgraphics-media-youtube");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * Asks where the video plays from, answering on this thread.
     *
     * <p>Fails with what yt-dlp said, or that it is not installed. Cancelling ends the program.</p>
     */
    public static CgJob<CgYouTubeVideo> look(String link) {
        String id = id(link);
        if (id == null) throw new IllegalArgumentException("Not a YouTube video: " + link);
        return CgJob.run(context -> ask(id, false, context));
    }

    /**
     * Asks afresh and in full, for a video whose answer would not play: the kept one is dropped, and the single file
     * comes too.
     */
    public static CgJob<CgYouTubeVideo> lookAgain(String link) {
        String id = id(link);
        if (id == null) throw new IllegalArgumentException("Not a YouTube video: " + link);
        return CgJob.run(context -> ask(id, true, context));
    }

    /** The video's eleven characters, or null where {@code link} is not a YouTube video's page. */
    @Nullable
    public static String id(String link) {
        Matcher match = LINK.matcher(link);
        return match.find() ? match.group(1) : null;
    }

    /** One video of a playlist, as its listing names it; {@code length} as {@code "3:22"}, or empty. */
    public record Listed(String id, String title, String channel, String length) {
    }

    private static final Pattern IN_LIST = Pattern.compile("[?&]list=([A-Za-z0-9_-]{2,64})(?![A-Za-z0-9_-])");

    /**
     * The playlist a video's link opens it in, such as YouTube's mix for it ({@code RD…}), or null.
     *
     * <pre>{@code
     * String list = CgYouTube.playlist("https://www.youtube.com/watch?v=2_opjVlYhi4&list=RD2_opjVlYhi4");
     * if (list != null) CgYouTube.listing(link).then(videos -> show(videos)).onError(e -> say(e.detail()));
     * }</pre>
     */
    @Nullable
    public static String playlist(String link) {
        Matcher match = IN_LIST.matcher(link);
        return id(link) != null && match.find() ? match.group(1) : null;
    }

    /**
     * The videos of the playlist {@code link} is in, from where it stands, up to {@value #MOST_LISTED}, without looking
     * any of them up: read from the watch page, which takes about a second, and asked of yt-dlp where the page does not
     * say. Under the same consent as {@link #look}.
     */
    public static CgJob<List<Listed>> listing(String link) {
        String id = id(link), list = playlist(link);
        if (list == null) throw new IllegalArgumentException("Not a YouTube video in a playlist: " + link);
        return CgJob.run(context -> list(id, list, context));
    }

    private static final int MOST_LISTED = 25;
    private static final int MOST_PAGE = 8 << 20;

    private static List<Listed> list(String id, String list, CgJobContext context) {
        // YouTube writes its own words ("and 2 more") in the language of where the request comes from unless told
        String language = Locale.getDefault(Locale.Category.DISPLAY).toLanguageTag();
        try (CgByteSource from = CgByteSource.open(watch(id) + "&list=" + list + "&hl=" + language)) {
            ByteArrayOutputStream page = new ByteArrayOutputStream();
            ByteBuffer chunk = ByteBuffer.allocate(32 * 1024);
            while (from.read(page.size(), chunk) >= 0 && page.size() <= MOST_PAGE) {
                page.write(chunk.array(), 0, chunk.position());
                chunk.clear();
                context.throwIfCancelled();
            }
            List<Listed> videos = panel(new String(page.toByteArray(), StandardCharsets.UTF_8));
            if (!videos.isEmpty()) return videos;
        } catch (IOException unread) {
            // Asked of yt-dlp below, which says why if it fails too
        }
        List<Path> programs = programs();
        if (programs.isEmpty()) throw new IllegalStateException("the page did not say, and yt-dlp is not installed");
        Path out = null, err = null;
        Process process = null;
        try {
            out = Files.createTempFile("cg-youtube", ".json");
            err = Files.createTempFile("cg-youtube", ".log");
            process = run(programs.get(0), out, err, Arrays.asList("--yes-playlist", "--flat-playlist",
                    "--playlist-end", String.valueOf(MOST_LISTED), "-J", "--", watch(id) + "&list=" + list));
            await(process, out, context);
            if (Files.size(out) > MOST_ANSWER) throw new IllegalStateException("yt-dlp answered too much");
            String json = answer(text(out));
            if (json.isEmpty()) throw new IllegalStateException(why(text(err)));
            return listed(json);
        } catch (IOException e) {
            throw new IllegalStateException("yt-dlp could not be run: " + e.getMessage(), e);
        } finally {
            discard(process, out, err);
        }
    }

    /** The videos in the playlist panel of a watch page, or none where it has no panel that reads. */
    static List<Listed> panel(String page) {
        List<Listed> videos = new ArrayList<>();
        int at = page.indexOf("var ytInitialData = ");
        int end = at < 0 ? -1 : page.indexOf(";</script>", at);
        if (end < 0) return videos;
        try {
            panel(new JsonParser().parse(page.substring(page.indexOf('{', at), end)), videos);
        } catch (RuntimeException unreadable) {
            return new ArrayList<>();
        }
        return videos;
    }

    private static void panel(JsonElement element, List<Listed> into) {
        if (element.isJsonArray()) {
            for (JsonElement each : element.getAsJsonArray()) panel(each, into);
        }
        if (!element.isJsonObject()) return;
        for (Map.Entry<String, JsonElement> each : element.getAsJsonObject().entrySet()) {
            if (!each.getKey().equals("playlistPanelVideoRenderer")) {
                panel(each.getValue(), into);
                continue;
            }
            JsonObject video = each.getValue().getAsJsonObject();
            String id = string(video, "videoId");
            if (into.size() < MOST_LISTED && id.matches("[A-Za-z0-9_-]{11}")) {
                into.add(new Listed(id, words(video, "title"), words(video, "shortBylineText"), words(video, "lengthText")));
            }
        }
    }

    /* A page's text: one string, or runs of them */
    private static String words(JsonObject object, String name) {
        JsonElement value = object.get(name);
        if (value == null || !value.isJsonObject()) return "";
        JsonElement runs = value.getAsJsonObject().get("runs");
        if (runs == null || !runs.isJsonArray()) return string(value.getAsJsonObject(), "simpleText");
        StringBuilder out = new StringBuilder();
        for (JsonElement run : runs.getAsJsonArray()) out.append(string(run.getAsJsonObject(), "text"));
        return out.toString();
    }

    private static String clock(JsonObject entry) {
        JsonElement seconds = entry.get("duration");
        if (seconds == null || !seconds.isJsonPrimitive()) return "";
        int all = seconds.getAsInt(), hours = all / 3600;
        String tail = String.format(Locale.ROOT, "%02d", all % 60);
        return hours > 0 ? hours + ":" + String.format(Locale.ROOT, "%02d", all / 60 % 60) + ":" + tail : all / 60 + ":" + tail;
    }

    /** The videos in what {@code yt-dlp --flat-playlist -J} says of a playlist. */
    static List<Listed> listed(String json) {
        JsonElement entries;
        try {
            entries = new JsonParser().parse(json).getAsJsonObject().get("entries");
        } catch (RuntimeException unreadable) {
            throw new IllegalStateException("yt-dlp's answer could not be read", unreadable);
        }
        List<Listed> videos = new ArrayList<>();
        if (entries == null || !entries.isJsonArray()) return videos;
        for (JsonElement element : entries.getAsJsonArray()) {
            if (!element.isJsonObject()) continue;
            JsonObject entry = element.getAsJsonObject();
            String id = string(entry, "id"), channel = string(entry, "channel");
            if (!id.matches("[A-Za-z0-9_-]{11}")) continue;
            videos.add(new Listed(id, string(entry, "title"), channel.isEmpty() ? string(entry, "uploader") : channel,
                    clock(entry)));
        }
        return videos;
    }

    private static CgYouTubeCache cache() {
        CgYouTubeCache kept = cache;
        if (kept == null) cache = kept = CgYouTubeCache.inCache();
        return kept;
    }

    private static CgYouTubeVideo ask(String id, boolean inFull, CgJobContext context) {
        ReentrantLock turn = asking.computeIfAbsent(id, key -> new ReentrantLock());
        try {
            while (!turn.tryLock(25, TimeUnit.MILLISECONDS)) context.throwIfCancelled();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
        try {
            return answerFor(id, inFull, context);
        } finally {
            turn.unlock();
        }
    }

    private static CgYouTubeVideo answerFor(String id, boolean inFull, CgJobContext context) {
        long now = System.currentTimeMillis() / 1000;
        if (inFull) {
            cache().drop(id);
        } else {
            CgYouTubeVideo kept = cache().get(id, now);
            if (kept != null) return kept;
        }
        CgYouTubeVideo found = null;
        if (!inFull) {
            try {
                found = any(id, false, context);
            } catch (IllegalStateException e) {
                // Asked in full below, which says why if it fails too
            }
        }
        if (found == null || found.stream().isEmpty()) found = any(id, true, context);
        cache().put(id, found, now);
        return found;
    }

    /*
     * A stale copy left on the PATH is common, and YouTube gives an old one only the single file or nothing: so each is
     * asked until one answers with the playlist, and that one goes first from then on.
     */
    private static CgYouTubeVideo any(String id, boolean inFull, CgJobContext context) {
        CgYouTubeVideo found = null;
        IllegalStateException failure = new IllegalStateException("yt-dlp is not installed");
        for (Path program : programs()) {
            context.throwIfCancelled();
            try {
                CgYouTubeVideo video = ask(program, id, inFull, context);
                if (!video.stream().isEmpty()) {
                    cache().program(program.toString());
                    return video;
                }
                found = video;
            } catch (IllegalStateException e) {
                failure = e;
            }
        }
        if (found == null) throw failure;
        return found;
    }

    private static CgYouTubeVideo ask(Path program, String id, boolean inFull, CgJobContext context) {
        Path out = null, err = null;
        Process running = null;
        try {
            Process process = null;
            Waiting ready = inFull ? null : waiting.getAndSet(null);
            if (ready != null && ready.program.equals(program) && ready.process.isAlive()) {
                try (OutputStream in = ready.process.getOutputStream()) {
                    in.write((watch(id) + "\n").getBytes(StandardCharsets.UTF_8));
                    process = ready.process;
                    out = ready.out;
                    err = ready.err;
                } catch (IOException gone) {
                    ready.discard();
                }
            } else if (ready != null) {
                ready.discard();
            }
            boolean stoodBy = process != null;
            if (process == null) {
                out = Files.createTempFile("cg-youtube", ".json");
                err = Files.createTempFile("cg-youtube", ".log");
                process = start(program, inFull, out, err, "--", watch(id));
            }
            running = process;
            await(process, out, context);
            // Not standBy(): this is a job already, and one is not started from inside another
            if (stoodBy) startWaiting();
            if (Files.size(out) > MOST_ANSWER) throw new IllegalStateException("yt-dlp answered too much");
            String printed = text(out);
            String json = answer(printed);
            if (json.isEmpty()) throw new IllegalStateException(why(text(err)));
            CgYouTubeVideo video = read(json);
            String avatar = avatar(printed);
            if (!avatar.isEmpty()) {
                video = new CgYouTubeVideo(video.stream(), video.file(), video.title(), video.channel(), avatar,
                        video.live(), video.captions());
            }
            byte[] master = master(printed);
            // yt-dlp read it to list the formats: the player need not
            if (master != null && !video.stream().isEmpty()) CgHlsSource.offer(video.stream(), master);
            return video;
        } catch (IOException e) {
            throw new IllegalStateException("yt-dlp could not be run: " + e.getMessage(), e);
        } finally {
            discard(running, out, err);
        }
    }

    private static volatile boolean swept;

    /* An earlier run's waiting program held its files as the game closed, so they are still there */
    private static void sweep() {
        if (swept) return;
        swept = true;
        long old = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(1);
        File[] left = new File(System.getProperty("java.io.tmpdir", ".")).listFiles(
                (folder, name) -> name.startsWith("cg-youtube") && (name.endsWith(".json") || name.endsWith(".log")));
        if (left == null) return;
        for (File file : left) if (file.lastModified() < old) delete(file.toPath());
    }

    private static String watch(String id) {
        return "https://www.youtube.com/watch?v=" + id;
    }

    /* To files, so nothing has to drain its pipes while it runs */
    private static Process start(Path program, boolean inFull, Path out, Path err, String... asked) throws IOException {
        List<String> command = new ArrayList<>();
        command.add("--no-playlist");
        // Half the time: the playlist needs no JavaScript run, and no other client asked. The single file does
        if (!inFull) command.add("--no-js-runtimes");
        // The answer on its own line, after every page it downloaded, in base64
        command.addAll(Arrays.asList("-J", "--dump-pages", "--no-quiet", "--no-progress"));
        command.addAll(Arrays.asList(asked));
        return run(program, out, err, command);
    }

    private static Process run(Path program, Path out, Path err, List<String> asked) throws IOException {
        List<String> command = new ArrayList<>(Arrays.asList(program.toString(), "--ignore-config", "--no-warnings",
                "--socket-timeout", "15", "--encoding", "utf-8"));
        command.addAll(asked);
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectOutput(out.toFile()).redirectError(err.toFile());
        // A game started before the install has a PATH without it, and yt-dlp finds its JavaScript runtime there
        Map<String, String> environment = builder.environment();
        String key = "PATH";
        for (String name : environment.keySet()) {
            if (name.equalsIgnoreCase("PATH")) key = name;
        }
        environment.put(key, program.getParent() + File.pathSeparator + environment.getOrDefault(key, "")
                + File.pathSeparator + String.join(File.pathSeparator, installFolders()));
        return builder.start();
    }

    /* Until it has answered, or ended without: it takes a while to exit after answering */
    private static void await(Process process, Path out, CgJobContext context) throws IOException {
        long until = System.nanoTime() + PATIENCE_NANOS;
        boolean answered = false;
        try {
            while (!process.waitFor(25, TimeUnit.MILLISECONDS)) {
                context.throwIfCancelled();
                if (System.nanoTime() > until) throw new IllegalStateException("YouTube took too long to answer");
                if (endsWithAnswer(out)) break;
            }
            answered = true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        } finally {
            if (!answered) process.destroyForcibly();
        }
    }

    private static boolean endsWithAnswer(Path out) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(out.toFile(), "r")) {
            long length = file.length();
            if (length < 3) return false;
            byte[] tail = new byte[3];
            file.seek(length - 3);
            file.readFully(tail);
            return tail[2] == '\n' && (tail[1] == '}' || tail[1] == '\r' && tail[0] == '}');
        }
    }

    /*
     * A program that has answered is left to end by itself: killed, its packaged form leaves its unpacked files behind.
     * Windows deletes no file it still holds.
     */
    private static void discard(@Nullable Process process, @Nullable Path out, @Nullable Path err) {
        if (process == null || !process.isAlive()) {
            delete(out);
            delete(err);
            return;
        }
        Thread thread = new Thread(() -> {
            try {
                if (!process.waitFor(30, TimeUnit.SECONDS)) process.destroyForcibly().waitFor();
            } catch (InterruptedException e) {
                process.destroyForcibly();
            }
            delete(out);
            delete(err);
        }, "crystalgraphics-media-youtube");
        thread.setDaemon(true);
        thread.start();
    }

    /** The last line that is an object, or empty. */
    static String answer(String printed) {
        for (int end = printed.length(); end > 0; ) {
            int start = printed.lastIndexOf('\n', end - 2) + 1;
            if (printed.charAt(start) == '{') return printed.substring(start, end).trim();
            end = start;
        }
        return "";
    }

    /** The playlist of variants among the dumped pages, or null. */
    @Nullable
    static byte[] master(String printed) {
        // "#EXTM3" in base64
        for (int at = printed.indexOf("\nI0VYVE0z"); at >= 0; at = printed.indexOf("\nI0VYVE0z", at + 1)) {
            int end = printed.indexOf('\n', at + 1);
            if (end < 0) break;
            byte[] page = Base64.getDecoder().decode(printed.substring(at + 1, end).trim());
            if (new String(page, StandardCharsets.UTF_8).contains("#EXT-X-STREAM-INF")) return page;
        }
        return null;
    }

    private static final Pattern OWNER = Pattern.compile("\"videoOwnerRenderer\":\\{\"thumbnail\":\\{\"thumbnails\":"
            + "\\[\\{\"url\":\"(https://yt3\\.(?:ggpht|googleusercontent)\\.com/[^\"\\\\]+)\"");

    /** The channel's picture from the watch page yt-dlp downloaded, 176 pixels, or empty. The answer has none. */
    static String avatar(String printed) {
        // "<!DOCTYPE" and "<!doctype" in base64
        for (String head : new String[] {"\nPCFET0NUWVBF", "\nPCFkb2N0eXBl"}) {
            for (int at = printed.indexOf(head); at >= 0; at = printed.indexOf(head, at + 1)) {
                int end = printed.indexOf('\n', at + 1);
                if (end < 0) break;
                byte[] page = Base64.getDecoder().decode(printed.substring(at + 1, end).trim());
                Matcher owner = OWNER.matcher(new String(page, StandardCharsets.UTF_8));
                if (owner.find()) return owner.group(1).replaceFirst("=s\\d+", "=s176");
            }
        }
        return "";
    }

    /** What {@code yt-dlp -J} says of one video. */
    static CgYouTubeVideo read(String json) {
        JsonObject video;
        try {
            video = new JsonParser().parse(json).getAsJsonObject();
        } catch (RuntimeException unreadable) {
            throw new IllegalStateException("yt-dlp's answer could not be read", unreadable);
        }
        String stream = "", file = "", spoken = "";
        int tallest = 0;
        JsonElement formats = video.get("formats");
        if (formats != null && formats.isJsonArray()) {
            for (JsonElement element : formats.getAsJsonArray()) {
                JsonObject format = element.getAsJsonObject();
                String protocol = string(format, "protocol");
                if (stream.isEmpty() && protocol.startsWith("m3u8")) stream = secure(string(format, "manifest_url"));
                // yt-dlp's mark for the sound the video was made with
                if (spoken.isEmpty() && format.has("language_preference") && !format.get("language_preference").isJsonNull()
                        && format.get("language_preference").getAsInt() >= 10) spoken = string(format, "language");
                if (!protocol.equals("https") || !string(format, "ext").equals("mp4")) continue;
                String picture = string(format, "vcodec"), sound = string(format, "acodec");
                if (picture.isEmpty() || picture.equals("none") || sound.isEmpty() || sound.equals("none")) continue;
                int height = format.has("height") && !format.get("height").isJsonNull() ? format.get("height").getAsInt() : 0;
                String url = secure(string(format, "url"));
                if (!url.isEmpty() && (file.isEmpty() || height > tallest)) {
                    file = url;
                    tallest = height;
                }
            }
        }
        if (stream.isEmpty() && file.isEmpty()) throw new IllegalStateException("YouTube offered nothing that plays");
        String channel = string(video, "channel");
        return new CgYouTubeVideo(stream, file, string(video, "title"),
                channel.isEmpty() ? string(video, "uploader") : channel, "",
                video.has("is_live") && !video.get("is_live").isJsonNull() && video.get("is_live").getAsBoolean(),
                captions(video, spoken));
    }

    /*
     * The uploader's, then what was heard: an automatic caption ending -orig. The rest are machine translations of
     * those, which YouTube refuses a plain request for.
     */
    private static List<CgYouTubeVideo.Caption> captions(JsonObject video, String spoken) {
        List<CgYouTubeVideo.Caption> captions = new ArrayList<>();
        for (boolean automatic : new boolean[] {false, true}) {
            JsonElement all = video.get(automatic ? "automatic_captions" : "subtitles");
            if (all == null || !all.isJsonObject()) continue;
            List<CgYouTubeVideo.Caption> found = new ArrayList<>();
            for (Map.Entry<String, JsonElement> each : all.getAsJsonObject().entrySet()) {
                String key = each.getKey();
                if (automatic && !key.endsWith("-orig") || !each.getValue().isJsonArray()) continue;
                String language = automatic ? key.substring(0, key.length() - 5) : key;
                for (JsonElement element : each.getValue().getAsJsonArray()) {
                    JsonObject format = element.getAsJsonObject();
                    String url = secure(string(format, "url"));
                    // The uploader's in YouTube's own format, which keeps their styling; the heard ones roll, and VTT says enough
                    if (url.isEmpty() || !string(format, "ext").equals(automatic ? "vtt" : "json3")) continue;
                    String name = string(format, "name").replace(" (Original)", "");
                    if (name.isEmpty()) name = language;
                    found.add(new CgYouTubeVideo.Caption(url, language, automatic ? name + " (auto-generated)" : name));
                    break;
                }
            }
            found.sort(Comparator.<CgYouTubeVideo.Caption, Boolean>comparing(c -> !primary(c.language()).equals(primary(spoken)))
                    .thenComparing(CgYouTubeVideo.Caption::label));
            captions.addAll(found);
        }
        return captions;
    }

    private static String primary(String language) {
        int dash = language.indexOf('-');
        return dash < 0 ? language : language.substring(0, dash);
    }

    /** The most of one caption file read. */
    private static final int MOST_CAPTIONS = 4 << 20;

    /**
     * Downloads one caption as WebVTT fit to show. Blocks: off the frame thread, as
     * {@code player.addTextTrackOnDemand(() -> CgYouTube.captions(caption), ...)} calls it.
     */
    public static byte[] captions(CgYouTubeVideo.Caption caption) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (CgByteSource from = CgByteSource.open(caption.url())) {
            ByteBuffer chunk = ByteBuffer.allocate(16 * 1024);
            while (from.read(out.size(), chunk) >= 0) {
                out.write(chunk.array(), 0, chunk.position());
                chunk.clear();
                if (out.size() > MOST_CAPTIONS) throw new IOException("A caption file over " + MOST_CAPTIONS + " bytes");
            }
        }
        String text = new String(out.toByteArray(), StandardCharsets.UTF_8);
        try {
            text = text.startsWith("{") ? CgYouTubeCaptions.vtt(text) : tidy(text);
        } catch (RuntimeException e) {
            throw new IOException("A caption file that could not be read", e);
        }
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static final Pattern TIMING = Pattern.compile("^([\\d:.]+) --> ([\\d:.]+).*");
    private static final Pattern LINE_SETTING = Pattern.compile("\\bline:\\S+");
    private static final Pattern WORD_MARKS = Pattern.compile("<\\d[\\d:.]*>|</?c[^>]*>");

    /*
     * YouTube's own captions roll: every word is timed, each cue is pinned to the left edge, and a cue of a hundredth
     * of a second repeats the last line between two. An uploader's styled ones draw each line several times over at once,
     * for a glow, and pad it with zero-width spaces. Only the words, their times and the line they sit on are kept.
     */
    static String tidy(String vtt) {
        StringBuilder out = new StringBuilder("WEBVTT\n");
        Set<String> shown = new HashSet<>();
        String[] lines = vtt.split("\r\n|\n|\r", -1);
        for (int i = 0; i < lines.length; i++) {
            Matcher timing = TIMING.matcher(lines[i]);
            if (!timing.matches()) continue;
            StringBuilder body = new StringBuilder();
            while (i + 1 < lines.length && !lines[i + 1].isEmpty() && !TIMING.matcher(lines[i + 1]).matches()) {
                String line = WORD_MARKS.matcher(lines[++i]).replaceAll("").replace("\u200B", "").trim();
                if (!line.isEmpty()) body.append(line).append('\n');
            }
            if (body.length() == 0 || seconds(timing.group(2)) - seconds(timing.group(1)) < 0.015) continue;
            String times = timing.group(1) + " --> " + timing.group(2);
            Matcher line = LINE_SETTING.matcher(timing.group());
            if (line.find()) times += " " + line.group();
            if (shown.add(times + '\n' + body)) out.append('\n').append(times).append('\n').append(body);
        }
        return out.toString();
    }

    private static double seconds(String time) {
        double total = 0;
        try {
            for (String part : time.split(":")) total = total * 60 + Double.parseDouble(part);
        } catch (NumberFormatException e) {
            return 0;
        }
        return total;
    }

    private static String string(JsonObject object, String name) {
        JsonElement value = object.get(name);
        return value == null || !value.isJsonPrimitive() ? "" : value.getAsString();
    }

    /* The player opens files too: only the web is taken from the answer */
    private static String secure(String url) {
        return url.startsWith("https://") ? url : "";
    }

    /** yt-dlp's last complaint, without its prefixes. */
    static String why(String log) {
        String said = "";
        for (String line : log.split("\n")) {
            if (line.startsWith("ERROR:")) said = line.substring(6).trim();
        }
        said = said.replaceFirst("^\\[[^\\]]*\\] [A-Za-z0-9_-]{11}: ", "");
        return said.isEmpty() ? "yt-dlp gave no answer" : said;
    }

    /** Every yt-dlp there is, the one that last gave a playlist first. */
    private static List<Path> programs() {
        String named = PROGRAM.get();
        List<Path> programs = new ArrayList<>();
        if (named.equalsIgnoreCase("off")) return programs;
        if (!named.isEmpty()) {
            add(programs, named, "");
            return programs;
        }
        String file = os("win") ? "yt-dlp.exe" : "yt-dlp";
        String path = System.getenv("PATH");
        List<String> folders = new ArrayList<>();
        if (path != null) {
            for (String folder : path.split(Pattern.quote(File.pathSeparator))) folders.add(folder.replace("\"", ""));
        }
        folders.addAll(installFolders());
        for (String folder : folders) {
            // A relative entry would be the game's own folder, which a download can put a file in
            if (!folder.isEmpty()) add(programs, folder, file);
        }
        // Only ever one of those found: what the cache names is not run for being named there
        String last = cache().program();
        for (int i = 1; i < programs.size(); i++) {
            if (programs.get(i).toString().equals(last)) {
                programs.add(0, programs.remove(i));
                break;
            }
        }
        return programs;
    }

    private static void add(List<Path> programs, String folder, String file) {
        try {
            Path path = Paths.get(folder);
            if (!file.isEmpty() && !path.isAbsolute()) return;
            path = path.resolve(file).toAbsolutePath();
            if (Files.isRegularFile(path) && !programs.contains(path)) programs.add(path);
        } catch (InvalidPathException ignored) {
        }
    }

    /** Where package managers put programs, for a game whose PATH is older than the install. */
    private static List<String> installFolders() {
        List<String> folders = new ArrayList<>();
        String local = System.getenv("LOCALAPPDATA"), home = System.getProperty("user.home", "");
        if (local != null) folders.add(local + "\\Microsoft\\WinGet\\Links");
        if (!os("win")) {
            folders.add("/opt/homebrew/bin");
            folders.add("/usr/local/bin");
            folders.add(home + "/.local/bin");
        }
        return folders;
    }

    private static boolean os(String prefix) {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith(prefix);
    }

    private static String text(Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }

    private static void delete(@Nullable Path file) {
        if (file == null) return;
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
        }
    }
}
