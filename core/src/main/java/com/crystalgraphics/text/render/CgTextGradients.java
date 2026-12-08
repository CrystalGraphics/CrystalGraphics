package com.crystalgraphics.text.render;

import com.crystalgraphics.gpu.resource.CgTextureDesc;
import com.crystalgraphics.api.texture.CgTextures;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;

import javax.annotation.Nullable;

import com.crystalgraphics.gpu.resource.CgTexture2D;
import com.crystalgraphics.api.paint.effect.CgEffectPaint;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.render.ui.effect.CgEffectSteps;

/**
 * Every text gradient drawn, a row each of one ramp texture that every text material samples as {@code _Gradients},
 * and a {@link CgEffectSteps} record naming the row: a glyph quad carries the record and how its corners map onto 0 to
 * 1, so gradients of any kind share one draw.
 *
 * <ul>
 *   <li>A gradient gets its row the first time it draws, and keeps it for the session: rows are never freed.</li>
 *   <li>{@value #ROWS} distinct gradients at most; one more throws, naming the count.</li>
 * </ul>
 */
final class CgTextGradients {

    /** Texels along a row: a stop falls within half a texel of where it is written. */
    static final int WIDTH = 256;
    static final int ROWS = 256;

    private static final Map<CgEffectPaint, Integer> ROW_OF = new HashMap<>();
    private static final Map<CgEffectPaint, Integer> STEP_OF = new HashMap<>();
    private static final float[] RECORD = new float[CgEffectSteps.FLOATS];
    @Nullable
    private static CgTexture2D texture;
    private static final ByteBuffer ROW = ByteBuffer.allocateDirect(WIDTH * 4).order(ByteOrder.nativeOrder());

    private CgTextGradients() {
    }

    /** The ramp texture, made at the first ask. */
    static synchronized CgTexture2D texture() {
        if (texture == null) texture = CgTextures.of("crystalgraphics.text.gradients", CgTextureDesc.of(WIDTH, ROWS, CgFormat.RGBA8_UNORM));
        return texture;
    }

    /** The step record a quad painted by {@code gradient} names, made the first time. */
    static synchronized int step(CgEffectPaint gradient) {
        Integer step = STEP_OF.get(gradient);
        if (step == null) {
            RECORD[CgEffectSteps.PAINT] = CgEffectSteps.PAINT_GRADIENT;
            RECORD[CgEffectSteps.RAMP_ROW] = row(gradient);
            step = CgEffectSteps.add(RECORD);
            STEP_OF.put(gradient, step);
        }
        return step;
    }

    /**
     * {@code gradient}'s row as a texture coordinate, its centre: written the first time it is asked for.
     *
     * @throws IllegalStateException past {@value #ROWS} gradients
     */
    static synchronized float row(CgEffectPaint gradient) {
        Integer row = ROW_OF.get(gradient);
        if (row == null) {
            if (ROW_OF.size() == ROWS) throw new IllegalStateException("more than " + ROWS + " text gradients drawn");
            row = ROW_OF.size();
            ROW.clear();
            for (int argb : ramp(gradient)) {
                ROW.put((byte) (argb >>> 16)).put((byte) (argb >>> 8)).put((byte) argb).put((byte) (argb >>> 24));
            }
            ROW.flip();
            texture().uploadRegion(0, 0, row, WIDTH, 1, ROW);
            ROW_OF.put(gradient, row);
        }
        return (row + 0.5f) / ROWS;
    }

    /**
     * {@code gradient}'s row, straight {@code 0xAARRGGBB}. A texel with no alpha takes the colour of the nearest one
     * with some, so the texture's linear filter never draws a fade's last visible texel toward black.
     */
    static int[] ramp(CgEffectPaint gradient) {
        int[] row = new int[WIDTH];
        for (int x = 0; x < WIDTH; x++) row[x] = gradient.at(x / (float) (WIDTH - 1));
        int last = -1;
        for (int x = 0; x < WIDTH; x++) {
            if ((row[x] >>> 24) == 0) continue;
            int from = last < 0 ? 0 : (last + x + 1) / 2;
            for (int y = from; y < x; y++) row[y] = row[x] & 0xFFFFFF;
            if (last >= 0) for (int y = last + 1; y < from; y++) row[y] = row[last] & 0xFFFFFF;
            last = x;
        }
        if (last >= 0) for (int y = last + 1; y < WIDTH; y++) row[y] = row[last] & 0xFFFFFF;
        return row;
    }

    /** Forgets every row and the texture: the context is going. */
    static synchronized void releaseAll() {
        ROW_OF.clear();
        STEP_OF.clear();
        CgEffectSteps.releaseAll();
        texture = null;
    }
}
