package com.crystalgraphics.material.shader;

import com.crystalgraphics.api.material.CgBlendMode;
import com.crystalgraphics.api.material.CgMaterialState;
import com.crystalgraphics.api.material.CgRenderPassVariant;
import com.crystalgraphics.material.shader.syntax.CgShaderError;
import org.junit.Test;

import java.util.Collections;
import java.util.Set;

import static com.crystalgraphics.material.shader.CgShaderSpecTest.global;
import static com.crystalgraphics.material.shader.CgShaderSpecTest.surface;
import static org.junit.Assert.*;

/** The GLSL a spec's passes are written into. Whether it links: the Vulkan module's {@code MaterialFormatTest}. */
public class CgGlslWriterTest {

    private static final String DISCARDS = "#define cg_Clip(v) { if ((v) < CG_CLIP_THRESHOLD) discard; }";
    private static final String RETURNS = "#define cg_Clip(v) { if ((v) < CG_CLIP_THRESHOLD) discard; return; }";
    private static final String NOTHING = "#define cg_Clip(v)\n";

    private static CgGlslProgram write(CgShaderSpec spec, Set<String> keywords) {
        return CgGlslWriter.write(spec, spec.pass(CgRenderPassVariant.FORWARD), Collections.emptyList(), null, keywords);
    }

    private static CgGlslProgram write(CgShaderSpec spec) {
        return write(spec, Collections.emptySet());
    }

    @Test
    public void addedLightIsWeighedByOpacityAuthoredOrUnderAState() {
        String added = "_cg_fragColor = vec4(_cg_fragColor.rgb * _cg_fragColor.a, 0.0);";
        String unlit = "s.emissive = vec3(1.0); s.opacity = i.uv0.x;";
        assertTrue(write(surface("BlendMode Additive  ShadingModel Unlit", unlit)).fragment().contains(added));
        CgShaderSpec composite = surface("BlendMode AlphaComposite  ShadingModel Unlit", unlit);
        assertFalse(write(composite).fragment().contains(added));
        CgShaderSpec overridden = composite.withState(CgMaterialState.builder().blend(CgBlendMode.ADDITIVE).build(), "test");
        assertTrue(write(overridden).fragment().contains(added));
    }

    @Test
    public void aUiElementUnderPlusAddsItsCoverageAndUnderAdditiveOnlyItsLight() {
        CgShaderSpec ui = CgShaderSpec.read("#domain ui\nMaterial { Primitive Curve }\n"
                + "void surface(in CgUiInput i, inout CgUiSurface s) { }\n", "test:u.shader");
        CgShaderSpec plus = ui.withState(CgMaterialState.builder().blend(CgBlendMode.PLUS).build(), "test");
        CgShaderSpec additive = ui.withState(CgMaterialState.builder().blend(CgBlendMode.ADDITIVE).build(), "test");
        assertTrue(write(plus).fragment().contains("#define CG_FOG_MODE 1\n"));
        assertTrue(write(additive).fragment().contains("#define CG_FOG_MODE 2\n"));
        for (CgBlendMode porterDuff : new CgBlendMode[] {CgBlendMode.SOURCE_IN, CgBlendMode.SOURCE_OUT, CgBlendMode.XOR}) {
            CgShaderSpec over = ui.withState(CgMaterialState.builder().blend(porterDuff).build(), "test");
            assertTrue(porterDuff.name(), write(over).fragment().contains("#define CG_FOG_MODE 1\n"));
        }
        assertThrows(CgShaderError.class, () -> surface("", "s.baseColor = vec3(1.0);")
                .withState(CgMaterialState.builder().blend(CgBlendMode.PLUS).build(), "test"));
    }

    @Test
    public void aWorldMaterialSamplesByTheViewsMipBias() {
        assertTrue(write(surface("", "s.baseColor = vec3(1.0);")).fragment().contains(CgGlslWriter.MIP_BIAS));
        assertFalse(write(surface("", "s.baseColor = vec3(1.0);")).vertex().contains(CgGlslWriter.MIP_BIAS));
        assertFalse(write(global("", "fragColor = vec4(1.0);")).fragment().contains(CgGlslWriter.MIP_BIAS));
    }

    @Test
    public void aMaskedMaterialDiscardsBelowItsThreshold() {
        String fragment = write(surface("BlendMode Masked  MaskClip 0.4", "s.opacityMask = i.uv0.x;")).fragment();
        assertTrue(fragment, fragment.contains("#define CG_CLIP_THRESHOLD 0.4"));
        assertTrue(fragment, fragment.contains(DISCARDS));
    }

    @Test
    public void aPrepassClipsOnlyInItsDepthVariant() {
        CgShaderSpec smoke = surface("BlendMode Translucent  DepthPrepass On", "s.opacity = 0.5; s.opacityMask = i.uv0.x;");
        CgGlslProgram blend = write(smoke);
        assertTrue(blend.fragment(), blend.fragment().contains(NOTHING));
        assertTrue(blend.vertex(), blend.vertex().contains("invariant gl_Position;"));

        CgGlslProgram depth = write(smoke, Set.of(CgEngineKeywords.DEPTH_PREPASS));
        assertTrue(depth.fragment(), depth.fragment().contains(RETURNS));
        assertTrue(depth.vertex(), depth.vertex().contains("invariant gl_Position;"));
    }

    @Test
    public void onlyTheKeywordsOnAreDefinedInBothStages() {
        CgShaderSpec spec = CgShaderSpec.read("#domain surface\nKeywords {\n    MOSS (\"Mossy\")\n    WET\n}\n"
                + CgShaderSpecTest.V2F + "void surface(in v2f i, inout CgSurface s) { s.baseColor = vec3(1.0); }\n",
                "test:k.shader");
        CgGlslProgram off = write(spec);
        assertFalse(off.vertex().contains("#define MOSS"));
        assertFalse(off.fragment().contains("#define WET"));

        CgGlslProgram moss = write(spec, Set.of("MOSS"));
        assertTrue(moss.vertex().contains("#define MOSS 1"));
        assertTrue(moss.fragment().contains("#define MOSS 1"));
        assertFalse(moss.fragment().contains("#define WET"));
        assertFalse(moss.fragment().contains("#pragma"));
    }

    @Test
    public void whatAProgramNamesIsIncluded() {
        String lights = write(global("", "fragColor = vec4(CG_DRAW_POINT_LIGHT_COLOR(0), 1.0);")).fragment();
        assertTrue(lights, lights.contains("#define CG_HANDED_LIGHTS 1"));
        assertTrue(lights, lights.contains("env/handed/lights.glsl"));

        String sun = write(global("", "fragColor = vec4(vec3(CG_DIRECTIONAL_SHADOW(i.n)), 1.0);")).fragment();
        assertTrue(sun, sun.contains("#define CG_HANDED_SUN 1"));
        assertTrue(sun, sun.contains("env/handed/sun.glsl"));

        String plain = write(global("", "fragColor = vec4(1.0);")).fragment();
        assertFalse(plain.contains("CG_HANDED_LIGHTS"));
    }

    @Test
    public void aBufferIsAStorageBlockInBothStagesAfterItsStruct() {
        CgShaderSpec spec = global("struct Spark { vec4 positionLife; vec4 velocitySeed; };\n"
                + "Buffers {\n    SPARKS (\"Sparks\", Spark, readonly)\n}\n", "fragColor = SPARKS(0u).positionLife;");
        CgGlslProgram p = write(spec);
        for (String stage : new String[]{p.vertex(), p.fragment()}) {
            assertTrue(stage, stage.contains("readonly buffer CgMaterialBuffer_SPARKS { Spark _cg_SPARKS[]; };"));
            assertTrue(stage, stage.contains("Spark SPARKS(uint i)"));
            assertTrue(stage.indexOf("struct Spark") < stage.indexOf("CgMaterialBuffer_SPARKS"));
        }
    }

    @Test
    public void theDepthFormRunsTheForwardVertexInvariantAndNoFragment() {
        Set<String> depth = Set.of(CgEngineKeywords.DEPTH_PREPASS);
        CgShaderSpec plain = surface("", "s.baseColor = vec3(1.0);");
        CgGlslProgram prepass = write(plain, depth);
        assertTrue(prepass.fragment(), prepass.fragment().contains("void main() {\n}"));
        assertTrue(prepass.vertex().contains("invariant gl_Position;"));
        assertTrue(write(plain).vertex().contains("invariant gl_Position;"));

        CgShaderSpec waving = CgShaderSpec.read("#domain surface\n" + CgShaderSpecTest.V2F
                + "void vertex(inout CgVertex v, out v2f o) { v.position.y += sin(cg_Time); o.uv0 = v.uv0; }\n"
                + "void surface(in v2f i, inout CgSurface s) { s.baseColor = vec3(1.0); }\n", "test:w.shader");
        String vertex = write(waving, depth).vertex();
        assertTrue(vertex, vertex.contains("sin(cg_Time)"));
    }

    @Test
    public void theVelocityPassRunsTheVertexAsOfLastFrame() {
        CgShaderSpec swaying = CgShaderSpec.read("#domain surface\n" + CgShaderSpecTest.V2F
                + "vec3 sway(vec3 p) { return p + vec3(sin(cg_Time.y), 0.0, 0.0); }\n"
                + "void vertex(inout CgVertex v, out v2f o) { v.world = (CG_OBJECT_TO_WORLD * vec4(sway(cg_Position), 1.0)).xyz; o.uv0 = v.uv0; }\n"
                + "void surface(in v2f i, inout CgSurface s) { s.baseColor = vec3(1.0); }\n", "test:sway.shader");
        assertTrue(swaying.vertexAnimates());
        String vertex = CgGlslWriter.write(swaying, swaying.pass(CgRenderPassVariant.VELOCITY), Collections.emptyList(), null,
                Collections.emptySet()).vertex();
        // The helper and vertex() again, under last frame's time, object-to-world and position
        assertTrue(vertex, vertex.contains("sin(cg_PreviousTime.y)"));
        assertTrue(vertex, vertex.contains("CG_PREVIOUS_OBJECT_TO_WORLD * vec4(sway_cgPrevious(cg_PreviousPosition), 1.0)"));
        assertTrue(vertex, vertex.contains("cg_MaterialVertex_cgPrevious(v, o);"));
        assertTrue(vertex, vertex.contains("cg_PreviousClip(_cg_previousWorld())"));

        assertFalse(surface("", "s.baseColor = vec3(1.0);").vertexAnimates());
    }

    @Test
    public void vertexInputsAreDeclaredAfterTheEnvironment() {
        String vertex = write(surface("", "s.baseColor = vec3(1.0);")).vertex();
        int env = vertex.indexOf("cg_env.glsl"), position = vertex.indexOf("cg_Position;");
        assertTrue(vertex, env >= 0 && position > env);
    }
}
