package com.lector.phonecam;

import static org.junit.Assert.*;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.Uri;
import android.view.View;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.io.FileOutputStream;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 34, qualifiers = "w393dp-h852dp-xhdpi")
public class ScreenTest {
    private static void save(MainActivity a, String name) throws Exception {
        ShadowLooper.idleMainLooper(400, java.util.concurrent.TimeUnit.MILLISECONDS);
        View v = a.getWindow().getDecorView();
        Bitmap b = Bitmap.createBitmap(v.getWidth(), v.getHeight(), Bitmap.Config.ARGB_8888);
        v.draw(new Canvas(b));
        File f = new File("build/screens/" + name + ".png");
        f.getParentFile().mkdirs();
        try (FileOutputStream o = new FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.PNG, 100, o); }
    }

    @Test public void waits() throws Exception {
        save(Robolectric.buildActivity(MainActivity.class).setup().get(), "waiting");
    }

    @Test @Config(qualifiers = "w852dp-h393dp-land-xhdpi") public void waitsSideways() throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get();
        a.getPreferences(0).edit().putString("link", "http://127.0.0.1:47810/?k=0123456789abcdef").commit();
        save(a, "wide");
    }

    @Test public void sends() throws Exception {
        StreamService s = new StreamService();
        s.link = Link.usb("0123456789abcdef");
        s.linked = s.torch = true;
        s.fps = 30;
        StreamService.live = s;
        try {
            save(Robolectric.buildActivity(MainActivity.class).setup().get(), "sending");
        } finally {
            StreamService.live = null;
        }
    }

    /** Another app could send a link too, so a strange computer must not get the camera without a yes. */
    @Test public void strangeComputerNeedsAYes() {
        Intent i = new Intent().setData(Uri.parse("http://127.0.0.1:47810/?k=0123456789abcdef"));
        MainActivity a = Robolectric.buildActivity(MainActivity.class, i).setup().get();
        assertNotNull(org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog());
        assertNull(Shadows.shadowOf(a).getNextStartedService());
    }

    /** The service keeps the processor awake, says so in a notification, and lets go of everything when it stops. */
    @Test public void serviceStartsAndStops() {
        org.robolectric.RuntimeEnvironment.getApplication();
        Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication()).grantPermissions(android.Manifest.permission.CAMERA);
        Intent i = new Intent().putExtra("link", "http://127.0.0.1:47810/?k=0123456789abcdef");
        StreamService s = Robolectric.buildService(StreamService.class, i).create().startCommand(0, 1).get();
        assertSame(s, StreamService.live);
        assertNotNull(Shadows.shadowOf(s).getLastForegroundNotification());
        assertTrue(org.robolectric.shadows.ShadowPowerManager.getLatestWakeLock().isHeld());
        s.onStartCommand(new Intent().setAction(StreamService.STOP), 0, 2);
        assertNull(StreamService.live);
        assertFalse(org.robolectric.shadows.ShadowPowerManager.getLatestWakeLock().isHeld());
        assertTrue(Shadows.shadowOf(s).isStoppedBySelf());
    }
}
