package com.crystalgraphics.media.party;

import com.crystalgraphics.net.CgPeer;
import com.crystalgraphics.net.object.CgNetObject;

/**
 * Who may drive a party: play, pause, seek, skip and choose what plays. Asked on the server. Whoever holds
 * {@link CgWatchParty#CONTROL} may whatever a party says.
 *
 * <pre>{@code
 * CgWatchParty.create(anchor).owner(player).control(CgPartyControl.OWNER);
 * CgWatchParty.create(anchor).control((party, peer) -> myTeams.same(party, peer.id()));
 * }</pre>
 */
@FunctionalInterface
public interface CgPartyControl {

    /** Its owner alone. */
    CgPartyControl OWNER = (party, peer) -> peer.id().equals(party.owner());

    CgPartyControl OPERATORS = (party, peer) -> peer.isOperator();

    CgPartyControl EVERYONE = (party, peer) -> true;

    boolean mayDrive(CgNetObject party, CgPeer peer);
}
