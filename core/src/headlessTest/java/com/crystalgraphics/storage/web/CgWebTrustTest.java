package com.crystalgraphics.storage.web;

import org.junit.Test;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.IOException;
import java.net.URL;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** The shipped root certificates and the sockets that use them. Touches no network. */
public class CgWebTrustTest {

    @Test
    public void theBundleHoldsMozillasRoots() throws IOException, CertificateException {
        List<X509Certificate> roots = CgWebTrust.shippedRoots();
        assertTrue(roots.size() + " roots", roots.size() > 100);
        assertTrue("ISRG Root X1, Let's Encrypt's",
                roots.stream().anyMatch(c -> c.getSubjectX500Principal().getName().contains("CN=ISRG Root X1")));
    }

    @Test
    public void socketsSpeakOnlyModernTls() throws IOException {
        SSLSocketFactory factory = CgWebTrust.socketFactory();
        try (SSLSocket socket = (SSLSocket) factory.createSocket()) {
            for (String protocol : socket.getEnabledProtocols()) {
                assertTrue(protocol, protocol.equals("TLSv1.2") || protocol.equals("TLSv1.3"));
            }
            assertTrue(Arrays.asList(socket.getEnabledProtocols()).contains("TLSv1.2"));
        }
        HttpsURLConnection connection = (HttpsURLConnection) new URL("https://example.invalid/").openConnection();
        CgWebTrust.apply(connection);
        assertEquals(factory, connection.getSSLSocketFactory());
    }
}
