package com.phonelink;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Set;

/** Экран ПК на телефоне: режим "Тач" и режим "Игра". */
public class PcScreenActivity extends Activity implements Link.Listener {
    private final Link link = Link.get();
    private PcView screen;
    private FrameLayout gameControls;
    private LinearLayout keyboard;
    private boolean game;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        screen = new PcView(this);
        root.addView(screen);

        gameControls = new FrameLayout(this);
        gameControls.addView(new Stick(this), at(180, 180, Gravity.BOTTOM | Gravity.START));
        LinearLayout right = column(
                row(holdKey("R", "r"), holdKey("E", "e"), holdKey("Q", "q")),
                row(holdKey("Ctrl", "ctrl"), holdKey("Shift", "shift"), holdKey("Пробел", "space")),
                row(holdMouse("ПКМ", "right"), holdMouse("ЛКМ", "left")));
        gameControls.addView(right, at(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END));
        gameControls.setVisibility(View.GONE);
        root.addView(gameControls);

        Button mode = button("Режим: тач");
        mode.setOnClickListener(v -> {
            game = !game;
            mode.setText(game ? "Режим: игра" : "Режим: тач");
            gameControls.setVisibility(game ? View.VISIBLE : View.GONE);
        });
        Button keys = button("Клавиатура");
        keys.setOnClickListener(v -> keyboard.setVisibility(
                keyboard.getVisibility() == View.GONE ? View.VISIBLE : View.GONE));
        root.addView(row(mode, keys, holdKey("Esc", "esc"), holdKey("Win", "win")),
                at(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP | Gravity.CENTER_HORIZONTAL));

        EditText text = new EditText(this);
        text.setHint("Текст для ПК");
        text.setSingleLine(true);
        text.setTextColor(Color.WHITE);
        text.setHintTextColor(Color.GRAY);
        Button send = button("Отправить");
        send.setOnClickListener(v -> {
            input("text", "s", text.getText().toString());
            text.setText("");
        });
        keyboard = row(text, send, holdKey("⌫", "backspace"), holdKey("Enter", "enter"));
        text.setLayoutParams(new LinearLayout.LayoutParams(dp(260), LinearLayout.LayoutParams.WRAP_CONTENT));
        keyboard.setBackgroundColor(0xdd000000);
        keyboard.setVisibility(View.GONE);
        FrameLayout.LayoutParams lp = at(FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        lp.topMargin = dp(52);
        root.addView(keyboard, lp);
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!link.connected()) {
            finish();
            return;
        }
        link.add(this);
        link.post(Link.STREAM, "{\"on\":true,\"w\":1280,\"q\":55}");
    }

    @Override
    protected void onPause() {
        link.remove(this);
        link.post(Link.STREAM, "{\"on\":false}");
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);
        }
    }

    @Override
    public void onPcFrame(byte[] jpeg) {
        Bitmap bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        link.post(Link.PC_ACK, new byte[0]);
        if (bitmap != null) screen.post(() -> screen.show(bitmap));
    }

    @Override
    public void onStatus(boolean connected, String message) {
        if (!connected) runOnUiThread(this::finish);
    }

    // ---- команды ПК ----
    private void input(String type, Object... pairs) {
        try {
            JSONObject o = new JSONObject().put("t", type);
            for (int i = 0; i < pairs.length; i += 2) o.put((String) pairs[i], pairs[i + 1]);
            link.post(Link.PC_INPUT, o.toString());
        } catch (JSONException ignored) {
        }
    }

    // ---- разметка ----
    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private FrameLayout.LayoutParams at(int w, int h, int gravity) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w > 0 ? dp(w) : w, h > 0 ? dp(h) : h, gravity);
        p.setMargins(dp(12), dp(4), dp(12), dp(12));
        return p;
    }

    private LinearLayout row(View... views) {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.END);
        for (View v : views) l.addView(v);
        return l;
    }

    private LinearLayout column(View... views) {
        LinearLayout l = row(views);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private Button button(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(0x77444444);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(48));
        p.setMargins(dp(3), dp(3), dp(3), dp(3));
        b.setLayoutParams(p);
        return b;
    }

    private Button holdKey(String label, String key) {
        return hold(label, down -> input("key", "k", key, "down", down));
    }

    private Button holdMouse(String label, String mouse) {
        return hold(label, down -> input("btn", "b", mouse, "down", down));
    }

    private interface Press {
        void set(boolean down);
    }

    private Button hold(String label, Press press) {
        Button b = button(label);
        b.setOnTouchListener((v, e) -> {
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) press.set(true);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) press.set(false);
            return true;
        });
        return b;
    }

    /** Левый стик: WASD. */
    private class Stick extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Set<String> held = new HashSet<>();
        private float knobX, knobY;

        Stick(Context c) {
            super(c);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, r = Math.min(cx, cy);
            paint.setColor(0x55ffffff);
            canvas.drawCircle(cx, cy, r, paint);
            paint.setColor(0xaaffffff);
            canvas.drawCircle(cx + knobX * r * 0.6f, cy + knobY * r * 0.6f, r * 0.35f, paint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int action = e.getActionMasked();
            float x = 0, y = 0;
            if (action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL) {
                float r = Math.min(getWidth(), getHeight()) / 2f;
                x = Math.max(-1, Math.min(1, (e.getX() - getWidth() / 2f) / r));
                y = Math.max(-1, Math.min(1, (e.getY() - getHeight() / 2f) / r));
            }
            knobX = x;
            knobY = y;
            set("a", x < -0.35f);
            set("d", x > 0.35f);
            set("w", y < -0.35f);
            set("s", y > 0.35f);
            invalidate();
            return true;
        }

        private void set(String key, boolean down) {
            if (down ? held.add(key) : held.remove(key)) input("key", "k", key, "down", down);
        }
    }

    /** Картинка с ПК и жесты по ней. */
    private class PcView extends View {
        private Bitmap bitmap;
        private final RectF box = new RectF();
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final int slop;
        private float startX, startY, lastX, lastY;
        private boolean moved, dragging, scrolling, done;
        private final Runnable longPress = () -> {
            done = true;
            move(startX, startY);
            click("right");
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
        };

        PcView(Context c) {
            super(c);
            slop = ViewConfiguration.get(c).getScaledTouchSlop();
        }

        void show(Bitmap b) {
            bitmap = b;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (bitmap == null) return;
            float scale = Math.min((float) getWidth() / bitmap.getWidth(), (float) getHeight() / bitmap.getHeight());
            float w = bitmap.getWidth() * scale, h = bitmap.getHeight() * scale;
            box.set((getWidth() - w) / 2, (getHeight() - h) / 2, (getWidth() + w) / 2, (getHeight() + h) / 2);
            canvas.drawBitmap(bitmap, null, box, paint);
        }

        private void move(float x, float y) {
            if (box.isEmpty()) return;
            double nx = Math.max(0, Math.min(1, (x - box.left) / box.width()));
            double ny = Math.max(0, Math.min(1, (y - box.top) / box.height()));
            input("move", "x", nx, "y", ny);
        }

        private void click(String mouse) {
            input("btn", "b", mouse, "down", true);
            input("btn", "b", mouse, "down", false);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            float x = e.getX(), y = e.getY();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    startX = lastX = x;
                    startY = lastY = y;
                    moved = dragging = scrolling = done = false;
                    if (!game) postDelayed(longPress, 500);
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                    removeCallbacks(longPress);
                    if (!game && !dragging) scrolling = true;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (game) {
                        // Обзор камерой: относительное движение мыши.
                        int dx = Math.round((x - lastX) * 1.5f), dy = Math.round((y - lastY) * 1.5f);
                        if (dx != 0 || dy != 0) {
                            input("rel", "dx", dx, "dy", dy);
                            lastX = x;
                            lastY = y;
                        }
                    } else if (scrolling) {
                        int delta = Math.round((y - lastY) * 3);
                        if (Math.abs(delta) >= 30) {
                            input("wheel", "d", delta);
                            lastY = y;
                        }
                    } else if (!done) {
                        if (!moved && Math.hypot(x - startX, y - startY) > slop) {
                            moved = dragging = true;
                            removeCallbacks(longPress);
                            move(startX, startY);
                            input("btn", "b", "left", "down", true);
                        }
                        if (dragging) move(x, y);
                    }
                    break;
                case MotionEvent.ACTION_UP:
                    removeCallbacks(longPress);
                    if (dragging) {
                        input("btn", "b", "left", "down", false);
                    } else if (!game && !scrolling && !done) {
                        move(x, y);
                        click("left");
                    }
                    break;
                case MotionEvent.ACTION_CANCEL:
                    removeCallbacks(longPress);
                    if (dragging) input("btn", "b", "left", "down", false);
                    break;
            }
            return true;
        }
    }
}
