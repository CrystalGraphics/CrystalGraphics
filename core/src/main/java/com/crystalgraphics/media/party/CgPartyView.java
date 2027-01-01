package com.crystalgraphics.media.party;

import com.crystalgraphics.api.material.CgMaterialInstance;
import com.crystalgraphics.media.CgMediaPlayer;
import com.crystalgraphics.media.CgMediaQuality;
import com.crystalgraphics.media.CgMediaRef;
import com.crystalgraphics.media.CgMediaResolvers;
import com.crystalgraphics.media.CgMediaScreen;
import com.crystalgraphics.media.CgMediaTrust;
import com.crystalgraphics.net.object.CgNetBehaviour;
import com.crystalgraphics.net.object.CgNetObject;
import com.crystalgraphics.storage.web.CgWebException;
import com.crystalgraphics.storage.web.CgWebUrl;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import javax.annotation.Nullable;

/**
 * One client's copy of a party: its player, what it is waiting on, and the keeping in step. Client thread.
 *
 * <pre>{@code
 * view.status();          // ASKING: the player has not agreed to the site yet
 * view.answer(true, CgMediaTrust.Scope.SERVER);
 * view.media();           // the player, once there is one: its volume and subtitles are this player's own
 * view.pause();           // asks the server, which refuses unless this player may drive it
 * view.play("https://youtu.be/dQw4w9WgXcQ");
 * }</pre>
 */
public final class CgPartyView implements CgNetBehaviour {

    public enum Status {
        /** Nothing is playing. */
        IDLE,
        /** Waiting for the player to agree to {@link #host}. */
        ASKING,
        /** The player said no. */
        REFUSED,
        /** Finding where the video is, or asking the server for it. */
        LOOKING,
        OPEN,
        /** It will not play: {@link #message} says why. */
        FAILED
    }

    /* The server is asked the time every ASK ticks; the quickest of the last SAMPLES answers is believed */
    private static final int ASK = 100, SAMPLES = 8;
    /* A stall that leaves it further out than this is made up at once */
    private static final double AFTER_STALL = 0.25;
    private static final double MOST_LEAD = 3;

    private final CgNetObject object;
    private final CgWatchSync sync = new CgWatchSync();
    private final long[] trips = new long[SAMPLES], offsets = new long[SAMPLES];
    private final List<Consumer<CgMediaPlayer>> opened = new ArrayList<>();
    private int answers, ticks, generation, revision = -1;

    @Nullable
    private CgWatchedPlayer player;
    private Status status = Status.IDLE;
    private String message = "", host = "";
    @Nullable
    private CgMediaTrust.Question question;
    @Nullable
    private CompletableFuture<CgMediaResolvers.Found> looking;
    private boolean reportedReady, reportedEnd, stalled, sought;
    private long soughtAt;
    private double lead;
    private boolean dormant, hidden;
    private float volume = 1;
    private CgMediaScreen custom;
    private CgMaterialInstance customMaterial;
    private String customSampler = "";

    CgPartyView(CgNetObject object) {
        this.object = object;
    }

    // ── For a screen or a control ────────────────────────────────────────────

    public CgNetObject object() {
        return object;
    }

    public CgMediaRef ref() {
        return timeline().ref();
    }

    public Status status() {
        return status;
    }

    /** Why it is refused or failed; empty otherwise. */
    public String message() {
        return message;
    }

    /** The site asked about, while {@link Status#ASKING} or {@link Status#REFUSED}. */
    public String host() {
        return host;
    }

    @Nullable
    public CgMediaPlayer media() {
        return player == null ? null : player.media();
    }

    /** Told of the player of each video as it opens, and of the one open now. */
    public CgPartyView onPlayer(Consumer<CgMediaPlayer> listener) {
        opened.add(listener);
        CgMediaPlayer now = media();
        if (now != null) listener.accept(now);
        return this;
    }

    /* How far behind the server this player is, in seconds; NaN with nothing playing */
    double drift() {
        CgMediaPlayer media = media();
        CgPartyTimeline timeline = timeline();
        if (media == null || answers == 0 || !timeline.playing()) return Double.NaN;
        return timeline.positionAt(CgWatchParties.clientMillis.getAsLong() + offset()) - media.currentTime();
    }

    /** What plays after this one, in order. */
    public List<CgMediaRef> queued() {
        List<CgMediaRef> queued = object.get(CgWatchParty.QUEUE);
        return queued == null ? List.of() : queued;
    }

    /** The screens the server gave this party. */
    public List<CgScreenSpec> screens() {
        List<CgScreenSpec> screens = object.get(CgWatchParty.SCREENS);
        return screens == null ? List.of() : screens;
    }

    /**
     * Puts the video on {@code material}'s sampler {@code name}, for each video as it opens: a screen of your own shape,
     * heard from the party's anchor.
     */
    public CgPartyView show(CgMaterialInstance material, String name) {
        customMaterial = material;
        customSampler = name;
        showCustom();
        return this;
    }

    /** This player's own loudness, 0 to 1: nobody else's changes. */
    public CgPartyView volume(float loudness) {
        volume = Math.max(0, Math.min(1, loudness));
        if (media() != null) media().volume(volume);
        return this;
    }

    /* The tallest quality no taller than lines, kept; 0 leaves it to the connection. Of the video playing now */
    void quality(int lines) {
        CgMediaPlayer media = media();
        if (media == null) return;
        List<CgMediaQuality> offered = media.qualities();
        int best = -1, lowest = -1;
        for (int i = 0; i < offered.size(); i++) {
            int height = offered.get(i).height();
            if (lowest < 0 || height < offered.get(lowest).height()) lowest = i;
            if (height <= lines && (best < 0 || height > offered.get(best).height())) best = i;
        }
        media.quality(lines == 0 ? -1 : best >= 0 ? best : lowest);
    }

    public float volume() {
        return volume;
    }

    /** Takes this party's screen away for this player alone, sound and all. */
    public CgPartyView hidden(boolean hide) {
        hidden = hide;
        dormant(hide);
        return this;
    }

    public boolean hidden() {
        return hidden;
    }

    /* Holds no player while dormant: too far to be worth one, or hidden */
    void dormant(boolean asleep) {
        if (dormant == asleep) return;
        dormant = asleep;
        if (asleep) {
            close();
            status = Status.IDLE;
        } else {
            revision = -1;
        }
    }

    private void showCustom() {
        CgMediaPlayer media = media();
        if (customMaterial == null || media == null) return;
        if (custom != null) custom.close();
        custom = CgMediaScreen.of(media).show(customMaterial, customSampler)
                .speaker(object.x(), object.y(), object.z());
    }

    /** The player's answer to {@link Status#ASKING}; also lets a refused one change their mind. */
    public void answer(boolean allow, CgMediaTrust.Scope scope) {
        if (status == Status.ASKING && question != null) {
            question.answer(allow, scope);
        } else if (status == Status.REFUSED && allow) {
            CgMediaTrust.forget(host);
            CgMediaTrust.decide(host, true, scope == CgMediaTrust.Scope.ONCE ? CgMediaTrust.Scope.SERVER : scope);
            open();
        }
    }

    public void play() {
        drive("play", 0);
    }

    public void pause() {
        drive("pause", 0);
    }

    public void seek(double seconds) {
        drive("seek", seconds);
    }

    public void speed(float times) {
        drive("speed", times);
    }

    public void skip() {
        drive("skip", 0);
    }

    /** Asks for what {@code text} names to play now, as {@link CgMediaRef#parse} reads it. */
    public void play(String text) {
        object.send(CgWatchParty.PLAY, text);
    }

    public void queue(String text) {
        object.send(CgWatchParty.ADD, text);
    }

    /** Asks for {@code ref} at {@code index} of the queue, 0 being next. */
    public void queue(int index, CgMediaRef ref) {
        object.send(CgWatchParty.EDIT, new CgWatchParty.QueueEdit(-1, index, ref));
    }

    /** Asks for the entry {@link #queued} has at {@code from} to be moved to {@code to}, counted without it. */
    public void move(int from, int to) {
        List<CgMediaRef> waiting = queued();
        if (from >= 0 && from < waiting.size()) {
            object.send(CgWatchParty.EDIT, new CgWatchParty.QueueEdit(from, to, waiting.get(from)));
        }
    }

    /** Asks to play the entry {@link #queued} has at {@code index} now, dropping those ahead of it. */
    public void jump(int index) {
        entry(index, CgWatchParty.QueueEdit.PLAYS);
    }

    /** Asks to take the entry {@link #queued} has at {@code index} out of the queue. */
    public void remove(int index) {
        entry(index, CgWatchParty.QueueEdit.REMOVES);
    }

    private void entry(int index, int what) {
        List<CgMediaRef> waiting = queued();
        if (index >= 0 && index < waiting.size()) {
            object.send(CgWatchParty.EDIT, new CgWatchParty.QueueEdit(index, what, waiting.get(index)));
        }
    }

    /** Asks for what {@code text} names to be put up, waiting for a {@link #play()}. */
    public void cue(String text) {
        object.send(CgWatchParty.CUE, text);
    }

    /** Whether what is up has not been started: a screen shows its picture, and a play begins it. */
    public boolean waiting() {
        CgPartyTimeline timeline = timeline();
        return !timeline.ref().isNone() && !timeline.playing() && timeline.position() == 0;
    }

    private void drive(String what, double value) {
        object.send(CgWatchParty.DRIVE, new CgWatchParty.Drive(timeline().revision(), what, value));
    }

    // ── The object's ─────────────────────────────────────────────────────────

    @Override
    public void spawned(CgNetObject o, float age) {
        CgWatchParties.joined(this);
        open();
    }

    @Override
    public void despawned(CgNetObject o, boolean killed) {
        close();
        CgWatchParties.left(this);
    }

    @Override
    public void tick(CgNetObject o) {
        // Quickly at first, for a few samples to choose between
        if (ticks % (answers < 3 ? 5 : ASK) == 0) askTime();
        ticks++;
        if (dormant) return;
        if (timeline().revision() != revision) open();
        if (looking != null && looking.isDone()) found();
        if (player == null) return;
        String failure = player.failure();
        if (failure != null) {
            fail(failure);
            return;
        }
        if (answers > 0) keep(player);
    }

    // ── Opening ──────────────────────────────────────────────────────────────

    private CgPartyTimeline timeline() {
        CgPartyTimeline now = object.get(CgWatchParty.TIMELINE);
        return now == null ? CgPartyTimeline.IDLE : now;
    }

    private void open() {
        close();
        CgPartyTimeline timeline = timeline();
        revision = timeline.revision();
        message = "";
        host = "";
        CgMediaRef ref = timeline.ref();
        int mine = generation;
        switch (ref.kind()) {
            case NONE -> status = Status.IDLE;
            case ASSET -> make(ref, ref.value());
            case WEB -> trusted(ref, siteOf(ref.value()), () -> make(ref, ref.value()));
            case YOUTUBE, CUSTOM -> {
                String site = CgMediaResolvers.hostOf(ref);
                if (site == null) {
                    fail("nothing here plays " + ref.scheme() + " links");
                    return;
                }
                trusted(ref, site, () -> {
                    status = Status.LOOKING;
                    looking = CgMediaResolvers.resolve(ref);
                });
            }
            case RELAYED, HOSTED -> {
                status = Status.LOOKING;
                object.call(CgWatchParty.OPEN, revision).then(mirrored -> {
                    if (mine != generation) return;
                    if (!mirrored.isEmpty()) trusted(ref, siteOf(mirrored), () -> make(ref, mirrored));
                    else make(ref, ref.kind() == CgMediaRef.Kind.HOSTED ? ref.toString() : ref.value());
                }).onError(error -> {
                    if (mine == generation) fail(error.code());
                });
            }
        }
    }

    private static String siteOf(String url) {
        try {
            return CgWebUrl.parse(url).host();
        } catch (CgWebException bad) {
            return url;
        }
    }

    private void trusted(CgMediaRef ref, String site, Runnable then) {
        int mine = generation;
        host = site;
        status = Status.ASKING;
        question = CgMediaTrust.ask(site, ref, () -> {
            if (mine != generation) return;
            question = null;
            then.run();
        }, () -> {
            if (mine != generation) return;
            question = null;
            status = Status.REFUSED;
            message = "not loaded from " + site;
        });
    }

    private void found() {
        CompletableFuture<CgMediaResolvers.Found> done = looking;
        looking = null;
        CgMediaResolvers.Found found;
        try {
            found = done.join();
        } catch (RuntimeException failed) {
            Throwable why = failed.getCause() != null ? failed.getCause() : failed;
            fail(why.getMessage());
            return;
        }
        make(ref(), found.url());
        CgMediaPlayer media = media();
        if (media != null) found.prepare().accept(media);
    }

    private void make(CgMediaRef ref, String url) {
        try {
            player = CgWatchParties.players.apply(ref, url);
        } catch (RuntimeException failed) {
            fail(failed.getMessage());
            return;
        }
        status = Status.OPEN;
        CgMediaPlayer media = player.media();
        if (media != null) {
            media.volume(volume);
            for (Consumer<CgMediaPlayer> listener : opened) listener.accept(media);
            showCustom();
        }
    }

    private void fail(String why) {
        drop();
        status = Status.FAILED;
        message = why == null ? "it would not play" : why;
    }

    private void drop() {
        if (custom != null) custom.close();
        custom = null;
        if (player != null) player.release();
        player = null;
    }

    private void close() {
        generation++;
        if (question != null) question.cancel();
        question = null;
        looking = null;
        drop();
        sync.reset();
        reportedReady = reportedEnd = stalled = sought = false;
    }

    // ── Keeping in step ──────────────────────────────────────────────────────

    private void keep(CgWatchedPlayer player) {
        CgPartyTimeline timeline = timeline();
        long now = CgWatchParties.clientMillis.getAsLong() + offset();
        double duration = player.duration();
        // A live stream has one place: where it is
        if (Double.isInfinite(duration)) {
            if (timeline.playing() == player.paused()) {
                if (timeline.playing()) player.play();
                else player.pause();
            }
            return;
        }
        boolean steady = player.steady();
        if (steady && duration > 0 && !reportedReady) {
            reportedReady = true;
            object.send(CgWatchParty.REPORT, new CgWatchParty.Report(revision, false, duration));
        }
        double expected = timeline.positionAt(now);
        if (duration > 0 && expected >= duration) {
            // One that arrived after the end never plays it, and says so all the same, or the party stays there
            if (!reportedEnd && (player.ended() || steady && expected > duration + 1)) {
                reportedEnd = true;
                object.send(CgWatchParty.REPORT, new CgWatchParty.Report(revision, true, duration));
            }
            return;
        }
        reportedEnd = false;
        // Paused, or a start still ahead: stand where it will go from
        if (!timeline.playing() || now < timeline.at()) {
            if (!player.paused()) player.pause();
            if (steady && Math.abs(expected - player.currentTime()) > CgWatchSync.SETTLE) seek(player, expected, false);
            return;
        }
        if (player.paused()) {
            seek(player, expected, true);
            player.play();
            sync.reset();
            return;
        }
        if (!steady) {
            stalled = true;
            return;
        }
        if (sought) {
            sought = false;
            lead = Math.min(MOST_LEAD, (CgWatchParties.clientMillis.getAsLong() - soughtAt) / 1000.0);
        }
        double drift = expected - player.currentTime();
        CgWatchSync.Correction correction = sync.correct(drift, timeline.rate());
        boolean behind = stalled && Math.abs(drift) > AFTER_STALL;
        stalled = false;
        if (correction.seek() || behind) seek(player, expected, true);
        player.speed(correction.rate());
    }

    /* A seek lands as late as it takes, so a playing one is aimed that far ahead */
    private void seek(CgWatchedPlayer player, double to, boolean playing) {
        player.seek(playing ? to + lead * timeline().rate() : to);
        sought = playing;
        soughtAt = CgWatchParties.clientMillis.getAsLong();
    }

    private void askTime() {
        long sent = CgWatchParties.clientMillis.getAsLong();
        object.call(CgWatchParty.TIME, sent).then(server -> {
            long now = CgWatchParties.clientMillis.getAsLong(), trip = now - sent;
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
}
