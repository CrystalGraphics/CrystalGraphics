package com.crystalgraphics.text.layout;

import com.crystalgraphics.api.font.CgFontMetrics;
import com.crystalgraphics.api.text.CgTextLayout;
import org.junit.Before;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

/** One reused key serves every lookup: the cache keeps its own. */
public class CgTextLayoutCacheKeyTest {

    @Before
    public void empty() {
        CgTextLayoutCache.clear();
    }

    @Test
    public void aKeyOverwrittenAfterAPutLeavesTheLayoutWhereItWas() {
        CgTextLayout layout = new CgTextLayout(List.of(), 0, 0, new CgFontMetrics(10, 2, 1, 13, 6, 8));
        CgTextLayoutCache.Key reused = new CgTextLayoutCache.Key().set("one", "font", 0f, 0f, 0f);
        CgTextLayoutCache.put(reused, layout);
        reused.set("two", "font", 0f, 0f, 0f);

        assertNull(CgTextLayoutCache.get(reused));
        assertSame(layout, CgTextLayoutCache.get(CgTextLayoutCache.key("one", "font", 0f, 0f)));
    }
}
