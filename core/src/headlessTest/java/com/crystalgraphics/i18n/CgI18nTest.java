package com.crystalgraphics.i18n;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.crystalgraphics.platform.CgPlatform;
import com.crystalgraphics.platform.service.CgI18n;

import org.junit.After;
import org.junit.Test;

/** A text taking values reaches its caller as written; one taking none reads as on screen. */
public class CgI18nTest {

    @After
    public void tearDown() {
        CgPlatform.provide(CgI18n.HOST, CgI18n.Host.NONE);
    }

    private static String translated(String written) {
        CgPlatform.provide(CgI18n.HOST, key -> written);
        return CgI18n.translate("any");
    }

    @Test
    public void aTextTakingValuesIsTheCallersToFill() {
        assertEquals("Deposited %s gold", translated("Deposited %s gold"));
        assertEquals("%2$s took %1$s", translated("%2$s took %1$s"));
        assertEquals("30 gold, 50%", String.format(translated("%s gold, 50%%"), 30));
    }

    @Test
    public void aTextTakingNoneReadsAsOnScreen() {
        assertEquals("Bank", translated("Bank"));
        assertEquals("50% off", translated("50%% off"));
        assertEquals("a lone sign no format can read", "100% sure", translated("100% sure"));
        assertNull(translated(null));
    }
}
