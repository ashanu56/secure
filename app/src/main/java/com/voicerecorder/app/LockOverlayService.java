package com.voicerecorder.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

public class LockOverlayService extends Service {

    private static final String TAG = "LockOverlayService";
    private static final String CHANNEL_ID = "lock_overlay_channel";
    private static final int NOTIFICATION_ID = 998;

    private WindowManager windowManager;
    private LinearLayout overlayView;
    private LinearLayout statusBarBlocker;
    private ValueEventListener unlockListener;
    private String deviceId;
    private String lockPin;
    private StringBuilder enteredPin = new StringBuilder();
    private TextView[] dots;
    private TextView tvError;

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        startForeground(NOTIFICATION_ID, buildNotification());
        deviceId = Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID);
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            lockPin = intent.getStringExtra("lock_pin");
        }
        try {
            removeOverlay();
            showOverlay();
            listenForUnlock();
        } catch (Exception e) {
            Log.e(TAG, "Lock overlay failed: " + e.getMessage());
        }
        return START_STICKY;
    }

    private void showOverlay() {
        int layoutType = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_SYSTEM_ERROR;

        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                layoutType,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                        | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
                PixelFormat.OPAQUE
        );
        params.gravity = Gravity.CENTER;

        overlayView = new LinearLayout(this);
        overlayView.setOrientation(LinearLayout.VERTICAL);
        overlayView.setGravity(Gravity.CENTER);
        overlayView.setBackgroundColor(Color.parseColor("#DD000000"));
        overlayView.setPadding(dp(32), dp(48), dp(32), dp(32));

        // Lock icon
        TextView lockIcon = new TextView(this);
        lockIcon.setText("🔒");
        lockIcon.setTextSize(TypedValue.COMPLEX_UNIT_SP, 64);
        lockIcon.setGravity(Gravity.CENTER);
        overlayView.addView(lockIcon);

        // Title
        TextView title = new TextView(this);
        title.setText("This device is locked");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTypeface(null, Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(12), 0, 0);
        overlayView.addView(title);

        // Message
        TextView message = new TextView(this);
        message.setTextColor(Color.parseColor("#CCCCCC"));
        message.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        message.setGravity(Gravity.CENTER);
        message.setPadding(0, dp(8), 0, dp(24));

        if (lockPin != null && lockPin.length() == 4) {
            message.setText("Enter PIN to unlock");
            overlayView.addView(message);
            addPinUI();
        } else {
            message.setText("Contact the owner to unlock this device.");
            overlayView.addView(message);
        }

        try {
            windowManager.addView(overlayView, params);
        } catch (Exception e) {
            Log.e(TAG, "Failed to add overlay: " + e.getMessage());
        }

        // Block status bar / notification drawer pull-down
        addStatusBarBlocker(layoutType);
    }

    private void addStatusBarBlocker(int layoutType) {
        WindowManager.LayoutParams blockerParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                dp(40),
                layoutType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
        );
        blockerParams.gravity = Gravity.TOP;

        statusBarBlocker = new LinearLayout(this);
        statusBarBlocker.setBackgroundColor(Color.TRANSPARENT);
        // Consume all touches on the status bar area
        statusBarBlocker.setOnTouchListener((v, event) -> true);

        try {
            windowManager.addView(statusBarBlocker, blockerParams);
        } catch (Exception e) {
            Log.w(TAG, "Failed to add status bar blocker: " + e.getMessage());
        }
    }

    private void addPinUI() {
        // PIN dots
        LinearLayout dotsRow = new LinearLayout(this);
        dotsRow.setGravity(Gravity.CENTER);
        dotsRow.setPadding(0, 0, 0, dp(24));
        dots = new TextView[4];
        for (int i = 0; i < 4; i++) {
            dots[i] = new TextView(this);
            dots[i].setText("○");
            dots[i].setTextColor(Color.WHITE);
            dots[i].setTextSize(TypedValue.COMPLEX_UNIT_SP, 32);
            dots[i].setPadding(dp(12), 0, dp(12), 0);
            dotsRow.addView(dots[i]);
        }
        overlayView.addView(dotsRow);

        // Error text
        tvError = new TextView(this);
        tvError.setTextColor(Color.parseColor("#FF5555"));
        tvError.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvError.setGravity(Gravity.CENTER);
        tvError.setPadding(0, 0, 0, dp(12));
        overlayView.addView(tvError);

        // Number pad (1-9, clear, 0, backspace)
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(3);
        grid.setUseDefaultMargins(true);

        String[] keys = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "C", "0", "⌫"};
        for (String key : keys) {
            TextView btn = new TextView(this);
            btn.setText(key);
            btn.setTextColor(Color.WHITE);
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
            btn.setGravity(Gravity.CENTER);
            btn.setBackgroundColor(Color.parseColor("#333333"));
            btn.setPadding(dp(24), dp(14), dp(24), dp(14));

            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = dp(72);
            lp.height = dp(56);
            lp.setMargins(dp(6), dp(6), dp(6), dp(6));
            btn.setLayoutParams(lp);

            btn.setOnClickListener(v -> onKeyPress(key));
            grid.addView(btn);
        }
        overlayView.addView(grid);
    }

    private void onKeyPress(String key) {
        if (key.equals("C")) {
            enteredPin.setLength(0);
        } else if (key.equals("⌫")) {
            if (enteredPin.length() > 0) enteredPin.deleteCharAt(enteredPin.length() - 1);
        } else {
            if (enteredPin.length() < 4) enteredPin.append(key);
        }

        updateDots();

        if (enteredPin.length() == 4) {
            if (enteredPin.toString().equals(lockPin)) {
                // Correct PIN — unlock
                FirebaseDatabase.getInstance().getReference("devices/" + deviceId + "/locked").setValue(false);
                FirebaseDatabase.getInstance().getReference("devices/" + deviceId + "/lock_pin").removeValue();
                FirebaseDatabase.getInstance().getReference("devices/" + deviceId + "/command").setValue("unlock");
                stopSelf();
            } else {
                tvError.setText("Wrong PIN. Try again.");
                enteredPin.setLength(0);
                new Handler(Looper.getMainLooper()).postDelayed(this::updateDots, 500);
            }
        } else {
            if (tvError != null) tvError.setText("");
        }
    }

    private void updateDots() {
        if (dots == null) return;
        for (int i = 0; i < 4; i++) {
            dots[i].setText(i < enteredPin.length() ? "●" : "○");
        }
    }

    private void listenForUnlock() {
        if (unlockListener != null) {
            FirebaseDatabase.getInstance().getReference("devices/" + deviceId + "/locked")
                    .removeEventListener(unlockListener);
        }
        unlockListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                Boolean locked = snapshot.getValue(Boolean.class);
                if (locked == null || !locked) {
                    stopSelf();
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {}
        };
        FirebaseDatabase.getInstance().getReference("devices/" + deviceId + "/locked")
                .addValueEventListener(unlockListener);
    }

    private void removeOverlay() {
        if (overlayView != null && windowManager != null) {
            try {
                windowManager.removeView(overlayView);
            } catch (Exception e) {
                Log.w(TAG, "Overlay already removed");
            }
            overlayView = null;
        }
        if (statusBarBlocker != null && windowManager != null) {
            try {
                windowManager.removeView(statusBarBlocker);
            } catch (Exception e) {
                Log.w(TAG, "Status bar blocker already removed");
            }
            statusBarBlocker = null;
        }
    }

    @Override
    public void onDestroy() {
        removeOverlay();
        if (unlockListener != null) {
            FirebaseDatabase.getInstance().getReference("devices/" + deviceId + "/locked")
                    .removeEventListener(unlockListener);
        }
        super.onDestroy();
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Device Lock",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(ch);
        }
    }

    private Notification buildNotification() {
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentTitle("Device Locked")
                .setContentText("This device has been remotely locked.")
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) { return null; }
}
