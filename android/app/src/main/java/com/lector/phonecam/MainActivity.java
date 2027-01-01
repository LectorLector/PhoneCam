package com.lector.phonecam;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.media.Image;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

public class MainActivity extends Activity {
    private static final int CREAM = 0xfff3ebdc, ICE = 0xffd0e0e6, SKY = 0xffa6c5dd, STEEL = 0xff8ca2ca,
            BLUE = 0xff44659c, NAVY = 0xff1a2641;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences store;
    private Typeface thin, text;
    private LinearLayout root;
    private ArtView stage;
    private TextView big, state, rate, scan, flip, torch, rotate, pause, stop, again;
    private View dot, tools, hint;
    private boolean shown, scanning;
    private Runnable afterGrant;

    // scanning
    private HandlerThread eyes;
    private Lens lens;
    private final Frame seen = new Frame();
    private byte[] small;
    private volatile boolean reading;
    private volatile int scanTurn;

    private Bitmap shownPicture;
    private byte[] drawn;
    private volatile boolean decoding;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = getPreferences(MODE_PRIVATE);
        thin = getResources().getFont(R.font.thin);
        text = getResources().getFont(R.font.text);
        build();
        if (b == null) arrived(getIntent());
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        arrived(i);
    }

    /** The computer opens this app over USB and hands over its key. */
    private void arrived(Intent i) {
        Uri u = i.getData();
        if (u == null) return;
        setIntent(new Intent(this, MainActivity.class)); // once is enough
        Link l = Link.parse(u.toString());
        if (l == null) return;
        // Other apps could send the same thing, so a computer we have not met needs a yes.
        if (l.key.equals(store.getString("trusted", ""))) {
            go(l);
            return;
        }
        new AlertDialog.Builder(this).setTitle("把鏡頭傳到這台電腦？").setMessage("是你剛剛用 USB 線接上的電腦才按「連線」。")
                .setPositiveButton("連線", (d, w) -> go(l)).setNegativeButton("取消", null).show();
    }

    private void go(Link l) {
        ask(() -> {
            store.edit().putString("link", l.text()).putString("trusted", l.key).apply();
            endScan();
            StreamService.start(this, l);
        });
    }

    private void ask(Runnable then) {
        boolean camera = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
        boolean note = Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                || store.getBoolean("askedNote", false);
        if (camera && note) {
            then.run();
            return;
        }
        afterGrant = then;
        store.edit().putBoolean("askedNote", true).apply();
        requestPermissions(Build.VERSION.SDK_INT >= 33 ? new String[]{Manifest.permission.CAMERA, Manifest.permission.POST_NOTIFICATIONS}
                : new String[]{Manifest.permission.CAMERA}, 1);
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] got) {
        Runnable then = afterGrant;
        afterGrant = null;
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            if (then != null) then.run();
        } else if (!shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) && got.length > 0) {
            new AlertDialog.Builder(this).setMessage("要先允許相機。").setPositiveButton("打開設定", (d, w) ->
                    startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))))
                    .setNegativeButton("取消", null).show();
        }
    }

    // ---- scanning the QR code ----

    private void startScan() {
        if (scanning) return;
        scanning = true;
        StreamService.ended = "";
        eyes = new HandlerThread("scan");
        eyes.start();
        lens = new Lens(this, new Handler(eyes.getLooper()), new Lens.Sink() {
            @Override public void image(Image i) { look(i); }
            @Override public void failed(String why) {
                ui.post(() -> {
                    endScan();
                    StreamService.ended = why;
                });
            }
        });
        Settings s = new Settings();
        new Handler(eyes.getLooper()).post(() -> lens.open(s));
        refresh();
    }

    private void endScan() {
        if (!scanning) return;
        scanning = false;
        Lens l = lens;
        HandlerThread t = eyes;
        new Handler(t.getLooper()).post(() -> {
            l.close();
            t.quitSafely();
        });
        picture(null);
        refresh();
    }

    private void look(Image i) {
        Lens.copy(i, seen);
        int w = seen.width, h = seen.height, side = h;
        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
        try {
            PlanarYUVLuminanceSource src = new PlanarYUVLuminanceSource(seen.y, seen.yStride, h, (w - side) / 2, 0, side, side, false);
            Link l = Link.parse(new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(src)), hints).getText());
            if (l != null) ui.post(() -> {
                if (scanning) go(l);
            });
        } catch (ReaderException | ArrayIndexOutOfBoundsException | IllegalArgumentException ignored) { // nothing there yet
        }
        if (reading) return;
        // An upright picture of the same thing, so aiming is easy.
        int pw = 540, ph = 540;
        if (small == null) small = new byte[pw * ph * 3 / 2];
        seen.render(small, pw, ph, Frame.upright(lens.sensor, scanTurn, false), false, true);
        int[] px = new int[pw * ph];
        for (int k = 0; k < px.length; k++) {
            int y = small[k] & 255;
            px[k] = 0xff000000 | y << 16 | y << 8 | y;
        }
        Bitmap b = Bitmap.createBitmap(px, pw, ph, Bitmap.Config.ARGB_8888);
        reading = true;
        ui.post(() -> {
            reading = false;
            if (scanning) picture(b);
        });
    }

    // ---- screen ----

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!shown) return;
            refresh();
            ui.postDelayed(this, StreamService.live != null ? 80 : 300);
        }
    };

    @Override protected void onStart() {
        super.onStart();
        shown = true;
        ui.post(tick);
    }

    @Override protected void onStop() {
        super.onStop();
        shown = false;
        endScan();
        StreamService s = StreamService.live;
        if (s != null) s.watched = false; // the picture keeps going, only the preview stops
    }

    private void refresh() {
        StreamService s = StreamService.live;
        boolean on = s != null, saved = store.contains("link");
        Settings set = on ? s.settings : null;
        boolean sending = on && s.linked && !set.paused && s.trouble.isEmpty();
        show(tools, on);
        show(stop, on);
        show(scan, !on);
        show(again, !on && saved && !scanning);
        show(dot, sending);
        show(hint, on);
        text(scan, scanning ? "取消" : "掃描電腦上的 QR code");
        text(state, !on ? scanning ? "對準電腦上的 QR code" : StreamService.ended.isEmpty() ? "還沒連線" : StreamService.ended
                : !s.trouble.isEmpty() ? s.trouble : !s.linked ? "正在找電腦" : set.paused ? "已暫停" : "正在傳到電腦");
        text(rate, sending ? (s.link.isUsb() ? "USB  " : "Wi-Fi  ") + s.fps + " fps" : "");
        if (on) {
            s.watched = shown;
            press(pause, set.paused);
            press(torch, set.torch);
            show(torch, s.torch);
            text(pause, set.paused ? "繼續" : "暫停");
            byte[] j = sending ? s.last : null;
            if (j == null) {
                if (!sending) picture(null);
            } else if (j != drawn && !decoding) {
                decoding = true;
                drawn = j;
                new Thread(() -> {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inSampleSize = 2;
                    Bitmap b = BitmapFactory.decodeByteArray(j, 0, j.length, o);
                    ui.post(() -> {
                        decoding = false;
                        if (StreamService.live != null) picture(b);
                    });
                }).start();
            }
        } else if (!scanning) {
            picture(null);
        }
        scanTurn = new int[]{0, 270, 180, 90}[getDisplay0()];
    }

    @SuppressWarnings("deprecation")
    private int getDisplay0() { return getWindowManager().getDefaultDisplay().getRotation(); }

    private void picture(Bitmap b) {
        if (b == shownPicture) return;
        shownPicture = b;
        stage.show(b);
    }

    private static void show(View v, boolean on) {
        int want = on ? View.VISIBLE : View.GONE;
        if (v.getVisibility() != want) v.setVisibility(want);
    }

    private static void text(TextView v, String s) {
        if (!s.contentEquals(v.getText())) v.setText(s);
    }

    private void press(TextView v, boolean on) {
        if (v.isSelected() == on) return;
        v.setSelected(on);
        paint(v, on ? NAVY : (int) v.getTag(), on ? CREAM : NAVY);
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        build();
        refresh();
    }

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    /** Blocks of flat colour with a cream gap between them, and one very large thin word. */
    private void build() {
        boolean wide = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        int gap = dp(5);
        shownPicture = null;
        root = new LinearLayout(this);
        root.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        root.setBackgroundColor(CREAM);
        root.setOnApplyWindowInsetsListener((v, in) -> {
            v.setPadding(in.getSystemWindowInsetLeft(), in.getSystemWindowInsetTop(), in.getSystemWindowInsetRight(), in.getSystemWindowInsetBottom());
            return in;
        });
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inScaled = false;
        Bitmap art = BitmapFactory.decodeResource(getResources(), R.drawable.head, o);
        stage = new ArtView(this, art, BLUE, ICE, 1.1f, .48f, .42f);
        stage.setContentDescription("鏡頭畫面");

        LinearLayout side = column();
        LinearLayout plate = new LinearLayout(this);
        plate.setGravity(Gravity.CENTER_VERTICAL);
        plate.setBackgroundColor(NAVY);
        plate.setPadding(dp(20), 0, dp(20), 0);
        dot = new View(this);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(0xffe0656c);
        dot.setBackground(d);
        LinearLayout.LayoutParams dp0 = new LinearLayout.LayoutParams(dp(10), dp(10));
        dp0.rightMargin = dp(12);
        plate.addView(dot, dp0);
        state = label(20, CREAM);
        state.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        plate.addView(state, new LinearLayout.LayoutParams(0, -2, 1));
        rate = label(16, 0xffcbd7e2);
        plate.addView(rate);
        side.addView(plate, block(64, 0));

        LinearLayout t = new LinearLayout(this);
        flip = key("換鏡頭", SKY, v -> change("facing", "user".equals(now().facing) ? "environment" : "user"));
        torch = key("補光燈", ICE, v -> change("torch", !now().torch));
        rotate = key("旋轉", STEEL, v -> change("rotate", (now().rotate + 90) % 360));
        pause = key("暫停", ICE, v -> change("paused", !now().paused));
        TextView[] keys = {flip, torch, rotate, pause};
        for (int i = 0; i < keys.length; i++) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(72), 1);
            if (i > 0) p.leftMargin = gap;
            t.addView(keys[i], p);
        }
        tools = t;
        side.addView(t, block(-2, gap));

        big = label(wide ? 64 : 92, BLUE);
        big.setTypeface(thin);
        big.setText("PHONECAM");
        big.setIncludeFontPadding(false);
        big.setMaxLines(1);
        big.setAutoSizeTextTypeUniformWithConfiguration(28, 160, 2, android.util.TypedValue.COMPLEX_UNIT_SP);
        big.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, wide ? 0 : dp(112), wide ? 1 : 0);
        bp.leftMargin = bp.rightMargin = dp(14);
        side.addView(big, bp);

        TextView h = label(17, NAVY);
        h.setText("螢幕可以關掉，畫面會繼續傳。");
        h.setGravity(Gravity.CENTER);
        hint = h;
        side.addView(h, block(44, 0));
        again = key("連到上次的電腦", SKY, v -> {
            Link l = Link.parse(store.getString("link", ""));
            if (l != null) go(l);
        });
        side.addView(again, block(64, 0));
        scan = key("", BLUE, v -> {
            if (scanning) endScan();
            else ask(this::startScan);
        });
        paint(scan, BLUE, CREAM);
        side.addView(scan, block(72, gap));
        stop = key("停止", NAVY, v -> startService(new Intent(this, StreamService.class).setAction(StreamService.STOP)));
        paint(stop, NAVY, CREAM);
        side.addView(stop, block(64, gap));

        LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(wide ? 0 : -1, wide ? -1 : 0, wide ? 1.35f : 1);
        LinearLayout.LayoutParams s = new LinearLayout.LayoutParams(wide ? 0 : -1, wide ? -1 : -2, wide ? 1 : 0);
        if (wide) s.leftMargin = gap;
        else s.topMargin = gap;
        root.addView(stage, a);
        root.addView(side, s);
        setContentView(root);
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout.LayoutParams block(int height, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, height < 0 ? height : dp(height));
        p.topMargin = top;
        return p;
    }

    private TextView label(float size, int color) {
        TextView v = new TextView(this);
        v.setTypeface(text);
        v.setTextSize(size);
        v.setTextColor(color);
        v.setLetterSpacing(.04f);
        return v;
    }

    private TextView key(String name, int ground, View.OnClickListener act) {
        TextView v = label(19, NAVY);
        v.setText(name);
        v.setGravity(Gravity.CENTER);
        v.setTag(ground);
        v.setOnClickListener(act);
        v.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Button");
            }
        });
        paint(v, ground, NAVY);
        return v;
    }

    private void paint(TextView v, int ground, int ink) {
        v.setTextColor(ink);
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(ink & 0xffffff | 0x33000000), new ColorDrawable(ground), null));
    }

    private Settings now() {
        StreamService s = StreamService.live;
        return s == null ? new Settings() : s.settings;
    }

    private void change(String what, Object value) {
        StreamService s = StreamService.live;
        if (s == null) return;
        try {
            JSONObject o = new JSONObject().put(what, value);
            if (what.equals("facing")) o.put("device", "").put("zoom", 1).put("torch", false);
            s.change(o);
        } catch (JSONException ignored) { // cannot happen with these values
        }
    }
}
