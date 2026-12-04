package com.crystalgraphics.storage.web;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * What may be fetched: schemes, credentials and, for a server fetching on a player's behalf, which addresses.
 *
 * <pre>{@code
 * CgWebPolicy policy = CgWebPolicy.client();               // https; http only to this machine
 * policy.check(url);                                       // throws, saying why
 *
 * CgWebPolicy relay = CgWebPolicy.server().allowHttp(true);
 * relay.check(url);
 * relay.resolve(url);                                      // refuses a private, loopback or reserved address
 * }</pre>
 *
 * <ul>
 *   <li>Call both at every redirect hop, {@link #resolve} right before connecting: the JVM keeps the answer it
 *       connects to.</li>
 *   <li>A URL naming a user or password is refused in both modes: no request carries credentials.</li>
 * </ul>
 *
 * @param mode      whose fetch this is
 * @param allowHttp plain {@code http} anywhere; this machine's {@code localhost} and {@code 127.0.0.1} always may
 */
public record CgWebPolicy(Mode mode, boolean allowHttp) {

    public static final int MAX_REDIRECTS = 5;
    public static final int CONNECT_TIMEOUT_MS = 10_000;
    public static final int READ_TIMEOUT_MS = 30_000;
    /** The longest a whole body may take. */
    public static final int BODY_TIMEOUT_MS = 120_000;

    public enum Mode {
        /** The player's own mods and apps: their network is theirs. */
        CLIENT,
        /** A server fetching for players: only public addresses, or a client could aim it inward. */
        SERVER
    }

    public static CgWebPolicy client() {
        return new CgWebPolicy(Mode.CLIENT, false);
    }

    public static CgWebPolicy server() {
        return new CgWebPolicy(Mode.SERVER, false);
    }

    public CgWebPolicy allowHttp(boolean allow) {
        return new CgWebPolicy(mode, allow);
    }

    /** Refuses a URL this policy never fetches, before any lookup. */
    public void check(CgWebUrl url) throws CgWebException {
        if (!url.username().isEmpty() || !url.password().isEmpty()) {
            throw new CgWebException(url.host() + ": a URL with a user name is not fetched");
        }
        if (!url.isSecure() && !allowHttp && !local(url.host())) {
            throw new CgWebException(url + ": plain http is turned off; use https");
        }
        if (url.effectivePort() == 0) throw new CgWebException(url + ": port 0");
    }

    private static boolean local(String host) {
        return host.equals("localhost") || host.equals("127.0.0.1");
    }

    /** The addresses of the URL's host; in {@link Mode#SERVER}, refused unless every one is public. */
    public InetAddress[] resolve(CgWebUrl url) throws CgWebException {
        String host = url.host();
        if (host.startsWith("[")) host = host.substring(1, host.length() - 1);
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            throw new CgWebException(url.host() + ": unknown host", e);
        }
        if (mode == Mode.SERVER) {
            for (InetAddress each : addresses) {
                if (!isPublic(each.getAddress())) {
                    throw new CgWebException(url.host() + ": not a public address, so a server does not fetch it");
                }
            }
        }
        return addresses;
    }

    /**
     * Whether an IPv4 (4 bytes) or IPv6 (16 bytes) address is on the public internet, by IANA's special-purpose
     * registries.
     */
    static boolean isPublic(byte[] a) {
        if (a.length == 4) return publicV4(a[0] & 255, a[1] & 255, a[2] & 255, a[3] & 255);
        int first = (a[0] & 255) << 8 | a[1] & 255;
        int second = (a[2] & 255) << 8 | a[3] & 255;
        boolean zeroTo80 = true;
        for (int i = 0; i < 10; i++) zeroTo80 &= a[i] == 0;
        // IPv4-mapped (::ffff:0:0/96) and NAT64 (64:ff9b::/96) carry an IPv4 address
        if (zeroTo80 && a[10] == -1 && a[11] == -1) return publicV4(a, 12);
        if (first == 0x64 && second == 0xFF9B) {
            for (int i = 4; i < 12; i++) {
                if (a[i] != 0) return false;
            }
            return publicV4(a, 12);
        }
        // Only global unicast, 2000::/3, is public: this leaves out loopback, unique-local, link-local and multicast
        if ((first & 0xE000) != 0x2000) return false;
        if (first == 0x2001 && second < 0x200) return false;     // IETF protocol assignments, Teredo among them
        if (first == 0x2001 && second == 0xDB8) return false;    // documentation
        if (first == 0x2002) return publicV4(a, 2);              // 6to4 carries an IPv4 address
        return first != 0x3FFF || second >= 0x1000;              // documentation, 3fff::/20
    }

    private static boolean publicV4(byte[] a, int at) {
        return publicV4(a[at] & 255, a[at + 1] & 255, a[at + 2] & 255, a[at + 3] & 255);
    }

    private static boolean publicV4(int a, int b, int c, int d) {
        if (a == 0 || a == 10 || a == 127 || a >= 224) return false;        // this network, private, loopback, multicast, reserved
        if (a == 100 && b >= 64 && b < 128) return false;                    // carrier-grade NAT
        if (a == 169 && b == 254) return false;                              // link-local
        if (a == 172 && b >= 16 && b < 32) return false;                     // private
        if (a == 192 && b == 168) return false;                              // private
        if (a == 192 && b == 0 && c == 0) return d == 9 || d == 10;          // IETF protocol assignments
        if (a == 192 && b == 0 && c == 2) return false;                      // documentation
        if (a == 192 && b == 88 && c == 99) return false;                    // 6to4 relays, deprecated
        if (a == 198 && (b == 18 || b == 19)) return false;                  // benchmarking
        if (a == 198 && b == 51 && c == 100) return false;                   // documentation
        return !(a == 203 && b == 0 && c == 113);                            // documentation
    }
}
