package com.lector.phonecam;

/** One camera picture, turned into the exact 16:9 picture the computer shows. Plain Java, so it can be unit tested. */
final class Frame {
    byte[] y = new byte[0], u = new byte[0], v = new byte[0];
    int width, height, yStride, uvStride, uvPixel;

    /**
     * Writes an NV21 picture of outW x outH.
     *
     * @param turn   clockwise turn in degrees: 0, 90, 180 or 270
     * @param mirror flip left and right after turning
     * @param fill   crop to fill instead of leaving black bars
     */
    void render(byte[] out, int outW, int outH, int turn, boolean mirror, boolean fill) {
        boolean side = turn % 180 != 0;
        int inW = side ? height : width, inH = side ? width : height;
        double k = fill ? Math.max((double) outW / inW, (double) outH / inH) : Math.min((double) outW / inW, (double) outH / inH);
        int w = Math.min(outW, (int) Math.round(inW * k)) & ~1, h = Math.min(outH, (int) Math.round(inH * k)) & ~1;
        int left = (outW - w) / 2 & ~1, top = (outH - h) / 2 & ~1;

        int size = outW * outH;
        if (w < outW || h < outH) {
            java.util.Arrays.fill(out, 0, size, (byte) 0);
            java.util.Arrays.fill(out, size, size + size / 2, (byte) 128);
        }
        // Where a source pixel sits depends on column and row separately, so two small tables are enough.
        // Two samples per direction soften the picture when it gets smaller, as with an upright phone.
        double step = 1 / k;
        double half = step > 1.3 ? step / 4 : 0;
        int[] a = table(w, inW, step, -half, turn, true, mirror, yStride, 1, width, height);
        int[] a2 = table(w, inW, step, half, turn, true, mirror, yStride, 1, width, height);
        int[] b = table(h, inH, step, -half, turn, false, false, yStride, 1, width, height);
        int[] b2 = table(h, inH, step, half, turn, false, false, yStride, 1, width, height);
        for (int r = 0; r < h; r++) {
            int o = (top + r) * outW + left, p = b[r], q = b2[r];
            if (half == 0) {
                for (int c = 0; c < w; c++) out[o + c] = y[p + a[c]];
            } else {
                for (int c = 0; c < w; c++) {
                    int m = a[c], n = a2[c];
                    out[o + c] = (byte) ((y[p + m] & 255) + (y[p + n] & 255) + (y[q + m] & 255) + (y[q + n] & 255) + 2 >> 2);
                }
            }
        }
        int cw = width / 2, ch = height / 2;
        int[] ca = table(w / 2, side ? ch : cw, step, 0, turn, true, mirror, uvStride, uvPixel, cw, ch);
        int[] cb = table(h / 2, side ? cw : ch, step, 0, turn, false, false, uvStride, uvPixel, cw, ch);
        for (int r = 0; r < h / 2; r++) {
            int o = size + (top / 2 + r) * outW + left, p = cb[r];
            for (int c = 0; c < w / 2; c++) {
                int i = p + ca[c];
                out[o + 2 * c] = v[i];
                out[o + 2 * c + 1] = u[i];
            }
        }
    }

    /** Offsets into a plane for each output column (or row). Columns and rows simply add up. */
    private static int[] table(int n, int in, double step, double nudge, int turn, boolean column, boolean mirror,
                               int stride, int pixel, int planeW, int planeH) {
        int[] t = new int[n];
        double start = (in - n * step) / 2;
        for (int i = 0; i < n; i++) {
            int at = (int) Math.floor(start + (i + 0.5) * step + nudge);
            at = Math.max(0, Math.min(in - 1, at));
            if (mirror) at = in - 1 - at;
            switch (turn) {
                case 90: t[i] = column ? (planeH - 1 - at) * stride : at * pixel; break;
                case 180: t[i] = column ? (planeW - 1 - at) * pixel : (planeH - 1 - at) * stride; break;
                case 270: t[i] = column ? at * stride : (planeW - 1 - at) * pixel; break;
                default: t[i] = column ? at * pixel : at * stride;
            }
        }
        return t;
    }

    /** Clockwise turn that makes the picture upright. phone is how far the phone itself is turned clockwise. */
    static int upright(int sensor, int phone, boolean front) {
        return ((front ? sensor - phone : sensor + phone) % 360 + 360) % 360;
    }

    /** Snaps the free angle from the motion sensor, staying put near the diagonals so the picture does not flip back and forth. */
    static int snap(int angle, int was) {
        if (angle < 0) return was; // lying flat
        int away = Math.abs(((angle - was + 540) % 360) - 180);
        return away < 55 ? was : ((angle + 45) / 90 * 90) % 360;
    }
}
