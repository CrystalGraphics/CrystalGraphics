package com.crystalgraphics.media.party;

import com.crystalgraphics.api.material.CgMaterial;
import com.crystalgraphics.media.CgMediaRef;
import com.crystalgraphics.media.CgMediaTrust;
import com.crystalgraphics.platform.input.CgKeyBindings;
import com.crystalgraphics.platform.input.CgKeyCodes;
import com.crystalgraphics.render.precache.CgPipelineList;
import com.crystalgraphics.net.CgNetwork;
import com.crystalgraphics.net.CgPeer;
import com.crystalgraphics.net.CgPermission;
import com.crystalgraphics.net.object.CgAnchor;
import com.crystalgraphics.net.object.CgNetBehaviour;
import com.crystalgraphics.net.object.CgNetCall;
import com.crystalgraphics.net.object.CgNetCommand;
import com.crystalgraphics.net.object.CgNetField;
import com.crystalgraphics.net.object.CgNetObject;
import com.crystalgraphics.net.object.CgNetType;
import com.crystalgraphics.net.protocol.CgProtocolConnection;
import com.crystalgraphics.platform.world.CgPermissions;
import com.crystalgraphics.serialization.CgCodec;
import com.crystalgraphics.serialization.CgCodecs;
import com.crystalgraphics.storage.web.CgWebRoute;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import javax.annotation.Nullable;

/**
 * Watching together: a video the server keeps the time of, that every player who sees the party plays in step, late
 * arrivals included. The server says what plays and where it is, and never carries the video: each client fetches it,
 * once its player agrees. The one exception is a file only the server has ({@link CgMediaRef#hosted}).
 *
 * <p>Server, and nothing else is needed:</p>
 * <pre>{@code
 * CgWatchParty party = CgWatchParty.create(CgAnchor.at(level, x, y, z)).owner(player).spawn();
 * party.play(CgMediaRef.parse("https://youtu.be/dQw4w9WgXcQ"));
 * party.queue(CgMediaRef.web("https://example.com/next.mp4"));
 * party.pause();
 * party.seek(90);
 * party.skip();
 * }</pre>
 *
 * <p>Who may drive it, what may be queued, and hearing what happens:</p>
 * <pre>{@code
 * CgWatchParty party = CgWatchParty.create(anchor)
 *         .control(CgPartyControl.EVERYONE)
 *         .accepts((player, ref) -> ref.kind() == CgMediaRef.Kind.YOUTUBE)
 *         .startTogether(Duration.ofSeconds(8))   // wait, that long at most, for everyone to have it ready
 *         .persisted()                            // saved with the world
 *         .spawn();
 * party.onFinished(ref -> reward(party));
 * party.onRefused((player, why) -> log(player, why));
 * }</pre>
 *
 * <p>Client code is only for what the engine does not draw itself: {@link CgWatchParties}.</p>
 *
 * <ul>
 *   <li>May drive it: whoever {@link #control} says (its owner unless set), and whoever has {@link #CONTROL}.</li>
 *   <li>What a player asks to queue is checked against the server's {@link CgMediaConfig} and {@code accepts}; what
 *       your code queues, against the config alone, and refused with an {@link IllegalArgumentException}.</li>
 *   <li>A saved party comes back paused, with its control but without your lambdas: give them back in
 *       {@link #onRestored}.</li>
 * </ul>
 */
public final class CgWatchParty {

    public static final CgPermission CONTROL = CgPermission.define("crystalgraphics:media.party")
            .defaultsTo(CgPermissions.Level.OPERATORS).describedAs("Drive any watch party").build();

    static final int MOST_QUEUED = 100;
    /* Server milliseconds without hearing from a client before it no longer counts as watching */
    private static final long GONE_MILLIS = 15_000;
    /* The margin between everyone being ready and the start, for the word to reach them */
    private static final long LEAD_MILLIS = 300;

    private static final Logger LOG = LogManager.getLogger("CrystalGraphics");

    static final CgNetField<CgPartyTimeline> TIMELINE = CgNetField.of("timeline", CgPartyTimeline.CODEC).persisted();
    static final CgNetField<List<CgMediaRef>> QUEUE =
            CgNetField.of("queue", CgCodecs.listOf(CgMediaRef.CODEC)).persisted();
    static final CgNetField<List<CgScreenSpec>> SCREENS =
            CgNetField.of("screens", CgCodecs.listOf(CgScreenSpec.CODEC)).persisted();
    private static final CgNetField<String> MODE = CgNetField.of("control", CgCodecs.STRING).serverOnly().persisted();
    private static final CgNetField<Long> TOGETHER = CgNetField.ofLong("together").serverOnly().persisted();
    /* Where a saved party was, written as it plays: the clock its timeline is on does not outlive the server */
    private static final CgNetField<Double> RESUME = CgNetField.ofDouble("resume").serverOnly().persisted();

    record Drive(int revision, String what, double value) {
        static final CgCodec<Drive> CODEC = CgCodecs.record(
                CgCodecs.field("v", CgCodecs.INT, Drive::revision),
                CgCodecs.field("w", CgCodecs.STRING, Drive::what),
                CgCodecs.field("x", CgCodecs.DOUBLE, Drive::value),
                Drive::new);
    }

    /* One change to the queue: from -1 puts ref at `to`, to PLAYS plays it, REMOVES drops it; otherwise it is moved */
    record QueueEdit(int from, int to, CgMediaRef ref) {
        static final int PLAYS = -1, REMOVES = -2;

        static final CgCodec<QueueEdit> CODEC = CgCodecs.record(
                CgCodecs.field("f", CgCodecs.INT, QueueEdit::from),
                CgCodecs.field("t", CgCodecs.INT, QueueEdit::to),
                CgCodecs.field("r", CgMediaRef.CODEC, QueueEdit::ref),
                QueueEdit::new);
    }

    /* What a client found: it has it ready, or it ended; and how long it is */
    record Report(int revision, boolean ended, double seconds) {
        static final CgCodec<Report> CODEC = CgCodecs.record(
                CgCodecs.field("v", CgCodecs.INT, Report::revision),
                CgCodecs.field("e", CgCodecs.BOOL, Report::ended),
                CgCodecs.field("s", CgCodecs.DOUBLE, Report::seconds),
                Report::new);
    }

    /* Anyone who sees it may send: mayDrive says whose are acted on */
    static final CgNetCommand<Drive> DRIVE = CgNetCommand.of("drive", Drive.CODEC).fromAnyViewer();
    static final CgNetCommand<String> PLAY = CgNetCommand.of("play", CgCodecs.STRING).fromAnyViewer();
    static final CgNetCommand<String> ADD = CgNetCommand.of("add", CgCodecs.STRING).fromAnyViewer();
    static final CgNetCommand<String> CUE = CgNetCommand.of("cue", CgCodecs.STRING).fromAnyViewer();
    static final CgNetCommand<QueueEdit> EDIT = CgNetCommand.of("edit", QueueEdit.CODEC).fromAnyViewer();
    static final CgNetCommand<Report> REPORT = CgNetCommand.of("report", Report.CODEC).fromAnyViewer();
    static final CgNetCall<Long, Long> TIME = CgNetCall.of("time", CgCodecs.LONG, CgCodecs.LONG).fromAnyViewer();
    /* Asks to be let at what plays: the mirror's address, or empty for the reference itself */
    static final CgNetCall<Integer, String> OPEN = CgNetCall.of("open", CgCodecs.INT, CgCodecs.STRING).fromAnyViewer();

    public static final CgNetType<CgNetObject> TYPE = type("crystalgraphics:watch_party").build();
    /** A party saved with the world. */
    public static final CgNetType<CgNetObject> SAVED = type("crystalgraphics:saved_watch_party").persisted().build();

    static LongSupplier serverMillis = () -> System.nanoTime() / 1_000_000;

    private static final List<Consumer<CgWatchParty>> RESTORED = new CopyOnWriteArrayList<>();
    private static boolean installed;

    /* What the server keeps beside a party, gone with it */
    private static final class State {
        CgPartyControl control = CgPartyControl.OWNER;
        BiPredicate<CgPeer, CgMediaRef> accepts = (player, ref) -> true;
        final List<Consumer<CgMediaRef>> finished = new ArrayList<>();
        final List<BiConsumer<CgPeer, String>> refused = new ArrayList<>();
        final Map<UUID, Long> watching = new HashMap<>();
        final Set<UUID> ready = new HashSet<>(), ended = new HashSet<>();
    }

    private final CgNetObject object;

    private CgWatchParty(CgNetObject object) {
        this.object = object;
    }

    private static CgNetType.Builder<CgNetObject> type(String name) {
        return CgNetType.define(name)
                .fields(SCREENS, TIMELINE, QUEUE, MODE, TOGETHER, RESUME)
                .commands(DRIVE, PLAY, ADD, CUE, EDIT, REPORT)
                .calls(TIME, OPEN).range(96);
    }

    // ── Install ──────────────────────────────────────────────────────────────

    /** The engine's, as the network installs, on both sides. */
    public static synchronized void install() {
        if (installed) return;
        installed = true;
        CgMediaHosting.install();
        CgScreenRequests.install();
        handlers(TYPE);
        handlers(SAVED);
    }

    private static void handlers(CgNetType<CgNetObject> type) {
        type.onCommand(DRIVE, (party, sender, drive) -> of(party).drive(sender, drive));
        type.onCommand(PLAY, (party, sender, text) -> of(party).asked(sender, text, PLAY));
        type.onCommand(ADD, (party, sender, text) -> of(party).asked(sender, text, ADD));
        type.onCommand(CUE, (party, sender, text) -> of(party).asked(sender, text, CUE));
        type.onCommand(EDIT, (party, sender, edit) -> of(party).edit(sender, edit));
        type.onCommand(REPORT, (party, sender, report) -> of(party).reported(sender, report));
        type.onCall(TIME, (party, sender, sent, reply) -> {
            of(party).state().watching.put(sender.id(), serverMillis.getAsLong());
            reply.ok(serverMillis.getAsLong());
        });
        type.onCall(OPEN, (party, sender, revision, reply) -> of(party).open(sender, revision, reply));
        type.onServer(object -> new CgNetBehaviour() {
            private int ticks;

            @Override
            public void spawned(CgNetObject o, float age) {
                if (o.local() == null) of(o).restored();
            }

            @Override
            public void tick(CgNetObject o) {
                if (++ticks % 20 == 0) of(o).secondly();
            }
        });
        type.onClient(CgPartyView::new);
    }

    /** Engine side, the world's precache: the screens' materials. */
    public static void precache(CgPipelineList list) {
        list.add(CgMaterial.load(CgPartyScreens.LIT), false);
    }

    /** The key that agrees to what the nearest screen asks. Client, before the loader registers keys. */
    public static void declareKeys() {
        CgKeyBindings.declare("crystalgraphics:media_allow", CgKeyCodes.KEY_J, "crystalgraphics:keys",
                () -> CgPartyScreens.answer(true, CgMediaTrust.Scope.SERVER));
    }

    /** The network's share of a server tick: what hosted files send. */
    public static void serverTick() {
        CgMediaHosting.serverTick();
    }

    /** The network's share of a client tick: asks for the hosted pieces readers want. */
    public static void clientTick() {
        CgHostedSource.Link.GAME.tick();
        CgPartyScreens.tick();
    }

    // ── Server ───────────────────────────────────────────────────────────────

    /** A party at {@code anchor}, with nothing playing until it is spawned and told to. */
    public static Builder create(CgAnchor anchor) {
        return new Builder(anchor);
    }

    public static final class Builder {
        private final CgAnchor anchor;
        @Nullable
        private Object owner;
        private CgPartyControl control = CgPartyControl.OWNER;
        private BiPredicate<CgPeer, CgMediaRef> accepts = (player, ref) -> true;
        private boolean persisted;
        private long together;
        private double range;
        private final List<CgScreenSpec> screens = new ArrayList<>();

        private Builder(CgAnchor anchor) {
            this.anchor = anchor;
        }

        /** A player or their id. */
        public Builder owner(@Nullable Object playerOrId) {
            owner = playerOrId;
            return this;
        }

        public Builder control(CgPartyControl who) {
            control = Objects.requireNonNull(who, "who");
            return this;
        }

        public Builder accepts(BiPredicate<CgPeer, CgMediaRef> filter) {
            accepts = Objects.requireNonNull(filter, "filter");
            return this;
        }

        /** A screen every client draws; may be said more than once. */
        public Builder screen(CgScreenSpec screen) {
            screens.add(Objects.requireNonNull(screen, "screen"));
            return this;
        }

        public Builder persisted() {
            persisted = true;
            return this;
        }

        /** Each video starts once every watcher has it ready, or after {@code atMost}. Off unless said. */
        public Builder startTogether(Duration atMost) {
            together = atMost.toMillis();
            return this;
        }

        /** How near a player must be to see it, in blocks: 96 unless said. */
        public Builder range(double blocks) {
            range = blocks;
            return this;
        }

        public CgWatchParty spawn() {
            install();
            CgNetObject object = (persisted ? SAVED : TYPE).spawn(anchor)
                    .set(SCREENS, List.copyOf(screens))
                    .set(TIMELINE, CgPartyTimeline.IDLE)
                    .set(QUEUE, Collections.emptyList())
                    .set(MODE, control == CgPartyControl.OPERATORS ? "operators"
                            : control == CgPartyControl.EVERYONE ? "everyone" : "owner")
                    .setLong(TOGETHER, together)
                    .setDouble(RESUME, 0);
            if (owner != null) object.owner(owner);
            if (range > 0) object.range(range);
            State state = new State();
            state.control = control;
            state.accepts = accepts;
            object.local(state);
            return new CgWatchParty(object.start());
        }
    }

    /** The party an object of {@link #TYPE} or {@link #SAVED} is. */
    public static CgWatchParty of(CgNetObject object) {
        return new CgWatchParty(object);
    }

    /** Every party now on the server. */
    public static List<CgWatchParty> all() {
        List<CgWatchParty> all = new ArrayList<>();
        TYPE.forEach(object -> all.add(of(object)));
        SAVED.forEach(object -> all.add(of(object)));
        return all;
    }

    /** {@code restored} hears each saved party as it comes back, to be given what is not saved. At mod init. */
    public static void onRestored(Consumer<CgWatchParty> restored) {
        RESTORED.add(restored);
    }

    public CgNetObject object() {
        return object;
    }

    /** Plays {@code ref} from its start, now; the queue is left. */
    public CgWatchParty play(CgMediaRef ref) {
        check(ref);
        set(ref);
        return this;
    }

    /** Puts {@code ref} up at its start, waiting for a play: nobody's screen moves until one comes. */
    public CgWatchParty cue(CgMediaRef ref) {
        check(ref);
        set(ref, false);
        return this;
    }

    /** After what plays and what is already waiting; with nothing playing, now. */
    public CgWatchParty queue(CgMediaRef ref) {
        check(ref);
        add(ref);
        return this;
    }

    /** {@code ref} at {@code index} of the queue, 0 being next; with nothing playing, up now. */
    public CgWatchParty queue(int index, CgMediaRef ref) {
        check(ref);
        if (current().isNone()) add(ref);
        else insert(index, ref);
        return this;
    }

    /**
     * The queue's entry at {@code from} to {@code to}, counted without it.
     *
     * <pre>{@code
     * party.move(party.queued().size() - 1, 0);   // the last one plays next
     * }</pre>
     */
    public CgWatchParty move(int from, int to) {
        List<CgMediaRef> waiting = new ArrayList<>(object.get(QUEUE));
        if (from < 0 || from >= waiting.size()) return this;
        CgMediaRef moved = waiting.remove(from);
        waiting.add(Math.max(0, Math.min(to, waiting.size())), moved);
        object.set(QUEUE, waiting);
        return this;
    }

    /** Takes the entry at {@code index} out of the queue. */
    public CgWatchParty remove(int index) {
        List<CgMediaRef> waiting = new ArrayList<>(object.get(QUEUE));
        if (index < 0 || index >= waiting.size()) return this;
        waiting.remove(index);
        object.set(QUEUE, waiting);
        return this;
    }

    /** Plays the queue's entry at {@code index} now; those ahead of it are dropped, as skipping to it would. */
    public CgWatchParty jump(int index) {
        List<CgMediaRef> waiting = new ArrayList<>(object.get(QUEUE));
        if (index < 0 || index >= waiting.size()) return this;
        CgMediaRef next = waiting.get(index);
        object.set(QUEUE, new ArrayList<>(waiting.subList(index + 1, waiting.size())));
        set(next);
        return this;
    }

    private void insert(int index, CgMediaRef ref) {
        List<CgMediaRef> waiting = new ArrayList<>(object.get(QUEUE));
        if (waiting.size() >= MOST_QUEUED) return;
        waiting.add(Math.max(0, Math.min(index, waiting.size())), ref);
        object.set(QUEUE, waiting);
    }

    private void edit(CgPeer sender, @Nullable QueueEdit edit) {
        if (edit == null || !mayDrive(sender)) return;
        if (edit.from() < 0) {
            CgMediaRef ref = edit.ref();
            if (ref.isNone()) return;
            String why = refusal(sender, ref);
            if (why != null) refuse(sender, why);
            else if (current().isNone()) set(ref, false);
            else insert(edit.to(), ref);
            return;
        }
        // The queue may have moved on under the viewer's hand: the link says which entry was meant
        List<CgMediaRef> waiting = object.get(QUEUE);
        int from = edit.from() < waiting.size() && waiting.get(edit.from()).equals(edit.ref())
                ? edit.from() : waiting.indexOf(edit.ref());
        if (from < 0) return;
        if (edit.to() == QueueEdit.PLAYS) jump(from);
        else if (edit.to() == QueueEdit.REMOVES) remove(from);
        else move(from, edit.to());
    }

    /** The next in the queue, or nothing. */
    public CgWatchParty skip() {
        List<CgMediaRef> waiting = new ArrayList<>(object.get(QUEUE));
        CgMediaRef next = waiting.isEmpty() ? CgMediaRef.NONE : waiting.remove(0);
        object.set(QUEUE, waiting);
        set(next);
        return this;
    }

    public CgWatchParty play() {
        return playing(true);
    }

    public CgWatchParty pause() {
        return playing(false);
    }

    public CgWatchParty seek(double seconds) {
        timeline(timeline().seek(Math.max(0, seconds), serverMillis.getAsLong()));
        return this;
    }

    public CgWatchParty speed(float times) {
        timeline(timeline().rate(Math.max(0.25f, Math.min(4f, times)), serverMillis.getAsLong()));
        return this;
    }

    public CgWatchParty screen(CgScreenSpec screen) {
        List<CgScreenSpec> now = new ArrayList<>(object.get(SCREENS));
        now.add(Objects.requireNonNull(screen, "screen"));
        object.set(SCREENS, now);
        return this;
    }

    public CgWatchParty clearScreens() {
        object.set(SCREENS, Collections.emptyList());
        return this;
    }

    public CgWatchParty control(CgPartyControl who) {
        state().control = Objects.requireNonNull(who, "who");
        object.set(MODE, who == CgPartyControl.OPERATORS ? "operators" : who == CgPartyControl.EVERYONE ? "everyone" : "owner");
        return this;
    }

    public CgWatchParty accepts(BiPredicate<CgPeer, CgMediaRef> filter) {
        state().accepts = Objects.requireNonNull(filter, "filter");
        return this;
    }

    /** Told of each video that played to its end. */
    public CgWatchParty onFinished(Consumer<CgMediaRef> finished) {
        state().finished.add(finished);
        return this;
    }

    /** Told who asked to queue something that was refused, and why. */
    public CgWatchParty onRefused(BiConsumer<CgPeer, String> refused) {
        state().refused.add(refused);
        return this;
    }

    public void despawn() {
        object.despawn();
    }

    public CgMediaRef current() {
        return timeline().ref();
    }

    public boolean playing() {
        return timeline().playing();
    }

    public float speed() {
        return timeline().rate();
    }

    public List<CgMediaRef> queued() {
        return object.get(QUEUE);
    }

    /** Server: where the video is now, in seconds. */
    public double position() {
        return timeline().positionAt(serverMillis.getAsLong());
    }

    // ── What arrives ─────────────────────────────────────────────────────────

    boolean mayDrive(CgPeer peer) {
        return state().control.mayDrive(object, peer) || CONTROL.has(peer);
    }

    private void drive(CgPeer sender, @Nullable Drive drive) {
        if (drive == null || drive.revision() != timeline().revision() || !mayDrive(sender)) return;
        double value = drive.value();
        if (Double.isNaN(value) || Double.isInfinite(value)) return;
        switch (drive.what()) {
            case "play" -> play();
            case "pause" -> pause();
            case "seek" -> seek(value);
            case "speed" -> speed((float) value);
            case "skip" -> skip();
            default -> {
            }
        }
    }

    void asked(CgPeer sender, @Nullable String text, CgNetCommand<String> asked) {
        if (text == null || text.length() > CgMediaRef.MAX_LENGTH + 16 || !mayDrive(sender)) return;
        CgMediaRef ref;
        try {
            ref = CgMediaRef.parse(text);
        } catch (IllegalArgumentException bad) {
            refuse(sender, bad.getMessage());
            return;
        }
        if (ref.isNone()) return;
        String why = refusal(sender, ref);
        if (why != null) {
            refuse(sender, why);
            return;
        }
        LOG.info("Media: {} {} {}", sender.name(), asked == PLAY ? "plays" : asked == CUE ? "puts up" : "queues", ref);
        // A viewer's link onto an empty screen waits too: only a play starts it
        if (asked == PLAY) set(ref);
        else if (asked == CUE || current().isNone()) set(ref, false);
        else add(ref);
    }

    @Nullable
    private String refusal(CgPeer sender, CgMediaRef ref) {
        String why = CgMediaConfig.current().refuses(ref);
        if (why == null && ref.kind() == CgMediaRef.Kind.HOSTED && CgMediaHosting.file(ref.value()) == null
                && CgMediaConfig.current().mirror().isBlank()) {
            why = "no such file on the server: " + ref.value();
        }
        if (why == null && !state().accepts.test(sender, ref)) why = "not something this screen plays";
        return why;
    }

    private void refuse(CgPeer sender, String why) {
        LOG.info("Media: refused {}: {}", sender.name(), why);
        for (BiConsumer<CgPeer, String> refused : state().refused) refused.accept(sender, why);
    }

    private void reported(CgPeer sender, @Nullable Report report) {
        CgPartyTimeline now = timeline();
        if (report == null || report.revision() != now.revision()) return;
        State state = state();
        if (now.ref().kind() == CgMediaRef.Kind.HOSTED) measured(now.ref().value(), report.seconds());
        long time = serverMillis.getAsLong();
        state.watching.put(sender.id(), time);
        if (!report.ended()) {
            state.ready.add(sender.id());
            // Everyone has it: no need to wait out the rest of the time allowed
            if (now.playing() && now.at() > time + LEAD_MILLIS && state.ready.containsAll(state.watching.keySet())) {
                timeline(new CgPartyTimeline(now.ref(), true, now.position(), time + LEAD_MILLIS, now.rate(), now.revision()));
            }
            return;
        }
        // One who may drive it says it ended; with none of them watching, most of those who are
        if (!mayDrive(sender)) {
            state.ended.add(sender.id());
            if (aDriverWatches() || state.ended.size() * 2 <= state.watching.size()) return;
        }
        CgMediaRef finished = now.ref();
        skip();
        for (Consumer<CgMediaRef> listener : state.finished) listener.accept(finished);
    }

    private boolean aDriverWatches() {
        for (UUID id : state().watching.keySet()) {
            if (id.equals(object.owner())) return true;
        }
        return false;
    }

    private void measured(String path, double seconds) {
        if (!CgMediaConfig.current().mirror().isBlank()) return;
        int fits = CgMediaHosting.measured(path, seconds);
        if (fits < state().watching.size()) {
            LOG.warn("Media: {} fits about {} viewers in {} Mbit/s, and {} are watching. Put the media folder on a web host "
                            + "and set mirror in config/crystalgraphics/media.toml", path, fits,
                    CgMediaConfig.current().uploadMbit(), state().watching.size());
        }
    }

    private void open(CgPeer sender, Integer revision, CgNetCall.Reply<String> reply) {
        CgPartyTimeline now = timeline();
        if (revision == null || revision != now.revision()) {
            reply.fail("crystalgraphics/media_changed");
            return;
        }
        CgProtocolConnection<Object> connection = CgNetwork.forPlayer(sender.id());
        CgMediaConfig config = CgMediaConfig.current();
        CgMediaRef ref = now.ref();
        String why = config.refuses(ref);
        if (why != null || connection == null) {
            reply.fail(why != null ? why : "not connected");
            return;
        }
        switch (ref.kind()) {
            case RELAYED -> {
                CgWebRoute.allow(connection, Collections.singletonList(ref.value()));
                reply.ok("");
            }
            case HOSTED -> {
                String mirrored = config.mirrored(ref.value());
                if (mirrored == null) CgMediaHosting.grant(connection, ref.value());
                reply.ok(mirrored == null ? "" : mirrored);
            }
            default -> reply.ok("");
        }
    }

    // ── Keeping ──────────────────────────────────────────────────────────────

    CgPartyTimeline timeline() {
        CgPartyTimeline now = object.get(TIMELINE);
        return now == null ? CgPartyTimeline.IDLE : now;
    }

    private void timeline(CgPartyTimeline next) {
        object.set(TIMELINE, next);
    }

    private State state() {
        State state = object.local();
        if (state == null) object.local(state = new State());
        return state;
    }

    private void check(CgMediaRef ref) {
        String why = CgMediaConfig.current().refuses(ref);
        if (why != null) throw new IllegalArgumentException(why + ": " + ref);
    }

    private CgWatchParty playing(boolean on) {
        CgPartyTimeline now = timeline();
        if (now.playing() == on || now.ref().isNone()) return this;
        // From its start, with the same moment's grace as a new one, so all begin together
        long lead = on && now.position() == 0 ? object.getLong(TOGETHER) : 0;
        timeline(now.playing(on, serverMillis.getAsLong() + lead));
        return this;
    }

    private void set(CgMediaRef ref) {
        set(ref, true);
    }

    private void set(CgMediaRef ref, boolean playing) {
        State state = state();
        state.ready.clear();
        state.ended.clear();
        long start = serverMillis.getAsLong() + (ref.isNone() ? 0 : object.getLong(TOGETHER));
        CgPartyTimeline next = timeline().next(ref, start);
        timeline(playing ? next : next.playing(false, start));
        object.setDouble(RESUME, 0);
    }

    private void add(CgMediaRef ref) {
        if (current().isNone()) {
            set(ref);
            return;
        }
        List<CgMediaRef> waiting = new ArrayList<>(object.get(QUEUE));
        if (waiting.size() >= MOST_QUEUED) return;
        waiting.add(ref);
        object.set(QUEUE, waiting);
    }

    private void restored() {
        State state = state();
        String mode = object.get(MODE);
        state.control = "operators".equals(mode) ? CgPartyControl.OPERATORS
                : "everyone".equals(mode) ? CgPartyControl.EVERYONE : CgPartyControl.OWNER;
        CgPartyTimeline was = timeline();
        timeline(new CgPartyTimeline(was.ref(), false, object.getDouble(RESUME), serverMillis.getAsLong(), was.rate(),
                was.revision() + 1));
        for (Consumer<CgWatchParty> listener : RESTORED) listener.accept(this);
    }

    private void secondly() {
        long now = serverMillis.getAsLong();
        state().watching.values().removeIf(heard -> now - heard > GONE_MILLIS);
        if (!timeline().ref().isNone()) object.setDouble(RESUME, position());
    }
}
