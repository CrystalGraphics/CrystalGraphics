package com.crystalgraphics.media.party;

import com.crystalgraphics.media.CgMedia;
import com.crystalgraphics.net.CgPeer;
import com.crystalgraphics.net.CgPermission;
import com.crystalgraphics.net.object.CgAnchor;
import com.crystalgraphics.net.object.CgNetBehaviour;
import com.crystalgraphics.net.object.CgNetCall;
import com.crystalgraphics.net.object.CgNetCommand;
import com.crystalgraphics.net.object.CgNetField;
import com.crystalgraphics.net.object.CgNetObject;
import com.crystalgraphics.net.object.CgNetType;
import com.crystalgraphics.platform.world.CgPermissions;
import com.crystalgraphics.serialization.CgCodecs;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;

import javax.annotation.Nullable;

/**
 * Watching together: a film the server keeps the time of, that every client who sees it plays in step, late arrivals
 * included. The server says what plays and where it is; each client opens it for itself and keeps by the server's clock,
 * a little faster or slower when slightly out, by a seek when far out.
 *
 * <p>Both sides, once, at mod init:</p>
 * <pre>{@code
 * CgWatchParty.install();
 * }</pre>
 *
 * <p>Server:</p>
 * <pre>{@code
 * CgWatchParty party = CgWatchParty.spawn(CgAnchor.at(level, x, y, z), player);   // player may drive it
 * party.load("https://example.com/film.m3u8");
 * party.queue("https://example.com/next.mp4");
 * party.pause();
 * party.seek(90);
 * }</pre>
 *
 * <p>Client: put a screen on what arrives, and ask the server to change it:</p>
 * <pre>{@code
 * CgWatchParty.onPlayer((party, player) -> screens.put(party, CgMediaScreen.of(player.media()).show(material, "_MainTex")),
 *         party -> screens.remove(party).close());
 *
 * CgWatchParty.askPlaying(object, false);   // refused unless the sender may drive it
 * CgWatchParty.askSeek(object, 90);
 * }</pre>
 *
 * <ul>
 *   <li>May drive it: its owner, whoever has {@link #CONTROL} (operators unless a permission mod says otherwise), or
 *       anyone where {@link #anyone} is on.</li>
 *   <li>An address comes from the server, so a client opens it as {@code CgMedia.openFromServer} allows: no files of
 *       the player's, and no headers.</li>
 *   <li>At the end of one, the next in the queue starts when somebody who may drive it has watched it end.</li>
 * </ul>
 */
public final class CgWatchParty {

    public static final CgPermission CONTROL = CgPermission.define("crystalgraphics:media.party")
            .defaultsTo(CgPermissions.Level.OPERATORS).describedAs("Drive any watch party").build();

    /* The longest address and queue a client may ask for */
    private static final int MOST_ADDRESS = 2048, MOST_QUEUED = 100;

    private static final CgNetField<String> URL = CgNetField.of("url", CgCodecs.STRING);
    private static final CgNetField<Boolean> PLAYING = CgNetField.ofBool("playing");
    /* Where it was at the server's millisecond AT */
    private static final CgNetField<Double> POSITION = CgNetField.ofDouble("position");
    private static final CgNetField<Long> AT = CgNetField.ofLong("at");
    private static final CgNetField<Float> SPEED = CgNetField.ofFloat("speed");
    private static final CgNetField<List<String>> QUEUE = CgNetField.of("queue", CgCodecs.listOf(CgCodecs.STRING));
    private static final CgNetField<Boolean> ANYONE = CgNetField.ofBool("anyone");

    /* Anyone who sees it may send: mayDrive says whose are acted on */
    private static final CgNetCommand<Boolean> SET_PLAYING = CgNetCommand.of("playing", CgCodecs.BOOL).fromAnyViewer();
    private static final CgNetCommand<Double> SEEK = CgNetCommand.of("seek", CgCodecs.DOUBLE).fromAnyViewer();
    private static final CgNetCommand<Float> SET_SPEED = CgNetCommand.of("speed", CgCodecs.FLOAT).fromAnyViewer();
    private static final CgNetCommand<String> ADD = CgNetCommand.of("add", CgCodecs.STRING).fromAnyViewer();
    /* Carries the address that was playing, so that many saying so move on once */
    private static final CgNetCommand<String> NEXT = CgNetCommand.of("next", CgCodecs.STRING).fromAnyViewer();
    private static final CgNetCall<Long, Long> TIME = CgNetCall.of("time", CgCodecs.LONG, CgCodecs.LONG).fromAnyViewer();

    public static final CgNetType<CgNetObject> TYPE = CgNetType.define("crystalgraphics:watch_party")
            .fields(URL, SPEED, POSITION, AT, PLAYING, QUEUE, ANYONE)
            .commands(SET_PLAYING, SEEK, SET_SPEED, ADD, NEXT).calls(TIME).range(96).build();

    private static LongSupplier serverMillis = () -> System.nanoTime() / 1_000_000;
    private static LongSupplier clientMillis = () -> System.nanoTime() / 1_000_000;
    private static Function<String, CgWatchedPlayer> players = url -> CgWatchedPlayer.of(CgMedia.openFromServer(url));
    private static BiConsumer<CgNetObject, CgWatchedPlayer> opened = (party, player) -> { };
    private static Consumer<CgNetObject> closed = party -> { };
    private static boolean installed;

    private final CgNetObject object;

    private CgWatchParty(CgNetObject object) {
        this.object = object;
    }

    // ── Both sides ───────────────────────────────────────────────────────────

    /** Declares the type's handlers; at mod init on both sides, before anybody connects. */
    public static synchronized void install() {
        if (installed) return;
        installed = true;
        TYPE.onCommand(SET_PLAYING, (party, sender, playing) -> {
            if (playing != null) of(party).playing(playing);
        });
        TYPE.onCommand(SEEK, (party, sender, seconds) -> {
            if (seconds != null && seconds >= 0 && !seconds.isInfinite()) of(party).seek(seconds);
        });
        TYPE.onCommand(SET_SPEED, (party, sender, times) -> {
            if (times != null && times >= 0.25f && times <= 4f) of(party).speed(times);
        });
        TYPE.onCommand(ADD, (party, sender, url) -> {
            if (url != null && !url.isEmpty() && url.length() <= MOST_ADDRESS) of(party).queue(url);
        });
        TYPE.onCommand(NEXT, (party, sender, was) -> {
            if (party.get(URL).equals(was)) of(party).next();
        });
        TYPE.onCall(TIME, (party, sender, sent, reply) -> reply.ok(serverMillis.getAsLong()));
        for (CgNetCommand<?> command : new CgNetCommand<?>[] {SET_PLAYING, SEEK, SET_SPEED, ADD, NEXT}) {
            TYPE.allow(command, CgWatchParty::mayDrive);
        }
        TYPE.onClient(Viewer::new);
    }

    private static boolean mayDrive(CgNetObject party, CgPeer sender) {
        return party.getBool(ANYONE) || sender.id().equals(party.owner()) || CONTROL.has(sender);
    }

    // ── Server ───────────────────────────────────────────────────────────────

    /** A party with nothing playing, at {@code anchor}; {@code owner}, a player or an id, may drive it. */
    public static CgWatchParty spawn(CgAnchor anchor, @Nullable Object owner) {
        CgNetObject object = TYPE.spawn(anchor).set(URL, "").setFloat(SPEED, 1f).set(QUEUE, Collections.emptyList());
        if (owner != null) object.owner(owner);
        return new CgWatchParty(object.start());
    }

    /** The party an object of {@link #TYPE} is. */
    public static CgWatchParty of(CgNetObject object) {
        return new CgWatchParty(object);
    }

    public CgNetObject object() {
        return object;
    }

    /** Lets anyone who sees it drive it. */
    public CgWatchParty anyone(boolean on) {
        object.setBool(ANYONE, on);
        return this;
    }

    /** Plays {@code url} from its start, now; the queue is left. */
    public CgWatchParty load(String url) {
        object.set(URL, url);
        at(0);
        object.setBool(PLAYING, true);
        return this;
    }

    /** After what plays and what is already waiting; with nothing playing, now. */
    public CgWatchParty queue(String url) {
        if (object.get(URL).isEmpty()) return load(url);
        List<String> waiting = new ArrayList<>(object.get(QUEUE));
        if (waiting.size() >= MOST_QUEUED) return this;
        waiting.add(url);
        object.set(QUEUE, waiting);
        return this;
    }

    /** The next in the queue, or nothing. */
    public CgWatchParty next() {
        List<String> waiting = new ArrayList<>(object.get(QUEUE));
        if (waiting.isEmpty()) {
            object.set(URL, "");
            object.setBool(PLAYING, false);
            return this;
        }
        String url = waiting.remove(0);
        object.set(QUEUE, waiting);
        return load(url);
    }

    public CgWatchParty play() {
        return playing(true);
    }

    public CgWatchParty pause() {
        return playing(false);
    }

    private CgWatchParty playing(boolean on) {
        if (object.getBool(PLAYING) == on) return this;
        at(position());
        object.setBool(PLAYING, on);
        return this;
    }

    public CgWatchParty seek(double seconds) {
        at(seconds);
        return this;
    }

    public CgWatchParty speed(float times) {
        at(position());
        object.setFloat(SPEED, times);
        return this;
    }

    private void at(double seconds) {
        object.setDouble(POSITION, seconds);
        object.setLong(AT, serverMillis.getAsLong());
    }

    public String url() {
        return object.get(URL);
    }

    public boolean playing() {
        return object.getBool(PLAYING);
    }

    public List<String> queued() {
        return object.get(QUEUE);
    }

    /** Server: where the film is now, in seconds. */
    public double position() {
        return position(serverMillis.getAsLong());
    }

    private double position(long now) {
        double from = object.getDouble(POSITION);
        return object.getBool(PLAYING) ? from + (now - object.getLong(AT)) / 1000.0 * object.getFloat(SPEED) : from;
    }

    // ── Client ───────────────────────────────────────────────────────────────

    /** Told of each party's player as it opens, and when it is gone, for a screen to be put on it and taken off. */
    public static void onPlayer(BiConsumer<CgNetObject, CgWatchedPlayer> open, Consumer<CgNetObject> close) {
        opened = open;
        closed = close;
    }

    /** What opens an address a server named: {@code CgMedia.openFromServer} unless changed. */
    public static void playersFrom(Function<String, CgWatchedPlayer> source) {
        players = source;
    }

    /** Asks the server to play or pause; refused unless the sender may drive it. */
    public static void askPlaying(CgNetObject party, boolean playing) {
        party.send(SET_PLAYING, playing);
    }

    public static void askSeek(CgNetObject party, double seconds) {
        party.send(SEEK, seconds);
    }

    public static void askSpeed(CgNetObject party, float times) {
        party.send(SET_SPEED, times);
    }

    public static void askQueue(CgNetObject party, String url) {
        party.send(ADD, url);
    }

    public static void askNext(CgNetObject party) {
        party.send(NEXT, party.get(URL));
    }

    /* For a test: a server and its clients in one VM, on clocks of their own */
    static void clocks(LongSupplier server, LongSupplier client) {
        serverMillis = server;
        clientMillis = client;
    }

    /* One client's copy: its player, its guess at the server's clock, and the correcting */
    private static final class Viewer implements CgNetBehaviour {
        /* The server is asked the time every ASK ticks; the quickest of the last SAMPLES answers is believed */
        private static final int ASK = 100, SAMPLES = 8;

        private final CgNetObject object;
        private final CgWatchSync sync = new CgWatchSync();
        private final long[] trips = new long[SAMPLES], offsets = new long[SAMPLES];
        private int answers, ticks;
        @Nullable
        private CgWatchedPlayer player;
        private String url = "";
        private boolean finished;

        private Viewer(CgNetObject object) {
            this.object = object;
        }

        @Override
        public void spawned(CgNetObject o, float age) {
            open();
        }

        @Override
        public void tick(CgNetObject o) {
            // Quickly at first, for a few samples to choose between
            if (ticks % (answers < 3 ? 5 : ASK) == 0) askTime();
            ticks++;
            if (!object.get(URL).equals(url)) open();
            if (player == null || answers == 0) return;
            keep(player);
        }

        private void keep(CgWatchedPlayer player) {
            boolean playing = object.getBool(PLAYING);
            double expected = of(object).position(clientMillis.getAsLong() + offset());
            double duration = player.duration();
            if (duration > 0 && expected >= duration) {
                if (player.ended() && !finished) {
                    finished = true;
                    askNext(object);
                }
                return;
            }
            finished = false;
            float speed = object.getFloat(SPEED);
            if (!playing) {
                if (!player.paused()) player.pause();
                if (player.steady() && Math.abs(expected - player.currentTime()) > CgWatchSync.SETTLE) player.seek(expected);
                return;
            }
            if (player.paused()) {
                player.seek(expected);
                player.play();
                sync.reset();
                return;
            }
            if (!player.steady()) return;
            CgWatchSync.Correction c = sync.correct(expected - player.currentTime(), speed);
            // A seek lands late by what it takes, which the next correction sees
            if (c.seek()) player.seek(expected);
            player.speed(c.rate());
        }

        private void askTime() {
            long sent = clientMillis.getAsLong();
            object.call(TIME, sent).then(server -> {
                long now = clientMillis.getAsLong(), trip = now - sent;
                int at = answers++ % SAMPLES;
                trips[at] = trip;
                // The answer was read half a round trip ago
                offsets[at] = server + trip / 2 - now;
            });
        }

        private long offset() {
            int best = 0;
            for (int i = 1; i < Math.min(answers, SAMPLES); i++) {
                if (trips[i] < trips[best]) best = i;
            }
            return offsets[best];
        }

        private void open() {
            close();
            url = object.get(URL);
            finished = false;
            sync.reset();
            if (url.isEmpty()) return;
            player = players.apply(url);
            opened.accept(object, player);
        }

        private void close() {
            if (player == null) return;
            closed.accept(object);
            player.release();
            player = null;
        }

        @Override
        public void despawned(CgNetObject o, boolean killed) {
            close();
        }
    }
}
