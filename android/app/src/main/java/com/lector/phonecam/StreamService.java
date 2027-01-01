package com.lector.phonecam;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.media.Image;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.OrientationEventListener;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Sends the camera to the computer. It is a foreground service with a visible
 * notification, which is what lets Android keep the camera on while the screen is off.
 */
public class StreamService extends Service {
    static final String STOP = "stop";
    private static final int WORKERS = 3;
    private static final long GIVE_UP = 10 * 60_000;

    /** The screen reads these a few times a second. */
    static volatile StreamService live;
    static volatile String ended = ""; // why the last one stopped

    volatile Settings settings = new Settings();
    volatile boolean linked, torch;
    volatile String trouble = "";
    volatile int fps;
    volatile byte[] last; // newest picture as sent, for the preview
    volatile boolean watched; // the screen is showing the preview
    Link link;

    private HandlerThread thread;
    private Handler handler;
    private Lens lens;
    private OrientationEventListener tilt;
    private ExecutorService workers, control;
    private PowerManager.WakeLock awake;
    private WifiManager.WifiLock wifi;
    private final AtomicInteger busy = new AtomicInteger();
    private final java.util.ArrayDeque<Worker> spare = new java.util.ArrayDeque<>();
    private String session, opened = "";
    private volatile int phone;
    private volatile boolean running;
    private volatile long retryAt, goodAt;
    private long nextShot, seq, countFrom;
    private int sent, skipped, quality = 80;

    /** Everything one picture needs, kept between pictures. */
    private static final class Worker {
        final Frame frame = new Frame();
        byte[] nv21 = new byte[0];
        final ByteArrayOutputStream jpeg = new ByteArrayOutputStream(256 << 10) {
            @Override public synchronized byte[] toByteArray() { return buf; } // no copy, size() says how much counts
        };
    }

    static void start(Context c, Link l) {
        ended = "";
        c.startForegroundService(new Intent(c, StreamService.class).putExtra("link", l.text()));
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        if (i == null || STOP.equals(i.getAction())) {
            finish("");
            return START_NOT_STICKY;
        }
        if (!notice()) return START_NOT_STICKY;
        Link l = Link.parse(i.getStringExtra("link"));
        if (l == null || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            finish("");
            return START_NOT_STICKY;
        }
        if (running) {
            if (l.text().equals(link.text())) return START_NOT_STICKY;
            halt();
        }
        link = l;
        begin();
        return START_NOT_STICKY;
    }

    private boolean notice() {
        NotificationManager m = getSystemService(NotificationManager.class);
        m.createNotificationChannel(new NotificationChannel("live", "鏡頭使用中", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, StreamService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, "live").setSmallIcon(R.drawable.small)
                .setContentTitle("鏡頭正在傳到電腦").setContentText("可以關掉螢幕").setContentIntent(open).setOngoing(true)
                .setColor(0xff44659c).addAction(new Notification.Action.Builder(null, "停止", stop).build()).build();
        try {
            if (Build.VERSION.SDK_INT >= 30) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA);
            else startForeground(1, n);
            return true;
        } catch (RuntimeException e) { // no camera permission, or not started from the screen
            finish("請打開 App 再開始");
            return false;
        }
    }

    private void begin() {
        byte[] b = new byte[12];
        new SecureRandom().nextBytes(b);
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x));
        session = s.toString();
        running = true;
        live = this;
        settings = new Settings();
        opened = trouble = "";
        linked = false;
        asking = false;
        told = "";
        retryAt = seq = nextShot = 0;
        busy.set(0);
        goodAt = countFrom = SystemClock.elapsedRealtime();
        spare.clear();
        for (int i = 0; i < WORKERS; i++) spare.add(new Worker());

        awake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PhoneCam:live");
        awake.acquire();
        if (!link.isUsb()) {
            wifi = ((WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE)).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "PhoneCam:live");
            wifi.acquire();
        }
        thread = new HandlerThread("camera");
        thread.start();
        handler = new Handler(thread.getLooper());
        workers = Executors.newFixedThreadPool(WORKERS);
        control = Executors.newSingleThreadExecutor();
        lens = new Lens(this, handler, new Lens.Sink() {
            @Override public void image(Image i) { take(i); }
            @Override public void failed(String why) {
                trouble = why;
                opened = "";
                retryAt = SystemClock.elapsedRealtime() + 2000;
            }
        });
        tilt = new OrientationEventListener(this) {
            @Override public void onOrientationChanged(int a) { phone = Frame.snap(a, phone); }
        };
        if (tilt.canDetectOrientation()) tilt.enable();
        handler.post(beat);
    }

    /** Twice a second: keep the camera and the connection in the state they should be in. */
    private final Runnable beat = new Runnable() {
        @Override public void run() {
            if (!running) return;
            long now = SystemClock.elapsedRealtime();
            Settings s = settings;
            if (!opened.equals(s.camera()) && now >= retryAt) {
                opened = s.camera();
                trouble = "";
                lens.open(s);
                linkUp();
            } else if (!linked || s.paused || now - goodAt > 1200) {
                linkUp();
            }
            if (now - countFrom >= 2000) {
                fps = Math.round(sent * 1000f / (now - countFrom));
                // Trade sharpness for smoothness when the link cannot keep up.
                if (skipped > sent / 4) quality = Math.max(40, quality - 8);
                else if (skipped == 0) quality = Math.min(s.quality, quality + 3);
                sent = skipped = 0;
                countFrom = now;
            }
            if (now - goodAt > 4000) linked = false;
            if (now - goodAt > GIVE_UP) finish("太久連不到電腦，已經停止");
            else handler.postDelayed(this, 500);
        }
    };

    private volatile boolean asking;

    /** Says hello, or just asks for news. Runs beside the pictures, never two at a time. */
    private void linkUp() {
        if (asking) return;
        asking = true;
        boolean hello = !linked || !opened.equals(told);
        String about = opened;
        later(() -> {
            try {
                if (hello) {
                    JSONObject caps = lens.caps();
                    torch = caps.getBoolean("torch");
                    byte[] b = caps.toString().getBytes("UTF-8");
                    accept(link.post("/hello", session, "X-Update", linked ? "1" : "0", b, b.length));
                    told = about;
                    linked = true;
                } else {
                    accept(link.post("/poll", session, null, null, new byte[0], 0));
                }
            } catch (Exception e) {
                problem(e);
            } finally {
                asking = false;
            }
        });
    }

    private volatile String told = "";

    private void later(Runnable r) {
        try {
            control.execute(r);
        } catch (RejectedExecutionException ignored) { // stopping
        }
    }

    void change(JSONObject patch) {
        later(() -> {
            try {
                byte[] b = patch.toString().getBytes("UTF-8");
                accept(link.post("/settings", session, null, null, b, b.length));
            } catch (Exception e) {
                problem(e);
            }
        });
    }

    private synchronized void accept(String json) throws JSONException {
        goodAt = SystemClock.elapsedRealtime();
        Settings n = Settings.parse(json), was = settings;
        if (n.version <= was.version) return;
        if (n.quality != was.quality) quality = n.quality;
        settings = n;
        if (n.zoom != was.zoom || n.torch != was.torch || was.version == 0) handler.post(() -> lens.apply(n));
    }

    private void problem(Exception e) {
        if (!running) return;
        if (e instanceof Link.Refused) {
            int code = ((Link.Refused) e).code;
            if (code == 410) linked = false;
            if (code == 409) handler.post(() -> finish("另一支手機接手了"));
            if (code == 403) handler.post(() -> finish("配對失效了，請重新掃描"));
        }
    }

    private void take(Image i) {
        Settings s = settings;
        long now = SystemClock.elapsedRealtimeNanos(), gap = 1_000_000_000L / s.fps;
        if (!running || !linked || s.paused || now < nextShot - gap / 5) return;
        Worker w;
        synchronized (spare) { w = spare.poll(); }
        if (w == null) {
            skipped++;
            return;
        }
        nextShot = Math.max(nextShot + gap, now);
        Lens.copy(i, w.frame);
        int turn = (Frame.upright(lens.sensor, phone, lens.front) + s.rotate) % 360, q = quality;
        long n = ++seq;
        sent++;
        try {
            workers.execute(() -> {
                try {
                    send(w, s, turn, q, n);
                } catch (Exception e) {
                    problem(e);
                } finally {
                    synchronized (spare) { spare.add(w); }
                }
            });
        } catch (RejectedExecutionException ignored) { // stopping
        }
    }

    private void send(Worker w, Settings s, int turn, int q, long n) throws IOException, JSONException {
        int width = s.width(), height = s.height, size = width * height * 3 / 2;
        if (w.nv21.length != size) w.nv21 = new byte[size];
        w.frame.render(w.nv21, width, height, turn, s.mirror, s.fill);
        w.jpeg.reset();
        new YuvImage(w.nv21, ImageFormat.NV21, width, height, null).compressToJpeg(new Rect(0, 0, width, height), q, w.jpeg);
        int length = w.jpeg.size();
        if (watched) last = java.util.Arrays.copyOf(w.jpeg.toByteArray(), length);
        accept(link.post("/frame", session, "X-Seq", Long.toString(n), w.jpeg.toByteArray(), length));
    }

    /** Stops everything and remembers why, so the screen can say it. */
    void finish(String why) {
        ended = why;
        halt();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private synchronized void halt() {
        if (!running) return;
        running = false;
        live = null;
        if (tilt != null) tilt.disable();
        Lens l = lens;
        Link to = link;
        String who = session;
        HandlerThread t = thread;
        handler.removeCallbacks(beat);
        handler.post(() -> {
            l.close();
            t.quitSafely();
        });
        later(() -> {
            try {
                to.post("/bye", who, null, null, new byte[0], 0);
            } catch (IOException ignored) { // it notices by itself
            }
        });
        control.shutdown();
        workers.shutdown();
        if (awake != null && awake.isHeld()) awake.release();
        if (wifi != null && wifi.isHeld()) wifi.release();
        wifi = null;
    }

    @Override public void onDestroy() {
        halt();
        super.onDestroy();
    }
}
