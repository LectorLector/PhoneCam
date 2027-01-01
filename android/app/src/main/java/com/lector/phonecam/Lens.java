package com.lector.phonecam;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Handler;
import android.util.Range;
import android.util.Size;
import android.view.Surface;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.ByteBuffer;
import java.util.Collections;

/** The phone's camera, without any screen: pictures go straight into memory. */
final class Lens {
    interface Sink {
        void image(Image image);
        void failed(String why);
    }

    private final CameraManager manager;
    private final Handler handler;
    private final Sink sink;
    private CameraDevice device;
    private CameraCaptureSession session;
    private CaptureRequest.Builder request;
    private ImageReader reader;
    private CameraCharacteristics traits;
    private int turn; // counts openings, so late callbacks from an old one are ignored
    volatile int sensor;
    volatile boolean front;
    String id = "";

    Lens(Context c, Handler h, Sink s) {
        manager = (CameraManager) c.getSystemService(Context.CAMERA_SERVICE);
        handler = h;
        sink = s;
    }

    @SuppressLint("MissingPermission") // callers check
    void open(Settings s) {
        close();
        final int mine = ++turn;
        try {
            id = pick(s);
            if (id == null) {
                sink.failed("找不到相機");
                return;
            }
            traits = manager.getCameraCharacteristics(id);
            Integer o = traits.get(CameraCharacteristics.SENSOR_ORIENTATION);
            sensor = o == null ? 90 : o;
            front = facing(traits).equals("user");
            Size size = size(traits, s.height);
            reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 4);
            reader.setOnImageAvailableListener(r -> {
                try (Image i = r.acquireLatestImage()) {
                    if (i != null) sink.image(i);
                } catch (IllegalStateException ignored) { // closed meanwhile
                }
            }, handler);
            manager.openCamera(id, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice d) {
                    if (mine != turn) {
                        d.close();
                        return;
                    }
                    device = d;
                    begin(s, mine);
                }
                @Override public void onDisconnected(CameraDevice d) { lost(d, "相機被別的 App 拿走了"); }
                @Override public void onError(CameraDevice d, int e) { lost(d, "相機開不起來"); }
                private void lost(CameraDevice d, String why) {
                    d.close();
                    if (mine != turn) return;
                    device = null;
                    close();
                    sink.failed(why);
                }
            }, handler);
        } catch (CameraAccessException | SecurityException | IllegalArgumentException e) {
            close();
            sink.failed("相機開不起來");
        }
    }

    private void begin(Settings s, int mine) {
        try {
            Surface out = reader.getSurface();
            request = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
            request.addTarget(out);
            request.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
            Range<Integer> fps = rate(traits, s.fps);
            if (fps != null) request.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fps);
            tune(s);
            device.createCaptureSession(Collections.singletonList(out), new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession c) {
                    if (mine != turn) return;
                    session = c;
                    repeat();
                }
                @Override public void onConfigureFailed(CameraCaptureSession c) {
                    if (mine == turn) sink.failed("相機不支援這個解析度");
                }
            }, handler);
        } catch (CameraAccessException | IllegalStateException | IllegalArgumentException e) {
            sink.failed("相機開不起來");
        }
    }

    /** Zoom and light can change while the camera runs. */
    void apply(Settings s) {
        if (request == null) return;
        tune(s);
        repeat();
    }

    private void tune(Settings s) {
        boolean flash = Boolean.TRUE.equals(traits.get(CameraCharacteristics.FLASH_INFO_AVAILABLE));
        if (flash) request.set(CaptureRequest.FLASH_MODE, s.torch ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
        float[] z = zoom(traits);
        float want = (float) Math.max(z[0], Math.min(z[1], s.zoom));
        if (Build.VERSION.SDK_INT >= 30 && traits.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) != null) {
            request.set(CaptureRequest.CONTROL_ZOOM_RATIO, want);
        } else {
            Rect a = traits.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            if (a == null) return;
            int w = Math.round(a.width() / want), h = Math.round(a.height() / want);
            int x = (a.width() - w) / 2, y = (a.height() - h) / 2;
            request.set(CaptureRequest.SCALER_CROP_REGION, new Rect(x, y, x + w, y + h));
        }
    }

    private void repeat() {
        if (session == null) return;
        try {
            session.setRepeatingRequest(request.build(), null, handler);
        } catch (CameraAccessException | IllegalStateException ignored) { // a lost camera reports itself
        }
    }

    void close() {
        turn++;
        session = null;
        request = null;
        if (device != null) device.close();
        device = null;
        if (reader != null) reader.close();
        reader = null;
    }

    // ---- what this phone has ----

    private String pick(Settings s) throws CameraAccessException {
        String first = null;
        for (String c : manager.getCameraIdList()) {
            if (c.equals(s.device)) return c;
            if (first == null && facing(manager.getCameraCharacteristics(c)).equals(s.facing)) first = c;
        }
        if (first != null) return first;
        String[] all = manager.getCameraIdList();
        return all.length > 0 ? all[0] : null;
    }

    private static String facing(CameraCharacteristics c) {
        Integer f = c.get(CameraCharacteristics.LENS_FACING);
        return f != null && f == CameraCharacteristics.LENS_FACING_FRONT ? "user" : "environment";
    }

    /** The smallest 16:9 size that is large enough, or else the largest that the computer accepts. */
    private static Size size(CameraCharacteristics c, int height) {
        StreamConfigurationMap m = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Size best = null;
        for (Size s : m == null ? new Size[0] : m.getOutputSizes(ImageFormat.YUV_420_888)) {
            if (s.getWidth() > 1920 || s.getHeight() > 1080 || s.getWidth() * 9 != s.getHeight() * 16) continue;
            boolean enough = s.getHeight() >= height;
            if (best == null) best = s;
            else if (enough != best.getHeight() >= height) best = enough ? s : best;
            else if (enough == s.getHeight() < best.getHeight()) best = s;
        }
        return best != null ? best : new Size(640, 480); // every camera has this one
    }

    private static Range<Integer> rate(CameraCharacteristics c, int fps) {
        Range<Integer>[] all = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        Range<Integer> best = null;
        for (Range<Integer> r : all == null ? new Range[0] : all) {
            if (best == null || score(r, fps) < score(best, fps)) best = r;
        }
        return best;
    }

    private static int score(Range<Integer> r, int fps) { // the right top speed first, then a low floor for dark rooms
        return Math.abs(r.getUpper() - fps) * 100 + Math.abs(r.getLower() - Math.min(fps, 15));
    }

    private static float[] zoom(CameraCharacteristics c) {
        if (Build.VERSION.SDK_INT >= 30) {
            Range<Float> r = c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
            if (r != null) return new float[]{r.getLower(), r.getUpper()};
        }
        Float max = c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
        return new float[]{1, max == null ? 1 : max};
    }

    JSONObject caps() throws JSONException, CameraAccessException {
        JSONArray list = new JSONArray();
        int back = 0, face = 0;
        for (String c : manager.getCameraIdList()) {
            String f = facing(manager.getCameraCharacteristics(c));
            int n = f.equals("user") ? ++face : ++back;
            list.put(new JSONObject().put("id", c).put("facing", f)
                    .put("label", (f.equals("user") ? "前鏡頭" : "後鏡頭") + (n > 1 ? " " + n : "")));
        }
        CameraCharacteristics t = manager.getCameraCharacteristics(id);
        float[] z = zoom(t);
        return new JSONObject().put("name", Build.MODEL).put("app", true).put("cameras", list).put("current", id)
                .put("zoomMin", z[0]).put("zoomMax", z[1])
                .put("torch", Boolean.TRUE.equals(t.get(CameraCharacteristics.FLASH_INFO_AVAILABLE)));
    }

    static void copy(Image image, Frame f) {
        Image.Plane[] p = image.getPlanes();
        f.width = image.getWidth();
        f.height = image.getHeight();
        f.yStride = p[0].getRowStride();
        f.uvStride = p[1].getRowStride();
        f.uvPixel = p[1].getPixelStride();
        f.y = take(p[0].getBuffer(), f.y);
        f.u = take(p[1].getBuffer(), f.u);
        f.v = take(p[2].getBuffer(), f.v);
    }

    private static byte[] take(ByteBuffer b, byte[] old) {
        b.rewind();
        byte[] a = old.length == b.remaining() ? old : new byte[b.remaining()];
        b.get(a);
        return a;
    }
}
