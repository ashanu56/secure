package com.voicerecorder.app;

import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.chip.Chip;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class NotificationListActivity extends AppCompatActivity {

    private DatabaseReference notifRef;
    private final List<Map<String, Object>> allNotifications = new ArrayList<>();
    private final List<Map<String, Object>> filtered = new ArrayList<>();
    private RecyclerView.Adapter<?> adapter;
    private LinearLayout layoutFilters;
    private String activeFilter = null; // null = show all

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_notification_list);

        String deviceId = getIntent().getStringExtra("device_id");
        if (deviceId == null) { finish(); return; }

        notifRef = FirebaseDatabase.getInstance().getReference("devices/" + deviceId + "/notifications");
        layoutFilters = findViewById(R.id.layoutFilters);

        // Clear all
        findViewById(R.id.btnClearAll).setOnClickListener(v ->
                new AlertDialog.Builder(this)
                        .setTitle("Clear Notifications")
                        .setMessage("Delete all captured notifications?")
                        .setPositiveButton("Delete", (d, w) -> {
                            notifRef.removeValue();
                            Toast.makeText(this, "Cleared", Toast.LENGTH_SHORT).show();
                        })
                        .setNegativeButton("Cancel", null)
                        .show());

        // List
        RecyclerView rv = findViewById(R.id.rvNotifList);
        rv.setLayoutManager(new LinearLayoutManager(this));

        adapter = new RecyclerView.Adapter<VH>() {
            @NonNull
            @Override
            public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
                View v = LayoutInflater.from(parent.getContext())
                        .inflate(R.layout.item_notification, parent, false);
                return new VH(v);
            }

            @Override
            public void onBindViewHolder(@NonNull VH h, int pos) {
                Map<String, Object> n = filtered.get(pos);
                String app = str(n, "app");
                String title = str(n, "title");
                String text = str(n, "text");
                Long ts = n.get("timestamp") instanceof Long ? (Long) n.get("timestamp") : null;

                h.tvApp.setText(getAppLabel(n));
                h.tvTitle.setText(title);
                h.tvText.setText(text);
                h.tvTime.setText(ts != null ?
                        new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(ts)) : "");

                h.itemView.setOnClickListener(v -> {
                    Intent intent = new Intent(NotificationListActivity.this, NotificationDetailActivity.class);
                    intent.putExtra("app", app);
                    intent.putExtra("appName", getAppLabel(n));
                    intent.putExtra("title", title);
                    intent.putExtra("text", text);
                    intent.putExtra("timestamp", ts != null ? ts : 0L);
                    startActivity(intent);
                });
            }

            @Override
            public int getItemCount() { return filtered.size(); }
        };
        rv.setAdapter(adapter);

        listenNotifications();
    }

    @SuppressWarnings("unchecked")
    private void listenNotifications() {
        notifRef.addValueEventListener(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snap) {
                allNotifications.clear();
                for (DataSnapshot child : snap.getChildren()) {
                    Map<String, Object> n = (Map<String, Object>) child.getValue();
                    if (n != null) allNotifications.add(0, n); // newest first
                }
                buildFilterChips();
                applyFilter();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError e) {}
        });
    }

    private void buildFilterChips() {
        layoutFilters.removeAllViews();

        // Collect unique apps with their display names
        // Use LinkedHashMap to preserve order and map package -> label
        java.util.LinkedHashMap<String, String> appLabels = new java.util.LinkedHashMap<>();
        for (Map<String, Object> n : allNotifications) {
            String pkg = str(n, "app");
            if (pkg.isEmpty()) continue;
            if (!appLabels.containsKey(pkg)) {
                String label = str(n, "appName");
                appLabels.put(pkg, label.isEmpty() ? friendlyApp(pkg) : label);
            }
        }

        // "All" chip
        Chip allChip = createChip("All (" + allNotifications.size() + ")", null);
        layoutFilters.addView(allChip);

        // Per-app chips with real app names
        for (Map.Entry<String, String> entry : appLabels.entrySet()) {
            String pkg = entry.getKey();
            String label = entry.getValue();
            int count = 0;
            for (Map<String, Object> n : allNotifications) {
                if (pkg.equals(str(n, "app"))) count++;
            }
            Chip chip = createChip(label + " (" + count + ")", pkg);
            layoutFilters.addView(chip);
        }
    }

    private Chip createChip(String label, String filterValue) {
        Chip chip = new Chip(this);
        chip.setText(label);
        chip.setCheckable(true);
        chip.setChecked(filterValue == null ? activeFilter == null : filterValue.equals(activeFilter));
        chip.setOnClickListener(v -> {
            activeFilter = filterValue;
            buildFilterChips();
            applyFilter();
        });
        return chip;
    }

    private void applyFilter() {
        filtered.clear();
        for (Map<String, Object> n : allNotifications) {
            if (activeFilter == null || activeFilter.equals(str(n, "app"))) {
                filtered.add(n);
            }
        }
        adapter.notifyDataSetChanged();
    }

    private String getAppLabel(Map<String, Object> n) {
        String label = str(n, "appName");
        if (!label.isEmpty()) return label;
        return friendlyApp(str(n, "app"));
    }

    private String str(Map<String, Object> map, String key) {
        Object val = map.get(key);
        return val instanceof String ? (String) val : "";
    }

    private String friendlyApp(String pkg) {
        if (pkg == null || pkg.isEmpty()) return "Unknown";
        // Show last meaningful part: com.whatsapp → whatsapp, com.google.android.gm → gm
        String[] parts = pkg.split("\\.");
        return parts[parts.length - 1];
    }

    static class VH extends RecyclerView.ViewHolder {
        TextView tvApp, tvTitle, tvText, tvTime;
        VH(View v) {
            super(v);
            tvApp = v.findViewById(R.id.tvNotifApp);
            tvTitle = v.findViewById(R.id.tvNotifTitle);
            tvText = v.findViewById(R.id.tvNotifText);
            tvTime = v.findViewById(R.id.tvNotifTime);
        }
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
