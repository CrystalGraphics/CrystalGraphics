package com.crystalgraphics.text.style;

import com.crystalgraphics.api.material.CgBlendMode;
import com.crystalgraphics.api.paint.gradient.CgGradient;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Map;

import org.junit.BeforeClass;
import org.junit.Test;

import com.crystalgraphics.api.paint.effect.CgEffect;
import com.crystalgraphics.api.paint.effect.CgEffectPaint;
import com.crystalgraphics.asset.codec.CgAssetVersions;
import com.crystalgraphics.asset.codec.CgAssetYaml;
import com.crystalgraphics.asset.kind.CgAssetKinds;
import com.crystalgraphics.asset.kind.CgLookKinds;
import com.crystalgraphics.asset.tree.CgAssetData;
import com.crystalgraphics.asset.tree.CgAssetException;
import com.crystalgraphics.object.validate.CgValidation;

/** A text style built in Java, written, loaded and compiled back equal; inheritance by step id; a v1 file upgraded; failures by path. */
public class CgTextStyleTest {

    private static final String FONT = "kakarot_kit:fonts/Art/UI/Xcmn_Font/CMN/FOT-RodinNTLGPro-EB.otf";

    @BeforeClass
    public static void kinds() {
        CgAssetKinds.register();
    }

    private static CgTextStyle gold() {
        return CgTextStyle.builder("rpgcore:damage/gold").font(FONT).size(44f).letterSpacing(-120).skew(0.2f)
                .effect(CgEffect.dropShadow("shadow").outlined(true).offset(2f, 3f).paint(0xFF2A1406))
                .effect(CgEffect.stroke("outline").width(3f).paint(0xFF3A1E08))
                .effect(CgEffect.fill("fill").paint(CgEffectPaint.gradient(CgEffectPaint.Space.GLYPH, CgGradient.linear(180f)
                        .stop(0f, 0xFFFFF6B0).stop(0.55f, 0xFFFFC21A).stop(1f, 0xFFE07800))))
                .effect(CgEffect.outerGlow("glow").spread(2f).blur(4f).paint(0x80FFD040).blend(CgBlendMode.ADDITIVE))
                .build();
    }

    private static CgAssetData data(String id, Map<?, ?> tree, CgAssetData parent) {
        return CgAssetData.of(id, CgLookKinds.TEXT_STYLE, tree, parent);
    }

    private static CgTextStyle compile(CgAssetData data) {
        return CgTextStyle.compile(data, (kind, id) -> null);
    }

    /** {@code yaml} as the pipeline reads it: upgraded to the kind's version. */
    private static Map<?, ?> read(String yaml) {
        return CgAssetVersions.upgrade((Map<?, ?>) CgAssetYaml.read(yaml), CgLookKinds.TEXT_STYLE);
    }

    @Test
    public void aStyleBuiltInJavaRoundTripsThroughItsFile() {
        CgTextStyle built = gold();
        String yaml = CgAssetYaml.write(built.toTree(), CgLookKinds.TEXT_STYLE);
        CgAssetData read = data(built.id(), (Map<?, ?>) CgAssetYaml.read(yaml), null);
        CgValidation v = read.validate(CgValidation.Usecase.LOAD);
        assertTrue(yaml + "\n" + v.issues(), v.valid());
        assertEquals(yaml, built, compile(read));
        assertTrue("a flat paint is spelled as a colour:\n" + yaml, yaml.contains("paint: 0xFF3A1E08"));
        assertTrue("a gradient stop's colour is spelled as a colour:\n" + yaml, yaml.contains("[0.0, 0xFFFFF6B0]"));
    }

    @Test
    public void aRasterRequestRoundTripsAndAutoIsTheDefault() {
        CgTextStyle msdf = CgTextStyle.builder("t").font(FONT).raster(CgTextStyle.Raster.MSDF).build();
        String yaml = CgAssetYaml.write(msdf.toTree(), CgLookKinds.TEXT_STYLE);
        CgAssetData read = data("t", (Map<?, ?>) CgAssetYaml.read(yaml), null);
        assertTrue(yaml, read.validate(CgValidation.Usecase.LOAD).valid());
        assertEquals(CgTextStyle.Raster.MSDF, compile(read).raster());
        assertEquals(CgTextStyle.Raster.AUTO, CgTextStyle.builder("t").font(FONT).build().raster());
        assertTrue("auto is not written", !CgTextStyle.builder("t").font(FONT).build().toTree().containsKey("raster"));
    }

    @Test
    public void aChildChangesOneStepByIdAndKeepsTheRest() {
        CgTextStyle gold = gold();
        CgAssetData parent = data(gold.id(), gold.toTree(), null);
        CgAssetData child = data("rpgcore:damage/critical", read("""
                _v: 2
                parent: rpgcore:damage/gold
                effects:
                  - id: fill
                    paint: { gradient: { space: glyph, angle: 90, stops: [[0, 0xFFFFE0C0], [1, 0xFFFF3A10]] } }
                """), parent);
        CgTextStyle critical = compile(child);
        assertEquals("the parent's face", FONT, critical.font());
        assertEquals(4, critical.effect().steps().size());
        CgEffect.Step fill = critical.effect().steps().get(2);
        assertEquals("fill", fill.id());
        assertEquals("its own gradient", 0xFFFF3A10, fill.paint().gradient().color(1));
        assertEquals("the stroke kept", gold.effect().steps().get(1), critical.effect().steps().get(1));
    }

    @Test
    public void noEffectDrawsOneWhiteFill() {
        CgTextStyle plain = compile(data("mymod:plain", Map.of("_v", 2L, "font", FONT), null));
        assertEquals(1, plain.effect().steps().size());
        assertEquals(CgEffect.Kind.FILL, plain.effect().steps().get(0).kind());
        assertEquals(0xFFFFFFFF, plain.effect().steps().get(0).paint().colour());
        assertEquals("24 points at 96 DPI", 32f, plain.px(), 1e-4f);
    }

    @Test
    public void aShadowTakesAGradientFromItsFile() {
        CgAssetData bad = data("mymod:bad", read("""
                _v: 2
                font: kakarot_kit:fonts/a.otf
                effects:
                  - { id: drop, kind: drop_shadow, paint: { gradient: { space: distance, stops: [[0, 0xFF000000], [1, 0xFFFFFFFF]] } } }
                """), null);
        assertEquals(CgEffectPaint.Space.DISTANCE, compile(bad).effect().steps().get(0).paint().space());
    }

    @Test
    public void aFieldAnotherKindTakesFailsAtLoadByPath() {
        CgAssetData bad = data("mymod:bad", read("""
                _v: 2
                font: kakarot_kit:fonts/a.otf
                effects:
                  - { id: fill, kind: fill, width: 2 }
                  - { id: glow, kind: outer_glow, offset: [1, 1] }
                """), null);
        CgAssetException e = assertThrows(CgAssetException.class, () -> compile(bad));
        assertTrue(e.getMessage(), e.getMessage().contains("effects.fill") && e.getMessage().contains("a stroke's"));
    }

    @Test
    public void aStencilStepWritesItsFlag() {
        CgEffect.Step flames = CgEffect.outerGlow("flames").paint(CgEffectPaint.material("mymod:flames")).stencil(true)
                .build();
        assertEquals(Boolean.TRUE, flames.toTree().get("stencil"));
        assertTrue("off is not written", !CgEffect.fill("fill").build().toTree().containsKey("stencil"));
    }

    @Test
    public void aGlowHasNoOffset() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> CgEffect.outerGlow("glow").offset(1f, 0f).build());
        assertTrue(e.getMessage(), e.getMessage().contains("a glow has no offset"));
    }

    @Test
    public void aVersionOneFileIsUpgradedKindByKind() {
        CgTextStyle style = compile(data("rpgcore:hud/gold", read("""
                _v: 1
                font: kakarot_kit:fonts/a.otf
                layers:
                  - { id: drop, kind: shadow, offset: [2, 3], paint: 0xFF000000 }
                  - { id: halo, kind: shadow, spread: 2, blur: 1, paint: 0xFFFFD040 }
                  - { id: ink, kind: outline, width: 2, paint: 0xFF000000 }
                  - { id: fill, kind: fill }
                  - { id: sheen, kind: shadow, inset: true, offset: [0, -2], paint: 0x80FFFFFF }
                """), null));
        assertEquals(java.util.List.of(CgEffect.Kind.DROP_SHADOW, CgEffect.Kind.DROP_SHADOW, CgEffect.Kind.STROKE,
                        CgEffect.Kind.FILL, CgEffect.Kind.INNER_SHADOW),
                style.effect().steps().stream().map(CgEffect.Step::kind).toList());
    }

    @Test
    public void aVersionOneChildPatchingAShadowByIdTakesItsKindFromInset() {
        CgAssetData parent = data("rpgcore:hud/gold", read("""
                _v: 1
                font: kakarot_kit:fonts/a.otf
                layers:
                  - { id: drop, kind: shadow, offset: [2, 3], paint: 0xFF000000 }
                  - { id: fill, kind: fill }
                """), null);
        CgAssetData child = data("rpgcore:hud/critical", read("""
                _v: 1
                parent: rpgcore:hud/gold
                layers:
                  - { id: drop, inset: true }
                  - { id: fill, paint: 0xFFFF0000 }
                """), parent);
        CgTextStyle critical = compile(child);
        assertEquals("inset alone made the parent's shadow inner", CgEffect.Kind.INNER_SHADOW,
                critical.effect().steps().get(0).kind());
        assertEquals("a patch with no inset keeps the parent's kind", CgEffect.Kind.FILL,
                critical.effect().steps().get(1).kind());
    }

    @Test
    public void aNamedEffectGoesUnderTheStylesOwnSteps() {
        CgEffect glowing = CgEffect.of(CgEffect.outerGlow("glow").blur(4f).paint(0xFF30C0FF), CgEffect.fill("fill"));
        CgTextStyle style = CgTextStyle.compile(data("mymod:title", read("""
                _v: 2
                font: kakarot_kit:fonts/a.otf
                effect: mymod:glowing
                effects:
                  - { id: sheen, kind: inner_glow, blur: 1, paint: 0x60FFFFFF }
                """), null), (kind, id) -> kind == CgLookKinds.EFFECT && id.equals("mymod:glowing") ? glowing : null);
        assertEquals(java.util.List.of("glow", "fill", "sheen"),
                style.effect().steps().stream().map(CgEffect.Step::id).toList());
    }

    @Test
    public void aPaintWritesItsGradientAndPictureToItsFile() {
        CgEffectPaint.Space span = CgEffectPaint.Space.DISTANCE;
        for (CgEffectPaint p : new CgEffectPaint[] {
                CgEffectPaint.gradient(span, CgGradient.diamond(0.2f, 0.3f, 0.4f, 0.5f).repeat().dither(false)
                        .stop(0f, 0xFF000000).stop(0.5f, 0xFFFFFFFF)),
                CgEffectPaint.image("mymod:textures/scales.png").tiled(0.5f, 30f, 2f, 3f).fixedToCanvas()}) {
            CgTextStyle style = CgTextStyle.builder("a:b").font(FONT).size(10f)
                    .effect(CgEffect.fill("fill").paint(p)).build();
            assertEquals(p, compile(data("a:b", style.toTree(), null)).effect().steps().get(0).paint());
        }
    }
}
