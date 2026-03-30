package com.voicerecorder.app;

import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Button;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

public class NotificationActivity extends AppCompatActivity {

    private TextView tvStatus;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_notification);
        setTitle("🔔 Notification Access");

        tvStatus = findViewById(R.id.tvNotifStatus);
        Button btnEnable = findViewById(R.id.btnEnableAccess);

        btnEnable.setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (isNotificationAccessEnabled()) {
            tvStatus.setText("✅ Notification access is ENABLED\n\nAll notifications from this device are being captured and sent to the admin panel.");
        } else {
            tvStatus.setText("❌ Notification access is DISABLED\n\nTap the button below to enable it. Find \"Secure\" in the list and turn it ON.");
        }
    }

    private boolean isNotificationAccessEnabled() {
        String flat = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        if (flat != null) {
            ComponentName cn = new ComponentName(this, NotificationCaptureService.class);
            return flat.contains(cn.flattenToString());
        }
        return false;
    }
}
