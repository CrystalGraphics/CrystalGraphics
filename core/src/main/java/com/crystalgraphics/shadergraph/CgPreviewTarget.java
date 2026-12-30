package com.crystalgraphics.shadergraph;

import com.crystalgraphics.render.graph.CgExecutor;
import com.crystalgraphics.platform.gl.CgCapabilities;
import com.crystalgraphics.render.draw.CgOrder;
import com.crystalgraphics.render.draw.CgPassConstants;
import com.crystalgraphics.api.state.CgRenderState;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgLoad;
import com.crystalgraphics.render.graph.CgRasterPass;
import com.crystalgraphics.render.graph.CgRecording;
import com.crystalgraphics.gpu.resource.CgTextureDesc;

import javax.annotation.Nullable;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.render.graph.CgDepthAccess;

/**
 * One preview's render target: a multisampled texture to draw into, and a plain one to read from. Both are requested
 * graph textures, made when the frame that first draws into them executes and kept until {@link #delete()}.
 *
 * <pre>{@code
 * CgRasterPass pass = target.begin(recording, camera, state);   // cleared, depth too
 * // ... chunks ...
 * target.end(recording, pass);                                   // ended and resolved
 * ctx.drawLayer(target.texture(), x, y, w, h);
 * }</pre>
 *
 * <h3>Why two, and why that is not avoidable</h3>
 * <p>A multisampled attachment cannot be read by an ordinary {@code sampler2D} — the UI draws thumbnails
 * with the same quad shader as everything else, so it needs a normal texture. The standard resolution is
 * to render into the multisampled buffer and <b>blit</b> it into a single-sampled one; that blit
 * <em>is</em> the multisample resolve, performed by the driver.</p>
 *
 * <h3>Why MSAA rather than supersampling</h3>
 * <p>Both fix the same thing — a mesh silhouette rendered at thumbnail size has a hard, binary edge that
 * stair-steps. Supersampling gets there by rendering everything bigger, so it multiplies <em>shading</em>
 * cost as well as memory. MSAA multiplies coverage only: the fragment shader still runs once per pixel,
 * which for a node graph running dozens of live previews is the difference that matters.</p>
 */
public final class CgPreviewTarget {

    private static final CgFormat RESOLVED = CgFormat.RGBA8_UNORM;

    private final int width, height;
    @Nullable
    private final CgGraphTexture multisampled, multisampledDepth;
    private final CgGraphTexture resolved;
    private boolean deleted;

    /**
     * @param size    edge length in pixels, square
     * @param samples requested sample count; 1 skips the multisampled texture entirely
     */
    public CgPreviewTarget(String name, int size, int samples) {
        this(name, size, size, samples);
    }

    /** A target that need not be square: a preview drawn at the device pixels of the box showing it. */
    public CgPreviewTarget(String name, int width, int height, int samples) {
        this.width = width;
        this.height = height;
        // Clamped against the context, so a machine offering 2x is not quietly assumed to be giving 4x.
        int wanted = Math.max(1, Math.min(samples, CgCapabilities.detect().getMaxSamples()));
        this.resolved = CgGraphTexture.requested(name, CgTextureDesc.of(width, height, RESOLVED));
        if (wanted <= 1) {
            // Drawn straight into the readable target: correct, just not antialiased.
            this.multisampled = null;
            this.multisampledDepth = null;
            return;
        }
        // Nothing samples these, and the depth carries the colour's sample count. WHAT WAS ASKED, not the hardware's
        // most: up to 32x on a desktop card, resolved per preview.
        this.multisampledDepth = CgGraphTexture.requested(name + "_ms_depth",
                CgTextureDesc.of(width, height, CgFormat.DEPTH32_FLOAT_STENCIL8).withSamples(wanted));
        this.multisampled = CgGraphTexture.requested(name + "_ms", CgTextureDesc.of(width, height, RESOLVED).withSamples(wanted));
    }

    /**
     * Opens a raster pass into this target, cleared to transparent (and its depth to 1): any opaque clear would show
     * as a square behind the node's rounded preview region.
     */
    public CgRasterPass begin(CgRecording recording, CgPassConstants camera, CgRenderState state) {
        CgGraphTexture into = multisampled != null ? multisampled : resolved;
        CgRasterPass pass = recording.raster("shadergraph.preview").color(into, CgLoad.CLEAR)
                .constants(camera).state(state).order(CgOrder.LOOKBACK);
        if (into == multisampled) pass.depth(multisampledDepth, CgLoad.CLEAR_DEPTH, CgDepthAccess.WRITE);
        return pass;
    }

    /** Ends {@code pass} and records the multisample resolve into {@link #texture()}. */
    public void end(CgRecording recording, CgRasterPass pass) {
        pass.end();
        // NEAREST: same size both sides, and GL refuses a filtered multisample resolve outright.
        if (multisampled != null) recording.copy(multisampled, 0, 0, width, height, resolved, 0, 0, width, height, false);
    }

    /** The readable colour texture — what the UI draws. */
    public CgGraphTexture texture() {
        return resolved;
    }

    /** Frees both textures' storage now. Render thread, at context teardown. */
    public void delete() {
        if (deleted) return;
        deleted = true;
        deleteStorage(resolved);
        if (multisampled != null) {
            deleteStorage(multisampled);
            deleteStorage(multisampledDepth);
        }
    }

    private static void deleteStorage(CgGraphTexture texture) {
        CgExecutor.freeStorage(texture);
    }
}
