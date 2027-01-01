package com.lector.phonecam;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.Binarizer;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.LuminanceSource;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.common.GlobalHistogramBinarizer;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/** Finds a QR code in a camera picture. */
final class Scan {
    private static final Map<DecodeHintType, Object> HINTS = new EnumMap<>(DecodeHintType.class);
    static {
        HINTS.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
        HINTS.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
    }

    /** Each picture is tried one way; the next pictures get the other ways, since no single one always works. */
    static String read(Frame f, int turn) {
        int w = f.width, h = f.height;
        LuminanceSource s;
        switch (turn % 4) {
            case 0: s = crop(f, (w - h) / 2, 0, h, h); break;
            case 1: s = new Half(f); break; // averaging hides the screen's own pixels and noise
            case 2: s = crop(f, 0, 0, w, h); break;
            default: s = new Half(f);
        }
        Binarizer b = turn % 4 == 3 ? new GlobalHistogramBinarizer(s) : new HybridBinarizer(s);
        try {
            return new QRCodeReader().decode(new BinaryBitmap(b), HINTS).getText();
        } catch (ReaderException | ArrayIndexOutOfBoundsException | IllegalArgumentException e) { // nothing there yet
            return null;
        }
    }

    private static LuminanceSource crop(Frame f, int x, int y, int w, int h) {
        return new PlanarYUVLuminanceSource(f.y, f.yStride, f.height, x, y, w, h, false);
    }

    /** The picture at half size. */
    private static final class Half extends LuminanceSource {
        private final byte[] v;

        Half(Frame f) {
            super(f.width / 2, f.height / 2);
            int w = getWidth(), h = getHeight();
            v = new byte[w * h];
            for (int y = 0; y < h; y++) {
                int a = 2 * y * f.yStride, b = a + f.yStride;
                for (int x = 0; x < w; x++, a += 2, b += 2) {
                    v[y * w + x] = (byte) ((f.y[a] & 255) + (f.y[a + 1] & 255) + (f.y[b] & 255) + (f.y[b + 1] & 255) + 2 >> 2);
                }
            }
        }

        @Override public byte[] getRow(int y, byte[] row) {
            if (row == null || row.length < getWidth()) row = new byte[getWidth()];
            System.arraycopy(v, y * getWidth(), row, 0, getWidth());
            return row;
        }

        @Override public byte[] getMatrix() { return v; }
    }
}
