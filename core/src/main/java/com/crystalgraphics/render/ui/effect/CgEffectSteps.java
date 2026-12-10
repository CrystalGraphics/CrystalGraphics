package com.crystalgraphics.render.ui.effect;

import com.crystalgraphics.api.buffer.CgBufferLayout;
import com.crystalgraphics.gpu.resource.CgBufferLifetime;
import com.crystalgraphics.gpu.resource.CgShaderBuffer;
import com.crystalgraphics.gpu.resource.CgShaderBufferRegistry;
import com.crystalgraphics.gpu.staging.CgBufferWriter;
import com.crystalgraphics.render.shader.CgBindingModel;

import java.util.Arrays;

import javax.annotation.Nullable;

/**
 * The settings of effect steps that do not fit a glyph quad, one record each: a quad names one in
 * {@code CgQuadRecord.STEP} and {@code text.glsl} reads it as {@code EFFECT_STEP_DATA(CG_QUAD_STEP)}.
 *
 * <pre>{@code
 * float[] record = new float[CgEffectSteps.FLOATS];
 * record[CgEffectSteps.PAINT] = CgEffectSteps.PAINT_GRADIENT;
 * record[CgEffectSteps.PAINT + 1] = rowCentre;                // 0 to 1 down the ramp texture
 * int step = CgEffectSteps.add(record);                       // keep it: the same settings keep one index
 * quads[at + CgQuadRecord.STEP] = step;
 * }</pre>
 *
 * <ul>
 *   <li>Index 0 is a step with nothing of its own, the zero record: what a plain colour's quad names.</li>
 *   <li>Records are kept until {@link CgEffectPaintQuads#generation()} moves or the context goes: a holder of quads
 *       across frames checks that. Add one per distinct settings and keep its index.</li>
 *   <li>What depends on the glyph (widths and offsets in its texels) stays on the quad, not here.</li>
 *   <li>The record has two mirrors: this class's offsets and {@code text.glsl}'s reads.</li>
 * </ul>
 */
public final class CgEffectSteps {

    /** The macro the {@code effect_step} engine buffer declares. */
    public static final String MACRO_NAME = "EFFECT_STEP_DATA";
    /** Where its shaders read the records. */
    public static final CgBindingModel.Slot SLOT = CgBindingModel.token("effect_step");

    private static final CgBufferLayout FORMAT = CgBufferLayout.builder("EffectStep",
            CgBufferLayout.MemoryLayout.STD430).vec4("paint").vec4("geometry").vec4("extra").vec4("falloff").vec4("light").vec4("bevel").build();

    public static final int FLOATS = FORMAT.getFloatCount();
    /** {@code paint.x}: how the step is painted, one of the {@code PAINT_} values. */
    public static final int PAINT = FORMAT.getField("paint").getFloatOffset();
    /**
     * A gradient's {@code paint}: (kind, its ramp row's texture coordinate, {@code CgGradient.Shape}, {@code CgSpread}),
     * {@code geometry} its {@code CgGradient.geometry}, {@code extra} (first stop, last stop, dithered).
     * A picture's: (kind, 1 tiled), {@code geometry} (tile width, tile height, angle in radians),
     * {@code extra} (phase x, phase y).
     */
    public static final int GEOMETRY = FORMAT.getField("geometry").getFloatOffset();
    public static final int EXTRA = FORMAT.getField("extra").getFloatOffset();
    /** (contour's ramp row or 0, noise, antialiased, whether the falloff still ends where it ended). */
    public static final int FALLOFF = FORMAT.getField("falloff").getFloatOffset();
    /** A bevel's light, x right and y down, z toward the eye, and its depth, negative when sunk. */
    public static final int LIGHT = FORMAT.getField("light").getFloatOffset();
    /** A bevel's (style, 1 for smooth, gloss's ramp row or 0, profile's ramp row or 0). */
    public static final int BEVEL = FORMAT.getField("bevel").getFloatOffset();

    /** The quad's colour alone, or a material's own. */
    public static final float PAINT_COLOUR = 0f;
    /** A gradient over a box: the quad's paint rect maps its corners. */
    public static final float PAINT_GRADIENT = 1f;
    /** A gradient over the distance from the shape's edge, read from its field. */
    public static final float PAINT_DISTANCE = 2f;
    /** A picture, from the draw's {@code _Pattern}. */
    public static final float PAINT_IMAGE = 3f;

    private static float[] records = new float[FLOATS * 64];
    private static int count = 1;
    @Nullable
    private static CgShaderBuffer buffer;

    private CgEffectSteps() {
    }

    /** The {@code effect_step} engine buffer, made at its first ask with the zero record in it. */
    public static synchronized CgShaderBuffer buffer() {
        if (buffer == null) {
            buffer = CgShaderBufferRegistry.get()
                    .getOrCreateInternal("CgEffectSteps", FORMAT, SLOT, CgBufferLifetime.RETAINED);
            upload();
        }
        return buffer;
    }

    /** A new record, copied from {@code record}'s first {@link #FLOATS} floats: its index, 1 or more. Any thread. */
    public static synchronized int add(float[] record) {
        if ((count + 1) * FLOATS > records.length) records = Arrays.copyOf(records, records.length * 2);
        System.arraycopy(record, 0, records, count * FLOATS, FLOATS);
        int index = count++;
        if (buffer == null) buffer();
        else upload();
        return index;
    }

    /** Records made, the zero one included. */
    static synchronized int count() {
        return count;
    }

    /** Forgets every record, keeping the buffer. */
    static synchronized void clear() {
        count = 1;
        Arrays.fill(records, 0f);
        if (buffer != null) upload();
    }

    /** Record {@code step} copied into {@code out}: one to build another from. */
    public static synchronized void read(int step, float[] out) {
        System.arraycopy(records, step * FLOATS, out, 0, FLOATS);
    }

    /** Forgets every record and the buffer: the context is going. */
    public static synchronized void releaseAll() {
        count = 1;
        Arrays.fill(records, 0f);
        buffer = null;
    }

    // Every record again: they are few, and added only when something new is first drawn
    private static void upload() {
        CgBufferWriter w = buffer.beginWrite(count);
        for (int i = 0; i < count; i++) {
            int o = i * FLOATS;
            w.beginRecord()
                    .vec4("paint", records[o], records[o + 1], records[o + 2], records[o + 3])
                    .vec4("geometry", records[o + 4], records[o + 5], records[o + 6], records[o + 7])
                    .vec4("extra", records[o + 8], records[o + 9], records[o + 10], records[o + 11])
                    .vec4("falloff", records[o + 12], records[o + 13], records[o + 14], records[o + 15])
                    .vec4("light", records[o + 16], records[o + 17], records[o + 18], records[o + 19])
                    .vec4("bevel", records[o + 20], records[o + 21], records[o + 22], records[o + 23]);
            buffer.endRecord();
        }
        buffer.endWrite();
    }
}
