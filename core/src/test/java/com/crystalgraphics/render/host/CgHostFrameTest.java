package com.crystalgraphics.render.host;

import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;

import com.crystalgraphics.platform.rhi.CgExternalTarget;
import com.crystalgraphics.platform.rhi.CgHostImports;
import com.crystalgraphics.platform.rhi.CgRHI;
import com.crystalgraphics.platform.rhi.nulldrv.CgNullRHI;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/** A host frame's target, as its host remakes it. */
public class CgHostFrameTest {

    private static CgNullRHI rhi;

    @BeforeClass
    public static void install() {
        rhi = new CgNullRHI(64, 48).withoutLog();
        CgRHI.install(rhi);
        CgHostImports.install(CgHostImports.surface(rhi));
    }

    @AfterClass
    public static void uninstall() {
        CgExternalTarget.forgetHosts();
        CgHostImports.install(null);
        rhi.close();
        CgRHI.install(null);
    }

    /** A GUI scale change: Minecraft remakes its main target at the same size, and may get the same name back. */
    @Test
    public void aTargetRemadeUnderTheSameNameAndSizeIsImportedAgain() {
        CgHostFrame frame = new CgHostFrame().set(0f, 64, 48, 0);
        CgExternalTarget first = frame.target();
        assertSame("held while the host's is", first, frame.set(0.5f, 64, 48, 0).target());

        CgExternalTarget.forgetHosts();
        assertNotSame("before the host sets the frame again", first, frame.target());
        assertNotSame(first, frame.set(0f, 64, 48, 0).target());
    }

    @Test
    public void aTargetGivenWholeIsKept() {
        CgExternalTarget whole = CgExternalTarget.host(0, 64, 48);
        CgHostFrame frame = new CgHostFrame().set(0f, 64, 48, whole);
        CgExternalTarget.forgetHosts();
        assertSame(whole, frame.target());
        assertNotSame("a named target replaces it", whole, frame.set(0f, 64, 48, 0).target());
    }
}
