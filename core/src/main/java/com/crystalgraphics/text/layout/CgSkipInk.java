package com.crystalgraphics.text.layout;

import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.freetype.FTBitmap;
import com.crystalgraphics.freetype.FTFace;
import com.crystalgraphics.freetype.FTGlyphMetrics;
import com.crystalgraphics.freetype.FTLoadFlags;
import com.crystalgraphics.freetype.FTRenderMode;
import com.crystalgraphics.freetype.FreeTypeException;

import javax.annotation.Nullable;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Where a glyph's ink crosses a horizontal band, read from the glyph drawn at its own size. */
final class CgSkipInk {

    private static final float[] NONE = new float[0];
    private static final Map<Key, float[]> FOUND = new ConcurrentHashMap<>();

    private record Key(CgFont font, int glyph, int top, int bottom) {
    }

    private CgSkipInk() {
    }

    /**
     * The left and right edges of {@code glyph}'s ink between {@code top} and {@code bottom}, in pixels from its
     * origin on the baseline, down positive; null where none of it is there.
     */
    @Nullable
    static float[] crossing(CgFont font, int glyph, float top, float bottom) {
        if (font.isPictureOnly() || font.isDisposed()) return null;
        if (FOUND.size() > 4096) FOUND.clear();
        float[] found = FOUND.computeIfAbsent(new Key(font, glyph, (int) Math.floor(top), (int) Math.ceil(bottom)),
                CgSkipInk::read);
        return found == NONE ? null : found;
    }

    private static float[] read(Key key) {
        synchronized (key.font().faceLock()) {
            FTFace face = key.font().getFtFace();
            try {
                face.setPixelSizes(0, key.font().getTargetPx());
                face.loadGlyph(key.glyph(), FTLoadFlags.FT_LOAD_NO_BITMAP);
                face.renderGlyph(FTRenderMode.FT_RENDER_MODE_NORMAL);
                FTBitmap bitmap = face.getGlyphBitmap();
                FTGlyphMetrics metrics = face.getGlyphMetrics();
                if (bitmap.getPixelMode() != FTBitmap.PIXEL_MODE_GRAY) return NONE;
                float left = metrics.getHoriBearingX() / 64f, height = metrics.getHoriBearingY() / 64f;
                int from = Math.max(0, (int) Math.floor(key.top() + height));
                int to = Math.min(bitmap.getHeight(), (int) Math.ceil(key.bottom() + height));
                int min = bitmap.getWidth(), max = -1;
                byte[] pixels = bitmap.getBuffer();
                for (int row = from; row < to; row++) {
                    for (int x = 0; x < bitmap.getWidth(); x++) {
                        // Faint edges are not worth a gap
                        if ((pixels[row * Math.abs(bitmap.getPitch()) + x] & 0xff) < 64) continue;
                        min = Math.min(min, x);
                        max = Math.max(max, x);
                    }
                }
                return max < 0 ? NONE : new float[]{left + min, left + max + 1};
            } catch (FreeTypeException e) {
                return NONE;
            }
        }
    }
}
