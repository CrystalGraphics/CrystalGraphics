package com.crystalgraphics.media;

import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.job.CgJobLane;
import com.crystalgraphics.media.youtube.CgYouTube;
import com.crystalgraphics.media.youtube.CgYouTubeVideo;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;

import javax.annotation.Nullable;

/**
 * Kinds of {@link CgMediaRef} that must be looked up before they play: which site a lookup reaches, so the player can
 * be asked about it first, and where the video then is. {@code youtube} is here already, through the player's yt-dlp.
 *
 * <pre>{@code
 * // at mod init, on both sides: a worker does the lookup, and only after the player agreed to twitch.tv
 * CgMediaResolvers.register("twitch", "twitch.tv", ref -> playlistOf(ref.value()));
 *
 * party.play(CgMediaRef.custom("twitch", "somebody"));
 * }</pre>
 *
 * <ul>
 *   <li>What a lookup answers is fetched by this machine, from a public address only.</li>
 *   <li>Register a scheme on the server too, or a player's typed {@code twitch:somebody} is not read as one.</li>
 * </ul>
 */
public final class CgMediaResolvers {

    /** Where it plays from, and what its player is given before it starts, such as captions. */
    public record Found(String url, Consumer<CgMediaPlayer> prepare) {

        public static Found at(String url) {
            return new Found(url, player -> {
            });
        }
    }

    private record Resolver(String host, Function<CgMediaRef, CompletableFuture<Found>> lookup) {
    }

    private static final Map<String, Resolver> RESOLVERS = new ConcurrentHashMap<>();

    static {
        registerAsync("youtube", "youtube.com", CgMediaResolvers::youtube);
    }

    private CgMediaResolvers() {
    }

    /** {@code lookup} runs on a worker and answers a web address, or throws. */
    public static void register(String scheme, String host, Function<CgMediaRef, String> lookup) {
        registerAsync(scheme, host, ref -> CompletableFuture.supplyAsync(() -> Found.at(lookup.apply(ref)),
                CgJob.executor(CgJobLane.BACKGROUND)));
    }

    /** For a lookup that already answers later. */
    public static void registerAsync(String scheme, String host, Function<CgMediaRef, CompletableFuture<Found>> lookup) {
        RESOLVERS.put(scheme, new Resolver(host, lookup));
    }

    public static boolean knows(String scheme) {
        return RESOLVERS.containsKey(scheme);
    }

    /** The site a lookup of {@code ref} reaches, or null for a kind that needs none. */
    @Nullable
    public static String hostOf(CgMediaRef ref) {
        Resolver resolver = resolver(ref);
        return resolver == null ? null : resolver.host;
    }

    /** Looks {@code ref} up: only once the player agreed to {@link #hostOf}. */
    public static CompletableFuture<Found> resolve(CgMediaRef ref) {
        Resolver resolver = resolver(ref);
        if (resolver == null) {
            CompletableFuture<Found> none = new CompletableFuture<>();
            none.completeExceptionally(new IllegalStateException("nothing here plays " + ref.scheme() + " links"));
            return none;
        }
        return resolver.lookup.apply(ref);
    }

    @Nullable
    private static Resolver resolver(CgMediaRef ref) {
        return switch (ref.kind()) {
            case YOUTUBE -> RESOLVERS.get("youtube");
            case CUSTOM -> RESOLVERS.get(ref.scheme());
            default -> null;
        };
    }

    /**
     * The picture that stands for {@code ref} before anything has looked it up, or empty where only the lookup knows.
     * Fetch it under the same consent as the lookup.
     *
     * <pre>{@code
     * String art = CgMediaResolvers.poster(ref);   // "https://i.ytimg.com/vi/<id>/maxresdefault.jpg"
     * }</pre>
     */
    public static String poster(CgMediaRef ref) {
        return ref.kind() == CgMediaRef.Kind.YOUTUBE
                ? "https://i.ytimg.com/vi/" + ref.value() + "/maxresdefault.jpg" : "";
    }

    private static CompletableFuture<Found> youtube(CgMediaRef ref) {
        CompletableFuture<Found> found = new CompletableFuture<>();
        if (!CgYouTube.installed()) {
            found.completeExceptionally(new IllegalStateException(
                    "YouTube needs yt-dlp on this computer: " + CgYouTube.INSTALL));
            return found;
        }
        CgYouTube.look("https://youtu.be/" + ref.value())
                .then(video -> found.complete(new Found(video.best(), player -> {
                    captions(player, video);
                    player.poster(poster(ref));
                })))
                .onError(error -> found.completeExceptionally(new IllegalStateException(error.detail())));
        return found;
    }

    private static void captions(CgMediaPlayer player, CgYouTubeVideo video) {
        player.title(video.title());
        player.author(video.channel());
        player.authorPicture(video.avatar());
        for (CgYouTubeVideo.Caption caption : video.captions()) {
            player.addTextTrackOnDemand(() -> CgYouTube.captions(caption), caption.language(), caption.label());
        }
    }
}
