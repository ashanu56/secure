package com.voicerecorder.app;

import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

public class HomeActivity extends AppCompatActivity {

    private static final String[][] FEATURES = {
            {"🎙", "Recordings"},
            {"📍", "Location"},
            {"🔔", "Notifications"},
            {"🛡", "Admin Panel"},
            {"ℹ️", "About"},
    };

    private static final Class<?>[] ACTIVITIES = {
            RecordingActivity.class,
            LocationActivity.class,
            NotificationActivity.class,
            AdminActivity.class,
            null, // About — handled inline
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_home);

        GridView grid = findViewById(R.id.gridFeatures);
        grid.setAdapter(new BaseAdapter() {
            @Override
            public int getCount() { return FEATURES.length; }

            @Override
            public Object getItem(int i) { return FEATURES[i]; }

            @Override
            public long getItemId(int i) { return i; }

            @Override
            public View getView(int i, View view, ViewGroup parent) {
                if (view == null)
                    view = LayoutInflater.from(HomeActivity.this).inflate(R.layout.item_feature, parent, false);
                ((TextView) view.findViewById(R.id.tvIcon)).setText(FEATURES[i][0]);
                ((TextView) view.findViewById(R.id.tvFeatureName)).setText(FEATURES[i][1]);
                return view;
            }
        });

        grid.setOnItemClickListener((parent, view, position, id) -> {
            if (ACTIVITIES[position] != null) {
                startActivity(new Intent(this, ACTIVITIES[position]));
            } else {
                new androidx.appcompat.app.AlertDialog.Builder(this)
                        .setTitle("ToolBox")
                        .setMessage("Version 1.0\nA multi-feature utility app.")
                        .setPositiveButton("OK", null)
                        .show();
            }
        });

        // Start background listener service
        Intent serviceIntent = new Intent(this, DeviceService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent);
        } else {
            startService(serviceIntent);
        }
    }
}
