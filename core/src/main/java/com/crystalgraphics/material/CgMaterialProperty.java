package com.crystalgraphics.material;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Collections;
import java.util.ArrayList;
import com.crystalgraphics.api.paint.CgCssColors;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.api.buffer.CgBufferLayout;
import com.crystalgraphics.api.texture.CgSampler;
import com.crystalgraphics.gpu.staging.CgBufferWriter;
import com.crystalgraphics.material.shader.CgShaderSpec;
import com.crystalgraphics.gpu.resource.CgEngineTextures;
import lombok.Getter;

import java.util.Locale;
import java.util.function.Supplier;

/**
 * A material property — declaration, current value, and binding logic for one
 * entry in a {@code .shader} file's {@code Properties { }} block.
 *
 * <p>Replaces the former {@code PropertyDecl} + {@code CgPropertyParser} split.
 * At parse time, {@link #fromDecl} creates the property and eagerly applies the
 * default value into {@link #floatValue}. At draw time, non-sampler properties
 * are written to the material UBO via {@link #writeToUbo}, while sampler properties
 * bind their textures via {@link #applyToSampler}.</p>
 */
public final class CgMaterialProperty {

    /** GLSL type categories for the Properties block. */
    public enum Type {
        FLOAT("float", "float", 1),
        VEC2("vec2", "vec2", 2),
        VEC3("vec3", "vec3", 3),
        VEC4("vec4", "vec4", 4),
        INT("int", "int", 1),
        /**
         * Boolean property. User writes {@code bool} in the {@code .shader} Properties block;
         * GLSL type is {@code bool}. Stored as {@code intValue} (0 = false, 1 = true).
         * Default string accepts {@code "true"}/{@code "false"} (case-insensitive) or {@code "0"}/{@code "1"}.
         */
        BOOLEAN("boolean", "bool", 1),
        /**
         * Color property. User writes {@code color} in the {@code .shader} Properties block;
         * the compiled GLSL type is {@code vec4}. {@code fromGlsl("color")} returns {@code null}
         * because {@code color} is not a GLSL keyword.
         */
        COLOR("color", "vec4", 4),
        /**
         * Range property. User writes {@code Range(min, max)} in the Properties block;
         * the GLSL type is {@code float}.
         */
        RANGE("Range", "float", 1),

        SAMPLER2D("sampler2D", "sampler2D", 0, true),
        /** An unsigned integer texture (a stencil view, {@code CgGraphTexture.stencil()}): {@code texelFetch}, default "zero". */
        USAMPLER2D("usampler2D", "usampler2D", 0, true),
        SAMPLER2D_ARRAY("sampler2DArray", "sampler2DArray", 0, true),
        SAMPLER3D("sampler3D", "sampler3D", 0, true),
        SAMPLER_CUBE("samplerCube", "samplerCube", 0, true);

        /** The token written by the user in the {@code .shader} Properties block. */
        @Getter
        private final String propertyTypeName;
        /** The GLSL type emitted in compiled shader source. */
        @Getter
        private final String glslName;
        /** Number of float components; 0 for sampler types. */
        @Getter
        private final int components;

        /** If type is any of the texture samplers**/
        private boolean isSampler;

        Type(String propertyTypeName, String glslName, int components) {
            this(propertyTypeName, glslName, components, false);
        }

        Type(String propertyTypeName, String glslName, int components, boolean isSampler) {
            this.propertyTypeName = propertyTypeName;
            this.glslName = glslName;
            this.components = components;
            this.isSampler = isSampler;
        }

        /**
         * Returns {@code true} if this type represents an opaque sampler (texture) type.
         * Sampler properties are bound via {@link CgMaterialProperty#applyToSampler} and
         * cannot be written into a UBO.
         */
        public boolean isSampler() {
            return isSampler;
        }

        /**
         * Looks up a type by its GLSL name (compiler usage).
         * Returns {@code null} for names that have no direct GLSL equivalent
         * (e.g. {@code "color"}).
         *
         * @param glslType the GLSL type string (e.g. {@code "float"}, {@code "vec4"})
         * @return the matching type or {@code null}
         */
        public static Type fromGlsl(String glslType) {
            for (Type t : values()) {
                if (t.glslName.equals(glslType) && !t.propertyTypeName.equals("color")) return t;
            }
            return null;
        }

        /**
         * Looks up a type by its property-block name (parser usage), case-insensitively.
         * Returns {@code null} for unknown names.
         *
         * @param typeName the property type string as written in the {@code .shader} file
         * @return the matching type or {@code null}
         */
        public static Type fromPropertyType(String typeName) {
            if (typeName == null) return null;
            String lower = typeName.toLowerCase(java.util.Locale.ROOT);
            for (Type t : values()) {
                if (t.propertyTypeName.toLowerCase(java.util.Locale.ROOT).equals(lower)) return t;
            }
            return null;
        }
    }

    @Getter
    private final String name;
    /**
     * The human-readable display name declared in the {@code .shader} Properties block,
     * e.g. {@code "Main Texture"} for {@code _MainTex ("Main Texture", sampler2D) = "white"}.
     * Falls back to {@link #name} for old-style declarations ({@code _Name : type}).
     */
    @Getter
    private final String displayName;
    @Getter
    private final Type   type;
    /**
     * The raw default string as written in the source, or {@code null}.
     */
    @Getter
    private final String rawDefault;

    // Float-family current value (length = type.components times count, or 1 for FLOAT/INT/RANGE)
    private final float[] floatValue;
    /** Elements: 1 for a plain property, n for an array ({@code color[n]}), read in GLSL as {@code _Name(i)}. */
    @Getter
    private final int count;
    private final boolean array;
    /** Readable from a draw's property row ({@code PerDrawValues On}): its block field is renamed. */
    private boolean rows;
    /** Generated by the parser, not declared: a row-bound property's place in the row, {@code _cg_at_<name>}. */
    private boolean hidden;
    /** Marked {@code hdr}: an editor's colour picker goes past 1. Changes nothing the shader computes. */
    private boolean hdr;

    /**
     * -- GETTER --
     * Returns the current int value for 
     *  properties. 
     */
    // INT type current value
    @Getter
    private int intValue;

    // RANGE type bounds
    @Getter
    private float rangeMin;
    @Getter
    private float rangeMax;

    // Sampler state
    @Getter
    private int       samplerUnit    = -1;   // -1 = not yet set
    @Getter
    private CgTexture samplerTexture = null;
    /** What samples it in place of the texture's own filter and wrap; null for its own. */
    @Getter
    private CgSampler sampler;
    /** The engine texture the default names ({@link CgEngineTextures}), found at first use. */
    private Supplier<CgTexture> namedDefault;

    // ── Factory ───────────────────────────────────────────────────────────────

    /**
     * Creates a property from parse-time declaration data, eagerly parsing the
     * raw default string into {@link #floatValue}.
     * Sampler properties always start with no texture (unit = -1).
     *
     * @param name        the property name (e.g. {@code "_Alpha"})
     * @param displayName the human-readable display name (e.g. {@code "Opacity"}), or {@code null} to fall back to name
     * @param typeName    the property type as written in the {@code .shader} Properties block
     * @param rawDefault  the default value as written, or {@code null}: a number, a tuple, or for a {@code color} or
     *                    {@code vec4} any CSS colour ({@link #colour})
     * @throws IllegalArgumentException for an unknown type, or a default its type cannot hold
     */
    public static CgMaterialProperty fromDecl(String name, String displayName, String typeName, String rawDefault) {
        return fromDecl(name, displayName, typeName, rawDefault, 0);
    }

    /**
     * {@link #fromDecl(String, String, String, String)} for an array of {@code arrayLength} elements, or a plain property
     * for 0. Only {@code color} and {@code vec4} make arrays; the default is one tuple or colour per element, the last
     * repeated.
     *
     * <pre>{@code
     * _Bands ("Band colours", color[3]) = (1, 1, 1, 1), gold, oklch(0.8 0.2 330)
     * }</pre>
     */
    public static CgMaterialProperty fromDecl(String name, String displayName, String typeName, String rawDefault,
                                              int arrayLength) {
        Type type = Type.fromPropertyType(typeName);
        if (type == null) {
            // Fallback: try glsl lookup for backward compatibility
            type = Type.fromGlsl(typeName);
        }
        if (type == null) {
            throw new IllegalArgumentException("Unknown material property type: " + typeName);
        }
        if (type == Type.VEC3) {
            throw new UnsupportedOperationException(
                    "vec3 is not supported as a material property type due to STD140 alignment "
                    + "ambiguity — use vec4 instead.");
        }
        if (arrayLength > 0 && type != Type.COLOR && type != Type.VEC4) {
            throw new UnsupportedOperationException("Only color and vec4 properties make arrays, not " + typeName);
        }
        CgMaterialProperty p = new CgMaterialProperty(name, displayName != null ? displayName : name, type, rawDefault,
                arrayLength);
        if (rawDefault != null && !type.isSampler()) {
            p.setFromRaw(rawDefault);
        }
        return p;
    }

    private CgMaterialProperty(String name, String displayName, Type type, String rawDefault, int arrayLength) {
        this.name        = name;
        this.displayName = displayName;
        this.type        = type;
        this.rawDefault  = rawDefault;
        this.array       = arrayLength > 0;
        this.count       = Math.max(1, arrayLength);
        this.floatValue  = new float[Math.max(1, type.getComponents()) * count];
    }

    /** Whether it was declared as an array, {@code color[n]}: GLSL reads it {@code _Name(i)}. */
    public boolean isArray() {
        return array;
    }

    /** Whether a draw's property row may hold it: true for every number of a shader setting {@code PerDrawValues On}. */
    public boolean isRows() {
        return rows;
    }

    /** Whether the parser made it, rather than the shader declaring it: a row-bound property's place in the row. */
    public boolean isHidden() {
        return hidden;
    }

    /** Whether it was declared {@code hdr} ({@code _Glow ("Glow", color, hdr)}): a colour an editor lets go past 1. */
    public boolean isHdr() {
        return hdr;
    }

    /** Marks it {@code hdr}: the parser's. */
    public void markHdr() {
        hdr = true;
    }

    /** Whether a row may hold it: a number, a vector, a colour or an array of them. */
    public boolean isRowable() {
        return !type.isSampler() && type != Type.INT && type != Type.BOOLEAN && !hidden;
    }

    /** Makes it readable from a draw's row: the parser's, for a shader setting {@code PerDrawValues On}. */
    public void markRows() {
        rows = true;
    }

    private void markHidden() {
        hidden = true;
    }

    /**
     * The field its value takes in the material block: its name, or {@code _cgm<name>} when the compiler reads it
     * through an accessor of that name (a row-bound property, an array's elements).
     */
    public String blockName() {
        return rows || array ? "_cgm" + name : name;
    }

    /** Element {@code i}'s field: an array's elements are fields of their own, {@code _cgm<name>_<i>}. */
    public String blockName(int i) {
        return array ? "_cgm" + name + "_" + i : blockName();
    }

    /** The row-bound property {@code name}'s place in a draw's row: the hidden int the binder sets, -1 when unbound. */
    public static String rowSlotName(String name) {
        return "_cg_at" + name;
    }

    /** A row-bound property's hidden place in the row, -1 until a binder sets it. */
    public static CgMaterialProperty rowSlot(String name) {
        CgMaterialProperty p = fromDecl(rowSlotName(name), rowSlotName(name), "int", "-1");
        p.markHidden();
        return p;
    }

    // ── Declaration accessors ─────────────────────────────────────────────────

    /** Returns the GLSL type name (e.g. {@code "vec4"}) for use in GLSL code generation. */
    public String getGlslType() {return type.getGlslName();}

    // ── Value setters ─────────────────────────────────────────────────────────

    // Each setter answers whether the value moved, bit for bit, so a write of what is already there dirties nothing.
    public boolean set(float v)                            { return put(0, (type == Type.RANGE) ? Math.max(rangeMin, Math.min(rangeMax, v)) : v); }
    public boolean set(float x, float y)                   { return put(0, x) | put(1, y); }
    public boolean set(float x, float y, float z)          { return put(0, x) | put(1, y) | put(2, z); }
    public boolean set(float x, float y, float z, float w) { return put(0, x) | put(1, y) | put(2, z) | put(3, w); }

    public boolean setInt(int v) {
        if (intValue == v) return false;
        intValue = v;
        return true;
    }

    /** An array's elements from {@code values}, four floats an element; fewer leaves the rest. Answers whether any moved. */
    public boolean setArray(float[] values) {
        boolean moved = false;
        for (int i = 0; i < Math.min(values.length, floatValue.length); i++) moved |= put(i, values[i]);
        return moved;
    }

    /** Element {@code i} of an array. */
    public boolean setElement(int i, float x, float y, float z, float w) {
        int at = i * 4;
        return put(at, x) | put(at + 1, y) | put(at + 2, z) | put(at + 3, w);
    }

    private boolean put(int i, float v) {
        if (Float.floatToRawIntBits(floatValue[i]) == Float.floatToRawIntBits(v)) return false;
        floatValue[i] = v;
        return true;
    }
    public void setTexture(int unit, CgTexture texture)  { setTexture(unit, texture, null); }

    /** {@code texture} at {@code unit}, sampled by {@code sampler} in place of its own; null for its own. */
    public void setTexture(int unit, CgTexture texture, CgSampler sampler) {
        this.samplerUnit = unit;
        this.samplerTexture = texture;
        this.sampler = sampler;
    }

    /** Sets the Range bounds. Use alongside {@link #set(float)} to set both bounds and current value. */
    public void setRange(float min, float max) {
        this.rangeMin = min;
        this.rangeMax = max;
    }

    // ── Value accessors ───────────────────────────────────────────────────────

    /** Float {@code i} of its value, without a copy. */
    public float floatValue(int i) {
        return floatValue[i];
    }

    /** Returns a defensive copy of the float value array. */
    public float[] getFloatValue() {return floatValue.clone();}

    // ── UBO write ─────────────────────────────────────────────────────────────

    /**
     * Writes this property's current value into the material UBO writer at the field named
     * {@link #getName()}. Must only be called on non-sampler properties.
     *
     * <p>Dispatch table: FLOAT/RANGE → {@code float_}; INT/BOOLEAN → {@code int_};
     * COLOR/VEC4 → {@code vec4}; VEC2 → {@code vec2}.</p>
     * 
     * Doesn't write sampler properties, these must be passed to shader via {@code #applyToSampler}
     *
     * @param w the UBO buffer writer for the current material properties record
     
     */
    public void writeToUbo(CgBufferWriter w) {
        String field = blockName();
        switch (type) {
            case FLOAT:
            case RANGE:
                w.float_(field, floatValue[0]);
                break;
            case INT:
                w.int_(field, intValue);
                break;
            case BOOLEAN:
                w.int_(field, intValue);
                break;
            case COLOR:
            case VEC4:
                for (int i = 0; i < count; i++) {
                    w.vec4(blockName(i), floatValue[i * 4], floatValue[i * 4 + 1], floatValue[i * 4 + 2],
                            floatValue[i * 4 + 3]);
                }
                break;
            case VEC2:
                w.vec2(field, floatValue[0], floatValue[1]);
                break;
            default:
                break; 
        }
    }

    // ── Format builder ────────────────────────────────────────────────────────

    /**
     * Adds this property's type and name as a field in the given {@link CgBufferLayout.Builder}.
     * Called by {@link CgMaterialProperties#buildUboFormat()} to construct the
     * {@code CgMaterialBlock} format.
     * Must only be called on non-sampler properties.
     *
     * <p>Builder method names use underscore suffixes for Java keyword avoidance:
     * {@code float_()}, {@code int_()}, {@code vec2()}, {@code vec3()}, {@code vec4()}.</p>
     *
     * @param b the format builder to add this field to
     * @throws IllegalStateException if called on a sampler property
     */
    public void addToFormatBuilder(CgBufferLayout.Builder b) {
        String field = blockName();
        switch (type) {
            case FLOAT:
            case RANGE:
                b.float_(field);
                break;
            case INT:
                b.int_(field);
                break;
            case BOOLEAN:
                b.int_(field);
                break;
            case COLOR:
            case VEC4:
                for (int i = 0; i < count; i++) b.vec4(blockName(i));
                break;
            case VEC2:
                b.vec2(field);
                break;
            default:
                break;
        }
    }

    /**
     * The texture this sampler reads: the one set, else the engine texture its default names
     * ({@code = "white"}, {@code = "cg_noise"}: {@link CgEngineTextures}); null for neither.
     */
    public CgTexture boundTexture() {
        if (samplerTexture != null || rawDefault == null) return samplerTexture;
        if (namedDefault == null) {
            namedDefault = type == Type.SAMPLER3D ? CgEngineTextures.volume(rawDefault) : CgEngineTextures.supplier(rawDefault);
        }
        return namedDefault == null ? null : namedDefault.get();
    }
    
    // ── Default reset ─────────────────────────────────────────────────────────

    /**
     * Resets this property to its parsed default value.
     * No-op if no default was specified or if this is a sampler type.
     */
    public void resetToDefault() {
        if (rawDefault != null && !type.isSampler()) {
            setFromRaw(rawDefault);
        }
    }

    /**
     * Returns a fresh {@code CgMaterialProperty} with the same name, display name, type, and
     * raw default, with the value reset to that default. Used when initialising per-material
     * property stores from a shared {@link CgShaderSpec}.
     *
     * <p>The returned instance is independent — mutating the copy does not affect the original.</p>
     */
    public CgMaterialProperty copyWithDefaults() {
        return copyNamed(name, displayName);
    }

    /**
     * {@link #copyWithDefaults()} under another name: a material layer's own property, {@code Moss_Tint} for its slot's
     * {@code Tint} ({@code Layers { }}).
     */
    public CgMaterialProperty copyNamed(String name, String displayName) {
        CgMaterialProperty copy = CgMaterialProperty.fromDecl(name, displayName, type.getPropertyTypeName(), rawDefault,
                array ? count : 0);
        copy.rows = rows;
        copy.hidden = hidden;
        copy.hdr = hdr;
        // For RANGE type, fromDecl clamps the default value to [rangeMin, rangeMax] = [0, 0],
        // which gives 0 instead of the parsed default. Copy the bounds and re-apply the default
        // so the copy has the correct value within the correct range.
        if (type == Type.RANGE) {
            copy.setRange(rangeMin, rangeMax);
            copy.resetToDefault();
        }
        return copy;
    }

    /**
     * Copies the current runtime value from {@code src} into this property.
     * No-op if types differ — type-changed properties retain their default value.
     * Used by {@code CgMaterial.onShaderRecompiled()} to preserve user-set values across
     * hot-reload rebuilds of the property store.
     *
     * @param src the source property to copy values from; must not be null
     */
    public void copyValueFrom(CgMaterialProperty src) {
        if (src.type != this.type || src.count != this.count) return;
        if (type.isSampler()) {
            this.samplerUnit    = src.samplerUnit;
            this.samplerTexture = src.samplerTexture;
            this.sampler        = src.sampler;
        } else if (type == Type.INT || type == Type.BOOLEAN) {
            this.intValue = src.intValue;
        } else {
            System.arraycopy(src.floatValue, 0, this.floatValue, 0, this.floatValue.length);
            if (type == Type.RANGE) {
                // Preserve the range bounds so the copy stays within the same clamp window.
                this.rangeMin = src.rangeMin;
                this.rangeMax = src.rangeMax;
            }
        }
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    private void setFromRaw(String raw) {
        String s = raw.trim();
        if (type == Type.INT) {
            try {
                intValue = Integer.parseInt(s);
            } catch (NumberFormatException e) {
                throw bad(s, "a whole number");
            }
        } else if (type == Type.BOOLEAN) {
            String v = s.toLowerCase(Locale.ROOT);
            if (!v.equals("true") && !v.equals("false") && !v.equals("1") && !v.equals("0")) throw bad(s, "true or false");
            intValue = v.equals("true") || v.equals("1") ? 1 : 0;
        } else if (type.getComponents() == 1) {
            floatValue[0] = number(s, s, "a number");
        } else if (array) {
            // One value per element, the last filling those it does not reach; a bare list of numbers is one value
            if (s.startsWith("{") && s.endsWith("}")) s = s.substring(1, s.length() - 1).trim();
            List<String> items = topLevel(s);
            if (items.stream().allMatch(item -> item.matches("[-+.0-9eEfF]+"))) items = Collections.singletonList(s);
            if (items.size() > count) throw bad(s, "at most " + count + " values");
            for (int i = 0; i < count; i++) {
                System.arraycopy(vector(items.get(Math.min(i, items.size() - 1)), 4), 0, floatValue, i * 4, 4);
            }
        } else {
            System.arraycopy(vector(s, type.getComponents()), 0, floatValue, 0, type.getComponents());
        }
    }

    /** A tuple of {@code components} numbers, its parentheses optional, or for four any CSS colour. */
    private float[] vector(String s, int components) {
        float[] colour = components == 4 ? colour(s) : null;
        if (colour != null) return colour;
        String want = components + " numbers" + (components == 4 ? " or a CSS colour" : "");
        boolean open = s.startsWith("("), close = s.endsWith(")");
        if (open != close) throw bad(s, want);
        String[] parts = (open ? s.substring(1, s.length() - 1) : s).split(",", -1);
        if (parts.length != components) throw bad(s, want);
        float[] out = new float[components];
        for (int i = 0; i < components; i++) out[i] = number(parts[i].trim(), s, want);
        return out;
    }

    private float number(String written, String whole, String want) {
        try {
            return Float.parseFloat(written);
        } catch (NumberFormatException e) {
            throw bad(whole, want);
        }
    }

    private IllegalArgumentException bad(String written, String want) {
        return new IllegalArgumentException("'" + written + "' is no default of " + name + ", which takes " + want);
    }

    /** {@code s} split at the commas outside parentheses. */
    private static List<String> topLevel(String s) {
        List<String> out = new ArrayList<>();
        int depth = 0, from = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (c == ',' && depth == 0) {
                out.add(s.substring(from, i).trim());
                from = i + 1;
            }
        }
        out.add(s.substring(from).trim());
        return out;
    }

    /**
     * A CSS colour as a material takes it: its straight red, green, blue and alpha, 0 to 1, with no conversion for the
     * material's colour space. Null where {@code css} is no colour.
     *
     * <pre>{@code
     * float[] rgba = CgMaterialProperty.colour("#ff880080");    // 1, 0.533, 0, 0.502: alpha last, as CSS writes it
     * }</pre>
     */
    @Nullable
    public static float[] colour(String css) {
        Integer argb = CgCssColors.parse(css);
        if (argb == null) return null;
        int v = argb;
        return new float[] {(v >> 16 & 0xFF) / 255f, (v >> 8 & 0xFF) / 255f, (v & 0xFF) / 255f, (v >>> 24) / 255f};
    }
}
