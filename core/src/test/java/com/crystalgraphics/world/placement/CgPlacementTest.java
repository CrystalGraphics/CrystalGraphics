package com.crystalgraphics.world.placement;

import com.crystalgraphics.collision.CgCollisionWorld;
import com.crystalgraphics.collision.CollisionFakes;
import com.crystalgraphics.job.reply.CgPendingReply;
import com.crystalgraphics.job.reply.CgReply;
import com.crystalgraphics.job.reply.CgReplyError;
import com.crystalgraphics.platform.world.CgEntityQuery;
import com.crystalgraphics.world.placement.session.CgPlaced;
import com.crystalgraphics.world.placement.session.CgPlacementSession;
import com.crystalgraphics.world.placement.solve.CgAim;
import com.crystalgraphics.world.placement.solve.CgPlacements;
import com.crystalgraphics.world.placement.solve.CgSolution;
import org.joml.Vector3d;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CgPlacementTest {

    /** Ground below y = 0, and a wall of blocks behind z = 0 facing south, 20 wide and 8 tall. */
    private static final class Room extends CollisionFakes.Yard {
        @Override public int collisionBoxes(int x, int y, int z, float[] out) {
            if (y < 0 || (z == -1 && x >= -10 && x < 10 && y < 8)) {
                out[0] = out[1] = out[2] = 0;
                out[3] = out[4] = out[5] = 1;
                return 1;
            }
            return 0;
        }
    }

    private final CgCollisionWorld world = CgCollisionWorld.of(new Room(), CgEntityQuery.NONE);
    private final CgPlacementRules rules = CgPlacementRules.of(2);
    private final CgPlacementFeel feel = new CgPlacementFeel();

    /* An eye 6 blocks south of the wall looking at (x, y) on it */
    private static CgAim at(double x, double y, float width) {
        double ex = 0, ey = 1.62, ez = 6;
        double dx = x - ex, dy = y - ey, dz = -ez;
        float yaw = (float) Math.toDegrees(Math.atan2(dx, dz));
        float pitch = (float) Math.toDegrees(-Math.atan2(dy, Math.hypot(dx, dz)));
        return CgAim.of(ex, ey, ez, yaw, pitch, width);
    }

    private CgSolution solve(CgAim aim) {
        return CgPlacements.solve(aim, world, rules, feel, Collections.emptyList(), null);
    }

    @Test
    public void aWallTakesItFlat() {
        CgSolution s = solve(at(1.4, 3.7, 4));
        assertEquals(CgSupport.WALL, s.support());
        assertEquals(CgVerdict.OK, s.verdict());
        assertEquals(0, s.placement().yaw(), 1e-3);
        assertEquals(0.03, s.placement().z(), 1e-6);
        assertEquals(1.4, s.placement().x(), 1e-3);
        assertEquals(2, s.placement().height(), 1e-6);
    }

    @Test
    public void anEdgeTakesTheBlockLine() {
        CgSolution s = solve(at(1.1, 3.93, 4));
        assertEquals("left edge on -1", 1.0, s.placement().x(), 1e-6);
        assertEquals("bottom edge on 3", 4.0, s.placement().y(), 1e-6);
        assertEquals(1.1, solve(at(1.1, 3.93, 4).unsnapped()).placement().x(), 1e-3);
    }

    @Test
    public void aShakyAimDoesNotFlickerWithAWiderRelease() {
        feel.release(0.35f);
        Random shake = new Random(7);
        CgSolution last = null;
        int changes = 0;
        boolean snapped = false;
        for (int frame = 0; frame < 300; frame++) {
            CgSolution now = CgPlacements.solve(at(1.2 + (shake.nextDouble() - 0.5) * 0.1, 3.5, 4), world, rules, feel,
                    Collections.emptyList(), last);
            boolean is = !Double.isNaN(now.snapU());
            if (last != null && is != snapped) changes++;
            snapped = is;
            last = now;
        }
        assertTrue("snap changed " + changes + " times", changes <= 1);
    }

    @Test
    public void aimingLowSlidesUpOffTheFloor() {
        CgSolution s = solve(at(0.5, 0.4, 4));
        assertEquals(CgVerdict.OK, s.verdict());
        assertTrue("bottom " + (s.placement().y() - 1), s.placement().y() - 1 >= -0.02);
    }

    @Test
    public void aFloorStandsItUprightTurnedToThePlayer() {
        CgSolution s = solve(CgAim.of(0.2, 1.62, 6, 180, 30, 2));
        assertEquals(CgSupport.FLOOR, s.support());
        assertEquals(CgVerdict.OK, s.verdict());
        assertEquals(0.5, s.placement().y(), 0.01);
        assertEquals("facing south, back at them", 0, s.placement().yaw(), 1e-3);
        Vector3d top = s.placement().point(0, 0.5, new Vector3d());
        assertEquals(1.0, top.y, 0.01);
    }

    @Test
    public void openAirFloatsItFacingTheEye() {
        CgSolution s = solve(CgAim.of(0, 1.62, 6, 0, -10, 2));
        assertEquals(CgSupport.AIR, s.support());
        Vector3d normal = s.placement().normal(new Vector3d());
        Vector3d toEye = new Vector3d(0, 1.62, 6).sub(s.placement().x(), s.placement().y(), s.placement().z()).normalize();
        assertTrue("faces the eye: " + normal.dot(toEye), normal.dot(toEye) > 0.99);
    }

    @Test
    public void pulledInItFloatsInFrontOfTheWall() {
        CgSolution s = solve(at(0, 2.5, 2).holding(3));
        assertEquals(CgSupport.AIR, s.support());
        assertTrue(s.placement().z() > 2);
    }

    @Test
    public void whatCannotBeSaysWhy() {
        assertEquals(CgVerdict.UNSUPPORTED, CgPlacements.solve(CgAim.of(0, 1.62, 6, 0, 0, 2), world,
                rules.only(CgSupport.WALL), feel, Collections.emptyList(), null).verdict());
        CgPlacement inside = new CgPlacement(0, 3, -0.5, 0, 0, 4, 2);
        assertEquals(CgVerdict.BLOCKED, CgPlacements.check(inside, world, rules, 0, 1.62, 6));
        assertEquals(CgVerdict.TOO_FAR, CgPlacements.check(inside.moved(0, 30, 90), world, rules, 0, 1.62, 6));
        assertEquals(CgVerdict.BAD_SIZE,
                CgPlacements.check(new CgPlacement(0, 3, 1, 0, 0, 4, 4), world, rules, 0, 1.62, 6));
        assertEquals(CgVerdict.BAD_SIZE,
                CgPlacements.check(new CgPlacement(Double.NaN, 3, 1, 0, 0, 4, 2), world, rules, 0, 1.62, 6));
    }

    @Test
    public void whatItSolvesItsCheckAccepts() {
        Random any = new Random(3);
        for (int i = 0; i < 500; i++) {
            CgAim aim = at(any.nextDouble() * 16 - 8, any.nextDouble() * 8 - 1, 1 + any.nextFloat() * 6);
            CgSolution s = solve(aim);
            if (s.ok()) {
                assertEquals(aim.toString(), CgVerdict.OK,
                        CgPlacements.check(s.placement(), world, rules, aim.x(), aim.y(), aim.z()));
            }
        }
    }

    @Test
    public void itSitsFlushBesideANeighbour() {
        CgPlacement left = new CgPlacement(-2.3, 3.4, 0.03, 0, 0, 2, 1);
        CgSolution s = CgPlacements.solve(at(-0.25, 3.5, 2), world, rules, feel, List.of(left), null);
        assertEquals(-0.3, s.placement().x(), 1e-6);
        assertEquals("level with it", 3.4, s.placement().y(), 1e-6);
    }

    @Test
    public void itDoesNotLieOverAnother() {
        CgPlacement there = new CgPlacement(0, 3.5, 0.03, 0, 0, 4, 2);
        // A little onto its right edge: pushed flush beside it
        CgSolution beside = CgPlacements.solve(at(3.4, 3.5, 4), world, rules, feel, List.of(there), null);
        assertEquals(CgVerdict.OK, beside.verdict());
        assertEquals(4, beside.placement().x(), 1e-6);
        // Right on top of it: refused
        assertEquals(CgVerdict.BLOCKED,
                CgPlacements.solve(at(0.1, 3.5, 4), world, rules, feel, List.of(there), null).verdict());
    }

    // ── The session ──────────────────────────────────────────────────────────

    private final List<CgPlacement> asked = new ArrayList<>();
    private CgPendingReply<CgPlaced> answer;
    private int removed, ended;

    private CgPlacementSession session() {
        return CgPlacementSession.pick(rules).width(4).target(at -> {
            asked.add(at);
            answer = new CgPendingReply<>(null);
            return answer;
        }).onEnd(s -> ended++).start();
    }

    private CgPlaced made() {
        return new CgPlaced() {
            @Override public void move(CgPlacement to) { }
            @Override public void remove() { removed++; }
        };
    }

    private void aim(CgPlacementSession session, CgAim aim, float dt) {
        session.update(dt, world, aim.x(), aim.y(), aim.z(), aim.yaw(), aim.pitch());
    }

    @Test
    public void aRefusalKeepsItInHandThenItPlaces() {
        CgPlacementSession session = session();
        aim(session, at(1.4, 3.7, 4), 0.016f);
        assertTrue(session.confirm());
        assertFalse("a second click asks nothing", session.confirm());
        answer.fail(new CgReplyError("limit", ""));
        assertEquals(CgPlacementSession.State.HELD, session.state());
        assertEquals("limit", session.refusal());
        assertTrue(session.confirm());
        answer.resolve(made());
        assertEquals(CgPlacementSession.State.PLACED, session.state());
        assertEquals(1, ended);
        assertEquals(2, asked.size());
    }

    @Test
    public void whatArrivesAfterACancelIsRemoved() {
        CgPlacementSession session = session();
        aim(session, at(1.4, 3.7, 4), 0.016f);
        session.confirm();
        session.cancel();
        session.cancel();
        answer.resolve(made());
        assertEquals(1, removed);
        assertEquals(1, ended);
        assertEquals(CgPlacementSession.State.CANCELLED, session.state());
    }

    @Test
    public void aThrowingTargetIsARefusal() {
        CgPlacementSession session = CgPlacementSession.pick(rules).target(at -> {
            throw new IllegalStateException("boom");
        }).start();
        aim(session, at(1.4, 3.7, 4), 0.016f);
        assertFalse(session.confirm());
        assertEquals(CgPlacementSession.State.HELD, session.state());
        assertEquals("boom", session.refusal());
    }

    @Test
    public void theGhostMovesAlikeAtAnyFrameRate() {
        double slow = eased(40), fast = eased(400);
        assertEquals(slow, fast, 0.02);
        assertTrue("most of the way in 150 ms: " + slow, slow > 1.85);
        assertTrue(slow < 2.0001);
    }

    /* How far it got toward a spot 2 along in 150 ms */
    private double eased(int fps) {
        CgPlacementSession session = session();
        aim(session, at(0, 4, 4), 0);
        double from = session.shown().x();
        for (int i = 0; i < fps * 3 / 20; i++) aim(session, at(2, 4, 4), 1f / fps);
        assertEquals("the target is there at once", 2, session.solution().placement().x(), 1e-6);
        return session.shown().x() - from;
    }

    @Test
    public void scrollAndPushStayInBounds() {
        CgPlacementSession session = session();
        aim(session, at(0, 4, 4), 0.016f);
        session.scroll(1000);
        aim(session, at(0, 4, 4), 0.016f);
        assertEquals(32, session.solution().placement().width(), 1e-4);
        session.scroll(-1000);
        session.push(-1000);
        aim(session, at(0, 4, 4), 0.016f);
        assertEquals(1, session.solution().placement().width(), 1e-4);
        assertEquals(CgSupport.AIR, session.solution().support());
        session.push(1000);
        aim(session, at(0, 4, 4), 0.016f);
        assertEquals(CgSupport.WALL, session.solution().support());
    }
}
