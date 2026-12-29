package com.crystalgraphics.render.ui.effect;

import com.crystalgraphics.api.paint.effect.CgBevel;
import com.crystalgraphics.svg.SvgPicture;
import com.crystalgraphics.api.material.CgBlendMode;
import com.crystalgraphics.media.image.CgImage;

import com.crystalgraphics.api.material.CgMaterialInstance;
import com.crystalgraphics.text.render.CgTextMaterials;
import com.crystalgraphics.api.state.CgRenderState;
import com.crystalgraphics.api.material.CgMaterialInterface;
import com.crystalgraphics.api.material.CgMaterialDefinition;
import com.crystalgraphics.api.font.CgGlyphPlacement;
import com.crystalgraphics.render.ui.element.CgQuadRecord;
import com.crystalgraphics.text.atlas.CgGlyphAtlas;
import com.crystalgraphics.api.canvas.CgPictureField;
import com.crystalgraphics.api.canvas.CgPictureFields;
import com.crystalgraphics.api.canvas.CgPictureShadow;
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
 *   <li>A step takes any paint; a gradient or picture spans the picture's box, or the distance from its edge.</li>
 *   <li>Lengths are the picture's local units; an effect reaches as far as the field's range, past which it is
 *       clamped, as a glyph's is.</li>
 *   <li>A blurred shadow or glow in a colour draws its cell ({@link CgPictureFields#shadow}): the silhouette grown and
 *       blurred, as CSS's {@code drop-shadow} is. Until the cell is built it draws from the field's distance, which
 *       creases outside a concave corner.</li>
 * </ul>
 */
public final class CgPictureEffects {

    private static final int RECORD = CgQuadRecord.FLOATS;
    /** The last {@link #write}'s quads, one a step, bottom to top, and whether each adds light. */
    private float[] q = new float[RECORD * 8];
    private CgBlendMode[] blends = new CgBlendMode[8];
    private CgEffect.Step[] stepOf = new CgEffect.Step[8];
    /** Whether each quad draws a shadow cell rather than the field, and the cell's placement. */
    private boolean[] cell = new boolean[8];
    private CgGlyphPlacement[] placementOf = new CgGlyphPlacement[8];
    private int count;
    private boolean loading, drewMaterial;
    private float pixels = 1f;
    /** Whether the last {@link #write} drew a blurred step from the field because its cell is still building. */
    private boolean cellPending;
    private final Vector3f origin = new Vector3f(), right = new Vector3f(), up = new Vector3f();
    private final float[] paintMap = new float[5];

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
        boolean drew = false;
        loading = cellPending;   // painted again once the cell is built, or a kept paint keeps the stand-in
        drewMaterial = false;
        for (int i = 0; i < n; i++) {
            CgMaterialInterface material;
            CgRenderState state = null;
            CgEffectPaint paint = stepOf[i].paint();
            if (paint.kind() == CgEffectPaint.Kind.MATERIAL) {
                CgMaterialDefinition definition = paint.drawable();
                if (definition == null) {
                    if (!paint.failed()) loading = true;   // painted again once it has loaded; a failed one never draws
                    continue;
                }
                material = CgTextMaterials.paint(definition, true, blends[i]);
                state = CgTextMaterials.paintState(material, screen, blends[i]);
                if (state == null) continue;   // its program is still building: held, as any draw is
            } else if (paint.kind() == CgEffectPaint.Kind.IMAGE) {
                if (CgTextMaterials.vector(paint.image())) {
                    // write() drew this step only where its tile is there
                    material = CgTextMaterials.pattern(CgTextMaterials.tile(paint, pixels), !cell[i], screen, gamma,
                            blends[i], linear);
                } else {
                    CgImage image = CgTextMaterials.image(paint.image());
                    material = CgTextMaterials.pattern(image, !cell[i], screen, gamma, blends[i], linear);
                    drewMaterial |= CgTextMaterials.plays(image);   // an animation is never kept
                }
            } else if (cell[i]) {
                material = CgEffectQuads.cellMaterial(screen, gamma, blends[i], linear);
            } else {
                material = CgEffectQuads.fieldMaterial(screen, gamma, blends[i], linear);
            }
            if (blends[i].readsBehind()) target.separate();
            if (paint.writes()) {
                synchronized (material) {
                    CgTextMaterials.write((CgMaterialInstance) material, paint);
                    target.textQuads(material, state, CgGlyphAtlas.texture(placementOf[i].atlasId()), q, i, 1, node);
                }
            } else {
                target.textQuads(material, state, CgGlyphAtlas.texture(placementOf[i].atlasId()), q, i, 1, node);
            }
            drew = true;
            drewMaterial |= state != null;
        }
        return drew;
    }

    /** Whether the last {@link #draw} skipped a step whose material is still loading, or drew one whose cell is building. */
    public boolean loading() {
        return loading;
    }

    /** Whether the last {@link #draw} drew a step with a material, whose picture may change every frame. */
    public boolean drewMaterial() {
        return drewMaterial;
    }

    /** Device pixels a unit of the next draws, which sizes a vector pattern's tile; 1 unless set. */
    public CgPictureEffects pixels(float pixels) {
        this.pixels = pixels;
        return this;
    }

    /** The quads {@link #draw} lands, into {@link #quads()}; their count. */
    int write(Matrix4f pose, int clip, int node, CgPictureField field, float x, float y, float w, float h,
              CgEffect effect, int tint, boolean over) {
        count = 0;
        cellPending = false;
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
            CgEffectPaint paint = l.paint();
            int stepRecord = 0;
            if (paint.kind() == CgEffectPaint.Kind.GRADIENT) {
                stepRecord = CgEffectPaintQuads.gradient(paint);
            } else if (paint.kind() == CgEffectPaint.Kind.IMAGE && CgTextMaterials.vector(paint.image())) {
                SvgPicture svg = SvgPicture.of(paint.image());
                if (svg == null || CgTextMaterials.tile(paint, pixels) == null) {
                    cellPending |= svg != null || SvgPicture.loading(paint.image());
                    continue;
                }
                stepRecord = CgEffectPaintQuads.image(paint, (int) Math.ceil(svg.width()),
                        (int) Math.ceil(svg.height()), true);
            } else if (paint.kind() == CgEffectPaint.Kind.IMAGE) {
                CgImage image = CgTextMaterials.image(paint.image());
                if (!image.ready()) {
                    cellPending |= image.error() == null;   // painted again once it has decoded
                    continue;
                }
                stepRecord = CgEffectPaintQuads.image(paint, image);
            }
            boolean spans = stepRecord > 0;
            stepRecord = CgEffectPaintQuads.falloff(stepRecord, l);
            float c0x = 0f, c0y = 0f, c0z = 0f, c0w = 0f, c1x = 0f, c1y = 0f, c1z = 0f;
            if (l.paint().kind() == CgEffectPaint.Kind.MATERIAL && !l.isShadow()) {
                // A material's 0 to 1 across the picture, from the padded quad's corners (cg_text_run_uv)
                c0x = -padX / w;
                c0y = -padY / h;
                c0z = qw / w;
                c0w = qh / h;
            }
            float ox = 0f, oy = 0f;
            CgPictureShadow blurred = null;
            switch (l.kind()) {
                case FILL -> { }
                case BEVEL_HIGHLIGHT, BEVEL_SHADOW -> {
                    CgBevel bevel = l.bevel();
                    c0w = CgEffectQuads.KIND_BEVEL;
                    c0x = l.kind() == CgEffect.Kind.BEVEL_HIGHLIGHT ? 1f : 0f;
                    c0y = mtsdf ? 1f : 0f;
                    c0z = bevel.soften() * texelsPerLocal;
                    c1x = bevel.size() * texelsPerLocal;
                    // A stroke emboss: the shape grown by the first stroke, shading that stroke alone
                    if (bevel.style() == CgBevel.Style.STROKE) {
                        if (outline == null) continue;
                        c1y = outward(outline) * texelsPerLocal;
                        c1z = outline.width() * texelsPerLocal;
                    }
                }
                case SATIN -> {
                    c0w = CgEffectQuads.KIND_SATIN;
                    c0x = l.offsetX() * (p.u1() - p.u0()) / qw * 0.5f;
                    c0y = l.offsetY() * (p.v1() - p.v0()) / qh * 0.5f;
                    c0z = l.blur() * texelsPerLocal;
                    c1x = l.invert() ? 1f : 0f;
                    c1y = mtsdf ? 1f : 0f;
                }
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
                    boolean distance = paint.kind() == CgEffectPaint.Kind.GRADIENT
                            && paint.space() == CgEffectPaint.Space.DISTANCE;
                    // A cell holds coverage alone, so it takes any paint but a material, and one that reads the field
                    // A knockout's cut is baked into its cell, so it blurs as softly as any other
                    boolean fromField = l.needsField() && !(l.knockout() && !l.precise());
                    if (distance || fromField) c0z = Math.min(c0z, Math.max(0f, 0.5f * pxRange - 1f - c1z) / 2.5f);
                    if (c0z > 0f && paint.kind() != CgEffectPaint.Kind.MATERIAL && !distance && !l.stencil() && !fromField) {
                        // Cast from the outline: an outer one from its outer edge, an inset one within its inner part
                        float ring = l.outlined() && outline != null ? (l.inset() ? outline.width() - outward(outline)
                                : outward(outline)) * texelsPerLocal : 0f;
                        blurred = l.knockout() ? CgPictureFields.knockoutShadow(field, c1z + ring, c0z,
                                l.offsetX() * texelsPerLocal, l.offsetY() * texelsPerLocal)
                                : CgPictureFields.shadow(field, l.inset(), c1z + ring, c0z,
                                l.inset() ? l.offsetX() * texelsPerLocal : 0f, l.inset() ? l.offsetY() * texelsPerLocal : 0f,
                                l.inset() ? ring : 0f);
                        cellPending |= blurred == null;
                    }
                    if (l.inset()) {
                        c0w = CgEffectQuads.KIND_FIELD_INSET;
                        c0x = l.offsetX() * (p.u1() - p.u0()) / qw;
                        c0y = l.offsetY() * (p.v1() - p.v0()) / qh;
                    } else {
                        c0w = CgEffectQuads.KIND_FIELD_OUTER;
                        if (l.knockout()) {
                            // Where the shape lies under this quad's pixel, the quad having moved by the offset
                            c0x = l.offsetX() * (p.u1() - p.u0()) / qw;
                            c0y = l.offsetY() * (p.v1() - p.v0()) / qh;
                        }
                        ox = l.offsetX();
                        oy = l.offsetY();
                    }
                }
            }
            int argb = CgEffectQuads.stepArgb(tint, l);
            if ((argb >>> 24) == 0) continue;
            if ((count + 1) * RECORD > q.length) {
                q = Arrays.copyOf(q, q.length * 2);
                blends = Arrays.copyOf(blends, blends.length * 2);
                stepOf = Arrays.copyOf(stepOf, stepOf.length * 2);
                cell = Arrays.copyOf(cell, cell.length * 2);
                placementOf = Arrays.copyOf(placementOf, placementOf.length * 2);
            }
            blends[count] = l.blend();
            stepOf[count] = l;
            cell[count] = blurred != null;
            if (blurred != null) {
                // The cell is the field's rect and its margin round it; an outer one moves by its offset
                placementOf[count] = blurred.placement();
                float mx = blurred.margin() * qw / field.width(), my = blurred.margin() * qh / field.height();
                record(count * RECORD, pose, clip, node, qx + ox - mx, qy + oy - my, qw + 2f * mx, qh + 2f * my,
                        blurred.placement(), argb, 0f, 0f, 0f, CgEffectQuads.KIND_CELL, 0f, 0f, 0f, 0f, 0f);
            } else {
                placementOf[count] = p;
                // A stencil step's material decides its coverage from the field: text.glsl reads a negative pxRange
                record(count * RECORD, pose, clip, node, qx + ox, qy + oy, qw, qh, p, argb, c0x, c0y, c0z, c0w, c1x, c1y,
                        c1z, l.stencil() ? -pxRange : pxRange, texelsPerLocal * h);
            }
            q[count * RECORD + CgQuadRecord.STEP] = stepRecord;
            if (spans) {
                // Every span of a picture is its box; a picture fixed to the canvas is mapped where its quad lands
                CgEffectPaint.Tile tile = paint.tile();
                if (tile != null && tile.canvas()) {
                    CgEffectPaintQuads.map(paint, 0f, 0f, 1f, 1f, origin.x, origin.y, right.x, up.y, paintMap);
                } else {
                    // A cell reaches its margin past the field's rect
                    float gx = blurred != null ? blurred.margin() * qw / field.width() : 0f;
                    float gy = blurred != null ? blurred.margin() * qh / field.height() : 0f;
                    CgEffectPaintQuads.map(paint, x, y, w, h, qx + ox - gx, qy + oy - gy, qw + 2f * gx, qh + 2f * gy,
                            paintMap);
                }
                int o = count * RECORD;
                System.arraycopy(paintMap, 0, q, o + CgQuadRecord.PAINT_RECT, 4);
                q[o + CgQuadRecord.PAINT_ASPECT] = paintMap[4];
            }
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

    /** How far {@code stroke} reaches past the edge: all of it outside, half centred, none inside. */
    private static float outward(CgEffect.Step stroke) {
        return switch (stroke.align()) {
            case OUTSIDE -> stroke.width();
            case CENTRE -> stroke.width() / 2f;
            case INSIDE -> 0f;
        };
    }

    private static CgEffect.Step firstStroke(List<CgEffect.Step> layers) {
        for (CgEffect.Step l : layers) if (l.kind() == CgEffect.Kind.STROKE) return l;
        return null;
    }

    private void record(int o, Matrix4f pose, int clip, int node, float x, float y, float w, float h,
                        CgGlyphPlacement p, int argb, float c0x, float c0y, float c0z, float c0w, float c1x, float c1y,
                        float c1z, float pxRange, float texelsPerUnit) {
        origin.set(x, y, 0f);
        right.set(w, 0f, 0f);
        up.set(0f, h, 0f);
        pose.transformPosition(origin);
        pose.transformDirection(right);
        pose.transformDirection(up);
        q[o + CgQuadRecord.ORIGIN] = origin.x; q[o + CgQuadRecord.ORIGIN + 1] = origin.y; q[o + CgQuadRecord.ORIGIN + 2] = origin.z;
        q[o + CgQuadRecord.RIGHT] = right.x; q[o + CgQuadRecord.RIGHT + 1] = right.y; q[o + CgQuadRecord.RIGHT + 2] = right.z;
        q[o + CgQuadRecord.UP] = up.x; q[o + CgQuadRecord.UP + 1] = up.y; q[o + CgQuadRecord.UP + 2] = up.z;
        q[o + CgQuadRecord.STEP] = 0f;
        q[o + CgQuadRecord.UV0] = p.u0(); q[o + CgQuadRecord.UV0 + 1] = p.v0();
        q[o + CgQuadRecord.UV1] = p.u1(); q[o + CgQuadRecord.UV1 + 1] = p.v1();
        q[o + CgQuadRecord.COLOR] = ((argb >>> 16) & 0xFF) / 255f;
        q[o + CgQuadRecord.COLOR + 1] = ((argb >>> 8) & 0xFF) / 255f;
        q[o + CgQuadRecord.COLOR + 2] = (argb & 0xFF) / 255f;
        q[o + CgQuadRecord.COLOR + 3] = ((argb >>> 24) & 0xFF) / 255f;
        q[o + CgQuadRecord.ATLAS_LAYER] = p.atlasPageIndex();
        q[o + CgQuadRecord.CUSTOM2] = texelsPerUnit;   // a material's distance, in the picture's heights (text's em)
        q[o + CgQuadRecord.CLIP] = clip;
        q[o + CgQuadRecord.NODE] = node;
        q[o + CgQuadRecord.CUSTOM0] = c0x; q[o + CgQuadRecord.CUSTOM0 + 1] = c0y;
        q[o + CgQuadRecord.CUSTOM0 + 2] = c0z; q[o + CgQuadRecord.CUSTOM0 + 3] = c0w;
        q[o + CgQuadRecord.CUSTOM1] = c1x; q[o + CgQuadRecord.CUSTOM1 + 1] = c1y;
        q[o + CgQuadRecord.CUSTOM1 + 2] = c1z; q[o + CgQuadRecord.CUSTOM1 + 3] = pxRange;
    }
}
