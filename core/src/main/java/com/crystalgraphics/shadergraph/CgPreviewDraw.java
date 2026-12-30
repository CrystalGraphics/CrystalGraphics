package com.crystalgraphics.shadergraph;

import com.crystalgraphics.material.CgMaterialProxy;
import com.crystalgraphics.api.material.CgMaterial;
import com.crystalgraphics.api.mesh.CgMesh;
import com.crystalgraphics.render.draw.CgChunkBuilder;
import com.crystalgraphics.render.draw.CgInstanceKind;
import com.crystalgraphics.render.draw.CgPipeline;
import com.crystalgraphics.render.graph.CgRasterPass;
import com.crystalgraphics.render.graph.CgRecording;
import com.crystalgraphics.render.draw.CgMaterialBindings;
import com.crystalgraphics.render.graph.CgBufferUsage;
import com.crystalgraphics.render.graph.CgBufferDesc;
import com.crystalgraphics.render.graph.CgGraphBuffer;
import org.joml.Matrix4f;
import com.crystalgraphics.api.material.CgMaterialInterface;

/** One preview mesh at the origin, under a material and its chain of further passes, recorded into a pass. */
final class CgPreviewDraw {

    private static final Matrix4f IDENTITY = new Matrix4f();

    private CgPreviewDraw() {
    }

    /**
     * Binds what a scene would hand {@code material}, before its pass opens: a preview has no world lights, so a lit
     * material reads none.
     */
    static void prepare(CgRecording recording, CgMaterialInterface material) {
        CgMaterialProxy proxy = CgMaterialProxy.of(material);
        if (!proxy.handedLights()) return;
        CgGraphBuffer none = CgGraphBuffer.transientBuffer("cg_preview.no_lights",
                CgBufferDesc.of(1024, CgBufferUsage.STORAGE, CgBufferUsage.COPY));
        recording.fill(none, 0);
        proxy.buffer("WORLD_LIGHTS", none).buffer("WORLD_LIGHT_CELLS", none).buffer("WORLD_LIGHT_INDICES", none);
    }

    /** {@code material}'s draw of {@code mesh} with an identity object record; custom slots zero. */
    static void object(CgRecording recording, CgRasterPass pass, CgMaterialInterface material, CgMesh mesh) {
        CgMaterialProxy proxy = CgMaterialProxy.of(material);
        CgPipeline pipeline = proxy.pipeline(CgInstanceKind.OBJECT);
        if (pipeline == null) return;
        CgMaterialBindings bindings = proxy.bindings();   // throws before a chunk is open
        CgChunkBuilder chunks = recording.chunks().begin();
        chunks.draw(pipeline, bindings, mesh);
        int at = chunks.instance();
        float[] data = chunks.data();
        IDENTITY.get(data, at);
        IDENTITY.get(data, at + 16);
        pass.add(chunks.end());
    }
}
