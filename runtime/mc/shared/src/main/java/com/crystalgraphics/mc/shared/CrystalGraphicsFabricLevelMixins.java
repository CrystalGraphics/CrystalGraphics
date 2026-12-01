package com.crystalgraphics.mc.shared;

/**
 * {@link CrystalGraphicsFabricFrameMixins} on Fabric 1.21.6–1.21.11, plus the level view: there Minecraft hands the
 * level's projection over on the CPU only as {@code renderLevel}'s argument; and on 1.21.10–1.21.11 the transparent
 * pass, where no Fabric API event fires after weather ({@code TransparentPassHook}).
 *
 * <p>Pinned as {@code variant.mixinPlugin} by those Fabric nodes.</p>
 */
public final class CrystalGraphicsFabricLevelMixins extends VariantMixins {

    public CrystalGraphicsFabricLevelMixins() {
        super("crystalgraphics", new String[]{"ChunkWriteHook", "EntitySaveHook"}, "FrameEndHook", "LevelViewHook", "CameraHook", "HandHook", "FovHook", "ExplosionHook", "LevelEventHook", "SoundVolumeHook",
                "TransparentPassHook", "FirstScreenHook", "ScreenOpenHook",
                "EntityRendererHook", "ActorRenderHook", "WorldSubmitHook", "VanillaPoseHook", "GuiTargetHook", "MainTargetHook", "GuiWindowHook", "GuiScissorHook", "GuiBlendHook", "GuiRegistryHook", "WalkAnimationAliasHook");
    }
}
