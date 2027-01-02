package com.crystalgraphics.world.placement;

import com.crystalgraphics.collision.CgCollisionWorld;
import com.crystalgraphics.platform.world.CgEntityQuery;
import com.crystalgraphics.platform.world.CgWorldQuery;
import com.crystalgraphics.world.placement.follow.CgFollow;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/* The viewer at the origin looking south, the screen four blocks ahead and a little to the side */
public class CgFollowTest {

    private final CgCollisionWorld open = CgCollisionWorld.of(CgWorldQuery.NONE, CgEntityQuery.NONE);
    private final CgPlacement placed = new CgPlacement(1, 2, 4, 180, 0, 4, 2.25f);
    private final CgFollow follow = CgFollow.keep(placed, 0, 1.6, 0, 0);

    private CgPlacement after(float seconds, double x, double z, float yaw) {
        CgPlacement at = null;
        for (int i = 0; i < Math.round(seconds * 60); i++) at = follow.update(1f / 60, open, x, 1.6, z, yaw);
        return at;
    }

    @Test
    public void itComesWithTheViewerAndFacesThem() {
        CgPlacement at = after(3, 10, 5, 0);
        assertEquals(11, at.x(), 1e-3);
        assertEquals(2, at.y(), 1e-3);
        assertEquals(9, at.z(), 1e-3);
        assertEquals(-166, at.yaw(), 0.5);
    }

    @Test
    public void lookingAboutDoesNotDragIt() {
        CgPlacement at = after(1, 0, 0, 50);
        assertEquals(1, at.x(), 1e-6);
        assertEquals(4, at.z(), 1e-6);
        // Turned right round, it is brought along
        assertTrue(after(3, 0, 0, 180).z() < 0);
    }

    @Test
    public void aTeleportDoesNotTrailIt() {
        CgPlacement at = follow.update(1f / 60, open, 1000, 1.6, 0, 0);
        assertEquals(1001, at.x(), CgFollow.MOST_BEHIND + 1e-6);
    }
}
