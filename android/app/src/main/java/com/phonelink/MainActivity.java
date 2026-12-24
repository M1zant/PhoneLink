package com.phonelink;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity implements Link.Listener {
    private static final int REQ_FILE = 1, REQ_SCREEN = 2;
    private final Link link = Link.get();
    private EditText ip, code;
    private TextView status;
    private Button connect, share;
    private LinearLayout actions;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        SharedPreferences prefs = getSharedPreferences("link", MODE_PRIVATE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        ip = field(root, "IP компьютера", prefs.getString("ip", ""), InputType.TYPE_CLASS_PHONE);
        button(root, "Найти ПК", v -> find());
        code = field(root, "Код с экрана ПК", prefs.getString("code", ""), InputType.TYPE_CLASS_NUMBER);
        connect = button(root, "Подключиться", v -> toggle());
        status = new TextView(this);
        status.setPadding(0, pad / 2, 0, pad / 2);
        root.addView(status);

        actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        button(actions, "Экран ПК", v -> startActivity(new Intent(this, PcScreenActivity.class)));
        share = button(actions, "Показать экран телефона на ПК", v -> toggleShare());
        button(actions, "Разрешить управление телефоном",
                v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        button(actions, "Отправить файл на ПК", v -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.setType("*/*");
            startActivityForResult(pick, REQ_FILE);
        });
        root.addView(actions);

        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(root);
        setContentView(scroll);

        link.store = store(getApplicationContext());
        link.add(this);
        refresh(link.connected() ? "Подключено" : "Не подключено");
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[] {"android.permission.POST_NOTIFICATIONS"}, 0);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh(null);
    }

    @Override
    protected void onDestroy() {
        link.remove(this);
        super.onDestroy();
    }

    private EditText field(LinearLayout parent, String hint, String value, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setInputType(type);
        parent.addView(e);
        return e;
    }

    private Button button(LinearLayout parent, String text, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(click);
        parent.addView(b);
        return b;
    }

    private void refresh(String message) {
        boolean on = link.connected();
        if (message != null) status.setText(message);
        connect.setText(on ? "Отключиться" : "Подключиться");
        actions.setVisibility(on ? View.VISIBLE : View.GONE);
        share.setText(ScreenService.running ? "Остановить показ экрана" : "Показать экран телефона на ПК");
    }

    private void toggle() {
        if (link.connected()) {
            link.disconnect();
            return;
        }
        String host = ip.getText().toString().trim();
        String pin = code.getText().toString().trim();
        getSharedPreferences("link", MODE_PRIVATE).edit().putString("ip", host).putString("code", pin).apply();
        status.setText("Подключаемся…");
        connect.setEnabled(false);
        new Thread(() -> {
            String error = null;
            try {
                link.connect(host, Link.PORT, pin);
            } catch (IOException | RuntimeException e) {
                error = "Не получилось: " + e.getMessage();
            }
            String result = error;
            runOnUiThread(() -> {
                connect.setEnabled(true);
                refresh(result != null ? result : "Подключено");
            });
        }).start();
    }

    private void find() {
        status.setText("Ищем ПК…");
        new Thread(() -> {
            String found = null;
            try (DatagramSocket socket = new DatagramSocket()) {
                socket.setBroadcast(true);
                socket.setSoTimeout(2000);
                byte[] ask = "PHONELINK?".getBytes(StandardCharsets.US_ASCII);
                socket.send(new DatagramPacket(ask, ask.length, InetAddress.getByName("255.255.255.255"), 47801));
                DatagramPacket reply = new DatagramPacket(new byte[64], 64);
                socket.receive(reply);
                String text = new String(reply.getData(), 0, reply.getLength(), StandardCharsets.US_ASCII);
                if (text.equals("PHONELINK!")) found = reply.getAddress().getHostAddress();
            } catch (IOException ignored) {
            }
            String result = found;
            runOnUiThread(() -> {
                if (result != null) ip.setText(result);
                status.setText(result != null ? "ПК найден" : "Не нашли. Впишите IP вручную.");
            });
        }).start();
    }

    private void toggleShare() {
        if (ScreenService.running) {
            stopService(new Intent(this, ScreenService.class));
            share.setText("Показать экран телефона на ПК");
        } else {
            MediaProjectionManager m = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            startActivityForResult(m.createScreenCaptureIntent(), REQ_SCREEN);
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null) return;
        if (request == REQ_SCREEN) {
            Intent service = new Intent(this, ScreenService.class);
            service.putExtra("code", result);
            service.putExtra("data", data);
            startForegroundService(service);
            share.setText("Остановить показ экрана");
        } else if (request == REQ_FILE) {
            sendFile(data.getData());
        }
    }

    private void sendFile(Uri uri) {
        ContentResolver resolver = getApplicationContext().getContentResolver();
        new Thread(() -> {
            String name = "file";
            long size = -1;
            try (Cursor c = resolver.query(uri, null, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    int n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    int s = c.getColumnIndex(OpenableColumns.SIZE);
                    if (n >= 0) name = c.getString(n);
                    if (s >= 0 && !c.isNull(s)) size = c.getLong(s);
                }
            }
            try {
                if (size < 0) {
                    // Размер неизвестен: считаем сами.
                    size = 0;
                    byte[] buffer = new byte[65536];
                    try (InputStream in = resolver.openInputStream(uri)) {
                        int count;
                        while ((count = in.read(buffer)) != -1) size += count;
                    }
                }
                onMessage("Отправляем " + name + "…");
                link.sendFile(name, size, resolver.openInputStream(uri));
            } catch (IOException | RuntimeException e) {
                onMessage("Не удалось открыть файл");
            }
        }).start();
    }

    /** Входящие файлы сохраняются в Загрузки/PhoneLink. */
    private static Link.FileStore store(Context context) {
        return name -> {
            ContentResolver resolver = context.getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/PhoneLink");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new IOException("не удалось создать файл");
            OutputStream out = resolver.openOutputStream(uri);
            if (out == null) throw new IOException("не удалось открыть файл");
            return new Link.Incoming() {
                @Override
                public OutputStream stream() {
                    return out;
                }

                @Override
                public void commit() throws IOException {
                    out.close();
                    ContentValues done = new ContentValues();
                    done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    resolver.update(uri, done, null, null);
                }

                @Override
                public void abort() {
                    try {
                        out.close();
                    } catch (IOException ignored) {
                    }
                    resolver.delete(uri, null, null);
                }
            };
        };
    }

    @Override
    public void onStatus(boolean connected, String message) {
        runOnUiThread(() -> {
            if (!connected) stopService(new Intent(this, ScreenService.class));
            refresh(message);
            if (!connected) share.setText("Показать экран телефона на ПК");
        });
    }

    @Override
    public void onMessage(String text) {
        runOnUiThread(() -> {
            status.setText(text);
            Toast.makeText(getApplicationContext(), text, Toast.LENGTH_SHORT).show();
        });
    }
}
