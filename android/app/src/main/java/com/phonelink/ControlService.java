package com.phonelink;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONException;
import org.json.JSONObject;

/** Касания, кнопки и текст на телефоне по командам с ПК. */
public class ControlService extends AccessibilityService {
    static volatile ControlService instance;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    protected void onServiceConnected() {
        instance = this;
    }

    @Override
    public void onDestroy() {
        instance = null;
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
    }

    @Override
    public void onInterrupt() {
    }

    void handle(String json) {
        main.post(() -> {
            try {
                run(new JSONObject(json));
            } catch (JSONException | RuntimeException ignored) {
            }
        });
    }

    private void run(JSONObject o) throws JSONException {
        switch (o.getString("t")) {
            case "tap":
                gesture(o.getDouble("x"), o.getDouble("y"), o.getDouble("x"), o.getDouble("y"), o.optInt("ms", 50));
                break;
            case "swipe":
                gesture(o.getDouble("x1"), o.getDouble("y1"), o.getDouble("x2"), o.getDouble("y2"), o.getInt("ms"));
                break;
            case "global":
                String a = o.getString("a");
                if (a.equals("back")) performGlobalAction(GLOBAL_ACTION_BACK);
                if (a.equals("home")) performGlobalAction(GLOBAL_ACTION_HOME);
                if (a.equals("recents")) performGlobalAction(GLOBAL_ACTION_RECENTS);
                break;
            case "text":
                edit(o.getString("s"), false);
                break;
            case "backspace":
                edit("", true);
                break;
            case "enter":
                AccessibilityNodeInfo node = focused();
                if (node != null && Build.VERSION.SDK_INT >= 30) {
                    node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
                }
                break;
        }
    }

    private void gesture(double x1, double y1, double x2, double y2, int ms) {
        DisplayMetrics m = new DisplayMetrics();
        getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(m);
        Path path = new Path();
        path.moveTo(clamp(x1, m.widthPixels), clamp(y1, m.heightPixels));
        if (x1 != x2 || y1 != y2) path.lineTo(clamp(x2, m.widthPixels), clamp(y2, m.heightPixels));
        int duration = Math.max(30, Math.min(2000, ms));
        dispatchGesture(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, duration))
                .build(), null, null);
    }

    private static float clamp(double v, int size) {
        return (float) Math.max(0, Math.min(size - 1, v * size));
    }

    private AccessibilityNodeInfo focused() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        return root == null ? null : root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
    }

    /** Дописывает текст в конец активного поля или стирает последний символ. */
    private void edit(String add, boolean erase) {
        AccessibilityNodeInfo node = focused();
        if (node == null || !node.isEditable() || node.isPassword()) return;
        CharSequence current = node.getText();
        String text = current == null || node.isShowingHintText() ? "" : current.toString();
        if (erase && !text.isEmpty()) text = text.substring(0, text.offsetByCodePoints(text.length(), -1));
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text + add);
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
    }
}
