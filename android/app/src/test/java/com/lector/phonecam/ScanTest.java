package com.lector.phonecam;

import static org.junit.Assert.*;

import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.google.zxing.qrcode.encoder.ByteMatrix;
import com.google.zxing.qrcode.encoder.Encoder;

import org.junit.Test;

import java.util.Random;

public class ScanTest {
    /** The code on a screen as a phone sees it from further away: small, turned, soft, grainy and low in contrast. */
    @Test public void readsACodeOnAScreen() throws Exception {
        String text = "https://192.168.100.123:47810/?k=0123456789abcdef&p=AbCdEfGhIjKlMnOpQrStUv";
        ByteMatrix m = Encoder.encode(text, ErrorCorrectionLevel.L).getMatrix();
        for (int degrees : new int[]{0, 90, 7}) {
            Frame f = new Frame();
            f.width = 1920; f.height = 1080; f.yStride = 1984;
            f.y = new byte[f.yStride * 1079 + 1920];
            double k = 380.0 / m.getWidth(), c = Math.cos(Math.toRadians(degrees)) / k, s = Math.sin(Math.toRadians(degrees)) / k;
            Random r = new Random(1);
            for (int y = 0; y < 1080; y++) for (int x = 0; x < 1920; x++) {
                double light = 0;
                for (int i = 0; i < 9; i++) { // a soft picture: nine samples, 3 pixels apart
                    double dx = x - 960 + (i % 3 - 1) * 3, dy = y - 540 + (i / 3 - 1) * 3;
                    int a = (int) Math.floor(c * dx + s * dy + m.getWidth() / 2.0), b = (int) Math.floor(c * dy - s * dx + m.getWidth() / 2.0);
                    boolean dark = a >= 0 && b >= 0 && a < m.getWidth() && b < m.getHeight() && m.get(a, b) == 1;
                    light += (dark ? 60 : 180) / 9.0;
                }
                f.y[y * f.yStride + x] = (byte) (light + r.nextGaussian() * 6);
            }
            String found = null;
            for (int i = 0; i < 4 && found == null; i++) found = Scan.read(f, i);
            assertEquals("turned " + degrees, text, found);
        }
    }
}
