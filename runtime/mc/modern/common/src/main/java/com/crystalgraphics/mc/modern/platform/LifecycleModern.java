package com.crystalgraphics.mc.modern.platform;

import com.crystalgraphics.mc.render.world.CgHostWorld;
import com.crystalgraphics.render.host.CgStageHost;
import com.crystalgraphics.net.object.CgNetEntities;
import com.crystalgraphics.mc.modern.platform.world.LevelEntityQueryModern;
import com.crystalgraphics.render.host.CgHostFrame;
import com.crystalgraphics.render.stage.CgRenderStage;
import com.crystalgraphics.render.CgDepthConvention;
import com.crystalgraphics.mc.modern.platform.actor.ActorsModern;
import com.crystalgraphics.mc.modern.platform.net.NetworkModern;
import com.crystalgraphics.mc.modern.platform.world.HostCameraModern;
import com.crystalgraphics.mc.modern.platform.world.EnvironmentModern;
import com.crystalgraphics.mc.modern.platform.world.TexturesModern;
import com.crystalgraphics.mc.modern.platform.world.WorldEventsModern;
import com.crystalgraphics.lifecycle.CgGraphicsLifecycle;
import com.crystalgraphics.lifecycle.CgEngineLifecycle;
import com.crystalgraphics.lifecycle.CgLifecycleListener;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.loading.CgLoadingScreen;
import com.crystalgraphics.mc.CgAssetReloader;
import com.crystalgraphics.platform.CgPlatform;
import com.crystalgraphics.platform.rhi.CgDeviceSection;
import com.crystalgraphics.mc.render.CgHostPictures;
import com.crystalgraphics.probe.CgPicturesProbe;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import org.apache.logging.log4j.LogManager;
import org.joml.Matrix4fc;
import javax.annotation.Nullable;
//? if <26.3 {
import org.lwjgl.glfw.GLFW;
//?}
//? if >=1.21.10 {
/*import net.minecraft.client.renderer.SubmitNodeCollector;
import com.crystalgraphics.camera.CgCamera;
import org.joml.Matrix4f;
*///?}
//? if >=1.21.10 <26.1 {
/*import net.minecraft.client.renderer.state.LevelRenderState;
*///?} elif >=26.1 {
/*import net.minecraft.client.renderer.state.level.LevelRenderState;
*///?}
//? if >=26.1 {
/*import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL45C;
*///?} elif >=1.21.5 {
/*import com.mojang.blaze3d.opengl.GlDevice;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import org.lwjgl.opengl.GL30;
import java.util.function.UnaryOperator;
*///?}
//? if >=26.2 {
/*import com.crystalgraphics.mc.modern.platform.vulkan.Blaze3dVulkanHost;
*///?}

/**
 * <b>The one class a modern loader talks to</b> — everything the engine does per frame, per reload
 * and at shutdown, written once for Forge, NeoForge and Fabric.
 *
 * <p>A loader subscribes its own events and forwards; it holds no engine logic of its own. That is the
 * whole point: the three used to carry the same four bodies, so a fix landed in one and the other two
 * kept the bug — silently, since each loader is only ever run on its own.</p>
 *
 * <pre>{@code
 * // Forge / NeoForge
 * if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES)
 *     LifecycleModern.opaquePass(event.getPartialTick());
 *
 * // Fabric
 * WorldRenderEvents.AFTER_ENTITIES.register(ctx -> LifecycleModern.opaquePass(ctx.tickDelta()));
 * }</pre>
 *
 * <p>What stays in a loader is the part that genuinely differs: which event to subscribe to, and which
 * stage of it counts. Everything after that is here.</p>
 */
public final class LifecycleModern {

    private LifecycleModern() {
    }

    //? if >=1.21.10 {
    /*// The level has submitted its entities (LevelRenderer.submitEntities): the scene's host-drawn components are
    // submitted after them, into the same collector under the level's camera, and drawn in its feature frame
    public static void worldSubmit(LevelRenderState level, SubmitNodeCollector collector) {
        if (!canRender()) return;
        CgHostWorld.Host host = CgPlatform.get(CgHostWorld.HOST);
        if (!(host instanceof HostWorldModern)) return;
        ((HostWorldModern) host).submitting(collector, level.cameraRenderState);
        // Culled by this frame's camera, which the opaque hook captures only after: one of its own, the frame's untouched
        Minecraft mc = Minecraft.getInstance();
        float partialTick = mc.getDeltaTracker().getGameTimeDeltaPartialTick(true);
        HostCameraModern.capture(mc, partialTick, SUBMIT_CAMERA);
        CgHostWorld.drawPoint(SUBMIT_CAMERA, IDENTITY, partialTick);
    }

    private static final Matrix4fc IDENTITY = new Matrix4f();
    private static final CgCamera SUBMIT_CAMERA = new CgCamera();
    *///?}

    /**
     * Minecraft has drawn its opaque world; run the engine's opaque passes.
     *
     * <p>Forge and NeoForge call this from {@code RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES},
     * Fabric from {@code WorldRenderEvents.AFTER_ENTITIES} — the same moment, after block entities and
     * before the translucent chunk layer.</p>
     *
     * @param partialTick the loader's frame interpolation factor
     */
    public static void opaquePass(float partialTick) {
        if (!canRender()) return;
        Minecraft mc = Minecraft.getInstance();
        CgHostFrame frame = CgStageHost.frame(CgStageHost.WORLD_OPAQUE);
        HostCameraModern.capture(mc, partialTick, frame.camera());
        //? if <1.21.10 {
        // Minecraft's objects in the scene, by Minecraft's renderers with its state: before the section, into its depth
        CgHostWorld.drawPoint(frame.camera(), partialTick);
        //?}
        CgDeviceSection.begin();
        try {
            // Named, not bound: Fabulous graphics leaves one of its OIT targets bound
            int mainFbo = bindMainTarget(mc);
            worldDepth(true);
            try {
                frame.set(partialTick, Windows.of(mc).getWidth(), Windows.of(mc).getHeight(), mainFbo);
                EnvironmentModern.capture(mc, partialTick, frame.camera(), frame.environment());
                TexturesModern.capture(mc, frame.textures());
                WorldEventsModern.poll(mc);
                CgStageHost.fire(CgStageHost.WORLD_OPAQUE);
            } finally {
                worldDepth(false);
            }
        } finally {
            CgDeviceSection.end();
        }
        // Off unless -Dcrystalgraphics.host.verify=true. @see HostStateVerifier
        HostStateVerifier.verify("opaque");
    }

    /**
     * Minecraft has drawn its translucent world, clouds and weather; run the engine's transparent pass.
     *
     * <p>After clouds and weather so the distortion bends them: Forge from {@code Stage.AFTER_LEVEL} (1.20-1.21.1;
     * {@code AFTER_WEATHER} before) and a node mixin from 1.21.3, NeoForge from {@code AFTER_LEVEL}/{@code AfterLevel},
     * Fabric from {@code WorldRenderEvents.LAST} and a node mixin from 1.21.10. The full table is
     * {@code docs/MINECRAFT_INTEGRATION.md} § <i>The world passes</i>.</p>
     *
     * <p>Engine geometry lands in the main FBO, outside Iris's GBuffer chain; {@code CgShaderPacks} says
     * whether a pack is in use.</p>
     */
    public static void transparentPass() {
        if (!canRender()) return;
        CgDeviceSection.begin();
        try {
            Minecraft mc = Minecraft.getInstance();
            int mainFbo = bindMainTarget(mc);
            worldDepth(true);
            try {
                // The opaque callback's frame, which this one shares: one level render. Its target bound again.
                CgHostFrame host = CgStageHost.frame(CgStageHost.WORLD_TRANSPARENT);
                host.set(host.partialTick(), Windows.of(mc).getWidth(), Windows.of(mc).getHeight(), mainFbo);
                CgStageHost.fire(CgStageHost.WORLD_TRANSPARENT);
            } finally {
                worldDepth(false);
            }
        } finally {
            CgDeviceSection.end();
        }
        HostStateVerifier.verify("transparent");
    }

    /**
     * Minecraft has drawn its HUD: fire {@link CgRenderStage#HUD}. Once a frame, from a hook that fires once (never
     * Forge's per-element overlay event).
     *
     * <pre>{@code
     * // Fabric: HudRenderCallback (HUD elements from 26.1); Forge: RenderGuiEvent.Post, a GUI layer from 1.20.6;
     * // NeoForge: RenderGuiEvent.Post
     * LifecycleModern.hud();
     * }</pre>
     */
    public static void hud() {
        hud(null);
    }

    /** {@link #hud()} from a hook that has the era's GUI object ({@code GuiGraphics}), which the pictures probe draws with. */
    public static void hud(@Nullable Object gui) {
        if (canRender()) CgPicturesProbe.hud(gui);
        overlay(CgRenderStage.HUD);
    }

    /** A screen has drawn: fire {@link CgRenderStage#SCREEN}. From each loader's screen-render event, after it. */
    public static void screen() {
        overlay(CgRenderStage.SCREEN);
    }

    /** 1.21.6+ GUI stages owed to the frame end. */
    private static boolean hudAtFrameEnd, screenAtFrameEnd;

    private static void overlay(CgRenderStage stage) {
        // From 1.21.6 the GUI is recorded and rendered at the frame's end (26.1 even extracts it before the level):
        // drawn from its hooks, a GUI stage lands under vanilla's GUI
        //? if >=1.21.6 {
        /*if (stage == CgRenderStage.HUD) hudAtFrameEnd = true;
        else screenAtFrameEnd = true;
        *///?} else {
        fireOverlay(stage);
        //?}
    }

    private static void fireOverlay(CgRenderStage stage) {
        if (!canRender()) return;
        Minecraft mc = Minecraft.getInstance();
        // The pointer first, so a listener has it where it is before the stage paints over it
        if (stage == CgRenderStage.SCREEN) ScreenInputModern.frame();
        // Minecraft's GUI batch drawn first, or it flushes over the stage: a tooltip's text is left in it, unflushed.
        // Before 1.15 GUI draws are immediate; from 1.21.6 the GUI is recorded and drawn at the frame's end.
        //? if >=1.15 <1.21.6 {
        mc.renderBuffers().bufferSource().endBatch();
        //?}
        // The draw point: Minecraft draws its objects into targets of its own here, before our section opens
        CgHostPictures.drawPoint();
        CgDeviceSection.begin();
        try {
            int mainFbo = bindMainTarget(mc);
            CgStageHost.fireOverlay(stage, Windows.of(mc).getWidth(), Windows.of(mc).getHeight(),
                    (float) Windows.of(mc).getGuiScale(), mainFbo);
        } finally {
            CgDeviceSection.end();
        }
    }

    /**
     * The level's view and projection, from a node mixin at the head of {@code LevelRenderer.renderLevel} on
     * 1.21.6–1.21.11: the only place Minecraft hands the projection over on the CPU there.
     */
    public static void levelMatrices(Matrix4fc view, Matrix4fc projection) {
        HostCameraModern.levelMatrices(view, projection);
    }

    /**
     * Draws into Minecraft's world depth as that world does: 26.2 renders reversed-Z, nearer greater and
     * cleared to 0, on OpenGL as on Vulkan. Earlier versions are standard, and this does nothing there.
     * @see CgDepthConvention#host
     */
    private static void worldDepth(boolean inWorld) {
        //? if >=26.2 {
        /*CgDepthConvention.host(inWorld);
        *///?}
    }

    /**
     * The host has drawn its whole frame, GUI included; end ours. Once per host frame, a world frame
     * and a title-screen frame alike — the resize check, then {@link CgGraphicsLifecycle#tickFrame()},
     * whose {@code onFrame} listeners are the last point to draw over the host's picture.
     *
     * <pre>{@code
     * // Forge: TickEvent.RenderTickEvent at END (Post from 1.20.4); NeoForge: RenderFrameEvent.Post;
     * // Fabric: a node mixin at GameRenderer.render TAIL
     * LifecycleModern.frameEnd();
     * }</pre>
     */
    public static void frameEnd() {
        if (canRender()) {
            // Before onFrame's listeners, which draw over everything (CrystalGUI's desktop on 1.21.6+).
            if (hudAtFrameEnd) {
                hudAtFrameEnd = false;
                fireOverlay(CgRenderStage.HUD);
            }
            if (screenAtFrameEnd) {
                screenAtFrameEnd = false;
                fireOverlay(CgRenderStage.SCREEN);
            }
            if (CgLoadingScreen.hostDraws() && CgGraphicsLifecycle.isInitialized() && !HeldFirstScreen.overHostLoading()) {
                drawLoadingScreen();
            }
            FrameHooks.endFrame();
            WorldInputModern.frame();
        }
        // Outside the check: an engine that stood down hid the screen, and the first menu must still open
        CgLoadingScreen.runHeld();
    }

    /** Our loading screen over the frame, in a host section of its own on the main target. */
    private static void drawLoadingScreen() {
        Minecraft mc = Minecraft.getInstance();
        // The world frame it fires draws as the world will: 26.2's reversed depth into D32_FLOAT, so a Vulkan
        // pipeline it builds is the world's
        //? if >=26.2 {
        /*CgLoadingScreen.hostWorld(CgFormat.DEPTH32_FLOAT, true);
        *///?}
        CgDeviceSection.begin();
        try {
            CgLoadingScreen.draw(bindMainTarget(mc), Windows.of(mc).getWidth(), Windows.of(mc).getHeight());
        } finally {
            CgDeviceSection.end();
        }
    }

    /**
     * The client has run a game tick: read the world events it brought. A tick, not a frame, because a hurt lasts half a
     * second and a lightning bolt a few ticks, and a slow frame spans both.
     *
     * <pre>{@code
     * // Forge: TickEvent.ClientTickEvent at END (Post from 1.20.4); NeoForge: ClientTickEvent.Post (TickEvent before
     * // 1.20.6); Fabric: ClientTickEvents.END_CLIENT_TICK
     * LifecycleModern.clientTick();
     * }</pre>
     */
    public static void clientTick() {
        WorldEventsModern.tick(Minecraft.getInstance());
        CgEngineLifecycle.clientTick();
    }

    /**
     * The head of a client tick, before the game reads its keys: a held camera releases them all here.
     *
     * <pre>{@code
     * // Forge: TickEvent.ClientTickEvent at START (Pre from 1.20.4); NeoForge: ClientTickEvent.Pre (TickEvent before
     * // 1.20.6); Fabric: ClientTickEvents.START_CLIENT_TICK
     * LifecycleModern.clientTickStart();
     * }</pre>
     */
    public static void clientTickStart() {
        HostCameraModern.tickStart();
    }

    /**
     * The client has left its server, or its singleplayer world: the connection closes, and a camera held as it goes is
     * given back, its perspective, HUD and keys with it.
     *
     * <pre>{@code
     * // Forge, NeoForge: ClientPlayerNetworkEvent.LoggingOut; Fabric: ClientPlayConnectionEvents.DISCONNECT
     * LifecycleModern.clientDisconnected();
     * }</pre>
     */
    public static void clientDisconnected() {
        NetworkModern.clientDisconnected();
        HostCameraModern.levelGone();
    }

    /**
     * An entity joined the client level. Loaders call it for client levels only: in single player the integrated
     * server's levels post the same event.
     *
     * <pre>{@code
     * // Forge, NeoForge: EntityJoinLevelEvent (EntityJoinWorldEvent to 1.18.2), when event.getLevel().isClientSide()
     * // Fabric: ClientEntityEvents.ENTITY_LOAD
     * LifecycleModern.entityJoined(entity);
     * }</pre>
     */
    public static void entityJoined(Entity entity) {
        WorldEventsModern.joined(entity);
        ActorsModern.joined(entity);
    }

    /** An entity left the client level: {@link #entityJoined}'s pair, from the matching leave event. */
    public static void entityLeft(Entity entity) {
        WorldEventsModern.left(entity);
        ActorsModern.left(entity);
    }

    /**
     * An entity joined one of the server's levels: its properties and its type's actor are made there too. Loaders call it for server levels
     * only, on both sides (single player's integrated server is a server). Names no client class.
     *
     * <pre>{@code
     * // Forge, NeoForge: EntityJoinLevelEvent (EntityJoinWorldEvent to 1.18.2), when !event.getLevel().isClientSide()
     * // Fabric: ServerEntityEvents.ENTITY_LOAD
     * LifecycleModern.entityJoinedServer(entity);
     * }</pre>
     */
    public static void entityJoinedServer(Entity entity) {
        CgNetEntities.enteredServer(entity, LevelEntityQueryModern.typeOf(entity));
    }

    /** An entity left one of the server's levels: {@link #entityJoinedServer}'s pair, where the loader has the event. */
    public static void entityLeftServer(Entity entity) {
        CgNetEntities.leftServer(entity);
    }

    //? if <1.14.4 {
    /*// Forge loads no mixins there, so no targetFreed: the GUI scale's change, which remakes the main target, is watched
    private static float guiScale;
    *///?}

    /**
     * Minecraft is freeing a render target's images. Every {@code RenderTarget.resize} does, to make them again, often
     * under the same GL names: a GUI scale change remakes the main target's at the same size.
     *
     * <pre>{@code
     * // Each loader's node mixin MainTargetHook, at the head of RenderTarget.destroyBuffers
     * LifecycleModern.targetFreed(this);
     * }</pre>
     *
     * @param target the {@code RenderTarget}; any but the main one is ignored
     */
    public static void targetFreed(Object target) {
        // The engine first: nothing is imported before it starts, and Minecraft may not have its main target yet
        if (CgGraphicsLifecycle.isInitialized() && target == CgMinecraftClient.mainTarget(Minecraft.getInstance())) {
            CgGraphicsLifecycle.onTargetsRemade();
        }
    }

    /**
     * Minecraft's main target's GL framebuffer, which a stage or a paint names as its current target. Below 1.21.5 it
     * is bound too, through Minecraft, so its cache and the driver agree.
     *
     * <pre>{@code
     * int fbo = LifecycleModern.bindMainTarget(Minecraft.getInstance());
     * }</pre>
     *
     * <p>From 1.21.5 Minecraft binds a target only inside its own render passes, and a target there has no
     * framebuffer of its own: its colour texture keeps one per depth attachment.</p>
     */
    public static int bindMainTarget(Minecraft mc) {
        //? if <1.14.4 {
        /*float scale = (float) Windows.of(mc).getGuiScale();
        if (scale != guiScale) {
            guiScale = scale;
            CgGraphicsLifecycle.onTargetsRemade();
        }
        *///?}
        //? if >=26.1 {
        /*return mainFbo(CgMinecraftClient.mainTarget(mc));
        *///?} elif >=1.21.5 {
        /*RenderTarget main = mc.getMainRenderTarget();
        return ((GlTexture) hostTexture.apply(main.getColorTexture()))
                .getFbo(((GlDevice) hostDevice.apply(RenderSystem.getDevice())).directStateAccess(),
                        hostTexture.apply(main.getDepthTexture()));
        *///?} else {
        mc.getMainRenderTarget().bindWrite(false);
        return mc.getMainRenderTarget().frameBufferId;
        //?}
    }

    //? if >=1.21.5 <26.1 {
    /*private static UnaryOperator<GpuTexture> hostTexture = UnaryOperator.identity();
    private static UnaryOperator<GpuDevice> hostDevice = UnaryOperator.identity();

    // For a loader that wraps Minecraft's GL texture and device in its own (NeoForge's dev-time validation),
    // set once at start: the GL object under each. A null texture must come back null.
    public static void unwrapWith(UnaryOperator<GpuTexture> texture, UnaryOperator<GpuDevice> device) {
        hostTexture = texture;
        hostDevice = device;
    }

    // The GL texture under one the loader may have wrapped: what a cast to GlTexture needs.
    public static GpuTexture hostTexture(GpuTexture texture) {
        return hostTexture.apply(texture);
    }
    *///?}

    // Whether the main target's depth carries stencil: vanilla's never does, NeoForge's does when a mod asks.
    //? if >=26.2 {
    /*private static boolean hasStencil(RenderTarget main) {
        return main.getDepthTexture() != null && main.getDepthTexture().getFormat().hasStencilAspect();
    }
    *///?} elif >=26.1 {
    /*private static boolean hasStencil(RenderTarget main) {
        // NeoForge's DEPTH24_STENCIL8 and DEPTH32_STENCIL8; vanilla 26.1 has no stencil format to name.
        return main.getDepthTexture() != null && main.getDepthTexture().getFormat().name().contains("STENCIL");
    }
    *///?}

    // The main target's framebuffer. Under Vulkan (26.2) a host framebuffer of our device's over Minecraft's images.
    //? if >=26.2 {
    /*private static int mainFbo(RenderTarget main) {
        if (GraphicsApi.vulkan()) Blaze3dVulkanHost.current().matchSurface(main.width, main.height);
        return mainFbo(main.getColorTexture(), main.getDepthTexture(), hasStencil(main));
    }

    private static int name(GpuTexture texture) {
        return texture == null ? 0 : ((GlTexture) texture).glId();
    }
    *///?} elif >=26.1 {
    /*private static int mainFbo(RenderTarget main) {
        return mainFbo(main.getColorTexture(), main.getDepthTexture(), hasStencil(main));
    }

    private static int name(GpuTexture texture) {
        return texture == null ? 0 : ((GlTexture) texture).glId();
    }
    *///?}

    //? if >=26.1 {
    /*private static int mainFbo = -1;
    private static GpuTexture mainColor;
    private static GpuTexture mainDepth;

    // OUR framebuffer over the main target's two textures: from 26.1 Minecraft's own is kept on a
    // package-private device (GlDevice). Attached as Minecraft's FrameBufferCache attaches them -- depth
    // alone, or depth and stencil when the texture has both (NeoForge's stencilled target), which is what
    // the depth snapshot reads its format and blit mask from. Made with DSA: nothing bound.
    //
    // Keyed on the TEXTURE OBJECTS, not their GL names: a resize deletes both while this framebuffer is
    // bound, which detaches them, and the driver can hand the new ones the same names -- keyed on names,
    // the empty framebuffer was kept and every draw after a maximise-then-restore failed as incomplete.
    private static int mainFbo(GpuTexture color, GpuTexture depth, boolean stencil) {
        if (mainFbo != -1 && mainColor == color && mainDepth == depth) return mainFbo;
        deleteMainFbo();
        int depthAttachment = stencil ? GL30.GL_DEPTH_STENCIL_ATTACHMENT : GL30.GL_DEPTH_ATTACHMENT;
        //? if >=26.2 {
        if (GraphicsApi.vulkan()) {
            mainFbo = Blaze3dVulkanHost.current().framebuffer(color, depth);
        } else {
            mainFbo = GL45C.glCreateFramebuffers();
            GL45C.glNamedFramebufferTexture(mainFbo, GL30.GL_COLOR_ATTACHMENT0, name(color), 0);
            GL45C.glNamedFramebufferTexture(mainFbo, depthAttachment, name(depth), 0);
        }
        //?} else {
        /^mainFbo = GL45C.glCreateFramebuffers();
        GL45C.glNamedFramebufferTexture(mainFbo, GL30.GL_COLOR_ATTACHMENT0, name(color), 0);
        GL45C.glNamedFramebufferTexture(mainFbo, depthAttachment, name(depth), 0);
        ^///?}
        mainColor = color;
        mainDepth = depth;
        CgEngineLifecycle.addListener(MAIN_FBO_OWNER);
        return mainFbo;
    }

    private static void deleteMainFbo() {
        //? if >=26.2 {
        if (mainFbo != -1 && GraphicsApi.vulkan()) Blaze3dVulkanHost.current().forgetFramebuffer(mainFbo);
        else if (mainFbo != -1) GL30.glDeleteFramebuffers(mainFbo);
        //?} else {
        /^if (mainFbo != -1) GL30.glDeleteFramebuffers(mainFbo);
        ^///?}
        mainFbo = -1;
    }

    // Idempotent to register; releases the framebuffer while the context is still whole.
    private static final CgLifecycleListener MAIN_FBO_OWNER = new CgLifecycleListener() {
        @Override
        public void onContextDestroy() {
            deleteMainFbo();
        }
    };
    *///?}

    private static Boolean canRender;

    /**
     * Whether this session can render: Minecraft's GL context, or from 26.2 its Vulkan
     * device, which then hosts ours. Decided once, on the render thread. A {@code false} stands the engine down
     * for the session ({@link CgGraphicsLifecycle#standDown}) and says why.
     *
     * <pre>{@code
     * if (!LifecycleModern.canRender()) return;   // before painting outside a world pass
     * }</pre>
     */
    public static boolean canRender() {
        // After the game's shutdown signal nothing of ours may record: under Vulkan the device is closing.
        if (CgGraphicsLifecycle.isContextDestroyed()) return false;
        if (canRender == null) {
            String refused = refusal();
            canRender = refused == null;
            if (!canRender) CgGraphicsLifecycle.standDown(refused);
        }
        return canRender;
    }

    // Why this session cannot render, or null. Under Vulkan the hosted device is built here, so a failure to
    // host stands the engine down with its cause rather than failing in the middle of a frame.
    private static String refusal() {
        //? if >=26.3 {
        /*// Forge's world hooks run inside the render pass Minecraft opens for terrain, where Blaze3D refuses our
        // submit; stood down until the 26.3 bring-up settles them (plan platform-transparent-pass).
        if (GraphicsApi.vulkan()) return "26.3 under Vulkan is not supported yet";
        *///?}
        if (GraphicsApi.vulkan()) {
            try {
                CgPlatform.startDevice();
                return null;
            } catch (RuntimeException | LinkageError failed) {
                LogManager.getLogger("CrystalGraphics").error("[cg] cannot host on Minecraft's Vulkan device", failed);
                return "Minecraft's Vulkan device could not host CrystalGraphics (" + failed + ")";
            }
        }
        //? if >=26.3 {
        /*return null;   // no GLFW to ask: a device that is not Vulkan is GL
        *///?} else {
        return GLFW.glfwGetCurrentContext() != 0L ? null : "no GL context on the render thread";
        //?}
    }

    /** A resource reload landed — drop every cache built from assets. */
    public static void reload() {
        CgAssetReloader.reload();
        resourcesLoaded = true;
    }

    private static volatile boolean resourcesLoaded;

    /** Whether the client's first resource reload has finished: the engine may start, reading shaders from it. */
    static boolean resourcesLoaded() {
        return resourcesLoaded;
    }

    /**
     * The game is closing.
     *
     * <p>Frees what the engine holds, from the render thread with the context whole, then stops it: the render
     * stages Minecraft keeps dispatching after its shutdown signal reach nothing. Under Vulkan our device then closes
     * from Blaze3D's destroy queue, before Minecraft's own device goes. @see CgEngineLifecycle#shutdown</p>
     */
    public static void shutdown() {
        CgEngineLifecycle.shutdown();
        //? if >=26.2 {
        /*if (GraphicsApi.vulkan()) Blaze3dVulkanHost.shutdown();
        *///?}
    }
}
