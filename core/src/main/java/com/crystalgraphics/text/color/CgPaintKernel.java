package com.crystalgraphics.text.color;

import com.crystalgraphics.compute.CgCompute;
import com.crystalgraphics.compute.CgKernel;
import com.crystalgraphics.render.graph.CgBufferDesc;
import com.crystalgraphics.render.graph.CgBufferUsage;
import com.crystalgraphics.render.graph.CgComputePass;
import com.crystalgraphics.render.graph.CgGraphBuffer;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgRecording;

/**
 * Draws {@link CgPaintProgram}s into a texture on the GPU ({@code shaders/ui/color_glyph.compute}).
 *
 * <pre>{@code
 * CgPaintKernel.Upload data = CgPaintKernel.upload(rec, program);     // every one before the pass opens
 * CgComputePass pass = rec.compute("glyphs");
 * CgPaintKernel.dispatch(pass, data, page, layer, x, y);              // the cell: the picture and a texel round it
 * pass.end();
 * CgRenderer.executeNow(rec);
 * }</pre>
 *
 * <p>The cell is {@code width + 2} by {@code height + 2}, premultiplied, rows top first. The render thread's.</p>
 */
public final class CgPaintKernel {

    private static final String FILE = "crystalgraphics:shaders/ui/color_glyph.compute";

    private CgPaintKernel() {
    }

    private static CgKernel kernel() {
        return CgCompute.load(FILE).kernel("Paint");
    }

    /** Starts its program: a collector's {@code kernels(...)}. */
    public static void precache() {
        kernel().precache();
    }

    /** Whether it is built, so a dispatch records without compiling. */
    public static boolean ready() {
        return kernel().isReady();
    }

    /** A program's words in a recording. */
    public record Upload(CgPaintProgram program, CgGraphBuffer ops, CgGraphBuffer segments, CgGraphBuffer bands,
                         CgGraphBuffer stops) {
    }

    public static Upload upload(CgRecording rec, CgPaintProgram program) {
        return new Upload(program,
                buffer(rec, "colorGlyph.ops", program.ops, CgPaintProgram.OP_WORDS),
                buffer(rec, "colorGlyph.segments", program.segments, CgPaintProgram.SEGMENT_WORDS),
                buffer(rec, "colorGlyph.bands", program.bands, CgPaintProgram.BAND_WORDS),
                buffer(rec, "colorGlyph.stops", program.stops, CgPaintProgram.STOP_WORDS));
    }

    private static CgGraphBuffer buffer(CgRecording rec, String name, int[] words, int stride) {
        CgGraphBuffer buffer = CgGraphBuffer.transientBuffer(name, CgBufferDesc.elements(
                Math.max(1, words.length / stride), stride * 4, CgBufferUsage.STORAGE, CgBufferUsage.COPY));
        if (words.length > 0) rec.update(buffer, 0, words, 0, words.length);
        else rec.fill(buffer, 0);
        return buffer;
    }

    /** Draws the cell with its top-left at {@code (x, y)} of {@code target}'s {@code layer} (-1 for a 2D texture). */
    public static void dispatch(CgComputePass pass, Upload data, CgGraphTexture target, int layer, int x, int y) {
        CgPaintProgram program = data.program();
        pass.dispatch(kernel(), (program.width + 2) * (program.height + 2))
                .bind("OPS", data.ops()).bind("SEGMENTS", data.segments()).bind("BANDS", data.bands())
                .bind("STOPS", data.stops()).image("CELLS", target, 0, layer)
                .set("_Ops", program.opCount).set("_Size", program.width, program.height, x, y);
    }
}
