
package com.sana.assistant;

import android.accessibilityservice.AccessibilityService;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

public class SanaAccessibilityService
        extends AccessibilityService {

    private static final String TAG =
            "SANA_ACCESSIBILITY";

    private static volatile SanaAccessibilityService instance;


    // ==========================================
    // SERVICE CONNECTION
    // ==========================================

    @Override
    protected void onServiceConnected() {

        super.onServiceConnected();

        instance = this;

        Log.d(TAG,
                "SANA Accessibility Service connected");
    }


    // ==========================================
    // SERVICE ACCESS
    // ==========================================

    public static SanaAccessibilityService getInstance() {

        return instance;
    }


    public static boolean isServiceEnabled() {

        return instance != null;
    }


    // ==========================================
    // ACCESSIBILITY EVENTS
    // ==========================================

    @Override
    public void onAccessibilityEvent(
            AccessibilityEvent event
    ) {

        // No automatic application-specific actions.
        // Screen inspection and execution are requested
        // through the existing SANA components.
    }


    // ==========================================
    // SERVICE INTERRUPTION
    // ==========================================

    @Override
    public void onInterrupt() {

        Log.d(TAG,
                "SANA Accessibility Service interrupted");
    }


    // ==========================================
    // SERVICE DISCONNECTION
    // ==========================================

    @Override
    public boolean onUnbind(android.content.Intent intent) {

        if (instance == this) {

            instance = null;
        }

        Log.d(TAG,
                "SANA Accessibility Service unbound");

        return super.onUnbind(intent);
    }


    @Override
    public void onDestroy() {

        if (instance == this) {

            instance = null;
        }

        super.onDestroy();

        Log.d(TAG,
                "SANA Accessibility Service disconnected");
    }
}
