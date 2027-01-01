package com.crystalgraphics.world.placement.session;

import com.crystalgraphics.job.reply.CgReply;
import com.crystalgraphics.world.placement.CgPlacement;

/**
 * What placing does. The reply may take a round trip; a failed one keeps the thing in hand with the error's code.
 *
 * <pre>{@code
 * CgPlacementTarget here = at -> {
 *     CgQuadComponent sign = scene.quad(at.width(), at.height(), look).at(at.x(), at.y(), at.z()).spawn();
 *     return CgReply.of(new CgPlaced() {
 *         public void move(CgPlacement to) { sign.at(to.x(), to.y(), to.z()); }
 *         public void remove() { sign.remove(); }
 *     });
 * };
 * }</pre>
 */
@FunctionalInterface
public interface CgPlacementTarget {
    CgReply<CgPlaced> place(CgPlacement at);
}
