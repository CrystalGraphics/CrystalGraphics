package com.crystalgraphics.world.placement.server;

import com.crystalgraphics.net.CgPeer;
import com.crystalgraphics.world.placement.CgPlacement;

import javax.annotation.Nullable;

/**
 * A server's say over where players may place things, for a claim or protection mod. Asked for every place and move, of
 * every kind.
 *
 * <pre>{@code
 * CgPlacedRequests.policy((peer, player, at) -> claims.mayBuild(player, at.x(), at.z()) ? null : "claimed");
 * }</pre>
 */
@FunctionalInterface
public interface CgPlacementPolicy {

    /** Null to allow it, else the code the player's request fails with. Server thread. */
    @Nullable
    String deny(CgPeer peer, Object player, CgPlacement at);
}
