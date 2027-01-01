package com.crystalgraphics.media;

import com.crystalgraphics.platform.service.CgGameDirectory;
import com.crystalgraphics.serialization.CgCodec;
import com.crystalgraphics.serialization.CgCodecs;
import com.crystalgraphics.storage.config.CgConfigStorage;
import com.crystalgraphics.storage.config.CgLocalConfigStorage;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import javax.annotation.Nullable;

/**
 * Which sites this player lets videos be loaded from. A server naming one is asking: the site learns the player's
 * address, so nothing is fetched until they agree. Client side.
 *
 * <p>What asks, and hears the answer:</p>
 * <pre>{@code
 * CgMediaTrust.Question question = CgMediaTrust.ask("example.com", ref, () -> open(), () -> showRefused());
 * // ... later, if the screen is gone before it was answered
 * question.cancel();
 * }</pre>
 *
 * <p>What answers: by default the screen asking shows the question and {@link #waiting()} is read by whatever draws it.
 * A UI may ask its own way:</p>
 * <pre>{@code
 * CgMediaTrust.prompt(question -> myDialog(question.host(),
 *         yes -> question.answer(yes, CgMediaTrust.Scope.SERVER)));
 * }</pre>
 *
 * <ul>
 *   <li>{@link Scope#ALWAYS} is kept in {@code config/crystalgraphics/media-trust.toml}, for every server;
 *       {@link Scope#SERVER} lasts until the player disconnects.</li>
 *   <li>A playlist's own files are read from wherever it names once its site is allowed, public addresses only.</li>
 *   <li>Client thread only.</li>
 * </ul>
 */
public final class CgMediaTrust {

    public enum Scope {
        /** This one video. */
        ONCE,
        /** Until the player leaves the server. */
        SERVER,
        ALWAYS
    }

    /** A question nobody has answered yet. */
    public static final class Question {
        private final String host;
        private final CgMediaRef ref;
        private final Runnable allowed, refused;

        private Question(String host, CgMediaRef ref, Runnable allowed, Runnable refused) {
            this.host = host;
            this.ref = ref;
            this.allowed = allowed;
            this.refused = refused;
        }

        public String host() {
            return host;
        }

        public CgMediaRef ref() {
            return ref;
        }

        /** Nothing where it was already answered or cancelled. */
        public void answer(boolean allow, Scope scope) {
            if (!WAITING.remove(this)) return;
            if (scope != Scope.ONCE) {
                decide(host, allow, scope);
                // Everything else waiting on the same site has its answer too
                for (Question other : WAITING) {
                    if (other.host.equals(host) && WAITING.remove(other)) (allow ? other.allowed : other.refused).run();
                }
            }
            (allow ? allowed : refused).run();
        }

        public void cancel() {
            WAITING.remove(this);
        }
    }

    private static final Logger LOG = LogManager.getLogger("CrystalGraphics");
    private static final String FILE = "media-trust.toml";

    private record Kept(List<String> allow, List<String> deny) {
        static final CgCodec<Kept> CODEC = CgCodecs.record(
                CgCodecs.optionalField("allow", CgCodecs.listOf(CgCodecs.STRING), Kept::allow, List.of()),
                CgCodecs.optionalField("deny", CgCodecs.listOf(CgCodecs.STRING), Kept::deny, List.of()),
                Kept::new);
    }

    private static final List<Question> WAITING = new CopyOnWriteArrayList<>();
    private static final Set<String> ALWAYS_ALLOW = new TreeSet<>(), ALWAYS_DENY = new TreeSet<>();
    private static final Set<String> SESSION_ALLOW = new HashSet<>(), SESSION_DENY = new HashSet<>();
    @Nullable
    private static CgConfigStorage storage;
    private static boolean loaded;
    @Nullable
    private static Consumer<Question> prompt;

    private CgMediaTrust() {
    }

    /**
     * Runs {@code allowed} now where the site is already allowed, {@code refused} where it is denied, and otherwise asks.
     */
    public static Question ask(String host, CgMediaRef ref, Runnable allowed, Runnable refused) {
        String site = host.toLowerCase(Locale.ROOT);
        Question question = new Question(site, ref, allowed, refused);
        Boolean decided = decided(site);
        if (decided != null) {
            (decided ? allowed : refused).run();
            return question;
        }
        WAITING.add(question);
        if (prompt != null) prompt.accept(question);
        return question;
    }

    /** Whether the player has said yes or no to {@code host}; null where they have not been asked. */
    @Nullable
    public static Boolean decided(String host) {
        load();
        String site = host.toLowerCase(Locale.ROOT);
        if (SESSION_DENY.contains(site) || ALWAYS_DENY.contains(site)) return false;
        if (SESSION_ALLOW.contains(site) || ALWAYS_ALLOW.contains(site)) return true;
        return null;
    }

    /** Settles a site without being asked, as a settings screen does. */
    public static void decide(String host, boolean allow, Scope scope) {
        load();
        String site = host.toLowerCase(Locale.ROOT);
        if (scope == Scope.ONCE) return;
        forget(site);
        if (scope == Scope.SERVER) (allow ? SESSION_ALLOW : SESSION_DENY).add(site);
        else {
            (allow ? ALWAYS_ALLOW : ALWAYS_DENY).add(site);
            save();
        }
    }

    public static void forget(String host) {
        load();
        String site = host.toLowerCase(Locale.ROOT);
        SESSION_ALLOW.remove(site);
        SESSION_DENY.remove(site);
        boolean kept = ALWAYS_ALLOW.remove(site);
        kept |= ALWAYS_DENY.remove(site);
        if (kept) save();
    }

    /** Every question waiting, oldest first. */
    public static List<Question> waiting() {
        return new ArrayList<>(WAITING);
    }

    /** What is told of each new question, to ask it its own way; null for nothing. */
    public static void prompt(@Nullable Consumer<Question> asks) {
        prompt = asks;
    }

    /** For the network: the server is gone, with its answers and questions. */
    public static void disconnected() {
        SESSION_ALLOW.clear();
        SESSION_DENY.clear();
        WAITING.clear();
    }

    /** Keeps the lasting answers somewhere else, as a test does. */
    public static void storage(CgConfigStorage kept) {
        storage = kept;
        loaded = false;
        ALWAYS_ALLOW.clear();
        ALWAYS_DENY.clear();
        disconnected();
    }

    private static CgConfigStorage kept() {
        if (storage == null) {
            storage = new CgLocalConfigStorage(CgGameDirectory.game().resolve("config").resolve("crystalgraphics"));
        }
        return storage;
    }

    private static void load() {
        if (loaded) return;
        loaded = true;
        try {
            Kept read = kept().read(FILE, Kept.CODEC);
            if (read == null) return;
            ALWAYS_ALLOW.addAll(read.allow);
            ALWAYS_DENY.addAll(read.deny);
        } catch (RuntimeException unreadable) {
            LOG.warn("{} does not read, so every site is asked again: {}", FILE, unreadable.getMessage());
        }
    }

    private static void save() {
        if (!kept().isWritable()) return;
        kept().write(FILE, Kept.CODEC, new Kept(new ArrayList<>(ALWAYS_ALLOW), new ArrayList<>(ALWAYS_DENY)));
    }
}
