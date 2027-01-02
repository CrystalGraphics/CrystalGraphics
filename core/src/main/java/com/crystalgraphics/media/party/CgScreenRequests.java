package com.crystalgraphics.media.party;

import com.crystalgraphics.job.reply.CgReply;
import com.crystalgraphics.media.CgMediaRef;
import com.crystalgraphics.net.CgPeer;
import com.crystalgraphics.net.CgPermission;
import com.crystalgraphics.net.object.CgAnchor;
import com.crystalgraphics.net.object.CgNetObject;
import com.crystalgraphics.platform.world.CgPermissions;
import com.crystalgraphics.serialization.CgCodec;
import com.crystalgraphics.serialization.CgCodecs;
import com.crystalgraphics.world.placement.CgPlacement;
import com.crystalgraphics.world.placement.CgPlacementRules;
import com.crystalgraphics.world.placement.server.CgPlacedRequests;
import com.crystalgraphics.world.placement.session.CgPlaced;

import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nullable;

/**
 * Screens players place from their own client, with no command: each a saved watch party its player owns.
 *
 * <pre>{@code
 * CgPlacementSession.pick(rules)
 *         .target(at -> CgScreenRequests.place(at, video, queued, 12.5, true))
 *         .start();
 *
 * CgScreenRequests.SCREENS.move(view.object().id(), elsewhere);   // the owner's, later
 * CgScreenRequests.SCREENS.remove(view.object().id());
 * }</pre>
 */
public final class CgScreenRequests {

    public static final CgPermission PLACE = CgPermission.define("crystalgraphics:media.place")
            .defaultsTo(CgPermissions.Level.OPERATORS).describedAs("Place a video screen").build();

    /* How far from themself a player may put one, and from where it was first made move it: viewers hear of it from there */
    private static final float REACH = 48;

    /** What a new screen plays; an empty {@code video} for an empty screen. */
    public record Video(String video, List<String> queue, double at, boolean playing) {
        static final CgCodec<Video> CODEC = CgCodecs.record(
                CgCodecs.field("v", CgCodecs.STRING, Video::video),
                CgCodecs.field("q", CgCodecs.listOf(CgCodecs.STRING), Video::queue),
                CgCodecs.field("a", CgCodecs.DOUBLE, Video::at),
                CgCodecs.field("p", CgCodecs.BOOL, Video::playing),
                Video::new);
    }

    public static final CgPlacedRequests<Video> SCREENS =
            CgPlacedRequests.define("crystalgraphics:media/screen", Video.CODEC, new Screens());

    private CgScreenRequests() {
    }

    /** Asks for a screen at {@code at} showing {@code video} from {@code seconds}, {@code queued} after it. Client. */
    public static CgReply<CgPlaced> place(CgPlacement at, @Nullable CgMediaRef video, List<CgMediaRef> queued,
                                          double seconds, boolean playing) {
        List<String> queue = new ArrayList<>(queued.size());
        for (CgMediaRef each : queued) queue.add(each.toString());
        return SCREENS.place(at, new Video(video == null ? "" : video.toString(), queue, seconds, playing));
    }

    /* Declares the requests: naming the class does it */
    static void install() {
    }

    private static final class Screens implements CgPlacedRequests.Kind<Video> {
        @Override
        public CgPermission permission() {
            return PLACE;
        }

        @Override
        public CgPlacementRules rules() {
            return CgPlacementRules.of(16f / 9).width(0.5f, 32).reach(REACH);
        }

        @Override
        public int most(CgPeer peer) {
            return CgMediaConfig.current().partiesPerPlayer();
        }

        @Override
        public List<CgNetObject> placed() {
            return CgWatchParty.all().stream().map(CgWatchParty::object).toList();
        }

        @Override
        public boolean manages(CgPeer peer, CgNetObject thing) {
            return peer.id().equals(thing.owner()) || CgWatchParty.CONTROL.has(peer);
        }

        @Override
        public CgNetObject place(CgPeer peer, Object player, CgPlacement at, Video video) {
            CgWatchParty party = CgWatchParty.create(CgAnchor.at(player, at.x(), at.y(), at.z())).owner(peer.id())
                    .screen(screen(at, at.x(), at.y(), at.z())).persisted().spawn();
            if (!video.video().isEmpty()) {
                party.asked(peer, video.video(), video.playing() ? CgWatchParty.PLAY : CgWatchParty.CUE);
                int most = Math.min(video.queue().size(), CgWatchParty.MOST_QUEUED);
                for (String each : video.queue().subList(0, most)) party.asked(peer, each, CgWatchParty.ADD);
                if (video.at() > 0 && Double.isFinite(video.at())) party.seek(video.at());
            }
            return party.object();
        }

        @Override
        public boolean move(CgNetObject thing, CgPlacement to) {
            double dx = to.x() - thing.x(), dy = to.y() - thing.y(), dz = to.z() - thing.z();
            CgWatchParty party = of(thing);
            if (party == null || dx * dx + dy * dy + dz * dz > REACH * REACH) return false;
            party.clearScreens().screen(screen(to, thing.x(), thing.y(), thing.z()));
            return true;
        }

        @Override
        public void remove(CgNetObject thing) {
            CgWatchParty party = of(thing);
            if (party != null) party.despawn();
        }

        @Nullable
        private static CgWatchParty of(CgNetObject thing) {
            for (CgWatchParty party : CgWatchParty.all()) {
                if (party.object() == thing) return party;
            }
            return null;
        }

        /* The screen as a party anchored at (x, y, z) carries it */
        private static CgScreenSpec screen(CgPlacement at, double x, double y, double z) {
            return CgScreenSpec.wall(CgScreenSpec.Facing.SOUTH, at.width(), at.height())
                    .at((float) (at.x() - x), (float) (at.y() - y), (float) (at.z() - z))
                    .turned(at.yaw()).tilted(at.pitch());
        }
    }
}
