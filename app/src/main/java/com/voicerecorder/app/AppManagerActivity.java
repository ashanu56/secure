package com.voicerecorder.app;

import android.app.ActivityManager;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class AppManagerActivity extends AppCompatActivity {

    private String deviceId;
    private DatabaseReference deviceRef;
    private List<AppItem> apps = new ArrayList<>();
    private AppAdapter adapter;
    private ValueEventListener appsListener;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_app_manager);

        deviceId = getIntent().getStringExtra("device_id");
        if (deviceId == null) { finish(); return; }

        setTitle("📱 App Manager");

        deviceRef = FirebaseDatabase.getInstance().getReference("devices/" + deviceId);

        RecyclerView rv = findViewById(R.id.rvApps);
        rv.setLayoutManager(new LinearLayoutManager(this));
        adapter = new AppAdapter();
        rv.setAdapter(adapter);

        findViewById(R.id.btnRefresh).setOnClickListener(v -> requestAppList());

        // Listen for app list from device
        appsListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!snapshot.exists()) return;
                apps.clear();
                for (DataSnapshot child : snapshot.getChildren()) {
                    String pkg = child.getKey().replace("_DOT_", ".");
                    String name = child.child("name").getValue(String.class);
                    Boolean running = child.child("running").getValue(Boolean.class);
                    if (name != null) {
                        apps.add(new AppItem(pkg, name, running != null && running));
                    }
                }
                Collections.sort(apps, (a, b) -> a.name.compareToIgnoreCase(b.name));
                adapter.notifyDataSetChanged();
                findViewById(R.id.tvEmpty).setVisibility(apps.isEmpty() ? View.VISIBLE : View.GONE);
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {}
        };
        deviceRef.child("user_apps").addValueEventListener(appsListener);

        // Request app list on open
        requestAppList();
    }

    private void requestAppList() {
        Toast.makeText(this, "Fetching apps...", Toast.LENGTH_SHORT).show();
        deviceRef.child("command").setValue("list_user_apps");
    }

    static class AppItem {
        String pkg, name;
        boolean running;
        AppItem(String pkg, String name, boolean running) {
            this.pkg = pkg;
            this.name = name;
            this.running = running;
        }
    }

    class AppAdapter extends RecyclerView.Adapter<AppAdapter.VH> {
        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_app_manager, parent, false);
            return new VH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int pos) {
            AppItem app = apps.get(pos);
            h.tvName.setText(app.name);
            h.tvPkg.setText(app.pkg);

            if (app.running) {
                h.tvStatus.setText("● Running");
                h.tvStatus.setTextColor(0xFF4CAF50);
                h.btnAction.setText("Stop");
                h.btnAction.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFFE74C3C));
            } else {
                h.tvStatus.setText("○ Stopped");
                h.tvStatus.setTextColor(0xFF999999);
                h.btnAction.setText("Open");
                h.btnAction.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFF4CAF50));
            }

            h.btnAction.setOnClickListener(v -> {
                if (app.running) {
                    deviceRef.child("command").setValue("close:" + app.pkg);
                    Toast.makeText(AppManagerActivity.this, "Closing " + app.name, Toast.LENGTH_SHORT).show();
                } else {
                    deviceRef.child("command").setValue("open:" + app.pkg);
                    Toast.makeText(AppManagerActivity.this, "Opening " + app.name, Toast.LENGTH_SHORT).show();
                }
                // Refresh after delay
                h.btnAction.postDelayed(() -> requestAppList(), 2000);
            });
        }

        @Override
        public int getItemCount() { return apps.size(); }

        class VH extends RecyclerView.ViewHolder {
            TextView tvName, tvPkg, tvStatus;
            Button btnAction;
            VH(View v) {
                super(v);
                tvName = v.findViewById(R.id.tvAppName);
                tvPkg = v.findViewById(R.id.tvAppPkg);
                tvStatus = v.findViewById(R.id.tvAppStatus);
                btnAction = v.findViewById(R.id.btnAppAction);
            }
        }
    }

    @Override
    protected void onDestroy() {
        if (appsListener != null) deviceRef.child("user_apps").removeEventListener(appsListener);
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        AdminSession.get().onAdminScreenResumed();
        if (!AdminSession.get().isAuthenticated()) finish();
    }

    @Override
    protected void onPause() {
        super.onPause();
        AdminSession.get().onAdminScreenPaused();
    }
}
