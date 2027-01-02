package com.crystalgraphics.media.party;

import com.crystalgraphics.media.CgMedia;
import com.crystalgraphics.media.CgMediaRef;
import com.crystalgraphics.settings.CgGraphicsSettings;
import com.crystalgraphics.net.object.CgNetObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import javax.annotation.Nullable;
import com.crystalgraphics.media.CgMediaPlayer;
import java.util.function.Supplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * The parties this client sees. The engine opens, syncs and draws each by itself: this is for a look, a sound or a
 * control of your own.
 *
 * <pre>{@code
 * // a screen of your own shape, on whatever your renderer draws
 * CgWatchParties.onJoin(view -> view.onPlayer(media -> CgMediaScreen.of(media).show(curvedMaterial, "_MainTex")));
 *
 * // a remote control
 * for (CgPartyView view : CgWatchParties.views()) view.pause();
 * }</pre>
 */
public final class CgWatchParties {

    private static final List<CgPartyView> VIEWS = new CopyOnWriteArrayList<>();
    private static final List<Consumer<CgPartyView>> JOINED = new CopyOnWriteArrayList<>();
    private static final List<Consumer<CgPartyView>> LEFT = new CopyOnWriteArrayList<>();

    static LongSupplier clientMillis = () -> System.nanoTime() / 1_000_000;
    @Nullable
    private static CgMediaRef offered;
    @Nullable
    private static Supplier<CgMediaPlayer> offer;
    static BiFunction<CgMediaRef, String, CgWatchedPlayer> players = CgWatchParties::open;

    private CgWatchParties() {
    }

    /** Told of each party as it comes into view, and of those already in it. */
    public static void onJoin(Consumer<CgPartyView> joined) {
        JOINED.add(joined);
        for (CgPartyView view : VIEWS) joined.accept(view);
    }

    public static void onLeave(Consumer<CgPartyView> left) {
        LEFT.add(left);
    }

    public static List<CgPartyView> views() {
        return new ArrayList<>(VIEWS);
    }

    /** This client's view of {@code object}, or null. */
    public static CgPartyView view(CgNetObject object) {
        for (CgPartyView view : VIEWS) {
            if (view.object() == object) return view;
        }
        return null;
    }

    /**
     * What opens a video: {@code url} is where {@code ref} was found to be. The engine's own players unless changed.
     */
    public static void playersFrom(BiFunction<CgMediaRef, String, CgWatchedPlayer> source) {
        players = source;
    }

    /**
     * Offers a player already showing {@code ref}, so that the next party to open it here takes it over rather than
     * loading it again. {@code take} is asked once and gives it up, or answers null where it no longer has one; an
     * offer of a null {@code ref} takes the last one back.
     *
     * <pre>{@code
     * CgWatchParties.offer(ref, myPlayback::give);
     * CgScreenRequests.place(at, ref, List.of(), player.currentTime(), true)
     *         .onError(e -> CgWatchParties.offer(null, null));
     * }</pre>
     */
    public static synchronized void offer(@Nullable CgMediaRef ref, @Nullable Supplier<CgMediaPlayer> take) {
        offered = ref;
        offer = take;
    }

    @Nullable
    private static synchronized CgMediaPlayer taken(CgMediaRef ref) {
        if (offer == null || !ref.equals(offered)) return null;
        Supplier<CgMediaPlayer> take = offer;
        offer(null, null);
        return take.get();
    }

    static void joined(CgPartyView view) {
        VIEWS.add(view);
        for (Consumer<CgPartyView> listener : JOINED) listener.accept(view);
    }

    static void left(CgPartyView view) {
        VIEWS.remove(view);
        for (Consumer<CgPartyView> listener : LEFT) listener.accept(view);
    }

    /* A test's own clock, for a server and its clients in one VM */
    static void clocks(LongSupplier server, LongSupplier client) {
        CgWatchParty.serverMillis = server;
        clientMillis = client;
    }

    /* Back to real time and the engine's players, after a test */
    static void reset() {
        clocks(() -> System.nanoTime() / 1_000_000, () -> System.nanoTime() / 1_000_000);
        players = CgWatchParties::open;
        offer(null, null);
    }

    private static CgWatchedPlayer open(CgMediaRef ref, String url) {
        CgMediaPlayer had = taken(ref);
        if (had != null) return CgWatchedPlayer.of(had);
        int lines = (int) CgGraphicsSettings.MEDIA_QUALITY.get();
        return CgWatchedPlayer.of(switch (ref.kind()) {
            case ASSET -> CgMedia.open(url);
            case RELAYED -> CgMedia.openFromServer(url, lines);
            case HOSTED -> url.startsWith("hosted:")
                    ? CgMedia.openThrough(url, CgHostedSource.Link.GAME::open, lines) : CgMedia.openPublic(url, lines);
            default -> CgMedia.openPublic(url, lines);
        });
    }
}
