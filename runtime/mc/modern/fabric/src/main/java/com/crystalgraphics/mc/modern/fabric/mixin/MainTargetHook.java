package com.crystalgraphics.mc.modern.fabric.mixin;

import com.crystalgraphics.mc.modern.platform.LifecycleModern;
import com.mojang.blaze3d.pipeline.RenderTarget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// The main target remade: every resize frees its images through this first, a GUI scale change's at the same size.
// No refmap: Mojang and intermediary names.
@Mixin(value = RenderTarget.class, remap = false)
public abstract class MainTargetHook {

    @Inject(method = {"destroyBuffers", "method_1238"}, at = @At("HEAD"), require = 1)
    private void crystalgraphics$targetFreed(CallbackInfo ci) {
        LifecycleModern.targetFreed(this);
    }
}
