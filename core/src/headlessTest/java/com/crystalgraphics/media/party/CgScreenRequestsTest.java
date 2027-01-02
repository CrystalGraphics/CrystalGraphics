package com.crystalgraphics.media.party;

import com.crystalgraphics.net.object.CgNetTestRig;
import com.crystalgraphics.world.placement.CgPlacement;
import com.crystalgraphics.world.placement.server.CgPlacedRequests;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class CgScreenRequestsTest {

    private static final CgPlacement WALL = new CgPlacement(0, 3, -5, 0, 0, 6.4f, 3.6f);

    private CgNetTestRig rig;
    private final List<String> failed = new ArrayList<>();

    @Before
    public void start() {
        CgWatchParty.install();
        CgMediaConfig.use(CgMediaConfig.DEFAULTS);
        rig = CgNetTestRig.of(2);
        rig.client(0).operator(true).moveTo(0, 1, 0);
        rig.client(1).moveTo(0, 1, 0);
        rig.tick(5);
    }

    @After
    public void end() {
        rig.close();
        CgMediaConfig.use(null);
    }

    private void place(int client, CgPlacement at) {
        CgScreenRequests.SCREENS.place(rig.client(client).connection(), at, new CgScreenRequests.Video("", List.of(), 0, false))
                .onError(e -> failed.add(e.code()));
        rig.tick(3);
    }

    @Test
    public void whoMayPlacesMovesAndRemoves() {
        place(0, WALL);
        assertEquals(List.of(), failed);
        CgWatchParty party = CgWatchParty.all().get(0);
        assertEquals(rig.client(0).id(), party.object().owner());

        int id = party.object().id();
        CgPlacement floor = new CgPlacement(2, 2, -6, 30, -20, 4, 2.25f);
        CgScreenRequests.SCREENS.move(rig.client(0).connection(), id, floor).onError(e -> failed.add(e.code()));
        rig.tick(3);
        CgScreenSpec screen = party.object().get(CgWatchParty.SCREENS).get(0);
        assertEquals(-20, screen.pitch(), 1e-6);
        assertEquals(2, screen.x(), 1e-6);
        assertEquals(List.of(), failed);

        CgScreenRequests.SCREENS.remove(rig.client(1).connection(), id).onError(e -> failed.add(e.code()));
        rig.tick(3);
        assertEquals("a stranger", List.of(CgPlacedRequests.REFUSED), failed);
        assertEquals(1, CgWatchParty.all().size());

        CgScreenRequests.SCREENS.remove(rig.client(0).connection(), id);
        rig.tick(3);
        assertTrue(CgWatchParty.all().isEmpty());
    }

    @Test
    public void theServerRefuses() {
        place(1, WALL);
        assertEquals(List.of(CgPlacedRequests.PERMISSION), failed);
        failed.clear();

        place(0, new CgPlacement(0, 3, -200, 0, 0, 6.4f, 3.6f));
        assertEquals("too far", List.of(CgPlacedRequests.REFUSED), failed);
        failed.clear();

        for (int i = 0; i < CgMediaConfig.DEFAULTS.partiesPerPlayer(); i++) place(0, WALL);
        assertEquals(List.of(), failed);
        place(0, WALL);
        assertEquals(List.of(CgPlacedRequests.LIMIT), failed);
        failed.clear();

        for (int i = 0; i < 12; i++) place(0, WALL);
        assertTrue("too often: " + failed, failed.contains(CgPlacedRequests.BUSY));
    }
}
