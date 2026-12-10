package com.crystalgraphics.render.ui.effect;

import com.crystalgraphics.api.paint.effect.CgContour;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;
import java.util.logging.Logger;

import javax.annotation.Nullable;

import com.crystalgraphics.api.paint.gradient.CgGradient;
import com.crystalgraphics.api.paint.gradient.CgSpread;
import com.crystalgraphics.api.texture.CgTextures;
import com.crystalgraphics.gpu.resource.CgTexture2D;
import com.crystalgraphics.gpu.resource.CgTextureDesc;
import com.crystalgraphics.platform.rhi.format.CgFormat;

/**
 * Every effect gradient's colours, a row each of one ramp texture that every text material samples as
 * {@code _Gradients}; a step's {@link CgEffectSteps} record names its row.
 *
 * <ul>
 *   <li>A gradient gets its row the first time it draws, and keeps it until {@link CgEffectPaintQuads} clears every
 *       row and record, between frames, once most are taken. A gradient animated frame by frame uses a row a frame.</li>
 *   <li>{@value #ROWS} distinct gradients in one frame: past them the last row is written over, and said once.</li>
 *   <li>A row holds the stops over 0 to 1; the shader applies the gradient's spread to t before reading it.</li>
 * </ul>
 */
public final class CgEffectRamps {

    /** Texels along a row: a stop falls within half a texel of where it is written. */
    static final int WIDTH = 256;
    static final int ROWS = 1024;

    // A gradient's colours or a contour's curve, a row each
    private static final Map<Object, Integer> ROW_OF = new HashMap<>();
    @Nullable
    private static CgTexture2D texture;
    private static final ByteBuffer ROW = ByteBuffer.allocateDirect(WIDTH * 4).order(ByteOrder.nativeOrder());

    private static final Logger LOGGER = Logger.getLogger(CgEffectRamps.class.getName());
    private static boolean full;

    private CgEffectRamps() {
    }

    /** The ramp texture, made at the first ask. */
    public static synchronized CgTexture2D texture() {
        if (texture == null) {
            texture = CgTextures.of("crystalgraphics.effect.ramps", CgTextureDesc.of(WIDTH, ROWS, CgFormat.RGBA8_UNORM));
        }
        return texture;
    }

    /**
     * {@code gradient}'s row as a texture coordinate, its centre: written the first time it is asked for.
     */
    static synchronized float row(CgGradient gradient) {
        Integer row = ROW_OF.get(gradient);
        return row != null ? at(row) : put(gradient, ramp(gradient));
    }

    /** The row holding {@code contour}, its value in every channel. */
    static synchronized float row(CgContour contour) {
        Integer row = ROW_OF.get(contour);
        if (row != null) return at(row);
        int[] argb = new int[WIDTH];
        for (int x = 0; x < WIDTH; x++) {
            argb[x] = Math.round(contour.at(x / (float) (WIDTH - 1)) * 255f) * 0x01010101;
        }
        return put(contour, argb);
    }

    private static float at(int row) {
        return (row + 0.5f) / ROWS;
    }

    private static float put(Object key, int[] colours) {
        Integer row = null;
        if (row == null) {
            if (ROW_OF.size() >= ROWS && !full) {
                full = true;
                LOGGER.warning("more than " + ROWS + " effect gradients and contours drawn: they share the last ramp row from here");
            }
            row = Math.min(ROW_OF.size(), ROWS - 1);
            ROW.clear();
            for (int argb : colours) {
                ROW.put((byte) (argb >>> 16)).put((byte) (argb >>> 8)).put((byte) argb).put((byte) (argb >>> 24));
            }
            ROW.flip();
            texture().uploadRegion(0, 0, row, WIDTH, 1, ROW);
            ROW_OF.put(key, row);
        }
        return at(row);
    }

    /**
     * {@code gradient}'s row, straight {@code 0xAARRGGBB}. A texel with no alpha takes the colour of the nearest one
     * with some, so the texture's linear filter never draws a fade's last visible texel toward black.
     */
    static int[] ramp(CgGradient gradient) {
        CgGradient held = gradient.spread(CgSpread.PAD);
        int[] row = new int[WIDTH];
        for (int x = 0; x < WIDTH; x++) row[x] = held.colorAt(x / (float) (WIDTH - 1));
        int last = -1;
        for (int x = 0; x < WIDTH; x++) {
            if ((row[x] >>> 24) == 0) continue;
            int from = last < 0 ? 0 : (last + x + 1) / 2;
            for (int y = from; y < x; y++) row[y] = row[x] & 0xFFFFFF;
            if (last >= 0) for (int y = last + 1; y < from; y++) row[y] = row[last] & 0xFFFFFF;
            last = x;
        }
        // colorAt answers 0 for a clear texel, so one before the first visible one takes that one's colour above
        if (last >= 0) for (int y = last + 1; y < WIDTH; y++) row[y] = row[last] & 0xFFFFFF;
        return row;
    }

    /** Rows taken. */
    static synchronized int used() {
        return ROW_OF.size();
    }

    /** Forgets every row, keeping the texture. */
    static synchronized void clear() {
        ROW_OF.clear();
    }

    /** Forgets every row and the texture: the context is going. */
    static synchronized void releaseAll() {
        ROW_OF.clear();
        full = false;
        texture = null;
    }
}
