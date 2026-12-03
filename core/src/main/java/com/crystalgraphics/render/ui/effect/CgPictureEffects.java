package com.crystalgraphics.render.ui.effect;

import com.crystalgraphics.api.font.CgGlyphPlacement;
import com.crystalgraphics.render.ui.element.CgQuadRecord;
import com.crystalgraphics.text.atlas.CgGlyphAtlas;
import com.crystalgraphics.api.canvas.CgPictureField;
import com.crystalgraphics.text.render.CgTextBatch;
import com.crystalgraphics.text.render.CgTextGamma;
import com.crystalgraphics.api.paint.effect.CgEffect;
import com.crystalgraphics.api.paint.effect.CgEffectPaint;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.Arrays;
import java.util.List;

/**
 * A picture's strokes, glows and shadows: a {@link CgEffect}'s steps drawn from the picture's field
 * ({@link CgPictureField}), one quad a step, laid out as {@code text.glsl} reads a glyph's. The effect's first
 * {@code FILL} is the picture itself, which the caller draws between the two calls; any other {@code FILL} paints the
 * silhouette. With no {@code FILL}, the picture goes under the first inner shadow or glow.
 *
 * <pre>{@code
 * effects.draw(target, pose, clip, node, gamma, field, x, y, w, h, effect, tint, false, true); // shadows, strokes
 * canvas.box(x, y, w, h).fill(texture).draw();                                                  // the picture
 * effects.draw(target, pose, clip, node, gamma, field, x, y, w, h, effect, tint, true, true);  // what goes over it
 * }</pre>
 *
 * <ul>
 *   <li>Every step paints in a colour: a gradient or a material is refused, naming the step.</li>
 *   <li>Lengths are the picture's local units; an effect reaches as far as the field's range, past which it is
 *       clamped, as a glyph's is.</li>
 * </ul>
 */
public final class CgPictureEffects {

    private static final int RECORD = CgQuadRecord.FLOATS;
    /** The last {@link #write}'s quads, one a step, bottom to top, and whether each adds light. */
    private float[] q = new float[RECORD * 8];
    private boolean[] additive = new boolean[8];
    private int count;
    private final Vector3f origin = new Vector3f(), right = new Vector3f(), up = new Vector3f();

    /**
     * Draws {@code effect}'s steps under the picture ({@code over} false) or over it, onto {@code target}.
     *
     * @return whether anything was drawn
     */
    public boolean draw(CgTextBatch.Target target, Matrix4f pose, int clip, int node, CgTextGamma gamma,
                        CgPictureField field, float x, float y, float w, float h, CgEffect effect, int tint,
                        boolean over, boolean screen) {
        int n = write(pose, clip, node, field, x, y, w, h, effect, tint, over);
        boolean linear = CgTextBatch.blendsLinearly(target.target());
        for (int i = 0; i < n; i++) {
            target.textQuads(CgEffectQuads.fieldMaterial(screen, gamma, additive[i], linear), null,
                    CgGlyphAtlas.texture(field.placement().atlasId()), q, i, 1, node);
        }
        return n > 0;
    }

    /** The quads {@link #draw} lands, into {@link #quads()}; their count. */
    int write(Matrix4f pose, int clip, int node, CgPictureField field, float x, float y, float w, float h,
              CgEffect effect, int tint, boolean over) {
        count = 0;
        if (w <= 0f || h <= 0f) return 0;
        List<CgEffect.Step> layers = effect.steps();
        int picture = pictureIndex(layers);
        int from = over ? picture + (picture < layers.size() && layers.get(picture).kind() == CgEffect.Kind.FILL
                && isFirstFill(layers, picture) ? 1 : 0) : 0;
        int to = over ? layers.size() : picture;
        CgGlyphPlacement p = field.placement();
        float padX = field.padX(w), padY = field.padY(h);
        float qx = x - padX, qy = y - padY, qw = w + 2f * padX, qh = h + 2f * padY;
        float texelsPerLocal = 0.5f * ((field.width() - 2f * field.pad()) / w + (field.height() - 2f * field.pad()) / h);
        float pxRange = p.pxRange();
        boolean mtsdf = p.atlasType() == CgGlyphAtlas.Type.MTSDF;
        CgEffect.Step outline = firstStroke(layers);
        for (int i = from; i < to; i++) {
            CgEffect.Step l = layers.get(i);
            if (i == picture && l.kind() == CgEffect.Kind.FILL) continue;
            if (l.paint().kind() != CgEffectPaint.Kind.COLOUR) {
                throw new IllegalArgumentException("a picture's effects paint in a colour: step " + l.id() + " is "
                        + l.paint());
            }
            float c0x = 0f, c0y = 0f, c0z = 0f, c0w = 0f, c1x = 0f, c1y = 0f, c1z = 0f;
            float ox = 0f, oy = 0f;
            switch (l.kind()) {
                case FILL -> { }
                case STROKE -> {
                    c1x = l.width() * texelsPerLocal;
                    c1y = CgEffectQuads.alignCode(CgEffectQuads.alignOf(l), l.join() == CgEffect.Join.ROUND && mtsdf);
                    c1z = CgEffectQuads.ring(layers, i) ? 1f : 0f;
                }
                default -> {
                    if (l.outlined() && outline != null) {
                        c1x = outline.width() * texelsPerLocal;
                        c1y = CgEffectQuads.alignCode(CgEffectQuads.alignOf(outline),
                                outline.join() == CgEffect.Join.ROUND && mtsdf);
                    }
                    c1z = Math.max(0f, l.spread()) * texelsPerLocal;
                    c0z = l.blur() * texelsPerLocal;
                    if (l.inset()) {
                        c0w = CgEffectQuads.KIND_FIELD_INSET;
                        c0x = l.offsetX() * (p.u1() - p.u0()) / qw;
                        c0y = l.offsetY() * (p.v1() - p.v0()) / qh;
                    } else {
                        c0w = CgEffectQuads.KIND_FIELD_OUTER;
                        ox = l.offsetX();
                        oy = l.offsetY();
                    }
                }
            }
            int argb = CgEffectQuads.stepArgb(tint, l);
            if ((argb >>> 24) == 0) continue;
            if ((count + 1) * RECORD > q.length) {
                q = Arrays.copyOf(q, q.length * 2);
                additive = Arrays.copyOf(additive, additive.length * 2);
            }
            additive[count] = l.blend() == CgEffect.Blend.ADDITIVE;
            record(count * RECORD, pose, clip, node, qx + ox, qy + oy, qw, qh, p, argb, c0x, c0y, c0z, c0w, c1x, c1y,
                    c1z, pxRange);
            count++;
        }
        return count;
    }

    /** {@link #write}'s records, {@link CgQuadRecord#FLOATS} floats a quad. */
    float[] quads() {
        return q;
    }

    /** Where the picture goes among the steps: its first fill, else under the first inner shadow or glow, else on top. */
    static int pictureIndex(List<CgEffect.Step> layers) {
        for (int i = 0; i < layers.size(); i++) if (layers.get(i).kind() == CgEffect.Kind.FILL) return i;
        for (int i = 0; i < layers.size(); i++) {
            CgEffect.Step l = layers.get(i);
            if (l.inset()) return i;
        }
        return layers.size();
    }

    private static boolean isFirstFill(List<CgEffect.Step> layers, int i) {
        for (int j = 0; j < i; j++) if (layers.get(j).kind() == CgEffect.Kind.FILL) return false;
        return true;
    }

    private static CgEffect.Step firstStroke(List<CgEffect.Step> layers) {
        for (CgEffect.Step l : layers) if (l.kind() == CgEffect.Kind.STROKE) return l;
        return null;
    }

    private void record(int o, Matrix4f pose, int clip, int node, float x, float y, float w, float h,
                        CgGlyphPlacement p, int argb, float c0x, float c0y, float c0z, float c0w, float c1x, float c1y,
                        float c1z, float pxRange) {
        origin.set(x, y, 0f);
        right.set(w, 0f, 0f);
        up.set(0f, h, 0f);
        pose.transformPosition(origin);
        pose.transformDirection(right);
        pose.transformDirection(up);
        q[o + CgQuadRecord.ORIGIN] = origin.x; q[o + CgQuadRecord.ORIGIN + 1] = origin.y; q[o + CgQuadRecord.ORIGIN + 2] = origin.z;
        q[o + CgQuadRecord.RIGHT] = right.x; q[o + CgQuadRecord.RIGHT + 1] = right.y; q[o + CgQuadRecord.RIGHT + 2] = right.z;
        q[o + CgQuadRecord.UP] = up.x; q[o + CgQuadRecord.UP + 1] = up.y; q[o + CgQuadRecord.UP + 2] = up.z;
        q[o + CgQuadRecord.UV0] = p.u0(); q[o + CgQuadRecord.UV0 + 1] = p.v0();
        q[o + CgQuadRecord.UV1] = p.u1(); q[o + CgQuadRecord.UV1 + 1] = p.v1();
        q[o + CgQuadRecord.COLOR] = ((argb >>> 16) & 0xFF) / 255f;
        q[o + CgQuadRecord.COLOR + 1] = ((argb >>> 8) & 0xFF) / 255f;
        q[o + CgQuadRecord.COLOR + 2] = (argb & 0xFF) / 255f;
        q[o + CgQuadRecord.COLOR + 3] = ((argb >>> 24) & 0xFF) / 255f;
        q[o + CgQuadRecord.ATLAS_LAYER] = p.atlasPageIndex();
        q[o + CgQuadRecord.CUSTOM2] = 0f;
        q[o + CgQuadRecord.CLIP] = clip;
        q[o + CgQuadRecord.NODE] = node;
        q[o + CgQuadRecord.CUSTOM0] = c0x; q[o + CgQuadRecord.CUSTOM0 + 1] = c0y;
        q[o + CgQuadRecord.CUSTOM0 + 2] = c0z; q[o + CgQuadRecord.CUSTOM0 + 3] = c0w;
        q[o + CgQuadRecord.CUSTOM1] = c1x; q[o + CgQuadRecord.CUSTOM1 + 1] = c1y;
        q[o + CgQuadRecord.CUSTOM1 + 2] = c1z; q[o + CgQuadRecord.CUSTOM1 + 3] = pxRange;
    }
}
