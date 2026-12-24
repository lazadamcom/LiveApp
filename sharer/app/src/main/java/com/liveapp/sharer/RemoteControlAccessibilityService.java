package com.liveapp.sharer;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

public class RemoteControlAccessibilityService
        extends AccessibilityService {

    private static final String TAG = "LiveAppRemoteControl";

    private static volatile RemoteControlAccessibilityService instance;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();

        instance = this;

        Log.d(TAG, "Accessibility service connected.");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // LiveApp does not collect screen content.
    }

    @Override
    public void onInterrupt() {
        Log.d(TAG, "Accessibility service interrupted.");
    }

    @Override
    public void onDestroy() {
        if (instance == this) {
            instance = null;
        }

        super.onDestroy();
    }

    public static boolean isAvailable() {
        return instance != null;
    }

    public static boolean performCommand(
            String type,
            float x,
            float y,
            float x2,
            float y2
    ) {
        if ("NAV_BACK".equals(type) || "BACK".equals(type)) {
            return performGlobalNavigation(GLOBAL_ACTION_BACK);
        }
        if ("NAV_HOME".equals(type) || "HOME".equals(type)) {
            return performGlobalNavigation(GLOBAL_ACTION_HOME);
        }
        return performGesture(type, x, y, x2, y2);
    }

    public static boolean performGlobalNavigation(int globalAction) {
        RemoteControlAccessibilityService service = instance;

        if (service == null) {
            Log.w(TAG, "Accessibility service is not enabled.");
            return false;
        }

        boolean dispatched = service.performGlobalAction(globalAction);
        Log.d(TAG, "Global action " + globalAction + " dispatched: " + dispatched);
        return dispatched;
    }

    public static boolean performGesture(
            String type,
            float x,
            float y,
            float x2,
            float y2
    ) {

        RemoteControlAccessibilityService service = instance;

        if (service == null) {
            Log.w(TAG, "Accessibility service is not enabled.");
            return false;
        }

        DisplayMetrics metrics =
                service.getResources().getDisplayMetrics();

        int width = metrics.widthPixels;
        int height = metrics.heightPixels;

        if (width <= 0 || height <= 0) {
            return false;
        }

        float startX = clamp(x) * (width - 1);
        float startY = clamp(y) * (height - 1);

        float endX = clamp(x2) * (width - 1);
        float endY = clamp(y2) * (height - 1);

        Path path = new Path();
        path.moveTo(startX, startY);

        long duration;

        if ("SWIPE".equals(type)) {
            path.lineTo(endX, endY);
            duration = 350;
        } else if ("TAP".equals(type)) {
            duration = 80;
        } else {
            return false;
        }

        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(
                        path,
                        0,
                        duration
                );

        GestureDescription gesture =
                new GestureDescription.Builder()
                        .addStroke(stroke)
                        .build();

        boolean dispatched = service.dispatchGesture(
                gesture,
                null,
                null
        );

        Log.d(TAG, "Gesture dispatched: " + dispatched);

        return dispatched;
    }

    private static float clamp(float value) {
        return Math.max(0f, Math.min(1f, value));
    }
}
