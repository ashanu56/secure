package com.voicerecorder.app;

public class AdminSession {

    private static AdminSession instance;
    private boolean authenticated = false;
    private int activeAdminScreens = 0;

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
                authenticated = false;
                activeAdminScreens = 0;
            }
        }, 500);
    }
}
