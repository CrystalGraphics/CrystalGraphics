package com.crystalgraphics.api.material;

import com.crystalgraphics.asset.load.CgAssetPreparer;

/**
 * What a material asset needs before it is {@code READY}: its textures decoded on a worker, as Unreal loads a
 * material's textures with it, and a UI material's programs built, in every combination of its switched and one-of
 * keywords. A first draw then decodes and compiles nothing on the render thread.
 *
 * <pre>{@code
 * assets.preparer(CgLookKinds.MATERIAL, new CgMaterialPreparer());   // CgVfx.preparers registers it
 * }</pre>
 *
 * <ul>
 *   <li>A surface material's programs depend on what draws it (a mesh, a skinned mesh, a particle), which its drawer
 *       precaches; a UI material names that in its shader ({@code Primitive}).</li>
 *   <li>A dedicated server registers none: it decodes no texture and compiles nothing.</li>
 * </ul>
 */
public final class CgMaterialPreparer implements CgAssetPreparer {

    @Override
    public void plan(Object definition, Plan plan) {
        if (!(definition instanceof CgMaterialDefinition material)) return;
        if (!material.textures().isEmpty()) {
            plan.preload(l -> {
                for (CgMaterialDefinition.Texture t : material.textures().values()) l.texture(t.resolve());
            });
        }
        if (material.domain() == CgMaterialDomain.UI) plan.pipelines(p -> p.addCanvas(CgMaterial.of(material)));
    }
}
