package com.crystalgraphics.storage.web;

import javax.annotation.Nullable;
import java.net.IDN;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * An {@code http} or {@code https} URL, parsed and resolved as the WHATWG URL Standard says, which is how a browser
 * reads it.
 *
 * <pre>{@code
 * CgWebUrl url = CgWebUrl.parse("HTTPS://Example.COM:443/a/./b/../c.png?x=1#top");
 * url.toString();                  // "https://example.com/a/c.png?x=1" : what is fetched, and the cache's key
 * url.href();                      // the same with "#top"
 * url.host();                      // "example.com"
 * url.effectivePort();             // 443
 *
 * url.resolve("d.png");            // https://example.com/a/d.png : a link inside a web style sheet
 * url.resolve("//cdn.example.org/e.png");
 * }</pre>
 *
 * <ul>
 *   <li>Any other scheme is refused: {@code data:} is {@link CgDataUrl}'s, resource ids and files are {@code CgIO}'s.</li>
 *   <li>A host with non-ASCII letters is punycoded by Java's IDNA 2003 mapping, except ß, ς and the joiners, kept
 *       as browsers keep them ({@code faß.de} is not {@code fass.de}).</li>
 * </ul>
 *
 * <p>Ported from jsdom's {@code whatwg-url} ({@code url-state-machine.js}), MIT, which follows the standard step for
 * step; only its states a special scheme reaches are here.</p>
 */
public final class CgWebUrl {

    private final String scheme;
    private final String username;
    private final String password;
    private final String host;
    private final int port;
    private final List<String> path;
    @Nullable
    private final String query;
    @Nullable
    private final String fragment;
    private final String href;
    private final String key;

    private CgWebUrl(Parts p) {
        scheme = p.scheme;
        username = p.username.toString();
        password = p.password.toString();
        host = p.host;
        port = p.port;
        path = p.path;
        query = p.query;
        fragment = p.fragment == null ? null : p.fragment.toString();
        key = serialize(false);
        href = fragment == null ? key : key + '#' + fragment;
    }

    /** Reads an absolute URL. */
    /**
     * Whether {@code path} names something on the web: an {@code http:} or {@code https:} URL, parseable or not, a
     * server's ({@link CgWeb#ofServer}) among them.
     *
     * <pre>{@code
     * if (CgWebUrl.is(path)) fetchIt(path);      // else a resource id, a file or a data: URL
     * }</pre>
     */
    public static boolean is(String path) {
        int at = CgWeb.isOfServer(path) ? CgWeb.SERVER.length() : 0;
        return path.regionMatches(true, at, "http:", 0, 5) || path.regionMatches(true, at, "https:", 0, 6);
    }

    public static CgWebUrl parse(String url) throws CgWebException {
        return new Parser(url, null).run();
    }

    /** Reads {@code reference} as a link found in the document at this URL. */
    public CgWebUrl resolve(String reference) throws CgWebException {
        return new Parser(reference, this).run();
    }

    /** {@code "https"} or {@code "http"}. */
    public String scheme() {
        return scheme;
    }

    public boolean isSecure() {
        return scheme.equals("https");
    }

    /** The user name written in the URL, or empty. */
    public String username() {
        return username;
    }

    public String password() {
        return password;
    }

    /** The host as serialised: a lower-case domain, a dotted IPv4 address, or an IPv6 address in brackets. */
    public String host() {
        return host;
    }

    /** The port written, or -1 for the scheme's own. */
    public int port() {
        return port;
    }

    public int effectivePort() {
        return port >= 0 ? port : defaultPort(scheme);
    }

    /** The path, starting with {@code /}. */
    public String path() {
        StringBuilder out = new StringBuilder();
        for (String segment : path) out.append('/').append(segment);
        return out.toString();
    }

    /** What follows {@code ?}, or null without one. */
    @Nullable
    public String query() {
        return query;
    }

    @Nullable
    public String fragment() {
        return fragment;
    }

    /** The whole URL, fragment included. */
    public String href() {
        return href;
    }

    /** The URL without its fragment: what is requested. */
    @Override
    public String toString() {
        return key;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof CgWebUrl other && other.href.equals(href);
    }

    @Override
    public int hashCode() {
        return href.hashCode();
    }

    private String serialize(boolean withFragment) {
        StringBuilder out = new StringBuilder(scheme).append("://");
        if (!username.isEmpty() || !password.isEmpty()) {
            out.append(username);
            if (!password.isEmpty()) out.append(':').append(password);
            out.append('@');
        }
        out.append(host);
        if (port >= 0) out.append(':').append(port);
        out.append(path());
        if (query != null) out.append('?').append(query);
        if (withFragment && fragment != null) out.append('#').append(fragment);
        return out.toString();
    }

    private static int defaultPort(String scheme) {
        return scheme.equals("https") ? 443 : 80;
    }

    /** The URL being built. */
    private static final class Parts {
        String scheme = "";
        final StringBuilder username = new StringBuilder();
        final StringBuilder password = new StringBuilder();
        String host = "";
        int port = -1;
        List<String> path = new ArrayList<>();
        @Nullable String query;
        @Nullable StringBuilder fragment;
    }

    private enum State {
        SCHEME_START, SCHEME, NO_SCHEME, SPECIAL_RELATIVE_OR_AUTHORITY, RELATIVE, RELATIVE_SLASH,
        SPECIAL_AUTHORITY_SLASHES, SPECIAL_AUTHORITY_IGNORE_SLASHES, AUTHORITY, HOST, PORT, PATH_START, PATH, QUERY,
        FRAGMENT
    }

    /** The standard's state machine over the input's code points; {@code EOF} is -1. */
    private static final class Parser {
        private final String given;
        @Nullable
        private final CgWebUrl base;
        private final int[] input;
        private final Parts url = new Parts();
        private final StringBuilder buffer = new StringBuilder();
        private State state = State.SCHEME_START;
        private int pointer;
        private boolean atSignSeen, insideBrackets, passwordTokenSeen;

        Parser(String given, @Nullable CgWebUrl base) {
            this.given = given;
            this.base = base;
            int from = 0, to = given.length();
            while (from < to && given.charAt(from) <= ' ') from++;
            while (to > from && given.charAt(to - 1) <= ' ') to--;
            StringBuilder kept = new StringBuilder(to - from);
            for (int i = from; i < to; i++) {
                char c = given.charAt(i);
                if (c != '\t' && c != '\n' && c != '\r') kept.append(c);
            }
            input = kept.codePoints().toArray();
        }

        private CgWebException refused(String why) {
            return new CgWebException(CgDataUrl.describe(given) + ": " + why);
        }

        private int at(int i) {
            return i >= 0 && i < input.length ? input[i] : -1;
        }

        CgWebUrl run() throws CgWebException {
            for (; pointer <= input.length; pointer++) step(at(pointer));
            return new CgWebUrl(url);
        }

        private void step(int c) throws CgWebException {
            switch (state) {
                case SCHEME_START -> {
                    if (isAlpha(c)) {
                        buffer.append((char) Character.toLowerCase(c));
                        state = State.SCHEME;
                    } else {
                        state = State.NO_SCHEME;
                        pointer--;
                    }
                }
                case SCHEME -> {
                    if (isAlpha(c) || isDigit(c) || c == '+' || c == '-' || c == '.') {
                        buffer.append((char) Character.toLowerCase(c));
                    } else if (c == ':') {
                        url.scheme = buffer.toString();
                        if (!url.scheme.equals("https") && !url.scheme.equals("http")) {
                            throw refused("only https and http are fetched");
                        }
                        buffer.setLength(0);
                        state = base != null && base.scheme.equals(url.scheme) ? State.SPECIAL_RELATIVE_OR_AUTHORITY
                                : State.SPECIAL_AUTHORITY_SLASHES;
                    } else {
                        buffer.setLength(0);
                        state = State.NO_SCHEME;
                        pointer = -1;
                    }
                }
                case NO_SCHEME -> {
                    if (base == null) throw refused("not an absolute URL");
                    state = State.RELATIVE;
                    pointer--;
                }
                case SPECIAL_RELATIVE_OR_AUTHORITY -> {
                    if (c == '/' && at(pointer + 1) == '/') {
                        state = State.SPECIAL_AUTHORITY_IGNORE_SLASHES;
                        pointer++;
                    } else {
                        state = State.RELATIVE;
                        pointer--;
                    }
                }
                case RELATIVE -> {
                    url.scheme = base.scheme;
                    if (c == '/' || c == '\\') {
                        state = State.RELATIVE_SLASH;
                    } else {
                        baseAuthority();
                        url.path = new ArrayList<>(base.path);
                        url.query = base.query;
                        if (c == '?') {
                            url.query = "";
                            state = State.QUERY;
                        } else if (c == '#') {
                            url.fragment = new StringBuilder();
                            state = State.FRAGMENT;
                        } else if (c != -1) {
                            url.query = null;
                            shortenPath();
                            state = State.PATH;
                            pointer--;
                        }
                    }
                }
                case RELATIVE_SLASH -> {
                    if (c == '/' || c == '\\') {
                        state = State.SPECIAL_AUTHORITY_IGNORE_SLASHES;
                    } else {
                        baseAuthority();
                        state = State.PATH;
                        pointer--;
                    }
                }
                case SPECIAL_AUTHORITY_SLASHES -> {
                    state = State.SPECIAL_AUTHORITY_IGNORE_SLASHES;
                    if (c == '/' && at(pointer + 1) == '/') pointer++;
                    else pointer--;
                }
                case SPECIAL_AUTHORITY_IGNORE_SLASHES -> {
                    if (c != '/' && c != '\\') {
                        state = State.AUTHORITY;
                        pointer--;
                    }
                }
                case AUTHORITY -> authority(c);
                case HOST -> host(c);
                case PORT -> port(c);
                case PATH_START -> {
                    state = State.PATH;
                    if (c != '/' && c != '\\') pointer--;
                }
                case PATH -> path(c);
                case QUERY -> {
                    if (c == '#' || c == -1) {
                        StringBuilder out = new StringBuilder(url.query);
                        buffer.codePoints().forEach(each -> encode(out, each, Set.SPECIAL_QUERY));
                        url.query = out.toString();
                        buffer.setLength(0);
                        if (c == '#') {
                            url.fragment = new StringBuilder();
                            state = State.FRAGMENT;
                        }
                    } else {
                        buffer.appendCodePoint(c);
                    }
                }
                case FRAGMENT -> {
                    if (c != -1) encode(url.fragment, c, Set.FRAGMENT);
                }
            }
        }

        private void baseAuthority() {
            url.username.setLength(0);
            url.username.append(base.username);
            url.password.setLength(0);
            url.password.append(base.password);
            url.host = base.host;
            url.port = base.port;
        }

        private void authority(int c) throws CgWebException {
            if (c == '@') {
                if (atSignSeen) buffer.insert(0, "%40");
                atSignSeen = true;
                buffer.codePoints().forEach(each -> {
                    if (each == ':' && !passwordTokenSeen) passwordTokenSeen = true;
                    else encode(passwordTokenSeen ? url.password : url.username, each, Set.USERINFO);
                });
                buffer.setLength(0);
            } else if (c == -1 || c == '/' || c == '?' || c == '#' || c == '\\') {
                if (atSignSeen && buffer.length() == 0) throw refused("no host");
                pointer -= buffer.codePointCount(0, buffer.length()) + 1;
                buffer.setLength(0);
                state = State.HOST;
            } else {
                buffer.appendCodePoint(c);
            }
        }

        private void host(int c) throws CgWebException {
            if (c == ':' && !insideBrackets) {
                if (buffer.length() == 0) throw refused("no host");
                url.host = parseHost(buffer.toString());
                buffer.setLength(0);
                state = State.PORT;
            } else if (c == -1 || c == '/' || c == '?' || c == '#' || c == '\\') {
                pointer--;
                if (buffer.length() == 0) throw refused("no host");
                url.host = parseHost(buffer.toString());
                buffer.setLength(0);
                state = State.PATH_START;
            } else {
                if (c == '[') insideBrackets = true;
                else if (c == ']') insideBrackets = false;
                buffer.appendCodePoint(c);
            }
        }

        private void port(int c) throws CgWebException {
            if (isDigit(c)) {
                buffer.appendCodePoint(c);
            } else if (c == -1 || c == '/' || c == '?' || c == '#' || c == '\\') {
                if (buffer.length() > 0) {
                    int value = 0;
                    for (int i = 0; i < buffer.length(); i++) {
                        value = value * 10 + buffer.charAt(i) - '0';
                        if (value > 65535) throw refused("a port over 65535");
                    }
                    url.port = value == defaultPort(url.scheme) ? -1 : value;
                    buffer.setLength(0);
                }
                state = State.PATH_START;
                pointer--;
            } else {
                throw refused("a bad port");
            }
        }

        private void path(int c) {
            boolean slash = c == '/' || c == '\\';
            if (c == -1 || slash || c == '?' || c == '#') {
                String segment = buffer.toString();
                String folded = segment.toLowerCase(Locale.ROOT);
                boolean dot = folded.equals(".") || folded.equals("%2e");
                boolean dots = folded.equals("..") || folded.equals("%2e.") || folded.equals(".%2e")
                        || folded.equals("%2e%2e");
                if (dots) {
                    shortenPath();
                    if (!slash) url.path.add("");
                } else if (dot && !slash) {
                    url.path.add("");
                } else if (!dot) {
                    url.path.add(segment);
                }
                buffer.setLength(0);
                if (c == '?') {
                    url.query = "";
                    state = State.QUERY;
                }
                if (c == '#') {
                    url.fragment = new StringBuilder();
                    state = State.FRAGMENT;
                }
            } else {
                encode(buffer, c, Set.PATH);
            }
        }

        private void shortenPath() {
            if (!url.path.isEmpty()) url.path.remove(url.path.size() - 1);
        }

        // ---- hosts ----

        private String parseHost(String host) throws CgWebException {
            if (host.startsWith("[")) {
                if (!host.endsWith("]")) throw refused("an unclosed IPv6 address");
                return "[" + serializeIpv6(parseIpv6(host.substring(1, host.length() - 1))) + "]";
            }
            String domain = new String(percentDecode(host), StandardCharsets.UTF_8);
            String ascii = toAscii(domain);
            for (int i = 0; i < ascii.length(); i++) {
                char c = ascii.charAt(i);
                if (c <= ' ' || c == 0x7F || "#%/:<>?@[\\]^|".indexOf(c) >= 0) throw refused("a bad host");
            }
            if (ascii.isEmpty()) throw refused("no host");
            if (endsInANumber(ascii)) return serializeIpv4(parseIpv4(ascii));
            return ascii;
        }

        private String toAscii(String domain) throws CgWebException {
            boolean plain = true;
            for (int i = 0; i < domain.length(); i++) {
                char c = domain.charAt(i);
                if (c == 0xFFFD) throw refused("a bad host");
                if (c >= 0x80) plain = false;
            }
            if (plain) return domain.toLowerCase(Locale.ROOT);
            StringBuilder out = new StringBuilder();
            // The four dots IDNA reads as one
            String[] labels = domain.split("[." + DOTS + "]", -1);
            for (int i = 0; i < labels.length; i++) {
                if (i > 0) out.append('.');
                String label = labels[i];
                if (label.isEmpty()) continue;
                try {
                    out.append(deviates(label)
                            ? "xn--" + punycode(Normalizer.normalize(label.toLowerCase(Locale.ROOT), Normalizer.Form.NFC))
                            : IDN.toASCII(label, IDN.ALLOW_UNASSIGNED).toLowerCase(Locale.ROOT));
                } catch (IllegalArgumentException e) {
                    throw refused("a bad host name");
                }
            }
            return out.toString();
        }

        private static final String DOTS = new String(new char[] {0x3002, 0xFF0E, 0xFF61});

        /** Whether IDNA 2003 would change {@code label} to another name: ß, ς, ZWNJ or ZWJ (UTS #46's deviations). */
        private static boolean deviates(String label) {
            return label.chars().anyMatch(c -> c == 0xDF || c == 0x3C2 || c == 0x200C || c == 0x200D);
        }

        /** RFC 3492 section 6.3's encoding procedure. */
        private String punycode(String label) throws CgWebException {
            int[] input = label.codePoints().toArray();
            if (input.length > 63) throw refused("a host label over 63 characters");
            StringBuilder out = new StringBuilder();
            for (int c : input) {
                if (c < 0x80) out.append((char) c);
            }
            int basic = out.length(), handled = basic;
            if (basic > 0) out.append('-');
            int n = 128, delta = 0, bias = 72;
            while (handled < input.length) {
                int next = Integer.MAX_VALUE;
                for (int c : input) {
                    if (c >= n && c < next) next = c;
                }
                delta += (next - n) * (handled + 1);
                n = next;
                for (int c : input) {
                    if (c < n) delta++;
                    if (c != n) continue;
                    int q = delta;
                    for (int k = 36; ; k += 36) {
                        int t = k <= bias ? 1 : Math.min(k - bias, 26);
                        if (q < t) break;
                        out.append(digit(t + (q - t) % (36 - t)));
                        q = (q - t) / (36 - t);
                    }
                    out.append(digit(q));
                    delta = handled == basic ? delta / 700 : delta / 2;
                    delta += delta / (handled + 1);
                    int k = 0;
                    for (; delta > (35 * 26) / 2; k += 36) delta /= 35;
                    bias = k + 36 * delta / (delta + 38);
                    delta = 0;
                    handled++;
                }
                delta++;
                n++;
            }
            return out.toString();
        }

        private static char digit(int value) {
            return (char) (value < 26 ? 'a' + value : '0' + value - 26);
        }

        private static boolean endsInANumber(String host) {
            String[] parts = host.split("\\.", -1);
            int last = parts.length - 1;
            if (parts[last].isEmpty()) {
                if (last == 0) return false;
                last--;
            }
            String part = parts[last];
            if (!part.isEmpty() && part.chars().allMatch(ch -> ch >= '0' && ch <= '9')) return true;
            return ipv4Number(part) >= 0;
        }

        /** An IPv4 part, decimal, octal or hex, or -1; a part past 2^32 answers 2^32. */
        private static long ipv4Number(String part) {
            if (part.isEmpty()) return -1;
            int radix = 10, from = 0;
            if (part.length() >= 2 && (part.startsWith("0x") || part.startsWith("0X"))) {
                radix = 16;
                from = 2;
            } else if (part.length() >= 2 && part.charAt(0) == '0') {
                radix = 8;
                from = 1;
            }
            long value = 0;
            for (int i = from; i < part.length(); i++) {
                int digit = part.charAt(i) < 0x80 ? Character.digit(part.charAt(i), radix) : -1;
                if (digit < 0) return -1;
                value = Math.min(value * radix + digit, 1L << 32);
            }
            return value;
        }

        private long parseIpv4(String input) throws CgWebException {
            String[] parts = input.split("\\.", -1);
            int count = parts.length;
            if (parts[count - 1].isEmpty() && count > 1) count--;
            if (count > 4) throw refused("a bad IPv4 address");
            long[] numbers = new long[count];
            for (int i = 0; i < count; i++) {
                numbers[i] = ipv4Number(parts[i]);
                if (numbers[i] < 0) throw refused("a bad IPv4 address");
            }
            for (int i = 0; i < count - 1; i++) {
                if (numbers[i] > 255) throw refused("a bad IPv4 address");
            }
            if (numbers[count - 1] >= 1L << (8 * (5 - count))) throw refused("a bad IPv4 address");
            long address = numbers[count - 1];
            for (int i = 0; i < count - 1; i++) address += numbers[i] << (8 * (3 - i));
            return address;
        }

        private static String serializeIpv4(long address) {
            return (address >> 24 & 255) + "." + (address >> 16 & 255) + "." + (address >> 8 & 255) + "."
                    + (address & 255);
        }

        private int[] parseIpv6(String text) throws CgWebException {
            int[] in = text.codePoints().toArray();
            int[] address = new int[8];
            int piece = 0, compress = -1, i = 0;
            CgWebException bad = refused("a bad IPv6 address");
            if (in.length > 0 && in[0] == ':') {
                if (in.length < 2 || in[1] != ':') throw bad;
                i = 2;
                compress = ++piece;
            }
            while (i < in.length) {
                if (piece == 8) throw bad;
                if (in[i] == ':') {
                    if (compress >= 0) throw bad;
                    i++;
                    compress = ++piece;
                    continue;
                }
                int value = 0, length = 0;
                while (length < 4 && i < in.length && isHex(in[i])) {
                    value = value * 16 + Character.digit(in[i], 16);
                    i++;
                    length++;
                }
                if (i < in.length && in[i] == '.') {
                    if (length == 0 || piece > 6) throw bad;
                    i -= length;
                    int seen = 0;
                    while (i < in.length) {
                        int part = -1;
                        if (seen > 0) {
                            if (in[i] != '.' || seen >= 4) throw bad;
                            i++;
                        }
                        if (i >= in.length || !isDigit(in[i])) throw bad;
                        while (i < in.length && isDigit(in[i])) {
                            int number = in[i] - '0';
                            if (part < 0) part = number;
                            else if (part == 0) throw bad;
                            else part = part * 10 + number;
                            if (part > 255) throw bad;
                            i++;
                        }
                        address[piece] = address[piece] * 256 + part;
                        seen++;
                        if (seen == 2 || seen == 4) piece++;
                    }
                    if (seen != 4) throw bad;
                    break;
                } else if (i < in.length && in[i] == ':') {
                    i++;
                    if (i >= in.length) throw bad;
                } else if (i < in.length) {
                    throw bad;
                }
                address[piece++] = value;
            }
            if (compress >= 0) {
                int swaps = piece - compress;
                piece = 7;
                while (piece != 0 && swaps > 0) {
                    int kept = address[compress + swaps - 1];
                    address[compress + swaps - 1] = address[piece];
                    address[piece] = kept;
                    piece--;
                    swaps--;
                }
            } else if (piece != 8) {
                throw bad;
            }
            return address;
        }

        private static String serializeIpv6(int[] address) {
            // The first longest run of two or more zero pieces becomes ::
            int compress = -1, longest = 1;
            for (int i = 0; i < 8; i++) {
                int j = i;
                while (j < 8 && address[j] == 0) j++;
                if (j - i > longest) {
                    longest = j - i;
                    compress = i;
                }
            }
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                if (i == compress) {
                    out.append(i == 0 ? "::" : ":");
                    i += longest - 1;
                    continue;
                }
                out.append(Integer.toHexString(address[i]));
                if (i != 7) out.append(':');
            }
            return out.toString();
        }

        private static byte[] percentDecode(String text) {
            byte[] in = text.getBytes(StandardCharsets.UTF_8);
            byte[] out = new byte[in.length];
            int length = 0;
            for (int i = 0; i < in.length; i++) {
                if (in[i] == '%' && i + 2 < in.length && isHex(in[i + 1]) && isHex(in[i + 2])) {
                    out[length++] = (byte) (Character.digit(in[i + 1], 16) << 4 | Character.digit(in[i + 2], 16));
                    i += 2;
                } else {
                    out[length++] = in[i];
                }
            }
            byte[] exact = new byte[length];
            System.arraycopy(out, 0, exact, 0, length);
            return exact;
        }

        // ---- percent-encoding ----

        /** The standard's percent-encode sets, each past the C0 controls and everything over {@code ~}. */
        private enum Set {
            FRAGMENT(" \"<>`"),
            SPECIAL_QUERY(" \"#<>'"),
            PATH(" \"#<>?^`{}"),
            USERINFO(" \"#<>?^`{}/:;=@[\\]|");

            private final String also;

            Set(String also) {
                this.also = also;
            }
        }

        private static void encode(StringBuilder out, int c, Set set) {
            if (c > 0x1F && c <= 0x7E && set.also.indexOf(c) < 0) {
                out.append((char) c);
                return;
            }
            // A lone surrogate is the replacement character's bytes, as the standard's strings hold none
            if (c >= 0xD800 && c <= 0xDFFF) c = 0xFFFD;
            for (byte b : new String(Character.toChars(c)).getBytes(StandardCharsets.UTF_8)) {
                out.append('%').append("0123456789ABCDEF".charAt(b >> 4 & 15))
                        .append("0123456789ABCDEF".charAt(b & 15));
            }
        }

        private static boolean isAlpha(int c) {
            return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
        }

        private static boolean isDigit(int c) {
            return c >= '0' && c <= '9';
        }

        private static boolean isHex(int c) {
            return isDigit(c) || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F';
        }
    }
}
