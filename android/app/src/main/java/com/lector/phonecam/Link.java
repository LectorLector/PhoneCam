package com.lector.phonecam;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Base64;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** The computer we send to. Comes from its QR code, or from the USB cable. */
final class Link {
    static final int PORT = 47810;

    final String base, key, pin;
    private final SSLSocketFactory tls;

    /** The computer answered, but said no. */
    static final class Refused extends IOException {
        final int code;
        Refused(int code) { super("HTTP " + code); this.code = code; }
    }

    private Link(String base, String key, String pin) {
        this.base = base;
        this.key = key;
        this.pin = pin;
        this.tls = pin == null ? null : pinned(pin);
    }

    static Link usb(String key) {
        return key != null && key.matches("[0-9a-f]{16,64}") ? new Link("http://127.0.0.1:" + PORT, key, null) : null;
    }

    /** Reads the address in the QR code. Returns null if it is some other QR code. */
    static Link parse(String text) {
        try {
            URI u = new URI(text.trim().replaceFirst("^phonecam://", "https://")); // the web page hands over with our own scheme
            String k = null, p = null;
            for (String part : String.valueOf(u.getRawQuery()).split("&")) {
                if (part.startsWith("k=")) k = part.substring(2);
                if (part.startsWith("p=")) p = part.substring(2);
            }
            if (k == null || !k.matches("[0-9a-f]{16,64}")) return null;
            if ("http".equals(u.getScheme()) && "127.0.0.1".equals(u.getHost())) return usb(k);
            if (!"https".equals(u.getScheme()) || u.getPort() != PORT || p == null || !p.matches("[A-Za-z0-9_-]{22}")) return null;
            if (!String.valueOf(u.getHost()).matches("[0-9.]{7,15}")) return null;
            return new Link("https://" + u.getHost() + ":" + PORT, k, p);
        } catch (Exception e) {
            return null;
        }
    }

    String text() { return base + "/?k=" + key + (pin == null ? "" : "&p=" + pin); }
    boolean isUsb() { return pin == null; }

    String post(String path, String session, String header, String value, byte[] body, int length) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        if (c instanceof HttpsURLConnection) {
            ((HttpsURLConnection) c).setSSLSocketFactory(tls);
            // The pin already proves it is this computer; its certificate names whatever address it has today.
            ((HttpsURLConnection) c).setHostnameVerifier((host, s) -> true);
        }
        c.setConnectTimeout(4000);
        c.setReadTimeout(5000);
        c.setUseCaches(false);
        c.setDoOutput(true);
        c.setRequestMethod("POST");
        c.setRequestProperty("X-Key", key);
        c.setRequestProperty("X-Session", session);
        if (header != null) c.setRequestProperty(header, value);
        c.setFixedLengthStreamingMode(length);
        try (OutputStream o = c.getOutputStream()) {
            o.write(body, 0, length);
        }
        int code = c.getResponseCode();
        try (InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream()) {
            String s = in == null ? "" : read(in); // reading to the end lets the connection be used again
            if (code != 200) throw new Refused(code);
            return s;
        }
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[2048];
        for (int n; (n = in.read(buf)) > 0 && b.size() < 65536; ) b.write(buf, 0, n);
        return b.toString("UTF-8");
    }

    static String pinOf(X509Certificate cert) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(cert.getPublicKey().getEncoded());
        d = java.util.Arrays.copyOf(d, 16);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(d);
    }

    /** Trusts exactly one key: the one shown in the QR code. */
    private static SSLSocketFactory pinned(String pin) {
        try {
            SSLContext c = SSLContext.getInstance("TLS");
            c.init(null, new TrustManager[]{new X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException {
                    throw new CertificateException();
                }
                @Override public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
                    try {
                        if (chain.length > 0 && pinOf(chain[0]).equals(pin)) return;
                    } catch (Exception e) {
                        throw new CertificateException(e);
                    }
                    throw new CertificateException("not the paired computer");
                }
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }}, new SecureRandom());
            return c.getSocketFactory();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
