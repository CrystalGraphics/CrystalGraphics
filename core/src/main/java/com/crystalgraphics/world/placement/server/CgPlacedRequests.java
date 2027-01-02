package com.crystalgraphics.world.placement.server;

import com.crystalgraphics.collision.CgCollisionWorld;
import com.crystalgraphics.job.reply.CgPendingReply;
import com.crystalgraphics.job.reply.CgReply;
import com.crystalgraphics.net.CgNetwork;
import com.crystalgraphics.net.CgPeer;
import com.crystalgraphics.net.CgPermission;
import com.crystalgraphics.net.CgRequest;
import com.crystalgraphics.net.object.CgNetObject;
import com.crystalgraphics.net.protocol.CgProtocolConnection;
import com.crystalgraphics.platform.world.CgEntityQuery;
import com.crystalgraphics.platform.world.CgPlayers;
import com.crystalgraphics.serialization.CgCodec;
import com.crystalgraphics.serialization.CgCodecs;
import com.crystalgraphics.world.CgEntityQueries;
import com.crystalgraphics.world.CgWorldQueries;
import com.crystalgraphics.world.placement.CgPlacement;
import com.crystalgraphics.world.placement.CgPlacementRules;
import com.crystalgraphics.world.placement.CgVerdict;
import com.crystalgraphics.world.placement.session.CgPlaced;
import com.crystalgraphics.world.placement.solve.CgPlacements;

import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import javax.annotation.Nullable;

/**
 * Placing, moving and removing things a player owns on a server: the server checks who may, how many, where and how
 * often, then the kind makes its own net object.
 *
 * <pre>{@code
 * static final CgPlacedRequests<String> SIGNS = CgPlacedRequests.define("mymod:sign", CgCodecs.STRING, new Signs());
 *
 * // Client: a hold's target, and what is done to one later
 * CgPlacementSession.pick(rules).target(at -> SIGNS.place(at, "Hello")).start();
 * SIGNS.move(id, elsewhere).onError(e -> say(e.code()));
 * SIGNS.remove(id);
 * }</pre>
 *
 * <ul>
 *   <li>Declare on both sides, before a world is joined.</li>
 *   <li>A server without the mod fails every request with {@code UNSUPPORTED}.</li>
 * </ul>
 */
public final class CgPlacedRequests<A> {

    /** The codes a request fails with, besides a {@link CgPlacementPolicy}'s own. */
    public static final String PERMISSION = "permission", LIMIT = "limit", REFUSED = "refused", BUSY = "busy";

    /** One sort of placed thing, as its server makes and changes it. */
    public interface Kind<A> {
        CgPermission permission();

        CgPlacementRules rules();

        /** How many {@code peer} may own at once. */
        int most(CgPeer peer);

        /** Every one on this server. */
        List<CgNetObject> placed();

        /** Makes it, owned by {@code peer}, for a placement already checked. */
        CgNetObject place(CgPeer peer, Object player, CgPlacement at, A with);

        /** Moves it; false where this one cannot go. */
        boolean move(CgNetObject thing, CgPlacement to);

        void remove(CgNetObject thing);

        /** Who may move or remove it. */
        default boolean manages(CgPeer peer, CgNetObject thing) {
            return peer.id().equals(thing.owner());
        }
    }

    private record Place<A>(CgPlacement at, A with) {}

    private record Move(int id, CgPlacement at) {}

    /* How many changes a player may ask for at once, and how fast that refills */
    private static final double BURST = 6, A_SECOND = 2;

    private static final List<CgPlacementPolicy> POLICIES = new CopyOnWriteArrayList<>();

    private final Kind<A> kind;
    private final CgRequest<Place<A>, Integer> place;
    private final CgRequest<Move, Boolean> move;
    private final CgRequest<Integer, Boolean> remove;
    // Server thread: each player's allowance left, and when it was last taken from. By their entity, so a login starts full
    private final Map<Object, double[]> allowance = new WeakHashMap<>();

    private CgPlacedRequests(String name, CgCodec<A> with, Kind<A> kind) {
        this.kind = kind;
        CgCodec<Place<A>> placing = CgCodecs.record(
                CgCodecs.field("p", CgPlacement.CODEC, Place::at),
                CgCodecs.field("w", with, Place::with),
                Place::new);
        CgCodec<Move> moving = CgCodecs.record(
                CgCodecs.field("i", CgCodecs.INT, Move::id),
                CgCodecs.field("p", CgPlacement.CODEC, Move::at),
                Move::new);
        place = CgRequest.toServer(name + "/place", placing, CgCodecs.INT);
        move = CgRequest.toServer(name + "/move", moving, CgCodecs.BOOL);
        remove = CgRequest.toServer(name + "/remove", CgCodecs.INT, CgCodecs.BOOL);
        place.onServer((peer, asked, reply) -> {
            String why = asked == null ? REFUSED : check(peer, asked.at());
            if (why == null && kind.placed().stream().filter(thing -> peer.id().equals(thing.owner())).count()
                    >= kind.most(peer)) why = LIMIT;
            if (why != null) {
                reply.fail(why);
                return;
            }
            reply.ok(kind.place(peer, CgPlayers.player(peer.id()), asked.at(), asked.with()).id());
        });
        move.onServer((peer, asked, reply) -> {
            CgNetObject thing = asked == null ? null : managed(peer, asked.id());
            String why = thing == null ? REFUSED : check(peer, asked.at());
            if (why == null && !kind.move(thing, asked.at())) why = REFUSED;
            if (why == null) reply.ok(true);
            else reply.fail(why);
        });
        remove.onServer((peer, id, reply) -> {
            CgNetObject thing = id == null ? null : managed(peer, id);
            if (thing == null) {
                reply.fail(REFUSED);
                return;
            }
            kind.remove(thing);
            reply.ok(true);
        });
    }

    public static <A> CgPlacedRequests<A> define(String name, CgCodec<A> with, Kind<A> kind) {
        return new CgPlacedRequests<>(name, with, kind);
    }

    /** Adds a server's say over every placement. */
    public static void policy(CgPlacementPolicy policy) {
        POLICIES.add(policy);
    }

    /** Asks for one at {@code at}; the answer moves and removes it. Client. */
    public CgReply<CgPlaced> place(CgPlacement at, A with) {
        return place(CgNetwork.client(), at, with);
    }

    /** {@link #place(CgPlacement, Object)} over a connection of the caller's: a test's client. */
    public CgReply<CgPlaced> place(@Nullable CgProtocolConnection<Object> server, CgPlacement at, A with) {
        CgPendingReply<CgPlaced> made = new CgPendingReply<>(null);
        place.ask(server, new Place<>(at, with))
                .then(id -> made.resolve(placed(id)))
                .onError(made::fail);
        return made;
    }

    /** The one whose net object is {@code id}, for one already up. Client. */
    public CgPlaced placed(int id) {
        return new CgPlaced() {
            @Override
            public void move(CgPlacement to) {
                CgPlacedRequests.this.move(id, to);
            }

            @Override
            public void remove() {
                CgPlacedRequests.this.remove(id);
            }
        };
    }

    public CgReply<Boolean> move(int id, CgPlacement to) {
        return move(CgNetwork.client(), id, to);
    }

    public CgReply<Boolean> move(@Nullable CgProtocolConnection<Object> server, int id, CgPlacement to) {
        return move.ask(server, new Move(id, to));
    }

    public CgReply<Boolean> remove(int id) {
        return remove(CgNetwork.client(), id);
    }

    public CgReply<Boolean> remove(@Nullable CgProtocolConnection<Object> server, int id) {
        return remove.ask(server, id);
    }

    @Nullable
    private CgNetObject managed(CgPeer peer, int id) {
        for (CgNetObject thing : kind.placed()) {
            if (thing.id() == id) return kind.manages(peer, thing) ? thing : null;
        }
        return null;
    }

    /* Null where this player may put it there now, else why not */
    @Nullable
    private String check(CgPeer peer, @Nullable CgPlacement at) {
        if (!kind.permission().has(peer)) return PERMISSION;
        Object player = CgPlayers.player(peer.id());
        if (player != null && !take(player)) return BUSY;
        double[] stands = new double[3];
        if (at == null || !at.finite() || player == null || !CgEntityQueries.position(player, stands)) return REFUSED;
        CgCollisionWorld world = CgCollisionWorld.of(CgWorldQueries.of(player), CgEntityQuery.NONE);
        if (CgPlacements.check(at, world, kind.rules(), stands[0], stands[1], stands[2]) != CgVerdict.OK) {
            return REFUSED;
        }
        for (CgPlacementPolicy policy : POLICIES) {
            String why = policy.deny(peer, player, at);
            if (why != null) return why;
        }
        return null;
    }

    private boolean take(Object player) {
        double now = System.nanoTime() / 1e9;
        double[] has = allowance.computeIfAbsent(player, fresh -> new double[] {BURST, now});
        has[0] = Math.min(BURST, has[0] + (now - has[1]) * A_SECOND);
        has[1] = now;
        if (has[0] < 1) return false;
        has[0]--;
        return true;
    }
}
