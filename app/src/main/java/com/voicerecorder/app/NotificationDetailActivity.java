package com.voicerecorder.app;

import android.os.Bundle;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class NotificationDetailActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_notification_detail);
        setTitle("Notification Detail");

        String app = getIntent().getStringExtra("app");
        String appName = getIntent().getStringExtra("appName");
        String title = getIntent().getStringExtra("title");
        String text = getIntent().getStringExtra("text");
        long timestamp = getIntent().getLongExtra("timestamp", 0);

        String displayApp = (appName != null && !appName.isEmpty()) ? appName : (app != null ? app : "Unknown");
        ((TextView) findViewById(R.id.tvDetailApp)).setText(displayApp);
        ((TextView) findViewById(R.id.tvDetailTitle)).setText(title != null ? title : "No title");
        ((TextView) findViewById(R.id.tvDetailText)).setText(text != null ? text : "No content");
        ((TextView) findViewById(R.id.tvDetailTime)).setText(timestamp > 0 ?
                new SimpleDateFormat("dd MMM yyyy, hh:mm:ss a", Locale.getDefault()).format(new Date(timestamp))
                : "Unknown time");
    }

    @Override
    protected void onResume() {
        super.onResume();
        AdminSession.get().onAdminScreenResumed();
        if (!AdminSession.get().isAuthenticated()) {
            finish();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        AdminSession.get().onAdminScreenPaused();
    }
}
