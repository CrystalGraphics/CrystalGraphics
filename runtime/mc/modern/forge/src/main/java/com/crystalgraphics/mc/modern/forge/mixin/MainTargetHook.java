package com.crystalgraphics.mc.modern.forge.mixin;

import com.crystalgraphics.mc.modern.platform.LifecycleModern;
import com.mojang.blaze3d.pipeline.RenderTarget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// The main target remade: every resize frees its images through this first, a GUI scale change's at the same size.
// No refmap: Mojang's name, SRG's from 1.17 (m_) and to 1.16.5 (func_). 1.13.2 and 1.14.3 load no mixins: there
// LifecycleModern.bindMainTarget watches the GUI scale.
@Mixin(value = RenderTarget.class, remap = false)
public abstract class MainTargetHook {

    @Inject(method = {"destroyBuffers", "m_83930_", "func_147608_a"}, at = @At("HEAD"), require = 1)
    private void crystalgraphics$targetFreed(CallbackInfo ci) {
        LifecycleModern.targetFreed(this);
    }
}
