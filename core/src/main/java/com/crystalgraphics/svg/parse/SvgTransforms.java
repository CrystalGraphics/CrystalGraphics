package com.crystalgraphics.svg.parse;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.annotation.Nullable;

import org.joml.Matrix4f;

/**
 * SVG's {@code transform} list ({@code matrix}, {@code translate}, {@code scale}, {@code rotate}, {@code skewX},
 * {@code skewY}) as one matrix, for the attributes that are not style: {@code gradientTransform} and
 * {@code patternTransform}.
 *
 * <pre>{@code
 * Matrix4f m = SvgTransforms.parse("translate(10 20) rotate(45 50 50) scale(2)");   // applied right to left to a point
 * SvgTransforms.parse("none");                                                        // null: the identity
 * }</pre>
 *
 * <ul>
 *   <li>Numbers are separated by spaces or commas; units are not read.</li>
 *   <li>A function it does not know is skipped, as the web skips an invalid list's tail.</li>
 *   <li>The answer is null for an empty list or one that comes to the identity.</li>
 * </ul>
 */
public final class SvgTransforms {

    private static final Pattern FUNCTION = Pattern.compile("([a-zA-Z]+)\\s*\\(([^)]*)\\)");

    private SvgTransforms() {
    }

    /** The list as one matrix, or null for none. */
    @Nullable
    public static Matrix4f parse(String list) {
        Matrix4f m = new Matrix4f();
        boolean any = false;
        Matcher found = FUNCTION.matcher(list);
        while (found.find()) {
            float[] n = SvgReader.numbersOf(found.group(2));
            switch (found.group(1)) {
                case "translate" -> m.translate(n.length > 0 ? n[0] : 0f, n.length > 1 ? n[1] : 0f, 0f);
                case "scale" -> m.scale(n.length > 0 ? n[0] : 1f, n.length > 1 ? n[1] : n.length > 0 ? n[0] : 1f, 1f);
                case "rotate" -> {
                    float radians = (float) Math.toRadians(n.length > 0 ? n[0] : 0f);
                    if (n.length >= 3) m.translate(n[1], n[2], 0f).rotateZ(radians).translate(-n[1], -n[2], 0f);
                    else m.rotateZ(radians);
                }
                case "skewX" -> m.mul(new Matrix4f().m10((float) Math.tan(Math.toRadians(n.length > 0 ? n[0] : 0f))));
                case "skewY" -> m.mul(new Matrix4f().m01((float) Math.tan(Math.toRadians(n.length > 0 ? n[0] : 0f))));
                case "matrix" -> {
                    if (n.length < 6) continue;
                    m.mul(new Matrix4f().m00(n[0]).m01(n[1]).m10(n[2]).m11(n[3]).m30(n[4]).m31(n[5]));
                }
                default -> {
                    continue;
                }
            }
            any = true;
        }
        return any && !isIdentity(m) ? m : null;
    }

    private static boolean isIdentity(Matrix4f m) {
        return m.m00() == 1f && m.m01() == 0f && m.m10() == 0f && m.m11() == 1f && m.m30() == 0f && m.m31() == 0f;
    }
}
