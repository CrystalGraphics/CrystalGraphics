package com.crystalgraphics.mc.shared;

/**
 * The world events on NeoForge 26.1 and later: an explosion and a block broken reach the client only as a packet and
 * a level event, which no NeoForge event carries. The level view comes from the frame's camera state there, so
 * {@code LevelViewHook} is not among them. On 26.2, our Vulkan device features ({@code DeviceFeaturesHook}) and
 * Minecraft's profiler sections in the trace ({@code ProfilerHook}).
 *
 * <p>Pinned as {@code variant.mixinPlugin} by those NeoForge nodes; the mixins live in the neoforge branch's
 * {@code mixin} package.</p>
 */
public final class CrystalGraphicsNeoForgeEventMixins extends VariantMixins {

    public CrystalGraphicsNeoForgeEventMixins() {
        super("crystalgraphics", new String[]{"ChunkWriteHook", "EntitySaveHook"}, "ExplosionHook", "LevelEventHook", "DeviceFeaturesHook", "ProfilerHook", "CameraHook", "SoundVolumeHook",
                "FirstScreenHook",
                "EntityRendererHook", "ActorRenderHook", "WorldSubmitHook", "VanillaPoseHook", "GuiTargetHook", "MainTargetHook", "GuiWindowHook", "GuiScissorHook", "GuiBlendHook", "SlotPlaceHook", "WalkAnimationHook");
    }
}
