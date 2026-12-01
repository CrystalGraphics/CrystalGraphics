package com.crystalgraphics.mc.shared;

/**
 * The mixins of NeoForge 1.20.2 to 1.21.5: the level mirror's chunk write hook ({@code ChunkWriteHook}), and on a
 * client the held camera's position ({@code CameraHook}) and the first screen held behind the loading screen
 * ({@code FirstScreenHook}).
 *
 * <p>Pinned as {@code variant.mixinPlugin} by those nodes; the mixins live in the neoforge branch's {@code mixin} package.</p>
 */
public final class CrystalGraphicsNeoForgeChunkMixins extends VariantMixins {

    public CrystalGraphicsNeoForgeChunkMixins() {
        super("crystalgraphics", new String[]{"ChunkWriteHook", "EntitySaveHook"}, "CameraHook", "SoundVolumeHook", "FirstScreenHook",
                "EntityRendererHook", "ActorRenderHook", "WorldSubmitHook", "VanillaPoseHook", "GuiTargetHook", "MainTargetHook", "GuiWindowHook", "GuiScissorHook", "GuiBlendHook", "SlotPlaceHook", "WalkAnimationHook");
    }
}
