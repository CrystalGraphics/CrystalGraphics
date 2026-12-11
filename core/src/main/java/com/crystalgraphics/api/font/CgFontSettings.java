package com.crystalgraphics.api.font;

import com.crystalgraphics.api.text.CgFontFeature;
import lombok.Builder;

import java.util.List;

/**
 * How a family shapes and fakes what its files lack: the part of a face that is not which file it is.
 *
 * <pre>{@code
 * CgFontSettings tabular = CgFontSettings.builder()
 *         .features(List.of(CgFontFeature.enable("tnum"), CgFontFeature.enable("smcp")))
 *         .synthesizeSmallCaps(true)   // a font with no smcp draws small capitals anyway
 *         .build();
 * CgTextLayout.of("Level 12", family.withSettings(tabular)).build();
 * }</pre>
 *
 * <p>Variable axes are not here: {@link CgFontFamily#withAxes} makes another instance of the font for those.</p>
 *
 * @param features            applied to every run, before a span's own
 * @param language            a BCP 47 tag the shaper picks glyph forms by, or null to guess from the text;
 *                            {@code x-hbot} and an OpenType language tag names one directly
 * @param syntheticBold       embolden the glyphs: a bold the face does not have
 * @param syntheticSkew       lean them: a slant the face does not have, as a horizontal shift per unit of height
 * @param synthesizeSmallCaps where {@code features} ask for small capitals the font lacks, draw capitals smaller
 * @param synthesizePosition  where {@code features} ask for {@code sups} or {@code subs} the font lacks, draw the text
 *                            smaller and raised or lowered
 */
@Builder(toBuilder = true)
public record CgFontSettings(List<CgFontFeature> features, String language, boolean syntheticBold,
                             float syntheticSkew, boolean synthesizeSmallCaps, boolean synthesizePosition) {

    public static final CgFontSettings NONE = new CgFontSettings(List.of(), null, false, 0f, false, false);

    public CgFontSettings {
        features = features == null ? List.of() : List.copyOf(features);
    }
}
