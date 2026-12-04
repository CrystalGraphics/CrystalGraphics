package com.crystalgraphics.storage.web;

import org.junit.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** What is fetched, and which addresses a server refuses (IANA's special-purpose registries). */
public class CgWebPolicyTest {

    /** The first and last address of each range a server must not reach. */
    private static final String[] PRIVATE = {
            "0.0.0.0", "0.255.255.255", "10.0.0.0", "10.255.255.255", "100.64.0.0", "100.127.255.255", "127.0.0.1",
            "127.255.255.255", "169.254.0.0", "169.254.255.255", "172.16.0.0", "172.31.255.255", "192.0.0.0",
            "192.0.0.8", "192.0.0.170", "192.0.0.255", "192.0.2.0", "192.88.99.2", "192.168.0.0", "192.168.255.255",
            "198.18.0.0", "198.19.255.255", "198.51.100.1", "203.0.113.1", "224.0.0.1", "239.255.255.255",
            "240.0.0.1", "255.255.255.255",
            "::", "::1", "::ffff:127.0.0.1", "::ffff:10.1.2.3", "64:ff9b::a00:1", "64:ff9b:1::1", "100::1",
            "100:0:0:1::1", "2001::1", "2001:2::1", "2001:1ff:ffff::1", "2001:db8::1", "2002:7f00:1::1",
            "2002:c0a8:101::", "3fff::1", "3fff:fff:ffff::1", "5f00::1", "fc00::1", "fdff::1", "fe80::1",
            "fec0::1", "ff02::1"};

    private static final String[] PUBLIC = {
            "1.1.1.1", "8.8.8.8", "100.63.255.255", "100.128.0.0", "172.15.255.255", "172.32.0.0", "192.0.0.9",
            "192.0.0.10", "192.0.1.1", "192.167.255.255", "192.169.0.0", "198.17.255.255", "198.20.0.0",
            "223.255.255.255",
            "2606:4700:4700::1111", "2001:200::1", "2001:4860::8888", "::ffff:8.8.8.8", "64:ff9b::808:808",
            "2002:808:808::1", "3fff:1000::1"};

    private static byte[] bytes(String address) throws UnknownHostException {
        byte[] raw = InetAddress.getByName(address).getAddress();
        // Java reads a v4-mapped literal back as the IPv4 address: keep the 16 bytes it was written as
        if (address.startsWith("::ffff:")) {
            byte[] mapped = new byte[16];
            mapped[10] = mapped[11] = -1;
            System.arraycopy(raw, 0, mapped, 12, 4);
            return mapped;
        }
        return raw;
    }

    @Test
    public void privateAndReservedAddressesAreNotPublic() throws UnknownHostException {
        for (String address : PRIVATE) assertFalse(address, CgWebPolicy.isPublic(bytes(address)));
        for (String address : PUBLIC) assertTrue(address, CgWebPolicy.isPublic(bytes(address)));
    }

    @Test
    public void aServerRefusesAPrivateHostAndAClientDoesNot() throws CgWebException {
        for (String url : new String[] {"https://127.0.0.1/", "https://[::1]/", "https://10.1.2.3/", "https://localhost/",
                "https://0x7f.1/", "https://[::ffff:192.168.0.1]/"}) {
            CgWebUrl parsed = CgWebUrl.parse(url);
            assertThrows(url, CgWebException.class, () -> CgWebPolicy.server().resolve(parsed));
            CgWebPolicy.client().resolve(parsed);
        }
        assertEquals("8.8.8.8", CgWebPolicy.server().resolve(CgWebUrl.parse("https://8.8.8.8/"))[0].getHostAddress());
    }

    @Test
    public void httpOnlyWhereAllowed() throws CgWebException {
        CgWebPolicy client = CgWebPolicy.client();
        client.check(CgWebUrl.parse("https://example.com/"));
        client.check(CgWebUrl.parse("http://localhost:8080/"));
        client.check(CgWebUrl.parse("http://127.0.0.1/"));
        CgWebUrl plain = CgWebUrl.parse("http://example.com/");
        assertThrows(CgWebException.class, () -> client.check(plain));
        client.allowHttp(true).check(plain);
        CgWebUrl named = CgWebUrl.parse("https://user:pass@example.com/");
        assertThrows(CgWebException.class, () -> client.check(named));
        CgWebUrl zero = CgWebUrl.parse("https://example.com:0/");
        assertThrows(CgWebException.class, () -> client.check(zero));
    }
}
