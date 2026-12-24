package com.phonelink;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Display;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/** Захват экрана телефона. Пока он работает, ПК может управлять телефоном. */
public class ScreenService extends Service implements Link.Listener {
    static volatile boolean running;
    private final Link link = Link.get();
    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private HandlerThread thread;
    private Handler handler;
    private int width, height;
    // Поля ниже меняются только в потоке handler.
    private Bitmap pending;
    private int inFlight;
    private long lastSent;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || "stop".equals(intent.getAction()) || !link.connected()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (projection != null) return START_NOT_STICKY;
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(
                new NotificationChannel("screen", "Показ экрана", NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop = PendingIntent.getService(this, 0,
                new Intent(this, ScreenService.class).setAction("stop"), PendingIntent.FLAG_IMMUTABLE);
        Notification note = new Notification.Builder(this, "screen")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("PhoneLink: экран виден на ПК")
                .setContentText("Нажмите, чтобы остановить")
                .setContentIntent(stop)
                .setOngoing(true)
                .build();
        startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);

        MediaProjectionManager projections = getSystemService(MediaProjectionManager.class);
        Intent data = intent.getParcelableExtra("data");
        projection = projections.getMediaProjection(intent.getIntExtra("code", 0), data);
        if (projection == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        thread = new HandlerThread("screen");
        thread.start();
        handler = new Handler(thread.getLooper());
        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                stopSelf();
            }
        }, handler);
        DisplayMetrics m = metrics();
        createReader(m);
        display = projection.createVirtualDisplay("PhoneLink", width, height, m.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, handler);
        running = true;
        link.add(this);
        link.post(Link.PHONE_STATE, new byte[] {1});
        handler.postDelayed(this::watchRotation, 500);
        return START_NOT_STICKY;
    }

    private DisplayMetrics metrics() {
        DisplayMetrics m = new DisplayMetrics();
        getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(m);
        return m;
    }

    private static int[] scaled(DisplayMetrics m) {
        float scale = Math.min(1f, 1280f / Math.max(m.widthPixels, m.heightPixels));
        return new int[] {Math.round(m.widthPixels * scale) & ~1, Math.round(m.heightPixels * scale) & ~1};
    }

    private void createReader(DisplayMetrics m) {
        int[] size = scaled(m);
        width = size[0];
        height = size[1];
        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3);
        reader.setOnImageAvailableListener(this::onImage, handler);
    }

    private void watchRotation() {
        if (!running) return;
        DisplayMetrics m = metrics();
        int[] size = scaled(m);
        if (size[0] != width || size[1] != height) {
            ImageReader old = reader;
            createReader(m);
            display.resize(width, height, m.densityDpi);
            display.setSurface(reader.getSurface());
            old.close();
        }
        // Если подтверждение потерялось или кадр отложен, отправляем его.
        if (SystemClock.elapsedRealtime() - lastSent > 2000) inFlight = 0;
        flush();
        handler.postDelayed(this::watchRotation, 500);
    }

    private void onImage(ImageReader source) {
        if (!running || source != reader) return;
        try (Image image = source.acquireLatestImage()) {
            if (image == null) return;
            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer buffer = plane.getBuffer();
            int padded = plane.getRowStride() / plane.getPixelStride();
            Bitmap full = Bitmap.createBitmap(padded, image.getHeight(), Bitmap.Config.ARGB_8888);
            full.copyPixelsFromBuffer(buffer);
            pending = padded == image.getWidth() ? full
                    : Bitmap.createBitmap(full, 0, 0, image.getWidth(), image.getHeight());
        }
        flush();
    }

    private void flush() {
        long now = SystemClock.elapsedRealtime();
        if (pending == null || inFlight >= 2) return;
        if (now - lastSent < 66) {
            handler.postDelayed(this::flush, 66 - (now - lastSent));
            return;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        pending.compress(Bitmap.CompressFormat.JPEG, 55, out);
        pending = null;
        lastSent = now;
        inFlight++;
        byte[] jpeg = out.toByteArray();
        link.send(Link.PHONE_FRAME, jpeg, jpeg.length);
    }

    @Override
    public void onPhoneAck() {
        handler.post(() -> {
            inFlight = Math.max(0, inFlight - 1);
            flush();
        });
    }

    @Override
    public void onPhoneInput(String json) {
        ControlService control = ControlService.instance;
        if (running && control != null) control.handle(json);
    }

    @Override
    public void onStatus(boolean connected, String message) {
        if (!connected) stopSelf();
    }

    @Override
    public void onDestroy() {
        if (running) link.post(Link.PHONE_STATE, new byte[] {0});
        running = false;
        link.remove(this);
        if (display != null) display.release();
        if (reader != null) reader.close();
        if (projection != null) projection.stop();
        if (thread != null) thread.quitSafely();
        super.onDestroy();
    }
}
