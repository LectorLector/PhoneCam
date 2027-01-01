package com.lector.phonecam;

import static org.junit.Assert.*;

import org.junit.Test;

public class FrameTest {
    /** 64x36 test picture: brightness grows with x, V with y, U with x. Strides wider than the picture, like real phones. */
    private static Frame sample() {
        Frame f = new Frame();
        f.width = 64; f.height = 36; f.yStride = 80; f.uvStride = 80; f.uvPixel = 2;
        f.y = new byte[80 * 36]; f.u = new byte[80 * 18]; f.v = new byte[80 * 18];
        for (int r = 0; r < 36; r++) for (int c = 0; c < 64; c++) f.y[r * 80 + c] = (byte) (c + 64 * (r / 18));
        for (int r = 0; r < 18; r++) for (int c = 0; c < 32; c++) { f.u[r * 80 + c * 2] = (byte) c; f.v[r * 80 + c * 2] = (byte) r; }
        return f;
    }
    private static byte[] render(int turn, boolean mirror, boolean fill) {
        byte[] out = new byte[64 * 36 * 3 / 2];
        sample().render(out, 64, 36, turn, mirror, fill);
        return out;
    }

    @Test public void straightIsACopy() {
        byte[] o = render(0, false, false);
        assertEquals(0, o[0]); assertEquals(63, o[63]); assertEquals(64 + 63, o[35 * 64 + 63]);
        int c = 64 * 36;
        assertEquals(0, o[c]); assertEquals(31, o[c + 63]); assertEquals(17, o[c + 17 * 64]); // V first, then U
    }
    @Test public void halfTurnAndMirror() {
        byte[] o = render(180, false, false);
        assertEquals(64 + 63, o[0]); assertEquals(0, o[35 * 64 + 63]);
        byte[] m = render(0, true, false);
        assertEquals(63, m[0]); assertEquals(0, m[63]); assertEquals(31, m[64 * 36 + 1]);
    }
    @Test public void uprightPhoneGetsBarsAndTurnsClockwise() {
        byte[] o = render(90, false, false);
        int mid = 18 * 64;
        assertEquals(0, o[mid + 2]); assertEquals((byte) 128, o[64 * 36 + 9 * 64 + 2]); // black bar
        // Turned clockwise, the left edge (dark) is on top and the bottom rows (+64) are on the left.
        int top = o[1 * 64 + 31] & 255, low = o[34 * 64 + 31] & 255;
        assertTrue(top % 64 < 8 && low % 64 > 55);
        assertTrue((o[mid + 24] & 255) >= 64); assertTrue((o[mid + 39] & 255) < 64);
        byte[] q = render(270, false, false);
        assertTrue((q[mid + 24] & 255) < 64); assertTrue((q[mid + 39] & 255) >= 64);
    }
    @Test public void fillLeavesNoBars() {
        byte[] o = render(90, false, true);
        for (int r = 0; r < 18; r++) assertNotEquals((byte) 128, o[64 * 36 + r * 64]);
    }
    @Test public void directions() {
        assertEquals(90, Frame.upright(90, 0, false));
        assertEquals(0, Frame.upright(90, 270, false));
        assertEquals(180, Frame.upright(90, 90, false));
        assertEquals(270, Frame.upright(270, 0, true));
        assertEquals(0, Frame.upright(270, 270, true));
        assertEquals(0, Frame.snap(50, 0)); assertEquals(90, Frame.snap(60, 0)); assertEquals(0, Frame.snap(330, 0)); assertEquals(270, Frame.snap(-1, 270)); assertEquals(0, Frame.snap(350, 270));
    }
}
