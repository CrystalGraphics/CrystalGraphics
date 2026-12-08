package com.crystalgraphics.demo;

import com.crystalgraphics.render.scene.CgScene;
import com.crystalgraphics.render.scene.renderer.CgFrameText;
import com.crystalgraphics.api.font.CgDefaultFont;
import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.material.CgMaterial;
import com.crystalgraphics.asset.kind.CgLookKinds;
import com.crystalgraphics.asset.load.CgAssetRef;
import com.crystalgraphics.asset.load.CgLoadPriority;
import com.crystalgraphics.asset.load.CgVfxAssets;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.text.render.CgTextDraw;
import com.crystalgraphics.api.paint.effect.CgEffect;
import com.crystalgraphics.api.material.CgBlendMode;
import com.crystalgraphics.api.paint.effect.CgEffectPaint;
import com.crystalgraphics.api.paint.effect.CgEffectPaint.Space;
import com.crystalgraphics.api.paint.gradient.CgGradient;
import com.crystalgraphics.text.style.CgTextStyle;
import org.joml.Quaternionf;

import java.util.Arrays;
import java.util.List;


/**
 * Seventeen text styles in the world, a station each: a 4×4 grid and Kakarot's "Critical!" left of its front row,
 * fixed where it was placed and facing where the camera stood then, a caption under each word naming what it shows: gradients over a glyph and a line; outlines under a fill,
 * over it and alone; stacked outlines; hard, soft, outlined, inset and additive shadows; skew, letter spacing and case;
 * a counting damage number; and seven shader stations, each a Text-domain material (one shader, {@code demo/text.shader},
 * its effect a value): galaxy, fire, an HSV rainbow, electricity, plasma, a hologram and a glitch. Each word is text in the
 * world ({@code scene.textOnce}), as a mod draws world text whose style takes an additive or material layer.
 *
 * <pre>{@code
 * CgTextDemo text = new CgTextDemo(labelFont);
 * text.precache();                                      // then ready() each frame until true
 * text.submit(scene, view, x, y, z, seconds);           // each frame, its point on the ground
 * text.clear();                                         // draws nothing until the next submit
 * }</pre>
 *
 * <p>{@code CgRenderDemo}'s {@code text}.</p>
 */
public final class CgTextDemo {

    /** Every style is sized at the font's 64 px, so its lengths read as pixels of it. */
    private static final int PX = 64;
    private static final float SIZE = PX * 72f / 96f;
    /** Blocks a pixel of the font is: a line about 1.4 blocks tall. */
    private static final float BLOCKS_PER_PX = 1.4f / PX;
    private static final int COLUMNS = 4;
    /** Hard shadows an extruded outline is drawn with: under a pixel a step at the damage number's 4.7 px. */
    private static final int EXTRUSION_STEPS = 5;
    /** The 4x4 grid, and the critical's word beside the damage number, left of the front row. */
    private static final int STATIONS = 17, CRITICAL_STATION = 16;
    private static final float SPACING = 7.5f, DEPTH = 5.5f, RISE = 1.4f, LIFT = 2.2f;

    /**
     * A critical hit's digits, measured from Kakarot's own atlas (Num_Dmg00_02.png): Arial Black, whose digits carry
     * the atlas's ink weight, sized so they stand its 46 px; a 2.2 px outline, its shape extruded 4.7 px down as the
     * atlas's dark mass is (one offset copy leaves a step at every corner), both (53, 12, 1); the fill's yellow-to-red
     * sampled down the digits from their top row; a slant of 0.57; a 38 px advance. The gradient's stops sit where the face's digits stand
     * in its line (0.26 to 0.79 of it).
     */
    private static final CgTextStyle DAMAGE = extruded(style("damage").font("system:Arial Black").size(46.6f)
            .skew(0.57f).letterSpacing(-55), 0.6f, 4.7f, 0xFF350C01)
            .effect(CgEffect.stroke("outline").width(2.2f).paint(0xFF350C01))
            .effect(CgEffect.fill("fill").paint(CgEffectPaint.gradient(Space.LINE, CgGradient.linear(180f)
                    .stop(0.264f, 0xFFFECE30).stop(0.317f, 0xFFFFC530).stop(0.527f, 0xFFFF7124).stop(0.684f, 0xFFFF2F13).stop(0.789f, 0xFFFE120C))))
            .build();

    private static final CgTextStyle NEON = style("neon")
            .effect(CgEffect.outerGlow("haze").spread(3f).blur(12f).blend(CgBlendMode.ADDITIVE).paint(0xC0FF2AA0))
            .effect(CgEffect.outerGlow("tube").spread(1f).blur(3f).blend(CgBlendMode.ADDITIVE).paint(0xFFFF60C0))
            .effect(CgEffect.fill("core").paint(0xFFFFE6F6))
            .build();

    /** The same tube unlit, as it shows for a beat of a stutter: dim pink glass, its glow all but gone. */
    private static final CgTextStyle NEON_OFF = style("neon_off")
            .effect(CgEffect.outerGlow("haze").spread(3f).blur(12f).blend(CgBlendMode.ADDITIVE).paint(0x14FF2AA0))
            .effect(CgEffect.fill("glass").paint(0xFF7A5868))
            .build();

    private static final CgTextStyle HOLLOW = style("hollow")
            .effect(CgEffect.outerGlow("glow").blur(6f).blend(CgBlendMode.ADDITIVE).paint(0x6040E0FF))
            .effect(CgEffect.stroke("ring").width(3f).align(CgEffect.Align.CENTRE).paint(0xFF60E8FF))
            .build();

    private static final CgTextStyle EMBOSSED = style("embossed")
            .effect(CgEffect.dropShadow("cast").offset(2f, 3f).blur(2f).paint(0x70000000))
            .effect(CgEffect.fill("stone").paint(0xFF9AA0A8))
            .effect(CgEffect.innerShadow("light").offset(2f, 2f).blur(1f).paint(0xD0FFFFFF))
            .effect(CgEffect.innerShadow("shade").offset(-2f, -2f).blur(1f).paint(0xC0202428))
            .build();

    private static final CgTextStyle COMIC = style("comic").skew(-0.12f)
            .effect(CgEffect.dropShadow("pop").offset(9f, 9f).outlined(true).paint(0xFFE01E3C))
            .effect(CgEffect.stroke("ink").width(6f).paint(0xFF000000))
            .effect(CgEffect.fill("fill").paint(0xFFFFE030))
            .build();

    private static final CgTextStyle STACKED = style("stacked")
            .effect(CgEffect.stroke("violet").width(16f).paint(0xFF5020A0))
            .effect(CgEffect.stroke("blue").width(12f).paint(0xFF2060E0))
            .effect(CgEffect.stroke("cyan").width(8f).paint(0xFF20D0F0))
            .effect(CgEffect.stroke("white").width(4f).paint(0xFFFFFFFF))
            .effect(CgEffect.fill("fill").paint(0xFF101830))
            .build();

    private static final CgTextStyle UPPER = style("level_up").transform(CgTextStyle.Transform.UPPER).letterSpacing(300)
            .effect(CgEffect.outerGlow("aura").spread(2f).blur(9f).blend(CgBlendMode.ADDITIVE).paint(0x90FFC030))
            .effect(CgEffect.stroke("gild").width(2f).paint(0xFF6A4000))
            .effect(CgEffect.fill("gold").paint(CgEffectPaint.gradient(Space.LINE, CgGradient.linear(180f)
                    .stop(0f, 0xFFFFF8D0).stop(0.5f, 0xFFFFC840).stop(0.52f, 0xFFD08A10).stop(1f, 0xFFFFE070))))
            .build();

    private static final CgTextStyle SPEED = style("speed").skew(0.35f)
            .effect(CgEffect.dropShadow("trail3").offset(-30f, 0f).opacity(0.18f).paint(0xFF3080FF))
            .effect(CgEffect.dropShadow("trail2").offset(-20f, 0f).opacity(0.35f).paint(0xFF3080FF))
            .effect(CgEffect.dropShadow("trail1").offset(-10f, 0f).opacity(0.6f).paint(0xFF50A0FF))
            .effect(CgEffect.stroke("edge").width(2f).paint(0xFF0A1A40))
            .effect(CgEffect.fill("fill").paint(0xFFFFFFFF))
            .build();

    private static final CgTextStyle EXTRUDE = extrude();

    private static final String[] CAPTIONS = {
            "Kakarot's critical hit; 1 to 9.9t and back, in units",
            "Additive glow layers; stutters to an unlit style",
            "An outline alone: the ring, centred on the edge",
            "Shader: nebula and twinkling stars, additive halo",
            "Shader: flames rising through the letters",
            "Shader: HSV hue cycling across the word",
            "Shader: bolts crackling over a dark charge",
            "Inset light and shade over a flat fill",
            "Hard offset shadow casting the outline",
            "Four stacked outlines under one fill",
            "Shader: plasma flowing over the run",
            "Shader, additive: scanlines, sweep and flicker",
            "Case transform and tracking: written \"level up!\"",
            "Skew and a motion trail of offset shadows",
            "Shader: torn bands under a static RGB split",
            "Twelve hard shadows: an extruded 3D face",
            "Kakarot's \"Critical!\": live text, not word art",
    };

    private final CgFont font = CgDefaultFont.bold(PX);
    private final CgFont labelFont;
    /** One program for every shader station: each a material asset of demo/text.shader with its own effect. */
    private final CgMaterial warm;
    private final CgTextStyle[] styles;
    /** Kakarot's "Critical!" as live text: an asset, so an edit to its file draws on the next frame (hot reload). */
    private static final CgAssetRef<CgTextStyle> CRITICAL_WORD =
            CgVfxAssets.ref(CgLookKinds.TEXT_STYLE, "crystalgraphics:demo/critical");
    /** The definition of {@link #CRITICAL_WORD} whose face was last read, so each reload reads its own once. */
    private CgTextStyle criticalFaced;
    private final String[] words = {"12.3k", "NEON", "HOLLOW", "GALAXY", "INFERNO", "RAINBOW", "ELECTRIC", "Embossed",
            "POW!", "STACKED", "PLASMA", "HOLOGRAM", "level up!", "SPEED", "GLITCH", "EXTRUDE", "Critical!"};

    private double seconds;
    /** The point the grid was last laid out round, and the turn it faces: fixed until the point moves. */
    private double laidX = Double.NaN, laidY, laidZ;
    private final Quaternionf facing = new Quaternionf();
    /** Where station {@code i}'s word stands, absolute, refreshed each submit. */
    private final double[] at = new double[STATIONS * 3];
    private long shownDamage = -1;

    public CgTextDemo(CgFont labelFont) {
        this.labelFont = labelFont;
        styles = stations().toArray(new CgTextStyle[0]);
        warm = CgMaterial.load(TEXT_SHADER).keyword("MSDF_MODE", true);
    }

    /**
     * Every station's style, in the grid's order: the critical's word, an asset, is null at its place. The shader
     * stations paint with material assets by id ({@code crystalgraphics:demo/text_<name>}), as CSS's
     * {@code material()} names them.
     *
     * <pre>{@code
     * CgTextStyle neon = CgTextDemo.stations().get(1);
     * }</pre>
     */
    public static List<CgTextStyle> stations() {
        CgEffectPaint plasma = fx("plasma"), hologram = fx("hologram"), rainbow = fx("rainbow"), fire = fx("fire"),
                electric = fx("electric"), glitch = fx("glitch"), galaxy = fx("galaxy");
        CgTextStyle galaxyStyle = style("galaxy").letterSpacing(60)
                .effect(CgEffect.outerGlow("halo").spread(3f).blur(12f).blend(CgBlendMode.ADDITIVE).paint(0x907040FF))
                .effect(CgEffect.stroke("rim").width(2.5f).paint(0xFFE8D8FF))
                .effect(CgEffect.fill("space").paint(galaxy))
                .build();
        CgTextStyle infernoStyle = style("inferno")
                .effect(CgEffect.dropShadow("heat").offset(0f, -8f).spread(2f).blur(10f).blend(CgBlendMode.ADDITIVE)
                        .paint(0xC0FF4A00))
                .effect(CgEffect.stroke("char").width(2.5f).paint(0xFF2A0600))
                .effect(CgEffect.fill("flames").paint(fire))
                .build();
        CgTextStyle rainbowStyle = style("rainbow")
                .effect(CgEffect.dropShadow("drop").offset(3f, 4f).blur(3f).paint(0x90000000))
                .effect(CgEffect.stroke("outline").width(3f).paint(0xFF101010))
                .effect(CgEffect.fill("spectrum").paint(rainbow))
                .build();
        CgTextStyle electricStyle = style("electric").skew(0.08f)
                .effect(CgEffect.outerGlow("charge").spread(3f).blur(10f).blend(CgBlendMode.ADDITIVE).paint(0xA040A0FF))
                .effect(CgEffect.stroke("insulation").width(2f).paint(0xFF020818))
                .effect(CgEffect.fill("bolts").paint(electric))
                .build();
        CgTextStyle plasmaStyle = style("plasma")
                .effect(CgEffect.dropShadow("drop").offset(3f, 4f).blur(4f).paint(0xA0000000))
                .effect(CgEffect.stroke("outline").width(3.5f).paint(0xFF120820))
                .effect(CgEffect.fill("plasma").paint(plasma))
                .build();
        CgTextStyle hologramStyle = style("hologram").letterSpacing(80)
                .effect(CgEffect.outerGlow("bloom").spread(2f).blur(10f).blend(CgBlendMode.ADDITIVE).paint(0x6020C0FF))
                .effect(CgEffect.fill("projection").blend(CgBlendMode.ADDITIVE).paint(hologram))
                .build();
        CgTextStyle glitchStyle = style("glitch").letterSpacing(40)
                .effect(CgEffect.dropShadow("red").offset(-5f, 0f).blend(CgBlendMode.ADDITIVE).paint(0xC0FF2040))
                .effect(CgEffect.dropShadow("blue").offset(5f, 1f).blend(CgBlendMode.ADDITIVE).paint(0xC02080FF))
                .effect(CgEffect.fill("signal").paint(glitch))
                .build();
        return Arrays.asList(DAMAGE, NEON, HOLLOW, galaxyStyle, infernoStyle, rainbowStyle, electricStyle, EMBOSSED,
                COMIC, STACKED, plasmaStyle, hologramStyle, UPPER, SPEED, glitchStyle, EXTRUDE, null);
    }

    /** Starts compiling the shader stations' program and loading the critical's style, and reads the damage's face. */
    public void precache() {
        DAMAGE.font(Math.round(DAMAGE.px()));
        CRITICAL_WORD.request(CgLoadPriority.PLAYING);
        for (CgTextStyle style : styles) {
            if (style == null) continue;
            for (CgEffect.Step step : style.effect().steps()) step.paint().drawnMaterial();   // asks for its asset
        }
        ready();
    }

    /** Whether the shader stations' program is built: it draws nothing until then. */
    public boolean ready() {
        return warm.precache();
    }

    /** The critical's style as last loaded, its face read once per definition; null until it has loaded. */
    private CgTextStyle critical() {
        CgTextStyle style = CRITICAL_WORD.loaded();
        if (style != null && style != criticalFaced) {
            style.font(Math.round(style.px()));
            criticalFaced = style;
        }
        return style;
    }

    private static final String TEXT_SHADER = "crystalgraphics:shaders/demo/text.shader";

    /** A shader station's paint: its material asset, {@code demo/text.shader} with the station's effect. */
    private static CgEffectPaint fx(String name) {
        return CgEffectPaint.material("crystalgraphics:demo/text_" + name);
    }

    /**
     * The grid this frame, its front row's middle on {@code (x, y, z)}, rows stepping away from the camera. Laid out
     * facing where the camera stood when the point moved (the demo moves it only for a new scene, a new level or a
     * jump), and fixed there: the words never turn after the camera.
     */
    public void submit(CgScene scene, CgCamera view, double x, double y, double z, double seconds) {
        this.seconds = seconds;
        if (x != laidX || y != laidY || z != laidZ) {
            laidX = x;
            laidY = y;
            laidZ = z;
            double toX = view.x() - x, toZ = view.z() - z, length = Math.max(1e-6, Math.hypot(toX, toZ));
            double backX = -toX / length, backZ = -toZ / length, acrossX = toZ / length, acrossZ = -toX / length;
            facing.rotationY((float) Math.atan2(toX, toZ));
            for (int i = 0; i < STATIONS; i++) {
                int row = i == CRITICAL_STATION ? 0 : i / COLUMNS, column = i == CRITICAL_STATION ? -1 : i % COLUMNS;
                double offset = (column - (COLUMNS - 1) * 0.5) * SPACING;
                at[i * 3] = x + acrossX * offset + backX * row * DEPTH;
                at[i * 3 + 1] = y + LIFT + row * RISE;
                at[i * 3 + 2] = z + acrossZ * offset + backZ * row * DEPTH;
            }
        }
        for (int i = 0; i < STATIONS; i++) {
            scene.textOnce(CAPTIONS[i]).at(at[i * 3], at[i * 3 + 1] - 1.05, at[i * 3 + 2]).height(0.28f).rotation(facing)
                    .font(labelFont).style(CgDemoStyles.LABEL).submit();
        }
        // A hit landing four times a second, climbing from single digits to the trillions, three random hits to each
        // order of magnitude, then back down: live text in a style, laid out only as it changes.
        long hit = (long) (seconds * 4.0);
        int step = (int) (hit % (2 * CLIMB)), order = (step < CLIMB ? step : 2 * CLIMB - 1 - step) / 3;
        long damage = POWERS[order] + (long) (unit(hit) * 9.0 * POWERS[order]);
        if (damage != shownDamage) {
            shownDamage = damage;
            words[0] = Long.toString(damage);
        }
        for (int i = 0; i < STATIONS; i++) word(scene, i);
    }

    /** Station {@code i}'s word: a label in the station's style, a line of it 1.4 blocks tall. */
    private void word(CgScene scene, int i) {
        CgTextStyle style = i == CRITICAL_STATION ? critical() : i == 1 && neonOut() ? NEON_OFF : styles[i];
        if (style == null) return;
        float height = BLOCKS_PER_PX * PX * (i == 0 ? 1f + 0.12f * punch(seconds) : 1f);
        CgFrameText label = scene.textOnce(words[i]).at(at[i * 3], at[i * 3 + 1], at[i * 3 + 2]).height(height)
                .rotation(facing);
        CgTextDraw draw = style.font() == null ? label.font(font) : label.draw();
        draw.style(style).contained(false).submit();
    }

    /**
     * Whether the neon tube is out this moment. Lit steadily, it stutters once every {@link #NEON_CYCLE} seconds at a
     * point that varies by cycle: out, back, out again, and in some cycles a longer drop before it catches. By time,
     * not frames, so it reads alike at any frame rate.
     */
    private boolean neonOut() {
        long cycle = (long) Math.floor(seconds / NEON_CYCLE);
        double into = seconds - cycle * NEON_CYCLE - (0.8 + 2.6 * unit(cycle));
        if (into < 0.0 || into > 0.4) return false;
        return into < 0.05 || (into > 0.09 && into < 0.13) || (into > 0.2 && into < 0.34 && unit(cycle + 7) > 0.4);
    }

    private static final double NEON_CYCLE = 4.7;

    /** A repeatable 0 to 1 from {@code n}. */
    private static double unit(long n) {
        return ((n * 0x9E3779B97F4A7C15L) >>> 40) / (double) (1 << 24);
    }

    /** 10 to the 0th through 12th: each order of magnitude the damage climbs through, single digits to trillions. */
    private static final long[] POWERS = {1L, 10L, 100L, 1_000L, 10_000L, 100_000L, 1_000_000L, 10_000_000L,
            100_000_000L, 1_000_000_000L, 10_000_000_000L, 100_000_000_000L, 1_000_000_000_000L};

    /** Hits from single digits to the top order: three to each. */
    private static final int CLIMB = 3 * POWERS.length;

    /** 1 at each hit, easing back to 0 over a quarter second. */
    private static float punch(double seconds) {
        double f = (seconds * 4.0) % 1.0;
        return (float) Math.max(0.0, 1.0 - f * 4.0);
    }

    /** A style at the demo's size, every length in pixels of its 64 px font. */
    private static CgTextStyle.Builder style(String name) {
        return CgTextStyle.builder("crystalgraphics:demo_text_" + name).size(SIZE);
    }

    /** {@code b} with its outline's shape swept to ({@code dx}, {@code dy}): a hard shadow every fifth of the way. */
    private static CgTextStyle.Builder extruded(CgTextStyle.Builder b, float dx, float dy, int argb) {
        for (int step = EXTRUSION_STEPS; step >= 1; step--) {
            float t = step / (float) EXTRUSION_STEPS;
            b.effect(CgEffect.dropShadow("extrusion" + step).offset(dx * t, dy * t).outlined(true).paint(argb));
        }
        return b;
    }

    private static CgTextStyle extrude() {
        CgTextStyle.Builder b = style("extrude");
        b.effect(CgEffect.dropShadow("ground").offset(16f, 18f).blur(6f).paint(0x80000000));
        for (int d = 12; d >= 1; d--) {
            int shade = 0x30 + d * 6;
            b.effect(CgEffect.dropShadow("depth" + d).offset(d, d).paint(0xFF000000 | shade << 16 | (shade / 3) << 8));
        }
        return b.effect(CgEffect.stroke("bevel").width(1.5f).paint(0xFFFFE0D0))
                .effect(CgEffect.fill("face").paint(CgEffectPaint.gradient(Space.GLYPH, CgGradient.linear(180f)
                    .stop(0f, 0xFFFF8A60).stop(1f, 0xFFE03A20))))
                .build();
    }

    /** Draws nothing until the next submit: its words are the frame's labels. */
    public void clear() {
    }
}
