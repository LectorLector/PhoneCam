package com.lector.phonecam;

import static org.junit.Assert.*;

import org.junit.Assume;
import org.junit.Test;

public class LinkTest {
    private static final String P = "AAAAAAAAAAAAAAAAAAAAAA", K = "0123456789abcdef";

    @Test public void readsOnlyOurCodes() {
        assertEquals("https://192.168.1.5:47810", Link.parse("https://192.168.1.5:47810/?k=" + K + "&p=" + P).base);
        assertTrue(Link.parse("http://127.0.0.1:47810/?k=" + K).isUsb());
        for (String bad : new String[]{"hello", "https://192.168.1.5:47810/?k=" + K, "https://evil.example:47810/?k=" + K + "&p=" + P,
                "http://192.168.1.5:47810/?k=" + K + "&p=" + P, "https://192.168.1.5:80/?k=" + K + "&p=" + P}) assertNull(bad, Link.parse(bad));
        assertEquals("https://192.168.1.5:47810", Link.parse("phonecam://192.168.1.5:47810/?k=" + K + "&p=" + P).base);
        Link l = Link.parse("https://10.0.0.2:47810/?k=" + K + "&p=" + P);
        assertEquals(l.text(), Link.parse(l.text()).text());
    }

    /** Against the real program: PHONECAM_URL is the address in its QR code. */
    @Test public void talksToTheComputer() throws Exception {
        String url = System.getenv("PHONECAM_URL");
        Assume.assumeNotNull(url);
        Link l = Link.parse(url);
        byte[] caps = "{\"name\":\"test\",\"app\":true}".getBytes("UTF-8");
        Settings s = Settings.parse(l.post("/hello", "javatest1", "X-Update", "0", caps, caps.length));
        assertTrue(s.version > 1);
        try {
            l.post("/frame", "javatest1", "X-Seq", "1", new byte[]{1, 2, 3}, 3);
            fail();
        } catch (Link.Refused e) {
            assertEquals(400, e.code);
        }
        l.post("/bye", "javatest1", null, null, new byte[0], 0);
        Link wrong = Link.parse(url.replaceAll("p=.*", "p=" + P));
        try {
            wrong.post("/poll", "javatest1", null, null, new byte[0], 0);
            fail("must not trust another key");
        } catch (javax.net.ssl.SSLException expected) {
        }
    }
}
