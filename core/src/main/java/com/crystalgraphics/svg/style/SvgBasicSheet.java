package com.crystalgraphics.svg.style;

import javax.annotation.Nullable;
import com.crystalgraphics.svg.SvgNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The rules of a {@code <style>} that the basic source reads: type, class and id selectors, compound, with descendant
 * ({@code a b}) and child ({@code a > b}) combinators. Anything else is not read, and is reported to the caller to be
 * counted in the document's one warning.
 *
 * <pre>{@code
 * SvgBasicSheet sheet = SvgBasicSheet.parse(".track { stroke: #8cf } g > circle { fill: red }", skipped::add);
 * for (SvgBasicSheet.Rule rule : sheet.rules()) { ... rule.matches(node) ... }
 * }</pre>
 *
 * <ul>
 *   <li>A selector it does not read is dropped; the rest of its list stays.</li>
 *   <li>At-rules ({@code @media}, {@code @keyframes}, {@code @font-face}) are skipped whole.</li>
 *   <li>The cascade order is specificity, then source order; {@code !important} is read as a plain declaration.</li>
 * </ul>
 */
final class SvgBasicSheet {

    /** One declaration: a property's lower-case name and its value text. */
    record Declaration(String property, String value) {
    }

    private static final Pattern COMPOUND = Pattern.compile("(\\*|[A-Za-z][\\w-]*)?((?:[.#][\\w-]+)*)");

    /** One compound selector: {@code circle.track#a}. */
    private record Compound(String type, String id, List<String> classes) {

        boolean matches(SvgNode node) {
            if (type != null && !type.equalsIgnoreCase(node.tag())) return false;
            if (id != null && !id.equals(node.id())) return false;
            for (String each : classes) if (!node.classes().contains(each)) return false;
            return true;
        }
    }

    /** One selector with its declarations. */
    static final class Rule {

        private final List<Compound> chain;
        private final List<Boolean> child;
        private final int specificity;
        private final int order;
        private final List<Declaration> declarations;

        private Rule(List<Compound> chain, List<Boolean> child, int specificity, int order, List<Declaration> declarations) {
            this.chain = chain;
            this.child = child;
            this.specificity = specificity;
            this.order = order;
            this.declarations = declarations;
        }

        int specificity() {
            return specificity;
        }

        int order() {
            return order;
        }

        List<Declaration> declarations() {
            return declarations;
        }

        /** Whether {@code node} is what the selector picks. */
        boolean matches(SvgNode node) {
            return matches(node, chain.size() - 1, null);
        }

        /** As {@link #matches}, in a tree that ends at {@code root}: nothing above it is an ancestor. */
        boolean matches(SvgNode node, @Nullable SvgNode root) {
            return matches(node, chain.size() - 1, root);
        }

        private boolean matches(SvgNode node, int at, @Nullable SvgNode root) {
            if (!chain.get(at).matches(node)) return false;
            if (at == 0) return true;
            SvgNode up = node == root ? null : node.parent();
            if (child.get(at)) return up != null && matches(up, at - 1, root);
            for (; up != null; up = up == root ? null : up.parent()) if (matches(up, at - 1, root)) return true;
            return false;
        }
    }

    private final List<Rule> rules = new ArrayList<>();

    private SvgBasicSheet() {
    }

    List<Rule> rules() {
        return rules;
    }

    /** Reads {@code css}; each construct it cannot read is passed to {@code unsupported} by name. */
    static SvgBasicSheet parse(String css, Consumer<String> unsupported) {
        SvgBasicSheet sheet = new SvgBasicSheet();
        sheet.read(css, unsupported, 0);
        return sheet;
    }

    /** Appends the rules of {@code css} after the ones already read, numbered on from {@code first}. */
    int read(String css, Consumer<String> unsupported, int first) {
        String text = css.replaceAll("(?s)/\\*.*?\\*/", " ");
        int order = first, i = 0;
        while (i < text.length()) {
            while (i < text.length() && Character.isWhitespace(text.charAt(i))) i++;
            if (i >= text.length()) break;
            if (text.charAt(i) == '@') {
                int name = i + 1;
                while (name < text.length() && (Character.isLetterOrDigit(text.charAt(name)) || text.charAt(name) == '-')) name++;
                unsupported.accept("@" + text.substring(i + 1, name));
                i = skipAtRule(text, name);
                continue;
            }
            int open = text.indexOf('{', i);
            if (open < 0) break;
            int close = text.indexOf('}', open);
            if (close < 0) close = text.length();
            String selectors = text.substring(i, open).trim();
            List<Declaration> declarations = declarations(text.substring(open + 1, close));
            for (String one : selectors.split(",")) {
                Rule rule = rule(one.trim(), declarations, order, unsupported);
                if (rule != null) rules.add(rule);
            }
            order++;
            i = close + 1;
        }
        return order;
    }

    private static int skipAtRule(String text, int from) {
        int depth = 0;
        for (int i = from; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == ';' && depth == 0) return i + 1;
            if (c == '{') depth++;
            if (c == '}' && --depth <= 0) return i + 1;
        }
        return text.length();
    }

    private static Rule rule(String selector, List<Declaration> declarations, int order, Consumer<String> unsupported) {
        if (selector.isEmpty()) return null;
        List<Compound> chain = new ArrayList<>();
        List<Boolean> child = new ArrayList<>();
        String[] parts = selector.replace(">", " > ").trim().split("\\s+");
        boolean nextIsChild = false;
        int ids = 0, classes = 0, types = 0;
        for (String part : parts) {
            if (part.equals(">")) {
                nextIsChild = true;
                continue;
            }
            Matcher m = COMPOUND.matcher(part);
            if (!m.matches() || part.isEmpty()) {
                unsupported.accept("the selector " + selector);
                return null;
            }
            String type = m.group(1) == null || m.group(1).equals("*") ? null : m.group(1).toLowerCase(Locale.ROOT);
            String id = null;
            List<String> names = new ArrayList<>();
            for (String piece : m.group(2).split("(?=[.#])")) {
                if (piece.startsWith("#")) {
                    id = piece.substring(1);
                    ids++;
                } else if (piece.startsWith(".")) {
                    names.add(piece.substring(1));
                    classes++;
                }
            }
            if (type != null) types++;
            chain.add(new Compound(type, id, names));
            child.add(nextIsChild);
            nextIsChild = false;
        }
        return chain.isEmpty() ? null : new Rule(chain, child, ids * 10000 + classes * 100 + types, order, declarations);
    }

    /** The declarations of a block: {@code name: value; ...}, names in lower case, {@code !important} dropped. */
    static List<Declaration> declarations(String block) {
        List<Declaration> out = new ArrayList<>();
        int depth = 0, start = 0;
        for (int i = 0; i <= block.length(); i++) {
            char c = i == block.length() ? ';' : block.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (c == ';' && depth <= 0) {
                String one = block.substring(start, i);
                start = i + 1;
                int colon = one.indexOf(':');
                if (colon <= 0) continue;
                String name = one.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String value = one.substring(colon + 1).replaceAll("(?i)\\s*!\\s*important\\s*$", "").trim();
                if (!name.isEmpty() && !value.isEmpty()) out.add(new Declaration(name, value));
            }
        }
        return out;
    }
}
