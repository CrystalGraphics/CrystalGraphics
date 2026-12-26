package com.crystalgraphics.text.unicode;

import com.crystalgraphics.api.text.CgTextDirection;

import java.util.Arrays;

/**
 * The Unicode Bidirectional Algorithm (UAX #9): which way each character of a paragraph runs. The same answer on every
 * Java.
 *
 * <pre>{@code
 * byte[] levels = CgBidi.levels(paragraph, CgTextDirection.AUTO);
 * if (levels == null) ...                          // all left to right: one run at level 0
 * boolean rtl = (levels[i] & 1) != 0;              // runs are the stretches of one level
 * CgBidi.reorderVisually(runLevels, runs);         // a line's runs, logical order to the order drawn
 * }</pre>
 *
 * <ul>
 *   <li>Levels are by {@code char}; a surrogate pair's two are alike.</li>
 *   <li>Rule L1 is applied to the paragraph as one line, not to each line it later wraps into.</li>
 * </ul>
 *
 * <p>Ported from Unicode's {@code BidiReference.java} and {@code BidiPBAReference.java}, Copyright (c) IBM, Google,
 * ASMUS and Deepak Jois, Unicode License v3. Where the reference is quadratic in a hostile string, this is linear.</p>
 */
public final class CgBidi {

    private static final byte L = 0, LRE = 1, LRO = 2, R = 3, AL = 4, RLE = 5, RLO = 6, PDF = 7, EN = 8, ES = 9, ET = 10,
            AN = 11, CS = 12, NSM = 13, BN = 14, B = 15, S = 16, WS = 17, ON = 18, LRI = 19, RLI = 20, FSI = 21, PDI = 22;
    private static final int MAX_DEPTH = 125, MAX_PAIRING_DEPTH = 63;
    private static final CgUnicode CLASSES = new CgUnicode(CgBidiData.CLASSES);
    /** Without one of these no character can be anything but level 0. */
    private static final int NEEDS_RESOLVING = 1 << R | 1 << AL | 1 << AN | 1 << LRE | 1 << LRO | 1 << RLE | 1 << RLO
            | 1 << PDF | 1 << LRI | 1 << RLI | 1 << FSI | 1 << PDI;
    private static final int[] BRACKETS;
    private static final int[] PARTNERS;
    private static final byte[] SIDES;

    static {
        int count = 0;
        for (String piece : CgBidiData.BRACKETS) count += piece.length();
        int[] all = new int[count];
        int at = 0;
        for (String piece : CgBidiData.BRACKETS) {
            for (int i = 0; i < piece.length(); i++) all[at++] = piece.charAt(i);
        }
        BRACKETS = new int[count / 3];
        PARTNERS = new int[count / 3];
        SIDES = new byte[count / 3];
        for (int i = 0; i < count / 3; i++) {
            BRACKETS[i] = all[i * 3];
            PARTNERS[i] = all[i * 3 + 1];
            SIDES[i] = (byte) all[i * 3 + 2];
        }
    }

    private CgBidi() {
    }

    /**
     * Each {@code char}'s embedding level, or null where every one is 0: left-to-right text in a left-to-right or
     * automatic paragraph, which allocates nothing.
     */
    public static byte[] levels(CharSequence text, CgTextDirection direction) {
        if (direction != CgTextDirection.RTL && !needsResolving(text)) return null;
        return new Paragraph(text, direction).resolve();
    }

    /** The paragraph's level: 0 left to right, 1 right to left. {@code AUTO} takes its first strong character (P2, P3). */
    public static int paragraphLevel(CharSequence text, CgTextDirection direction) {
        if (direction != CgTextDirection.AUTO) return direction == CgTextDirection.RTL ? 1 : 0;
        int isolates = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = Character.codePointAt(text, i);
            byte type = CLASSES.get(cp);
            if (type == LRI || type == RLI || type == FSI) isolates++;
            else if (type == PDI && isolates > 0) isolates--;
            else if (isolates == 0 && (type == L || type == R || type == AL)) return type == L ? 0 : 1;
            i += Character.charCount(cp);
        }
        return 0;
    }

    /**
     * Rule L2: puts one line's {@code items} into the order they are drawn, left to right, by their levels.
     * {@code levels} is left as it was.
     */
    public static void reorderVisually(byte[] levels, Object[] items) {
        int count = items.length, highest = 0, lowestOdd = MAX_DEPTH + 2;
        for (int i = 0; i < count; i++) {
            highest = Math.max(highest, levels[i]);
            if ((levels[i] & 1) != 0) lowestOdd = Math.min(lowestOdd, levels[i]);
        }
        if (lowestOdd > highest) return;
        byte[] moving = Arrays.copyOf(levels, count);
        for (int level = highest; level >= lowestOdd; level--) {
            for (int i = 0; i < count; i++) {
                if (moving[i] < level) continue;
                int limit = i + 1;
                while (limit < count && moving[limit] >= level) limit++;
                for (int j = i, k = limit - 1; j < k; j++, k--) {
                    Object item = items[j];
                    items[j] = items[k];
                    items[k] = item;
                    byte of = moving[j];
                    moving[j] = moving[k];
                    moving[k] = of;
                }
                i = limit;
            }
        }
    }

    private static boolean needsResolving(CharSequence text) {
        for (int i = 0, length = text.length(); i < length; i++) {
            int cp = text.charAt(i);
            // Nothing below the Hebrew block is right to left or a control
            if (cp < 0x590) continue;
            if (Character.isHighSurrogate((char) cp)) {
                cp = Character.codePointAt(text, i);
                if (cp > 0xFFFF) i++;
            }
            if ((NEEDS_RESOLVING & 1 << CLASSES.get(cp)) != 0) return true;
        }
        return false;
    }

    /** One paragraph's working arrays. A low surrogate is carried as a removed character (BN). */
    private static final class Paragraph {

        private final CharSequence text;
        private final int length;
        private final byte base;
        /** Each character's class as given, and as rules X4 to X6 override it. */
        private final byte[] initial, types;
        /** Explicit levels (X1 to X8), then the answer (I1, I2, X9, L1). */
        private final byte[] explicit, levels;
        /** An isolate initiator's PDI, {@code length} where it has none, -1 for anything else; and the way back. */
        private final int[] pdiOf, initiatorOf;

        Paragraph(CharSequence text, CgTextDirection direction) {
            this.text = text;
            length = text.length();
            base = (byte) paragraphLevel(text, direction);
            initial = new byte[length];
            for (int i = 0; i < length; ) {
                int cp = Character.codePointAt(text, i);
                initial[i++] = CLASSES.get(cp);
                if (cp > 0xFFFF) initial[i++] = BN;
            }
            types = initial.clone();
            explicit = new byte[length];
            levels = new byte[length];
            pdiOf = new int[length];
            initiatorOf = new int[length];
            matchIsolates();
        }

        private void matchIsolates() {
            int[] open = new int[length];
            int depth = 0;
            for (int i = 0; i < length; i++) {
                pdiOf[i] = -1;
                initiatorOf[i] = -1;
                byte t = initial[i];
                if (t == LRI || t == RLI || t == FSI) {
                    pdiOf[i] = length;
                    open[depth++] = i;
                } else if (t == PDI && depth > 0) {
                    int initiator = open[--depth];
                    pdiOf[initiator] = i;
                    initiatorOf[i] = initiator;
                }
            }
        }

        byte[] resolve() {
            explicitLevels();
            resolveSequences();
            byte last = base;
            for (int i = 0; i < length; i++) {
                if (removed(initial[i])) levels[i] = last;
                else last = levels[i];
            }
            resetWhitespace();
            for (int i = 1; i < length; i++) {
                if (Character.isLowSurrogate(text.charAt(i)) && Character.isHighSurrogate(text.charAt(i - 1))) {
                    levels[i] = levels[i - 1];
                }
            }
            return levels;
        }

        /** X1 to X8: the levels embeddings, overrides and isolates give. */
        private void explicitLevels() {
            byte[] stackLevel = new byte[MAX_DEPTH + 2];
            byte[] stackOverride = new byte[MAX_DEPTH + 2];
            boolean[] stackIsolate = new boolean[MAX_DEPTH + 2];
            int depth = 0;
            stackLevel[0] = base;
            stackOverride[0] = ON;
            int overflowIsolates = 0, overflowEmbeddings = 0, validIsolates = 0;
            for (int i = 0; i < length; i++) {
                byte t = initial[i];
                switch (t) {
                    case RLE, LRE, RLO, LRO, RLI, LRI, FSI -> {
                        boolean isolate = t == RLI || t == LRI || t == FSI;
                        boolean rtl = t == RLE || t == RLO || t == RLI
                                || t == FSI && paragraphLevel(text.subSequence(i + 1, pdiOf[i]), CgTextDirection.AUTO) == 1;
                        if (isolate) {
                            explicit[i] = stackLevel[depth];
                            if (stackOverride[depth] != ON) types[i] = stackOverride[depth];
                        }
                        int level = rtl ? (stackLevel[depth] + 1) | 1 : (stackLevel[depth] + 2) & ~1;
                        if (level <= MAX_DEPTH && overflowIsolates == 0 && overflowEmbeddings == 0) {
                            if (isolate) validIsolates++;
                            depth++;
                            stackLevel[depth] = (byte) level;
                            stackOverride[depth] = t == LRO ? L : t == RLO ? R : ON;
                            stackIsolate[depth] = isolate;
                            if (!isolate) explicit[i] = (byte) level;
                        } else if (isolate) {
                            overflowIsolates++;
                        } else if (overflowIsolates == 0) {
                            overflowEmbeddings++;
                        }
                    }
                    case PDI -> {
                        if (overflowIsolates > 0) {
                            overflowIsolates--;
                        } else if (validIsolates > 0) {
                            overflowEmbeddings = 0;
                            while (!stackIsolate[depth]) depth--;
                            depth--;
                            validIsolates--;
                        }
                        explicit[i] = stackLevel[depth];
                        if (stackOverride[depth] != ON) types[i] = stackOverride[depth];
                    }
                    case PDF -> {
                        explicit[i] = stackLevel[depth];
                        if (overflowIsolates == 0) {
                            if (overflowEmbeddings > 0) overflowEmbeddings--;
                            else if (depth > 0 && !stackIsolate[depth]) depth--;
                        }
                    }
                    case B -> {
                        depth = 0;
                        overflowIsolates = overflowEmbeddings = validIsolates = 0;
                        explicit[i] = base;
                    }
                    default -> {
                        explicit[i] = stackLevel[depth];
                        if (t != BN && stackOverride[depth] != ON) types[i] = stackOverride[depth];
                    }
                }
            }
        }

        /** X10: the level runs, chained across isolates, each resolved by W, N and I. */
        private void resolveSequences() {
            // The characters X9 keeps, and where each run of one level starts among them
            int[] kept = new int[length];
            int count = 0;
            for (int i = 0; i < length; i++) {
                if (!removed(initial[i])) kept[count++] = i;
            }
            int[] starts = new int[count + 1];
            int[] runOf = new int[length];
            int runs = 0;
            for (int k = 0; k < count; k++) {
                if (k == 0 || explicit[kept[k]] != explicit[kept[k - 1]]) starts[runs++] = k;
                runOf[kept[k]] = runs - 1;
            }
            starts[runs] = count;
            Sequence sequence = new Sequence(count);
            for (int run = 0; run < runs; run++) {
                int first = kept[starts[run]];
                if (initial[first] == PDI && initiatorOf[first] >= 0) continue;
                sequence.length = 0;
                int at = run, last;
                while (true) {
                    for (int k = starts[at]; k < starts[at + 1]; k++) sequence.indexes[sequence.length++] = kept[k];
                    last = sequence.indexes[sequence.length - 1];
                    if (pdiOf[last] < 0 || pdiOf[last] == length) break;
                    at = runOf[pdiOf[last]];
                }
                byte level = explicit[first];
                int before = starts[run] > 0 ? explicit[kept[starts[run] - 1]] : base;
                int after = base;
                // An unmatched isolate initiator ends at the paragraph's level
                if (pdiOf[last] < 0) {
                    int next = last + 1;
                    while (next < length && removed(initial[next])) next++;
                    if (next < length) after = explicit[next];
                }
                sequence.resolve(level, typeOf(Math.max(before, level)), typeOf(Math.max(after, level)));
            }
        }

        /** One isolating run sequence: the indexes it covers and their classes as they are resolved. */
        private final class Sequence {
            private final int[] indexes;
            private final byte[] of;
            private int length;

            Sequence(int most) {
                indexes = new int[most];
                of = new byte[most];
            }

            void resolve(byte level, byte sos, byte eos) {
                for (int i = 0; i < length; i++) of[i] = types[indexes[i]];
                weakTypes(sos, eos);
                brackets(sos, (level & 1) != 0 ? R : L);
                neutralTypes(level, sos, eos);
                // I1, I2
                for (int i = 0; i < length; i++) {
                    int up = (level & 1) == 0 ? of[i] == L ? 0 : of[i] == R ? 1 : 2 : of[i] == R ? 0 : 1;
                    levels[indexes[i]] = (byte) (level + up);
                }
            }

            private void weakTypes(byte sos, byte eos) {
                // W1: a mark takes what is before it
                byte before = sos;
                for (int i = 0; i < length; i++) {
                    if (of[i] == NSM) of[i] = before;
                    else before = of[i] == LRI || of[i] == RLI || of[i] == FSI || of[i] == PDI ? ON : of[i];
                }
                // W2, W3: digits after Arabic letters are Arabic digits
                byte strong = sos;
                for (int i = 0; i < length; i++) {
                    if (of[i] == L || of[i] == R || of[i] == AL) strong = of[i];
                    else if (of[i] == EN && strong == AL) of[i] = AN;
                }
                for (int i = 0; i < length; i++) {
                    if (of[i] == AL) of[i] = R;
                }
                // W4: one separator between two numbers
                for (int i = 1; i < length - 1; i++) {
                    if (of[i] != ES && of[i] != CS) continue;
                    if (of[i - 1] == EN && of[i + 1] == EN) of[i] = EN;
                    else if (of[i] == CS && of[i - 1] == AN && of[i + 1] == AN) of[i] = AN;
                }
                // W5: terminators beside a number
                for (int i = 0; i < length; i++) {
                    if (of[i] != ET) continue;
                    int limit = i;
                    while (limit < length && of[limit] == ET) limit++;
                    if ((i == 0 ? sos : of[i - 1]) == EN || (limit == length ? eos : of[limit]) == EN) {
                        Arrays.fill(of, i, limit, EN);
                    }
                    i = limit - 1;
                }
                // W6, W7
                strong = sos;
                for (int i = 0; i < length; i++) {
                    if (of[i] == ES || of[i] == ET || of[i] == CS) of[i] = ON;
                    else if (of[i] == L || of[i] == R) strong = of[i];
                    else if (of[i] == EN && strong == L) of[i] = L;
                }
            }

            /** N0: a pair of brackets takes one direction, from what it holds and what is before it (BD16). */
            private void brackets(byte sos, byte embedded) {
                int[] openers = null, partners = null, closers = null;
                int depth = 0;
                for (int i = 0; i < length; i++) {
                    if (of[i] != ON) continue;
                    int bracket = Arrays.binarySearch(BRACKETS, text.charAt(indexes[i]));
                    if (bracket < 0) continue;
                    if (openers == null) {
                        openers = new int[MAX_PAIRING_DEPTH];
                        partners = new int[MAX_PAIRING_DEPTH];
                        closers = new int[length];
                    }
                    if (SIDES[bracket] == 1) {
                        if (depth == MAX_PAIRING_DEPTH) break;
                        openers[depth] = i;
                        partners[depth++] = canonical(PARTNERS[bracket]);
                    } else {
                        for (int d = depth - 1; d >= 0; d--) {
                            if (partners[d] != canonical(BRACKETS[bracket])) continue;
                            closers[openers[d]] = i;
                            depth = d;
                            break;
                        }
                    }
                }
                if (closers == null) return;
                // In the order their openers come
                for (int open = 0; open < length; open++) {
                    int close = closers[open];
                    if (close == 0) continue;
                    byte found = ON;
                    for (int i = open + 1; i < close; i++) {
                        byte strong = strongType(of[i]);
                        if (strong == ON) continue;
                        found = strong;
                        if (strong == embedded) break;
                    }
                    if (found == ON) continue;
                    if (found != embedded) {
                        byte context = sos;
                        for (int i = open - 1; i >= 0; i--) {
                            if (strongType(of[i]) != ON) {
                                context = strongType(of[i]);
                                break;
                            }
                        }
                        if (context != found) found = embedded;
                    }
                    setBracket(open, found);
                    setBracket(close, found);
                }
            }

            /** A bracket's new direction, which the marks on it take too. */
            private void setBracket(int at, byte direction) {
                of[at] = direction;
                for (int i = at + 1; i < length && initial[indexes[i]] == NSM; i++) of[i] = direction;
            }

            /** N1, N2: neutrals between two of a direction take it, and the rest the embedding's. */
            private void neutralTypes(byte level, byte sos, byte eos) {
                for (int i = 0; i < length; i++) {
                    if (!neutral(of[i])) continue;
                    int limit = i;
                    while (limit < length && neutral(of[limit])) limit++;
                    byte leading = i == 0 ? sos : strongType(of[i - 1]);
                    byte trailing = limit == length ? eos : strongType(of[limit]);
                    Arrays.fill(of, i, limit, leading == trailing ? leading : typeOf(level));
                    i = limit - 1;
                }
            }
        }

        /** L1: separators, and the blanks before them and at the end, go to the paragraph's level. */
        private void resetWhitespace() {
            boolean trailing = true;
            for (int i = length - 1; i >= 0; i--) {
                byte t = initial[i];
                if (t == B || t == S) {
                    levels[i] = base;
                    trailing = true;
                } else if (trailing && (removed(t) || t == WS || t == LRI || t == RLI || t == FSI || t == PDI)) {
                    levels[i] = base;
                } else {
                    trailing = false;
                }
            }
        }
    }

    private static boolean removed(byte t) {
        return t == LRE || t == RLE || t == LRO || t == RLO || t == PDF || t == BN;
    }

    private static boolean neutral(byte t) {
        return t == WS || t == ON || t == B || t == S || t == RLI || t == LRI || t == FSI || t == PDI;
    }

    private static byte typeOf(int level) {
        return (level & 1) == 0 ? L : R;
    }

    /** A type's direction for N0 to N2, numbers counting as right to left; {@code ON} where it has none. */
    private static byte strongType(byte t) {
        return t == L ? L : t == R || t == AL || t == EN || t == AN ? R : ON;
    }

    /** U+2329 and U+232A are canonically U+3008 and U+3009 (BD16). */
    private static int canonical(int bracket) {
        return bracket == 0x2329 ? 0x3008 : bracket == 0x232A ? 0x3009 : bracket;
    }
}
