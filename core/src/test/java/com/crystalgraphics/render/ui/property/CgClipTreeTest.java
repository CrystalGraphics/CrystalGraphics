package com.crystalgraphics.render.ui.property;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.Test;

import java.lang.reflect.Field;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * {@link CgClipTree}'s promises a shader cannot check for itself: an entry maps a fragment back into its box's own
 * space under any pose, entries chain no deeper than {@link CgClipTree#MAX_DEPTH}, and a square clip at whole pixels
 * cuts what a scissor would.
 */
public class CgClipTreeTest {

    private static final float TARGET_HEIGHT = 1080f;
    private final CgClipTree table = new CgClipTree();
    private static final float[] ZEROS = new float[4];

    @Test
    public void aFragmentMapsBackToTheLocalPointThatProducedIt() throws Exception {
        Matrix4f pose = new Matrix4f().translate(300f, 200f, 0f).rotateZ((float) Math.toRadians(30)).scale(2f, 1.5f, 1f);
        int entry = table.add(0, pose, TARGET_HEIGHT, 0f, 0f, 120f, 80f, ZEROS, ZEROS, null);

        Vector3f onTarget = pose.transformPosition(new Vector3f(40f, 25f, 0f));
        float[] local = toLocal(entry, onTarget.x, TARGET_HEIGHT - onTarget.y);

        assertEquals(40f, local[0], 1e-3f);
        assertEquals(25f, local[1], 1e-3f);
        assertEquals("a rotated edge is reconstructed wider", 1.5f, rows(entry)[7], 0f);
    }

    @Test
    public void anAxisAlignedPoseKeepsThePixelGridRamp() throws Exception {
        Matrix4f pose = new Matrix4f().translate(12.5f, 40f, 0f).scale(2f);
        int entry = table.add(0, pose, TARGET_HEIGHT, 0f, 0f, 50f, 50f, ZEROS, ZEROS, null);

        float[] local = toLocal(entry, 12.5f + 2f * 10f, TARGET_HEIGHT - (40f + 2f * 30f));

        assertEquals(10f, local[0], 1e-4f);
        assertEquals(30f, local[1], 1e-4f);
        assertEquals(1f, rows(entry)[7], 0f);
    }

    @Test
    public void clipsChainToMaxDepthAndUnwindThroughTheirParents() {
        Matrix4f pose = new Matrix4f();
        int parent = 0;
        int[] chain = new int[CgClipTree.MAX_DEPTH];
        for (int i = 0; i < chain.length; i++) {
            chain[i] = table.add(parent, pose, TARGET_HEIGHT, 0f, 0f, 10f, 10f, ZEROS, ZEROS, null);
            parent = chain[i];
        }

        assertEquals("one past the deepest a draw can carry", -1,
                table.add(parent, pose, TARGET_HEIGHT, 0f, 0f, 10f, 10f, ZEROS, ZEROS, null));
        for (int i = chain.length - 1; i > 0; i--) assertEquals(chain[i - 1], table.parent(chain[i]));
        assertEquals(0, table.parent(chain[0]));
    }

    private int joined(int parent, float x0, float y0, float x1, float y1, float radius) {
        float[] r = {radius, radius, radius, radius};
        return table.addJoined(parent, 1, 0, TARGET_HEIGHT, x0, y0, x1, y1, r, r);
    }

    @Test
    public void clipsThatMakeOneRoundedRectangleAreOneEntry() throws Exception {
        int panel = joined(0, 0f, 0f, 200f, 100f, 12f);
        assertEquals("well inside", 0, table.parent(joined(panel, 20f, 20f, 60f, 60f, 8f)));
        assertEquals("the panel's own two corners, and two square ones", 0, table.parent(joined(panel, 0f, 0f, 200f, 50f, 0f)));
        assertEquals("a square corner in the panel's curve", panel, table.parent(joined(panel, 1f, 1f, 60f, 60f, 0f)));

        int deep = panel;
        for (int i = 0; i < 40; i++) deep = joined(deep, i * 0.5f, i * 0.5f, 200f - i, 100f - i, 12f);
        assertEquals(0, table.parent(deep));
    }

    /** What an entry keeps is what the clips it stands for keep, wherever they lie to each other. */
    @Test
    public void aJoinedEntryKeepsWhatTheTwoDo() throws Exception {
        java.util.Random random = new java.util.Random(7);
        int together = 0;
        for (int i = 0; i < 4000; i++) {
            float[] a = shape(random), b = shape(random), both = new float[CgRoundedRects.FLOATS];
            if (!CgRoundedRects.intersect(a, 0, b, 0, both)) continue;
            together++;
            for (float y = 0.25f; y < 40f; y += 1.5f) {
                for (float x = 0.25f; x < 40f; x += 1.5f) {
                    if (near(a, x, y) || near(b, x, y)) continue;
                    assertEquals(i + " at " + x + ", " + y, inside(a, x, y, 0f) && inside(b, x, y, 0f), inside(both, x, y, 0f));
                }
            }
        }
        assertTrue("some join and some do not: " + together, together > 400 && together < 4000);
    }

    private static float[] shape(java.util.Random random) {
        float x = random.nextInt(4) * 5, y = random.nextInt(4) * 5, w = 10 + random.nextInt(5) * 5, h = 10 + random.nextInt(5) * 5;
        float[] out = {x, y, x + w, y + h, 0, 0, 0, 0, 0, 0, 0, 0};
        for (int i = 4; i < 12; i++) out[i] = random.nextInt(3) * 2.5f;
        for (int i = 0; i < 4; i++) if (out[4 + i] == 0 || out[8 + i] == 0) out[4 + i] = out[8 + i] = 0;
        return out;
    }

    /** On an edge or a curve, where rounding decides. */
    private static boolean near(float[] r, float x, float y) {
        return inside(r, x, y, 0.02f) != inside(r, x, y, -0.02f);
    }

    private static boolean inside(float[] r, float x, float y, float grow) {
        if (x < r[0] - grow || y < r[1] - grow || x > r[2] + grow || y > r[3] + grow) return false;
        for (int c = 0; c < 4; c++) {
            float rx = r[4 + c], ry = r[8 + c];
            if (rx <= 0) continue;
            float dx = c == 0 || c == 3 ? r[0] + rx - x : x - r[2] + rx, dy = c < 2 ? r[1] + ry - y : y - r[3] + ry;
            float gx = rx + grow, gy = ry + grow;
            if (dx > 0 && dy > 0 && dx * dx / (gx * gx) + dy * dy / (gy * gy) > 1) return false;
        }
        return true;
    }

    @Test
    public void aPoseThatCollapsesTheBoxIsRefused() {
        Matrix4f flat = new Matrix4f().scale(1f, 0f, 1f);
        assertEquals(-1, table.add(0, flat, TARGET_HEIGHT, 0f, 0f, 10f, 10f, ZEROS, ZEROS, null));
    }

    @Test
    public void aPixelRectKeepsTheFragmentsWhoseCentresAreInside() throws Exception {
        int entry = table.addPixelRect(0, 0, 10, 20, 30, 50, TARGET_HEIGHT);

        float[] r = rows(entry);
        assertEquals("the pixel-centre test", 0f, r[7], 0f);
        float[] inside = toLocal(entry, 10.5f, TARGET_HEIGHT - 20.5f);
        float[] outside = toLocal(entry, 30.5f, TARGET_HEIGHT - 49.5f);
        assertEquals(10.5f, inside[0], 0f);
        assertEquals(20.5f, inside[1], 0f);
        assertEquals("the first column past the rect", 30.5f, outside[0], 0f);
        assertEquals(49.5f, outside[1], 0f);
    }

    @Test
    public void nestedPixelRectsInOneNodeMergeIntoOneEntry() throws Exception {
        int outer = table.addPixelRect(0, 3, 0, 0, 100, 100, TARGET_HEIGHT);
        int inner = table.addPixelRect(outer, 3, 50, -10, 200, 60, TARGET_HEIGHT);
        int elsewhere = table.addPixelRect(inner, 4, 0, 0, 10, 10, TARGET_HEIGHT);

        assertEquals("cut into the outer one's entry, not chained to it", 0, table.parent(inner));
        float[] rect = outer(inner);
        assertEquals(50f, rect[0], 0f);
        assertEquals(0f, rect[1], 0f);
        assertEquals(100f, rect[2], 0f);
        assertEquals(60f, rect[3], 0f);
        assertEquals("another node's rect is chained", inner, table.parent(elsewhere));
    }

    /** What a replayed segment relies on, when it is drawn in the other space than it was recorded in. */
    @Test
    public void aCopyIntoAnotherSpaceMapsAsOneAddedThere() {
        Matrix4f pose = new Matrix4f().translation(12f, 10f, 0f);
        int inNode = table.add(0, 5, pose, TARGET_HEIGHT, 0f, 0f, 36f, 36f, ZEROS, ZEROS, null);
        int atRoot = table.add(0, 0, pose, TARGET_HEIGHT, 0f, 0f, 36f, 36f, ZEROS, ZEROS, null);

        assertSameEntry(atRoot, table.addCopy(read(inNode), 0, 0, 0));
        assertSameEntry(inNode, table.addCopy(read(atRoot), 0, 0, 5));
        assertSameEntry(inNode, table.addCopy(read(inNode), 0, 0, 5));
    }

    private float[] read(int entry) {
        float[] out = new float[CgClipTree.ENTRY_FLOATS];
        table.read(entry, out, 0);
        return out;
    }

    private void assertSameEntry(int expected, int actual) {
        assertArrayEquals(read(expected), read(actual), 1e-4f);
    }

    /** The shader's mapping, over the table's own rows. */
    private float[] toLocal(int entry, float fragX, float fragY) throws Exception {
        float[] r = rows(entry);
        return new float[] {
                r[0] * fragX + r[1] * fragY + r[2],
                r[4] * fragX + r[5] * fragY + r[6],
        };
    }

    /** toLocal0 then toLocal1 of {@code entry}, as uploaded. */
    private float[] rows(int entry) throws Exception {
        return slice(entry, 0);
    }

    /** The outer rect of {@code entry}: x0 y0 x1 y1. */
    private float[] outer(int entry) throws Exception {
        return slice(entry, 8);
    }

    private float[] slice(int entry, int at) throws Exception {
        Field field = CgClipTree.class.getDeclaredField("entries");
        field.setAccessible(true);
        Field floats = CgClipTree.class.getDeclaredField("FLOATS");
        floats.setAccessible(true);
        float[] entries = (float[]) field.get(table);
        float[] out = new float[8];
        System.arraycopy(entries, entry * floats.getInt(null) + at, out, 0, 8);
        return out;
    }
}
