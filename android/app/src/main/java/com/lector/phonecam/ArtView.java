package com.lector.phonecam;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.View;

/** A flat block of colour with a sculpture drawn in horizontal lines: thick where the light falls. */
final class ArtView extends View {
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), plain = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Path path = new Path();
    private final Bitmap art;
    private final float zoom, atX, atY;
    private Bitmap picture;

    ArtView(Context c, Bitmap art, int ground, int ink, float zoom, float atX, float atY) {
        super(c);
        this.art = art;
        this.zoom = zoom;
        this.atX = atX;
        this.atY = atY;
        setBackgroundColor(ground);
        line.setColor(ink);
    }

    /** Shows a live picture instead of the sculpture; null brings the sculpture back. */
    void show(Bitmap b) {
        picture = b;
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        path.rewind();
        if (w == 0 || h == 0) return;
        float pitch = 4 * getResources().getDisplayMetrics().density, step = pitch * .75f;
        float k = Math.max((float) w / art.getWidth(), (float) h / art.getHeight()) * zoom;
        float left = Math.min(0, Math.max(w - art.getWidth() * k, w / 2f - art.getWidth() * k * atX));
        float top = Math.min(0, Math.max(h - art.getHeight() * k, h / 2f - art.getHeight() * k * atY));
        int n = (int) Math.ceil(w / step) + 1;
        float[] half = new float[n];
        for (float y = pitch / 2; y < h + pitch; y += pitch) {
            for (int i = 0; i < n; i++) half[i] = Math.max(.02f, light((i * step - left) / k, (y - top) / k, step / k)) * pitch * .46f;
            path.moveTo(0, y - half[0]);
            for (int i = 1; i < n; i++) path.lineTo(i * step, y - half[i]);
            for (int i = n - 1; i >= 0; i--) path.lineTo(i * step, y + half[i]);
            path.close();
        }
    }

    private float light(float x, float y, float reach) {
        float sum = 0;
        for (int i = 0; i < 4; i++) {
            int a = Math.round(x + (i % 2 - .5f) * reach / 2), b = Math.round(y + (i / 2 - .5f) * reach / 2);
            if (a < 0 || b < 0 || a >= art.getWidth() || b >= art.getHeight()) continue;
            int p = art.getPixel(a, b);
            sum += ((p >> 16 & 255) * .21f + (p >> 8 & 255) * .72f + (p & 255) * .07f) / 255 / 4;
        }
        return sum;
    }

    @Override protected void onDraw(Canvas c) {
        if (picture == null) {
            c.drawPath(path, line);
            return;
        }
        float k = Math.min((float) getWidth() / picture.getWidth(), (float) getHeight() / picture.getHeight());
        float w = picture.getWidth() * k, h = picture.getHeight() * k, x = (getWidth() - w) / 2, y = (getHeight() - h) / 2;
        c.drawBitmap(picture, new Rect(0, 0, picture.getWidth(), picture.getHeight()), new RectF(x, y, x + w, y + h), plain);
    }
}
