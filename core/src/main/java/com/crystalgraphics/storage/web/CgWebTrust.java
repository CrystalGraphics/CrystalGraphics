package com.crystalgraphics.storage.web;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/**
 * The roots our HTTPS connections trust: the JVM's own, plus Mozilla's list shipped with the engine, so a site works
 * on an old Java whose list predates its certificate authority (Minecraft before 1.17 often runs Java 8u51).
 *
 * <pre>{@code
 * HttpURLConnection connection = (HttpURLConnection) url.openConnection();
 * CgWebTrust.apply(connection);                // an https connection; anything else is left alone
 * }</pre>
 *
 * <p>Only connections it is applied to are changed: the JVM's default, which other mods use, is not.</p>
 */
public final class CgWebTrust {

    /** Mozilla's list as curl.se/ca publishes it, MPL-2.0. */
    static final String BUNDLE = "/assets/crystalgraphics/web/cacert.pem";

    private static final Logger LOG = LogManager.getLogger("CrystalGraphics");

    private static volatile SSLSocketFactory factory;

    private CgWebTrust() {
    }

    public static void apply(Object connection) {
        if (connection instanceof HttpsURLConnection https) https.setSSLSocketFactory(socketFactory());
    }

    /** TLS 1.2 and 1.3 over both sets of roots; built once, on the first call. */
    public static SSLSocketFactory socketFactory() {
        SSLSocketFactory made = factory;
        if (made != null) return made;
        synchronized (CgWebTrust.class) {
            if (factory == null) factory = build();
            return factory;
        }
    }

    private static SSLSocketFactory build() {
        try {
            KeyStore roots = KeyStore.getInstance(KeyStore.getDefaultType());
            roots.load(null, null);
            int added = 0;
            for (X509Certificate each : jvmRoots()) roots.setCertificateEntry("jvm" + added++, each);
            for (X509Certificate each : shippedRoots()) roots.setCertificateEntry("shipped" + added++, each);
            TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trust.init(roots);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, trust.getTrustManagers(), null);
            return new Modern(context.getSocketFactory());
        } catch (GeneralSecurityException | IOException e) {
            // The JVM's own, rather than no web at all
            LOG.warn("Web certificates not loaded, trusting this Java's alone", e);
            return (SSLSocketFactory) SSLSocketFactory.getDefault();
        }
    }

    private static List<X509Certificate> jvmRoots() throws GeneralSecurityException {
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init((KeyStore) null);
        List<X509Certificate> out = new ArrayList<>();
        for (TrustManager each : trust.getTrustManagers()) {
            if (each instanceof X509TrustManager x509) out.addAll(Arrays.asList(x509.getAcceptedIssuers()));
        }
        return out;
    }

    /** Every certificate in the shipped bundle this Java can read. */
    static List<X509Certificate> shippedRoots() throws IOException, CertificateException {
        InputStream in = CgWebTrust.class.getResourceAsStream(BUNDLE);
        if (in == null) throw new IOException(BUNDLE + " is not in the jar");
        CertificateFactory x509 = CertificateFactory.getInstance("X.509");
        List<X509Certificate> out = new ArrayList<>();
        try (BufferedReader lines = new BufferedReader(new InputStreamReader(in, StandardCharsets.US_ASCII))) {
            StringBuilder body = null;
            for (String line; (line = lines.readLine()) != null; ) {
                if (line.startsWith("-----BEGIN CERTIFICATE")) {
                    body = new StringBuilder();
                } else if (line.startsWith("-----END CERTIFICATE") && body != null) {
                    byte[] der = Base64.getDecoder().decode(body.toString());
                    try {
                        out.add((X509Certificate) x509.generateCertificate(new ByteArrayInputStream(der)));
                    } catch (CertificateException unreadable) {
                        // A key type this Java does not know
                    }
                    body = null;
                } else if (body != null) {
                    body.append(line.trim());
                }
            }
        }
        return out;
    }

    /** Sockets that speak only TLS 1.2 and 1.3, those this Java has. */
    private static final class Modern extends SSLSocketFactory {
        private final SSLSocketFactory under;

        Modern(SSLSocketFactory under) {
            this.under = under;
        }

        private Socket modern(Socket socket) {
            if (socket instanceof SSLSocket ssl) {
                List<String> supported = Arrays.asList(ssl.getSupportedProtocols());
                List<String> wanted = new ArrayList<>();
                for (String each : new String[] {"TLSv1.3", "TLSv1.2"}) {
                    if (supported.contains(each)) wanted.add(each);
                }
                if (!wanted.isEmpty()) ssl.setEnabledProtocols(wanted.toArray(new String[0]));
            }
            return socket;
        }

        @Override public String[] getDefaultCipherSuites() { return under.getDefaultCipherSuites(); }
        @Override public String[] getSupportedCipherSuites() { return under.getSupportedCipherSuites(); }
        @Override public Socket createSocket() throws IOException { return modern(under.createSocket()); }
        @Override public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            return modern(under.createSocket(s, host, port, autoClose));
        }
        @Override public Socket createSocket(String host, int port) throws IOException {
            return modern(under.createSocket(host, port));
        }
        @Override public Socket createSocket(String host, int port, InetAddress local, int localPort) throws IOException {
            return modern(under.createSocket(host, port, local, localPort));
        }
        @Override public Socket createSocket(InetAddress host, int port) throws IOException {
            return modern(under.createSocket(host, port));
        }
        @Override public Socket createSocket(InetAddress address, int port, InetAddress local, int localPort)
                throws IOException {
            return modern(under.createSocket(address, port, local, localPort));
        }
    }
}
