package com.crystalgraphics.text.layout;

import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.font.CgFontKey;
import com.crystalgraphics.api.font.CgFontSettings;
import com.crystalgraphics.api.text.CgFontFeature;
import com.crystalgraphics.api.text.CgShapedRun;
import com.crystalgraphics.api.text.CgTextOrientation;
import com.crystalgraphics.text.unicode.CgVerticalOrientation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Shapes one font's run, faking what {@link CgFontSettings} allows and the font lacks: small capitals from a smaller
 * size, superscripts and subscripts from a smaller size moved off the baseline. The sizes are Gecko's and Blink's.
 */
final class CgFontSynthesis {

    private CgFontSynthesis() {
    }

    private static final float SMALL_CAPS = 0.7f, POSITION = 0.66f, SUPER_UP = 0.34f, SUB_DOWN = 0.2f;

    /** Whether a font has small capitals, asked of it once. */
    private static final Map<CgFontKey, Boolean> HAS_SMALL_CAPS = new ConcurrentHashMap<>();

    static void shape(CgTextShaper shaper, String text, CgFontFamily.ResolvedFontRun run, boolean rtl,
                      CgFontSettings settings, List<CgFontFeature> features, CgTextOrientation orientation,
                      List<CgShapedRun> out) {
        CgFont font = run.getSource().requireFont();
        int from = run.getStart(), to = run.getEnd();
        if (orientation != CgTextOrientation.MIXED) {
            facing(shaper, text, run, from, to, font, rtl, settings, features, orientation == CgTextOrientation.UPRIGHT,
                    out);
            return;
        }
        List<CgShapedRun> pieces = new ArrayList<>(1);
        for (int at = from, end; at < to; at = end) {
            end = Math.min(to, CgVerticalOrientation.runEnd(text, at));
            int before = pieces.size();
            facing(shaper, text, run, at, end, font, rtl, settings, features,
                    CgVerticalOrientation.upright(text.codePointAt(at)), pieces);
            // Right to left, the later piece is further left
            if (rtl) Collections.rotate(pieces, pieces.size() - before);
        }
        out.addAll(pieces);
    }

    /** {@code [from, to)}, which faces one way, its small capitals and positions made where the face has none. */
    private static void facing(CgTextShaper shaper, String text, CgFontFamily.ResolvedFontRun run, int from, int to,
                               CgFont font, boolean rtl, CgFontSettings settings, List<CgFontFeature> features,
                               boolean upright, List<CgShapedRun> out) {
        if (settings.synthesizePosition()) {
            boolean up = enabled(features, "sups");
            String tag = up ? "sups" : "subs";
            if ((up || enabled(features, tag)) && !covers(shaper, text.substring(from, to), font, run.getFontKey(), tag)) {
                // Without the feature, or a character the font does have is raised twice
                List<CgFontFeature> rest = new ArrayList<>(features);
                rest.removeIf(feature -> feature.tag().equals(tag));
                CgFont small = sized(font, POSITION);
                float shift = font.getKey().getTargetPx() * (up ? -SUPER_UP : SUB_DOWN);
                out.add(one(shaper, text, from, to, small, rtl, rest, settings, false, upright).baselineShift(shift));
                return;
            }
        }
        boolean lower = enabled(features, "smcp") || enabled(features, "pcap");
        if (settings.synthesizeSmallCaps() && lower && !hasSmallCaps(shaper, font, run.getFontKey())) {
            boolean allCaps = enabled(features, "c2sc") || enabled(features, "c2pc");
            CgFont small = sized(font, SMALL_CAPS);
            int at = from;
            while (at < to) {
                boolean shrunk = shrinks(text.codePointAt(at), allCaps);
                int end = at + Character.charCount(text.codePointAt(at));
                while (end < to && shrinks(text.codePointAt(end), allCaps) == shrunk) {
                    end += Character.charCount(text.codePointAt(end));
                }
                out.add(one(shaper, text, at, end, shrunk ? small : font, rtl, features, settings, shrunk, upright));
                at = end;
            }
            return;
        }
        out.add(one(shaper, text, from, to, font, rtl, features, settings, false, upright));
    }

    private static CgShapedRun one(CgTextShaper shaper, String text, int from, int to, CgFont font, boolean rtl,
                                   List<CgFontFeature> features, CgFontSettings settings, boolean upper,
                                   boolean upright) {
        synchronized (font.faceLock()) {
            return shaper.shape(text, from, to, font.getKey(), font, rtl, font.getHbFontInternal(), features,
                            settings.language(), upper, upright)
                    .syntheticBold(settings.syntheticBold()).syntheticSkew(settings.syntheticSkew());
        }
    }

    private static CgFont sized(CgFont font, float by) {
        return font.atSize(Math.max(1, Math.round(font.getKey().getTargetPx() * by)));
    }

    /** A lowercase letter with a capital, or with {@code allCaps} a capital too. */
    private static boolean shrinks(int c, boolean allCaps) {
        return Character.isLowerCase(c) ? Character.toUpperCase(c) != c : allCaps && Character.isUpperCase(c);
    }

    private static boolean enabled(List<CgFontFeature> features, String tag) {
        // The last of a tag wins, as the shaper takes them
        for (int i = features.size() - 1; i >= 0; i--) {
            if (features.get(i).tag().equals(tag)) return features.get(i).value() != 0;
        }
        return false;
    }

    /** Whether {@code tag} gives another glyph for every character of the text that shows. */
    private static boolean covers(CgTextShaper shaper, String text, CgFont font, CgFontKey key, String tag) {
        String shown = text.replaceAll("\\s+", "");
        if (shown.isEmpty()) return true;
        synchronized (font.faceLock()) {
            int[] off = glyphs(shaper, shown, font, key, tag, 0), on = glyphs(shaper, shown, font, key, tag, 1);
            if (off.length != on.length) return true;
            for (int i = 0; i < off.length; i++) {
                if (off[i] == on[i]) return false;
            }
            return true;
        }
    }

    private static int[] glyphs(CgTextShaper shaper, String text, CgFont font, CgFontKey key, String tag, int value) {
        return shaper.shape(text, 0, text.length(), key, font, false, font.getHbFontInternal(),
                List.of(new CgFontFeature(tag, value))).glyphIds();
    }

    private static boolean hasSmallCaps(CgTextShaper shaper, CgFont font, CgFontKey key) {
        return HAS_SMALL_CAPS.computeIfAbsent(key, ignored -> changes(shaper, "a", font, key, "smcp"));
    }

    /** Whether turning {@code tag} on gives other glyphs for this text. */
    private static boolean changes(CgTextShaper shaper, String text, CgFont font, CgFontKey key, String tag) {
        synchronized (font.faceLock()) {
            return !Arrays.equals(glyphs(shaper, text, font, key, tag, 0), glyphs(shaper, text, font, key, tag, 1));
        }
    }
}
