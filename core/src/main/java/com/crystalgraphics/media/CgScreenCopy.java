package com.crystalgraphics.media;

import com.crystalgraphics.api.material.CgMaterial;
import com.crystalgraphics.api.material.CgMaterialInstance;
import com.crystalgraphics.api.mesh.CgMesh;
import com.crystalgraphics.api.mesh.CgMeshTopology;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.compute.ops.CgGpuOps;
import com.crystalgraphics.gpu.resource.CgTextureDesc;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.render.graph.CgComputePass;
import com.crystalgraphics.render.graph.CgExecutor;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgLoad;
import com.crystalgraphics.render.graph.CgRasterPass;
import com.crystalgraphics.render.graph.CgRecording;
import com.crystalgraphics.render.precache.CgPipelinePrecache;

import javax.annotation.Nullable;

/* A screen's Picture as its materials sample a video: top row first, with a mip chain. Render thread. */
final class CgScreenCopy {

    private static final String SHADER = "assets/crystalgraphics/shaders/media/screen_picture.shader";
    private static final CgMesh FULLSCREEN = CgMesh.vertices(3, CgMeshTopology.TRIANGLES);

    static {
        CgPipelinePrecache.register("crystalgraphics:media_screen", pipelines -> pipelines.addPass(SHADER));
    }

    @Nullable
    private CgMaterialInstance material;
    @Nullable
    private CgGraphTexture colour;

    CgTexture of(CgTexture picture, CgRecording into) {
        int width = picture.getWidth(), height = picture.getHeight();
        if (colour != null && (colour.getWidth() != width || colour.getHeight() != height)) {
            into.release(colour);
            colour = null;
        }
        if (colour == null) {
            colour = CgGraphTexture.requested("crystalgraphics.media.screen",
                    CgTextureDesc.of(width, height, CgFormat.RGBA8_UNORM).withMips());
        }
        if (material == null) material = CgMaterial.load(SHADER).instance();
        material.sampler("_MainTex", 0, picture);
        CgRasterPass pass = into.raster("media.screen").color(colour, CgLoad.CLEAR);
        pass.draw(FULLSCREEN, material);
        pass.end();
        CgComputePass mips = into.compute("media.screen.mips");
        CgGpuOps.downsample(mips, colour, CgGpuOps.Filter.AVERAGE);
        mips.end();
        return colour;
    }

    void release() {
        if (colour != null) CgExecutor.freeStorage(colour);
        colour = null;
        material = null;
    }
}
