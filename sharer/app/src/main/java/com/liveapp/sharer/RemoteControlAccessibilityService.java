
package com.liveapp.sharer;

import android.accessibilityservice.AccessibilityService;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

public class RemoteControlAccessibilityService
        extends AccessibilityService {

    private static final String TAG = "LiveAppRemoteControl";

    private boolean remoteControlEnabled = false;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();

        remoteControlEnabled = false;

        Log.d(TAG, "Accessibility service connected. Remote control is OFF.");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // No screen content is collected.
    }

    @Override
    public void onInterrupt() {
        disableRemoteControl();
    }

    public void enableRemoteControl() {
        remoteControlEnabled = true;
        Log.d(TAG, "Remote assistance enabled.");
    }

    public void disableRemoteControl() {
        remoteControlEnabled = false;
        Log.d(TAG, "Remote assistance disabled.");
    }

    public boolean isRemoteControlEnabled() {
        return remoteControlEnabled;
    }
}
