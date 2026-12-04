package com.crystalgraphics.platform.rhi.resource;

/**
 * A range of a texture's mips and layers: what an attachment renders to, or what a sampler reads. A value; a
 * device keeps the native view for each distinct one.
 *
 * <pre>{@code
 * CgTextureView all   = CgTextureView.whole(texture);            // sampling
 * CgTextureView layer = CgTextureView.attachment(array, 0, 3);    // render into mip 0 of layer 3
 * CgTextureView bits  = CgTextureView.stencil(depthStencil);      // its stencil, a usampler2D's: texelFetch(s, p, 0).r
 * CgTextureView page  = CgTextureView.layer(array, 0, 3);         // layer 3 as a plain 2D texture: a kernel's image2D
 * }</pre>
 *
 * <ul>
 *   <li>A depth-stencil texture's view samples its depth, unless {@link #stencil}: then its stencil, as an unsigned
 *       integer, through a nearest sampler.</li>
 *   <li>A view of an array is an array, even of one layer, unless {@link #flat}: then that layer is a 2D texture,
 *       what an {@code image2D} binds. A device types the view by it.</li>
 * </ul>
 */
public record CgTextureView(CgGpuTexture texture, int baseMip, int mips, int baseLayer, int layers, boolean stencil,
                            boolean flat) {

    public CgTextureView(CgGpuTexture texture, int baseMip, int mips, int baseLayer, int layers) {
        this(texture, baseMip, mips, baseLayer, layers, false, false);
    }

    public CgTextureView(CgGpuTexture texture, int baseMip, int mips, int baseLayer, int layers, boolean stencil) {
        this(texture, baseMip, mips, baseLayer, layers, stencil, false);
    }

    /** Mip {@code mip} of an array's {@code layer}, viewed as a plain 2D texture: what a kernel's {@code 2d} image binds. */
    public static CgTextureView layer(CgGpuTexture texture, int mip, int layer) {
        return new CgTextureView(texture, mip, 1, layer, 1, false, true);
    }

    public static CgTextureView whole(CgGpuTexture texture) {
        CgGpuTexture.Desc d = texture.desc();
        int layers = d.kind() == CgGpuTexture.Kind.D3 ? 1 : d.depthOrLayers();
        return new CgTextureView(texture, 0, d.mips(), 0, layers);
    }

    public static CgTextureView attachment(CgGpuTexture texture, int mip, int layer) {
        return new CgTextureView(texture, mip, 1, layer, 1);
    }

    /** The stencil of a depth-stencil texture's every mip and layer, sampled. */
    public static CgTextureView stencil(CgGpuTexture texture) {
        if (!texture.desc().format().hasStencil()) throw new IllegalArgumentException(texture + " has no stencil");
        CgTextureView all = whole(texture);
        return new CgTextureView(texture, 0, all.mips, 0, all.layers, true);
    }

    /** The width of {@link #baseMip}. */
    public int width() { return Math.max(1, texture.desc().width() >> baseMip); }

    /** The height of {@link #baseMip}. */
    public int height() { return Math.max(1, texture.desc().height() >> baseMip); }

    /** Whether the two share a subresource: the same texture, overlapping in mips and in layers, either aspect. */
    public boolean overlaps(CgTextureView o) {
        return texture == o.texture && baseMip < o.baseMip + o.mips && o.baseMip < baseMip + mips
                && baseLayer < o.baseLayer + o.layers && o.baseLayer < baseLayer + layers;
    }
}
