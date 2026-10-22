package com.voicerecorder.app;

import android.app.Activity;
import android.content.Intent;

import java.lang.ref.WeakReference;

public class AdminSession {

    private static AdminSession instance;
    private boolean authenticated = false;
    private int activeAdminScreens = 0;
    private WeakReference<Activity> currentActivity;
    private boolean pendingReauth = false;

    private AdminSession() {}

    public static synchronized AdminSession get() {
        if (instance == null) instance = new AdminSession();
        return instance;
    }

    public boolean isAuthenticated() {
        return authenticated;
    }

    public void setAuthenticated(boolean auth) {
        this.authenticated = auth;
        this.pendingReauth = false;
    }

    public void setCurrentActivity(Activity activity) {
        this.currentActivity = new WeakReference<>(activity);
    }

    public boolean isPendingReauth() {
        return pendingReauth;
    }

    public void clearPendingReauth() {
        this.pendingReauth = false;
    }

    public void onAdminScreenResumed() {
        activeAdminScreens++;
    }

    public void onAdminScreenPaused() {
        activeAdminScreens--;
        // Use a short delay to check — if count drops to 0 and stays 0,
        // user left all admin screens (went home or to non-admin app)
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            if (activeAdminScreens <= 0) {
                // Mark as needing re-auth but don't clear authenticated yet
                // This allows us to show PIN overlay without losing activity state
                if (authenticated) {
                    pendingReauth = true;
                    authenticated = false;
                }
                activeAdminScreens = 0;
            }
        }, 500);
    }

    /**
     * Request re-authentication with callback
     * Shows PIN activity as overlay, preserves current activity
     */
    public void requestReauth(Activity activity, Runnable onSuccess, Runnable onCancel) {
        if (authenticated) {
            onSuccess.run();
            return;
        }
        
        // Store callbacks for after PIN verification
        reauthSuccessCallback = onSuccess;
        reauthCancelCallback = onCancel;
        
        Intent intent = new Intent(activity, PinActivity.class);
        intent.putExtra("mode", PinActivity.MODE_VERIFY);
        intent.putExtra("overlay_mode", true);
        activity.startActivityForResult(intent, REQUEST_REAUTH);
    }

    public static final int REQUEST_REAUTH = 9999;
    private Runnable reauthSuccessCallback;
    private Runnable reauthCancelCallback;

    public void handleReauthResult(int resultCode) {
        if (resultCode == Activity.RESULT_OK) {
            if (reauthSuccessCallback != null) {
                reauthSuccessCallback.run();
            }
        } else {
            if (reauthCancelCallback != null) {
                reauthCancelCallback.run();
            }
        }
        reauthSuccessCallback = null;
        reauthCancelCallback = null;
    }
}
