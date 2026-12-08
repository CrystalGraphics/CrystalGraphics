package com.crystalgraphics.api.material;

import com.crystalgraphics.util.io.CgIO;
import org.junit.Test;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** The modes that read what is behind are one program told which by number: the numbers are the shader's. */
public class CgBlendModeTest {

    @Test
    public void eachModesNumberIsTheShadersConstant() {
        String glsl = CgIO.loadSource("crystalgraphics:shaders/lib/blend.glsl");
        assertNotNull(glsl);
        int behind = 0;
        for (CgBlendMode mode : CgBlendMode.values()) {
            if (!mode.readsBehind()) continue;
            behind++;
            Matcher define = Pattern.compile("#define CG_BLEND_" + mode.name() + " (\\d+)").matcher(glsl);
            assertTrue(mode + " has no constant in blend.glsl", define.find());
            assertEquals(mode.name(), Integer.parseInt(define.group(1)), mode.behindCode());
        }
        assertEquals(24, behind);
    }

    @Test
    public void everyModeThatReadsWhatIsBehindSharesAProgram() {
        String multiply = CgMaterialState.builder().blend(CgBlendMode.MULTIPLY).build().programKey();
        assertEquals(multiply, CgMaterialState.builder().blend(CgBlendMode.HARD_MIX).build().programKey());
        assertNotEquals(multiply, CgMaterialState.builder().blend(CgBlendMode.SCREEN).build().programKey());
    }

    /** An asset names every mode a material can be set to. */
    @Test
    public void everyModeButPlusHasAnAssetName() {
        for (CgBlendMode mode : CgBlendMode.values()) {
            if (mode != CgBlendMode.PLUS) assertNotNull(CgMaterialDefinitions.blendName(mode));
        }
    }
}
