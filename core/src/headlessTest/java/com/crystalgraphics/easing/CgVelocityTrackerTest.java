package com.crystalgraphics.easing;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** The tracker over Flutter's recorded pointer events, against the velocities Flutter's own test expects. */
public class CgVelocityTrackerTest {

    /** {@code velocity_tracker_test.dart}'s expected velocities, px/s, one per up event. */
    private static final double[][] EXPECTED = {
            {219.59280094228163, 1304.701682306001},
            {355.71046950050845, 967.2112857054104},
            {12.657970884022308, -36.90447839251946},
            {714.1399654786744, -2561.534447931869},
            {-19.668121066218564, -2910.105747052462},
            {646.8690114934209, 2976.977762577527},
            {396.6988447819592, 2106.225572911095},
            {298.31594440044495, -3660.8315955215294},
            {-1.7334232785165882, -3288.13174127454},
            {384.6361280392334, -2645.6612524779835},
            {176.37900397918557, 2711.2542876273264},
            {396.9328560260098, 4280.651578291764},
            {-71.51939428321249, 3716.7385187526947},
    };

    private static Map<String, List<double[]>> events() throws IOException {
        Map<String, List<double[]>> lists = new LinkedHashMap<>();
        InputStream in = CgVelocityTrackerTest.class.getResourceAsStream("/easing/flutter-velocity-events.txt");
        assertNotNull(in);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            List<double[]> current = null;
            for (String line; (line = reader.readLine()) != null; ) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                if (line.startsWith("= ")) {
                    lists.put(line.substring(2), current = new ArrayList<>());
                    continue;
                }
                String[] w = line.split(" ");
                double kind = w[0].equals("D") ? 0 : w[0].equals("M") ? 1 : 2;
                current.add(new double[]{kind, Double.parseDouble(w[1]), Double.parseDouble(w[2]), Double.parseDouble(w[3])});
            }
        }
        return lists;
    }

    /** Flutter's {@code _withinTolerance}: a tenth of a percent. */
    private static void near(double expected, double actual) {
        assertTrue("expected " + expected + ", was " + actual, Math.abs((actual - expected) / expected) < 0.001);
    }

    @Test
    public void matchesFlutterOverItsRecordedGestures() throws IOException {
        CgVelocityTracker tracker = new CgVelocityTracker();
        double last = 0;
        int up = 0;
        for (double[] e : events().get("velocityEventData")) {
            if (e[0] < 2) {
                tracker.add(e[1], e[2], e[3]);
                last = e[1];
            } else {
                assertTrue(tracker.estimate(last));
                near(EXPECTED[up][0], tracker.velocityX());
                near(EXPECTED[up][1], tracker.velocityY());
                up++;
            }
        }
        assertEquals(EXPECTED.length, up);
    }

    @Test
    public void anInterruptedGestureMatchesFlutter() throws IOException {
        CgVelocityTracker tracker = new CgVelocityTracker();
        double last = 0;
        int up = 0;
        for (double[] e : events().get("interruptedVelocityEventData")) {
            if (e[0] < 2) {
                tracker.add(e[1], e[2], e[3]);
                last = e[1];
            } else {
                tracker.estimate(last);
                near(649.5, tracker.velocityX());
                near(3890.3, tracker.velocityY());
                up++;
            }
        }
        assertEquals(1, up);
    }

    @Test
    public void noSamplesNoVelocity() {
        CgVelocityTracker tracker = new CgVelocityTracker();
        assertFalse(tracker.estimate(0));
        assertEquals(0, tracker.velocityX(), 0);
        assertEquals(0, tracker.velocityY(), 0);
    }

    @Test
    public void aPointerStillFor40msHasStopped() {
        CgVelocityTracker tracker = new CgVelocityTracker();
        for (int i = 0; i < 10; i++) tracker.add(i * 8, i * 10, 0);
        tracker.estimate(72);
        assertEquals(1250, tracker.velocityX(), 1e-6);
        tracker.estimate(72 + 41);
        assertEquals(0, tracker.velocityX(), 0);
        tracker.reset();
        assertFalse(tracker.estimate(0));
    }

    @Test
    public void estimatingAllocatesNothing() {
        com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        CgVelocityTracker tracker = new CgVelocityTracker();
        double sink = 0;
        for (int warm = 0; warm < 3; warm++) {
            long before = threads.getCurrentThreadAllocatedBytes();
            for (int i = 0; i < 50_000; i++) {
                tracker.add(i * 8, Math.sin(i * 0.1) * 100, i);
                tracker.estimate(i * 8);
                sink += tracker.velocityX();
            }
            long allocated = threads.getCurrentThreadAllocatedBytes() - before;
            if (warm == 2) assertTrue("allocated " + allocated + " bytes", allocated < 1024);
        }
        assertTrue(Double.isFinite(sink));
    }
}
