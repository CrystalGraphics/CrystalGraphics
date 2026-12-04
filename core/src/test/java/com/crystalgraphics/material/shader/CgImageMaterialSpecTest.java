package com.crystalgraphics.material.shader;

import com.crystalgraphics.api.material.CgRenderPassVariant;
import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.*;

/** A program that names an image frame macro gets the include and a timeline sampler beside each array. */
public class CgImageMaterialSpecTest {

    private static final String INCLUDE = "env/handed/image.glsl";

    private static CgShaderSpec spec(String surface) {
        return CgShaderSpec.read("#domain surface\nMaterial { ShadingModel Unlit }\n"
                + "Properties {\n    _Flames (\"Flames\", sampler2DArray) = \"black\"\n"
                + "    _Smoke (\"Smoke\", sampler2DArray) = \"black\"\n"
                + "    _Tint (\"Tint\", sampler2D) = \"white\"\n}\n"
                + "struct v2f { vec2 uv; };\n"
                + "void vertex(inout CgVertex v, out v2f o) { o.uv = cg_TexCoord0; }\n"
                + "void surface(in v2f i, inout CgSurface s) { " + surface + " }\n", "test:image.shader");
    }

    private static String fragment(CgShaderSpec spec) {
        return CgGlslWriter.write(spec, spec.pass(CgRenderPassVariant.FORWARD), Collections.emptyList(), null,
                Collections.emptySet()).fragment();
    }

    private static boolean declares(CgShaderSpec spec, String sampler) {
        return spec.properties().stream().anyMatch(p -> p.getName().equals(sampler));
    }

    @Test
    public void namingTheFrameDeclaresATimelinePerArray() {
        CgShaderSpec spec = spec("s.emissive = texture(_Flames, vec3(i.uv, CG_IMAGE_FRAME(_Flames))).rgb;");
        assertTrue(spec.handedImages());
        assertFalse(spec.imageTimes());
        assertTrue(declares(spec, "_cg_timeline_Flames"));
        assertTrue(declares(spec, "_cg_timeline_Smoke"));
        assertFalse("a 2D texture has no frames", declares(spec, "_cg_timeline_Tint"));
        String fragment = fragment(spec);
        assertTrue(fragment, fragment.contains(INCLUDE) || fragment.contains("cg_imageFrame("));
        assertTrue(fragment, fragment.contains("_cg_timeline_Flames"));
    }

    @Test
    public void aTimeOfItsOwnAloneIsHandedTooAndMarked() {
        CgShaderSpec spec = spec("s.emissive = texture(_Flames, vec3(i.uv, CG_IMAGE_FRAME_AT(_Flames, 1.0))).rgb;");
        assertTrue(spec.handedImages());
        assertTrue(spec.imageTimes());
        assertTrue(declares(spec, "_cg_timeline_Flames"));
    }

    @Test
    public void aProgramThatNeverAsksIsGivenNothing() {
        CgShaderSpec spec = spec("s.emissive = texture(_Flames, vec3(i.uv, 0.0)).rgb;");
        assertFalse(spec.handedImages());
        assertFalse(declares(spec, "_cg_timeline_Flames"));
        assertFalse(fragment(spec).contains("cg_imageFrame"));
    }
}
