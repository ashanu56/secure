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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class NotificationListActivity extends AppCompatActivity {

    private String deviceId;
    private DatabaseReference notifRef;
    private DatabaseReference blockedRef;
    private ValueEventListener notifListener;
    private final List<Map<String, Object>> allNotifications = new ArrayList<>();
    private final List<Map<String, Object>> filtered = new ArrayList<>();
    private final Set<String> blockedApps = new HashSet<>();
    private NotifAdapter adapter;
    private LinearLayout layoutFilters;
    private String activeFilter = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_notification_list);

        deviceId = getIntent().getStringExtra("device_id");
        if (deviceId == null) { finish(); return; }

        notifRef = FirebaseDatabase.getInstance().getReference("devices/" + deviceId + "/notifications");
        blockedRef = FirebaseDatabase.getInstance().getReference("devices/" + deviceId + "/blocked_notif_apps");

        layoutFilters = findViewById(R.id.layoutFilters);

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

        findViewById(R.id.btnManageBlocked).setOnClickListener(v -> showBlockedAppsDialog());

        RecyclerView rv = findViewById(R.id.rvNotifList);
        rv.setLayoutManager(new LinearLayoutManager(this));
        adapter = new NotifAdapter();
        rv.setAdapter(adapter);

        fetchBlockedApps();
        listenNotifications();
    }

    // One-time fetch of blocked apps (no real-time listener)
    private void fetchBlockedApps() {
        blockedRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                blockedApps.clear();
                for (DataSnapshot child : snapshot.getChildren()) {
                    Boolean val = child.getValue(Boolean.class);
                    if (val != null && val) blockedApps.add(decodeKey(child.getKey()));
                }
                refreshUI();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {}
        });
    }

    private void listenNotifications() {
        notifListener = new ValueEventListener() {
            @Override
            @SuppressWarnings("unchecked")
            public void onDataChange(@NonNull DataSnapshot snap) {
                allNotifications.clear();
                for (DataSnapshot child : snap.getChildren()) {
                    Object val = child.getValue();
                    if (val instanceof Map) {
                        allNotifications.add(0, (Map<String, Object>) val);
                    }
                }
                refreshUI();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError e) {}
        };
        notifRef.addValueEventListener(notifListener);
    }

    private void refreshUI() {
        buildFilterChips();
        applyFilter();
    }

    private void buildFilterChips() {
        layoutFilters.removeAllViews();

        LinkedHashMap<String, String> appLabels = collectAppLabels();

        Chip allChip = makeChip("All (" + allNotifications.size() + ")", null, false);
        layoutFilters.addView(allChip);

        for (Map.Entry<String, String> entry : appLabels.entrySet()) {
            String pkg = entry.getKey();
            String label = entry.getValue();
            boolean blocked = blockedApps.contains(pkg);
            int count = 0;
            for (Map<String, Object> n : allNotifications) {
                if (pkg.equals(str(n, "app"))) count++;
            }
            Chip chip = makeChip(label + " (" + count + ")" + (blocked ? " 🚫" : ""), pkg, blocked);
            layoutFilters.addView(chip);
        }
    }

    private Chip makeChip(String label, String filterValue, boolean blocked) {
        Chip chip = new Chip(this);
        chip.setText(label);
        chip.setCheckable(true);
        chip.setChecked(filterValue == null ? activeFilter == null : filterValue.equals(activeFilter));
        if (blocked) chip.setAlpha(0.5f);

        chip.setOnClickListener(v -> {
            activeFilter = filterValue;
            buildFilterChips();
            applyFilter();
        });

        if (filterValue != null) {
            final String pkg = filterValue;
            chip.setOnLongClickListener(v -> {
                String appLabel = label.replaceAll(" \\(\\d+\\).*", "");
                promptBlockToggle(pkg, appLabel, blocked);
                return true;
            });
        }
        return chip;
    }

    private void promptBlockToggle(String pkg, String appLabel, boolean currentlyBlocked) {
        String action = currentlyBlocked ? "Unblock" : "Block";
        new AlertDialog.Builder(this)
                .setTitle(action + " " + appLabel + "?")
                .setMessage(currentlyBlocked
                        ? "Resume syncing notifications from " + appLabel + "."
                        : "Stop syncing future notifications from " + appLabel + ".")
                .setPositiveButton(action, (d, w) -> {
                    String key = encodeKey(pkg);
                    if (currentlyBlocked) {
                        blockedApps.remove(pkg);
                        blockedRef.child(key).removeValue();
                    } else {
                        blockedApps.add(pkg);
                        blockedRef.child(key).setValue(true);
                    }
                    refreshUI();
                    Toast.makeText(this, action + "ed: " + appLabel, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showBlockedAppsDialog() {
        LinkedHashMap<String, String> allApps = collectAppLabels();
        // Include blocked apps with no notification history
        Set<String> blockedCopy = new HashSet<>(blockedApps);
        for (String pkg : blockedCopy) {
            if (!allApps.containsKey(pkg)) {
                allApps.put(pkg, friendlyApp(pkg) + "  (no history)");
            }
        }

        if (allApps.isEmpty()) {
            Toast.makeText(this, "No apps to manage yet", Toast.LENGTH_SHORT).show();
            return;
        }

        final ArrayList<String> pkgList = new ArrayList<>(allApps.keySet());
        final CharSequence[] labels = new CharSequence[pkgList.size()];
        final boolean[] syncing = new boolean[pkgList.size()];

        for (int i = 0; i < pkgList.size(); i++) {
            labels[i] = allApps.get(pkgList.get(i));
            syncing[i] = !blockedCopy.contains(pkgList.get(i));
        }

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Manage App Sync (✓ = syncing)")
                .setMultiChoiceItems(labels, syncing, (d, which, isChecked) -> {
                    syncing[which] = isChecked;
                })
                .setPositiveButton("Done", null)
                .setNegativeButton("Cancel", null)
                .create();

        dialog.setOnShowListener(dialogInterface -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                dialog.dismiss();
                saveBlockedState(pkgList, syncing);
            });
        });

        dialog.show();
    }

    private void saveBlockedState(ArrayList<String> pkgList, boolean[] syncing) {
        blockedApps.clear();
        for (int i = 0; i < pkgList.size(); i++) {
            String pkg = pkgList.get(i);
            String key = encodeKey(pkg);
            if (!syncing[i]) {
                blockedApps.add(pkg);
                blockedRef.child(key).setValue(true);
            } else {
                blockedRef.child(key).setValue(null);
            }
        }
        refreshUI();
        Toast.makeText(this, "Updated", Toast.LENGTH_SHORT).show();
    }

    private LinkedHashMap<String, String> collectAppLabels() {
        LinkedHashMap<String, String> appLabels = new LinkedHashMap<>();
        for (Map<String, Object> n : allNotifications) {
            String pkg = str(n, "app");
            if (pkg.isEmpty()) continue;
            if (!appLabels.containsKey(pkg)) {
                String label = str(n, "appName");
                appLabels.put(pkg, label.isEmpty() ? friendlyApp(pkg) : label);
            }
        }
        return appLabels;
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
        String[] parts = pkg.split("\\.");
        return parts[parts.length - 1];
    }

    // Firebase paths cannot contain '.', encode/decode package names
    private static String encodeKey(String key) {
        return key.replace(".", "_DOT_");
    }

    private static String decodeKey(String key) {
        return key.replace("_DOT_", ".");
    }

    // ==================== ADAPTER ====================

    class NotifAdapter extends RecyclerView.Adapter<NotifAdapter.VH> {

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
            boolean blocked = blockedApps.contains(app);
            String appLabel = getAppLabel(n);

            h.tvApp.setText(appLabel + (blocked ? "  🚫" : ""));
            h.tvTitle.setText(title);
            h.tvText.setText(text);
            h.tvTime.setText(ts != null ?
                    new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(ts)) : "");
            h.itemView.setAlpha(blocked ? 0.5f : 1.0f);

            h.itemView.setOnClickListener(v -> {
                Intent intent = new Intent(NotificationListActivity.this, NotificationDetailActivity.class);
                intent.putExtra("app", app);
                intent.putExtra("appName", appLabel);
                intent.putExtra("title", title);
                intent.putExtra("text", text);
                intent.putExtra("timestamp", ts != null ? ts : 0L);
                startActivity(intent);
            });

            h.itemView.setOnLongClickListener(v -> {
                promptBlockToggle(app, appLabel, blocked);
                return true;
            });
        }

        @Override
        public int getItemCount() { return filtered.size(); }

        class VH extends RecyclerView.ViewHolder {
            TextView tvApp, tvTitle, tvText, tvTime;
            VH(View v) {
                super(v);
                tvApp = v.findViewById(R.id.tvNotifApp);
                tvTitle = v.findViewById(R.id.tvNotifTitle);
                tvText = v.findViewById(R.id.tvNotifText);
                tvTime = v.findViewById(R.id.tvNotifTime);
            }
        }
    }

    // ==================== LIFECYCLE ====================

    @Override
    protected void onResume() {
        super.onResume();
        AdminSession.get().onAdminScreenResumed();
        if (!AdminSession.get().isAuthenticated()) finish();
        // Re-fetch blocked state when coming back
        fetchBlockedApps();
    }

    @Override
    protected void onPause() {
        super.onPause();
        AdminSession.get().onAdminScreenPaused();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (notifListener != null) notifRef.removeEventListener(notifListener);
    }
}
