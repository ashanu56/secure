package com.voicerecorder.app;

import android.app.KeyguardManager;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

public class LockScreenActivity extends AppCompatActivity {

    private ValueEventListener unlockListener;
    private String deviceId;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Show over lock screen and keep screen on
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
            KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
            if (km != null) km.requestDismissKeyguard(this, null);
        } else {
            getWindow().addFlags(
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED |
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON |
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            );
        }

        getWindow().addFlags(
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON |
                WindowManager.LayoutParams.FLAG_FULLSCREEN
        );

        // Prevent screenshots and recent apps preview
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);

        setContentView(R.layout.activity_lock_screen);

        String msg = getIntent().getStringExtra("message");
        if (msg != null && !msg.isEmpty()) {
            ((TextView) findViewById(R.id.tvLockMessage)).setText(msg);
        }

        // Listen for unlock command
        deviceId = Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID);
        unlockListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                Boolean locked = snapshot.getValue(Boolean.class);
                if (locked == null || !locked) {
                    finish();
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {}
        };
        FirebaseDatabase.getInstance().getReference("devices/" + deviceId + "/locked")
                .addValueEventListener(unlockListener);
    }

    @Override
    protected void onPause() {
        super.onPause();
        // Re-launch ourselves if the user somehow leaves (e.g. Home button, recent apps)
        // Check Firebase to see if still locked before re-launching
        FirebaseDatabase.getInstance().getReference("devices/" + deviceId + "/locked")
                .addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snapshot) {
                        Boolean locked = snapshot.getValue(Boolean.class);
                        if (locked != null && locked) {
                            Intent relaunch = new Intent(LockScreenActivity.this, LockScreenActivity.class);
                            relaunch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                                    | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
                            relaunch.putExtra("message", "This device has been remotely locked.");
                            startActivity(relaunch);
                        }
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {}
                });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (unlockListener != null) {
            FirebaseDatabase.getInstance().getReference("devices/" + deviceId + "/locked")
                    .removeEventListener(unlockListener);
        }
    }

    @Override
    public void onBackPressed() {
        // Block back button
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        // Block back and recent apps keys
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_APP_SWITCH) {
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus) {
            try {
                sendBroadcast(new Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS));
            } catch (Exception e) {
                // Blocked on Android 12+
            }
        }
    }
}
