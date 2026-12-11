package com.crystalgraphics.demo;

import com.crystalgraphics.variable.CgVar;
import com.crystalgraphics.render.scene.CgScene;
import com.crystalgraphics.render.scene.component.CgHazeComponent;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.trace.CgChannels;
import com.crystalgraphics.api.material.CgBlendMode;
import com.crystalgraphics.api.material.CgMaterial;
import com.crystalgraphics.api.material.CgMaterialDefinition;
import com.crystalgraphics.api.material.CgMaterialUsage;
import com.crystalgraphics.api.mesh.CgMeshShapes;
import com.crystalgraphics.collision.debug.CgCollisionDebug;
import com.crystalgraphics.easing.CgEasings;
import com.crystalgraphics.easing.CgKeyframes;
import com.crystalgraphics.render.scene.renderer.feature.light.CgLightCollector;
import com.crystalgraphics.render.scene.renderer.feature.light.CgSceneLights;
import com.crystalgraphics.render.precache.CgPipelinePrecache;
import com.crystalgraphics.shape.CgPose;
import com.crystalgraphics.shape.primitive.CgBox;
import com.crystalgraphics.shape.primitive.CgSphere;
import com.crystalgraphics.vfx.CgVfxOwner;
import com.crystalgraphics.vfx.look.CgVfxLook;
import com.crystalgraphics.vfx.look.CgVfxSchema;
import com.crystalgraphics.vfx.particle.CgVfxEmitter;
import com.crystalgraphics.vfx.particle.CgVfxModule;
import com.crystalgraphics.vfx.particle.gpu.CgVfxDrawnChannel;
import com.crystalgraphics.vfx.particle.renderer.CgVfxRendererProperties;
import com.crystalgraphics.vfx.particle.renderer.CgVfxRenderers;
import com.crystalgraphics.vfx.particle.spawn.CgVfxEmitterState;
import com.crystalgraphics.vfx.system.CgVfxSystemInstance;
import javax.annotation.Nullable;
import org.joml.Matrix4f;

/**
 * A light show over the ground round a point, every kind of world light ({@link CgSceneLights}) at once, made for the
 * night: a mirror ball sweeping coloured spots over the ground, two searchlights crossing the arena, a carousel of
 * rainbow lights, a neon arch of tubes with colour chasing along it, a lightsaber duel flashing where the blades meet,
 * fireworks and a swarm of fireflies whose particles are lights, and lightning flooding everything every few seconds.
 * The lights light what is transparent too (the world lights' translucency volume): a ring of tinted glass round the
 * carousel. And the whole arena stands in a thin haze the lights glow in, the spots
 * and searchlights as beams.
 *
 * <pre>
 *   fireworks      arch (tubes)      fireworks
 *   fireflies    ball (spots)    duel (tubes)
 *                carousel (points) in glass
 *   searchlight                  searchlight
 * </pre>
 *
 * <pre>{@code
 * CgLightsDemo demo = new CgLightsDemo(CgVfx.owner("crystalgraphics"));
 * demo.precache();                                         // then nothing until demo.ready()
 * demo.submit(CgScene.client(), x, y, z, seconds);   // each frame, before the world records
 * }</pre>
 *
 * <p>{@code CgRenderDemo}'s {@code lights}.</p>
 */
public final class CgLightsDemo {

    private static final CgVfxSchema SCHEMA = CgVfxSchema.of("crystalgraphics:demo/lights");
    private static final CgSphere MARK = CgSphere.of(0.12), BALL_MARK = CgSphere.of(0.6);
    private static final int BALL = 16, CAROUSEL = 12, ARCH = 9;
    /** Seconds between lightning strikes, and when in it each of its three flashes falls and how long it lasts. */
    private static final float STORM = 9f;
    private static final float[][] FLASHES = {{0f, 0.07f}, {0.16f, 0.06f}, {0.34f, 0.22f}};

    private static final int ZONE_SUBMIT = CgTrace.name("demo.lights.submit");
    private final CgVfxOwner vfx;
    private final CgVfxLook particles = CgVfxLook.builder(SCHEMA)
            .emitter(fireworks("fireworksGold", 0xFFFFC040, 0xFFFF4020, 3.1f, -20f, -12f))
            .emitter(fireworks("fireworksNeon", 0xFF40E0FF, 0xFFFF40E0, 2.3f, 20f, -12f))
            .emitter(fireflies()).build();
    /** The glass ring's panes round the carousel, and their tints, each with its alpha. */
    private static final int PANES = 8;
    private static final float[][] TINTS = {{0.85f, 0.9f, 1f, 0.35f}, {0.6f, 0.8f, 1f, 0.45f}, {1f, 0.7f, 0.8f, 0.45f},
            {0.75f, 1f, 0.75f, 0.45f}};
    private final Matrix4f pane = new Matrix4f();
    private CgMaterial glass;
    /**
     * The haze's extinction a block (-Dcrystalgraphics.demo.lightsHaze): thin, since the show's lights are bright enough
     * to light a floor several times its colour, and a thicker haze glows white round them.
     */
    private static final float HAZE = CgVar.number("crystalgraphics.demo.lightsHaze", 0.003f, 0f, 1f,
            CgVar.DEV | CgVar.RESTART, "The lights demo's haze: extinction a block.").get();
    /**
     * How strongly the beams (the mirror ball's spots and the searchlights) shine in the haze, over their intensity:
     * Unreal's VolumetricScatteringIntensity, raised as an artist raises it on a light meant to show its beam. At 1
     * a beam eight blocks from its source adds 2 of 255 to the haze round it (--mode=lights-air-quality).
     */
    private static final float BEAM_SCATTERING = 8f;
    /**
     * Extra point lights on a disc over the arena, in its haze, for measuring what a light costs
     * (-Dcrystalgraphics.demo.lightsSweep=n, none by default), all of one kind (-Dcrystalgraphics.demo.lightsSweepKind):
     * {@code exact} a particle light's defaults (no shadow, not sampled, not in the air), {@code shadowed} MegaLights'
     * rays, {@code scatter} glowing in the haze.
     */
    private static final int SWEEP = CgVar.integer("crystalgraphics.demo.lightsSweep", 0, 0, 100_000,
            CgVar.DEV | CgVar.RESTART, "The lights demo's sweep: that many lights of one kind.").get();
    private static final String SWEEP_KIND = CgVar.text("crystalgraphics.demo.lightsSweepKind", "exact",
            CgVar.DEV | CgVar.RESTART, "The kind of light the lights demo's sweep places.").get();
    /** The haze over the arena, spawned while the show plays. */
    @Nullable
    private CgHazeComponent haze;
    private final CgPose pose = new CgPose();
    private CgVfxSystemInstance<?> playing;
    private double playingX = Double.NaN, playingY, playingZ;

    public CgLightsDemo(CgVfxOwner vfx) {
        this.vfx = vfx;
    }

    /**
     * An intensity lighting a surface it faces {@code d} blocks off to {@code peak} times its colour: Unreal's simple
     * light gives albedo × intensity × N·L / (π d²).
     */
    private static float lit(float peak, float d) {
        return peak * (float) Math.PI * d * d;
    }

    /** Glowing sparks, added over the scene. */
    private static CgVfxRendererProperties sparks(String id) {
        return CgVfxRenderers.sprite(id).material(CgMaterialDefinition.of("crystalgraphics:materials/demo_lights_" + id,
                "crystalgraphics:shaders/vfx/particle/spark.shader").blend(CgBlendMode.ADDITIVE).usage(CgMaterialUsage.SPRITES)
                .build()).build();
    }

    /**
     * A shell bursting high over one of the arena's back corners every {@code every} seconds, its sparks falling as
     * lights: away from the mirror ball, whose beams they would hide.
     */
    private static CgVfxEmitter fireworks(String name, int a, int b, float every, float dx, float dz) {
        return CgVfxEmitter.builder(name).capacity(600).state(CgVfxEmitterState.infinite(every)).burst(0f, 220)
                .at(dx, 11f, dz).shape(CgSphere.of(0.2)).outward().speed(6f, 9f).life(1.4f, 2.2f).size(0.06f, 0.1f)
                .color(a, 6f, b, 6f).module(new CgVfxModule.Gravity(4f)).module(new CgVfxModule.Drag(1.2f, 0f))
                .opacity(CgKeyframes.start(0f, 1f).to(0.6f, 1f, CgEasings.LINEAR).to(1f, 0f, CgEasings.IN_QUAD).build())
                .light(160f, 2f, CgVfxDrawnChannel.over(CgKeyframes.constant(1f)), CgVfxDrawnChannel.over(CgKeyframes.constant(1f)),
                        CgVfxDrawnChannel.over(CgKeyframes.constant(1f)),
                        // About 90 sparks a burst, each nearly full 5 blocks off (Cascade's (1 - d²/r²)²): together
                        // about a sixth of the colour of what they light there at night, each divided by the night's
                        // lightmap at it as every world light is.
                        CgVfxDrawnChannel.over(CgKeyframes.start(0f, 0.11f).to(1f, 0f, CgEasings.IN_QUAD).build()))
                .renderer(sparks(name)).renderer(CgVfxRenderers.light(name + "Light").field("spawn_fraction", 0.4)
                        .field("inverse_squared_falloff", false).build())
                .build();
    }

    /** Fireflies drifting over a meadow beside the arena, every one a small light fading in and out. */
    private static CgVfxEmitter fireflies() {
        return CgVfxEmitter.builder("fireflies").capacity(512).state(CgVfxEmitterState.infinite(1f)).rate(70f)
                .at(-11f, 1.2f, 4f).shape(CgBox.of(5, 1, 5)).speed(0.1f, 0.5f).life(4f, 7f).size(0.05f, 0.09f)
                .color(0xFFC8FF50, 5f, 0xFF60FF90, 5f).module(new CgVfxModule.Turbulence(1.4f, 0.6f, 0.5f))
                .module(new CgVfxModule.Drag(1.5f, 0f))
                .opacity(CgKeyframes.start(0f, 0f).to(0.2f, 1f, CgEasings.OUT_QUAD).to(0.8f, 1f, CgEasings.LINEAR)
                        .to(1f, 0f, CgEasings.IN_QUAD).build())
                // Inverse-squared, as the world's lights: brighter the nearer, where a falloff exponent caps at its colour.
                .light(40f, 0f, CgVfxDrawnChannel.over(CgKeyframes.constant(1f)), CgVfxDrawnChannel.over(CgKeyframes.constant(1f)),
                        CgVfxDrawnChannel.over(CgKeyframes.constant(1f)),
                        // At its brightest about a third of the colour of what it lights a block off at night.
                        CgVfxDrawnChannel.over(CgKeyframes.start(0f, 0f).to(0.2f, 0.225f, CgEasings.OUT_QUAD)
                                .to(0.8f, 0.075f, CgEasings.LINEAR).to(1f, 0f, CgEasings.IN_QUAD).build()))
                .renderer(sparks("fireflies")).renderer(CgVfxRenderers.light("firefliesLight").field("spawn_fraction", 1.0)
                        .build())
                .build();
    }

    public void precache() {
        vfx.precache(particles);
        glass = CgMaterial.load("crystalgraphics:shaders/demo/glass.shader");
        programs = CgPipelinePrecache.request(pipelines -> pipelines.add(glass, false));
    }

    private CgPipelinePrecache.Request programs;

    public boolean ready() {
        return vfx.ready() && programs != null && programs.ready();
    }

    /** The show round a ground point {@code (x, y, z)} as it is at {@code seconds}. */
    public void submit(CgScene scene, double x, double y, double z, double seconds) {
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.MISC, ZONE_SUBMIT)) {
            CgLightCollector lights = scene.onceLights();
            float t = (float) (seconds % 3600.0);
            if (haze == null) haze = scene.haze().density(HAZE, 4f).box(x - 24, y - 1, z - 20, x + 24, y + 18, z + 20).spawn();
            else haze.box(x - 24, y - 1, z - 20, x + 24, y + 18, z + 20);
            mirrorBall(lights, x, y + 10, z - 2, t);
            searchlights(lights, x, y, z, t);
            carousel(lights, x, y, z + 4, t);
            glass(scene, x, y, z + 4);
            arch(lights, x, y, z - 13, t);
            duel(lights, x + 11, y, z + 3, t);
            lightning(lights, x, y, z, t);
            sweep(lights, x, y, z);
            // The particles: played once where the show stands, again where it moves to.
            if (playing == null || playing.state() == CgVfxSystemInstance.State.DEAD || playingX != x || playingY != y
                    || playingZ != z) {
                if (playing != null) playing.kill();
                playing = vfx.play(new CgVfxSystemInstance<>(particles, x, y, z));
                playingX = x;
                playingY = y;
                playingZ = z;
            }
        }
    }

    /** Sixteen narrow spots round a turning ball, each its own colour, sweeping circles over the ground. */
    private void mirrorBall(CgLightCollector lights, double x, double y, double z, float t) {
        CgCollisionDebug.shape(BALL_MARK, pose.at(x, y, z), 0xFFFFFFFF);
        for (int i = 0; i < BALL; i++) {
            double turn = i * 2 * Math.PI / BALL + t * 0.7, tilt = Math.toRadians(30 + 35 * ((i * 7) % BALL) / (double) BALL);
            float dx = (float) (Math.cos(turn) * Math.sin(tilt)), dy = (float) -Math.cos(tilt);
            float dz = (float) (Math.sin(turn) * Math.sin(tilt));
            lights.point(x, y, z, 30f, hue(i / (float) BALL + t * 0.05f), lit(4f, 14f)).spot(dx, dy, dz, 3f, 7f)
                    .volumetric(BEAM_SCATTERING);
        }
    }

    /** Two white searchlights from the arena's front corners, crossing and parting over it. */
    private void searchlights(CgLightCollector lights, double x, double y, double z, float t) {
        for (int side = -1; side <= 1; side += 2) {
            double sx = x + side * 15, sz = z + 12, sweep = Math.sin(t * 0.45 + side) * 0.9;
            float dx = (float) (-side * Math.cos(sweep) * 0.7), dz = (float) (-Math.cos(sweep * 0.7) * 0.9 + Math.sin(sweep) * 0.3);
            CgCollisionDebug.shape(MARK, pose.at(sx, y + 3, sz), 0xFFFFF4E0);
            lights.point(sx, y + 3, sz, 45f, 0xFFFFF4E0, lit(4f, 12f)).spot(dx, -0.3f, dz, 5f, 10f)
                    .volumetric(BEAM_SCATTERING);
        }
    }

    /** Twelve rainbow lights wheeling round the arena's middle, bobbing as they go. */
    private void carousel(CgLightCollector lights, double x, double y, double z, float t) {
        for (int i = 0; i < CAROUSEL; i++) {
            double a = i * 2 * Math.PI / CAROUSEL + t * 0.9;
            double lx = x + Math.cos(a) * 6, lz = z + Math.sin(a) * 6, ly = y + 1.4 + 0.6 * Math.sin(t * 2.2 + i);
            int colour = hue(i / (float) CAROUSEL + t * 0.08f);
            CgCollisionDebug.shape(MARK, pose.at(lx, ly, lz), colour);
            lights.point(lx, ly, lz, 7f, colour, lit(3f, 1.4f));
        }
    }

    /** Tinted panes standing in a ring just outside the carousel, facing in: each light lights the glass it passes. */
    private void glass(CgScene scene, double x, double y, double z) {
        for (int i = 0; i < PANES; i++) {
            double a = (i + 0.5) * 2 * Math.PI / PANES;
            float[] tint = TINTS[i % TINTS.length];
            pane.rotationY((float) (Math.PI / 2 - a)).scale(2.6f, 2.8f, 0.06f);
            scene.once().mesh(CgMeshShapes.cube(), glass).at(x + Math.cos(a) * 7.3, y + 1.4, z + Math.sin(a) * 7.3).transform(pane)
                    .customData(0, tint[0], tint[1], tint[2], tint[3]).add();
        }
    }

    /** A neon arch of tubes, a pulse of brightness chasing round it as its colours turn. */
    private void arch(CgLightCollector lights, double x, double y, double z, float t) {
        double radius = 6;
        for (int i = 0; i < ARCH; i++) {
            double a0 = Math.PI * i / ARCH, a1 = Math.PI * (i + 1) / ARCH;
            double x0 = x + Math.cos(a0) * radius, y0 = y + Math.sin(a0) * radius;
            double x1 = x + Math.cos(a1) * radius, y1 = y + Math.sin(a1) * radius;
            float pulse = 0.35f + 0.65f * (float) Math.pow(0.5 + 0.5 * Math.cos((i / (float) ARCH - t * 0.6) * 2 * Math.PI), 4);
            int colour = hue(0.75f + 0.25f * i / ARCH + t * 0.1f);
            CgCollisionDebug.line(x0, y0, z, x1, y1, z, colour);
            lights.point((x0 + x1) / 2, (y0 + y1) / 2, z, 14f, colour, lit(3f * pulse, 5f))
                    .tube((float) (x1 - x0), (float) (y1 - y0), 0f, (float) Math.hypot(x1 - x0, y1 - y0));
        }
    }

    /** A red and a blue saber swinging at each other; where they meet, a white flash. */
    private void duel(CgLightCollector lights, double x, double y, double z, float t) {
        float swing = (float) Math.sin(t * 2.6);
        float clash = (float) Math.pow(Math.max(0, Math.sin(t * 2.6 + Math.PI / 2)), 12);
        for (int side = -1; side <= 1; side += 2) {
            double hx = x + side * 1.3, hy = y + 1.1, a = Math.PI / 2 - side * (0.2 + 0.7 * (0.5 + 0.5 * swing));
            float dx = (float) (Math.cos(a) * -side), dy = (float) Math.sin(a);
            int colour = side < 0 ? 0xFFFF3030 : 0xFF3060FF;
            CgCollisionDebug.line(hx, hy, z, hx + dx * 1.8, hy + dy * 1.8, z, colour);
            lights.point(hx + dx * 0.9, hy + dy * 0.9, z, 10f, colour, lit(5f, 2f)).tube(dx, dy, 0f, 1.8f);
        }
        if (clash > 0.05f) lights.point(x, y + 2.6, z, 16f, 0xFFFFFFFF, lit(8f * clash, 4f));
    }

    /** Lightning far overhead every {@link #STORM} seconds: three flashes flooding the whole arena. */
    private void lightning(CgLightCollector lights, double x, double y, double z, float t) {
        float at = t % STORM, strength = 0f;
        for (float[] flash : FLASHES) {
            if (at >= flash[0] && at < flash[0] + flash[1]) strength = Math.max(strength, 1f - (at - flash[0]) / flash[1] * 0.6f);
        }
        if (strength > 0f) lights.point(x - 6, y + 40, z - 10, 90f, 0xFFD8E4FF, lit(2.5f * strength, 40f));
    }

    /** {@link #SWEEP}'s lights, on a golden-angle disc so any count covers it evenly. */
    private static void sweep(CgLightCollector lights, double x, double y, double z) {
        for (int i = 0; i < SWEEP; i++) {
            double r = 16 * Math.sqrt((i + 0.5) / SWEEP), a = i * 2.399963;
            CgLightCollector.Light light = lights.point(x + Math.cos(a) * r, y + 1.5, z + Math.sin(a) * r, 7f,
                    hue(i * 0.618f), lit(3f, 1.4f));
            switch (SWEEP_KIND) {
                case "exact" -> light.castsShadow(false).sampled(false).volumetric(0f);
                case "shadowed" -> light.volumetric(0f);
                case "scatter" -> light.castsShadow(false).sampled(false);
                default -> throw new IllegalArgumentException("crystalgraphics.demo.lightsSweepKind: " + SWEEP_KIND
                        + ", not exact, shadowed or scatter");
            }
        }
    }

    /** A saturated colour round the hue wheel, {@code h} in turns. */
    private static int hue(float h) {
        float r = channel(h + 1f / 3), g = channel(h), b = channel(h - 1f / 3);
        return 0xFF000000 | Math.round(r * 255) << 16 | Math.round(g * 255) << 8 | Math.round(b * 255);
    }

    private static float channel(float h) {
        h -= (float) Math.floor(h);
        return Math.max(0f, Math.min(1f, Math.abs(h * 6f - 3f) - 1f));
    }

    /** Ends the particles and the haze; the next submit plays them again. */
    public void clear() {
        if (playing != null) playing.kill();
        playing = null;
        if (haze != null) haze.remove();
        haze = null;
    }

    public void delete() {
        clear();
    }
}
