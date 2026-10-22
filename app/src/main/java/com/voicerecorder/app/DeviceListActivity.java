package com.voicerecorder.app;

import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.cardview.widget.CardView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class DeviceListActivity extends AppCompatActivity {

    private static final int PIN_REQUEST = 200;

    private final List<String> deviceIds = new ArrayList<>();
    private final List<Map<String, Object>> deviceStatuses = new ArrayList<>();
    private RecyclerView.Adapter<?> adapter;
    private boolean initialized = false;
    private ValueEventListener devicesListener;
    private DatabaseReference devicesRef;

    // Update components
    private AppUpdater appUpdater;
    private CardView cardUpdate;
    private TextView tvUpdateVersion, tvUpdateNotes, tvDownloadStatus, tvVersionInfo;
    private Button btnDownloadUpdate, btnDismissUpdate;
    private View layoutDownloadProgress;
    private ProgressBar progressDownload;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
    }

    @Override
    protected void onResume() {
        super.onResume();
        AdminSession.get().onAdminScreenResumed();
        AdminSession.get().setCurrentActivity(this);
        
        if (!AdminSession.get().isAuthenticated()) {
            if (!initialized) {
                // First time - need to authenticate
                authenticate();
            } else {
                // Already initialized - show PIN overlay to re-auth
                AdminSession.get().requestReauth(this,
                    () -> {
                        // Success - continue normally, re-attach listener
                        AdminSession.get().clearPendingReauth();
                        reattachDevicesListener();
                    },
                    () -> {
                        // Cancel - go back
                        finish();
                    }
                );
            }
        } else if (!initialized) {
            initDeviceList();
        } else {
            // Already initialized and authenticated, re-attach listener
            reattachDevicesListener();
        }
    }

    private void reattachDevicesListener() {
        if (devicesRef != null && devicesListener != null) {
            devicesRef.addValueEventListener(devicesListener);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PIN_REQUEST) {
            if (resultCode == RESULT_OK) {
                initDeviceList();
            } else {
                finish();
            }
        } else if (requestCode == AdminSession.REQUEST_REAUTH) {
            AdminSession.get().handleReauthResult(resultCode);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        AdminSession.get().onAdminScreenPaused();
        // Detach devices listener when not visible to save resources
        if (devicesRef != null && devicesListener != null) {
            devicesRef.removeEventListener(devicesListener);
        }
    }

    private void authenticate() {
        FirebaseDatabase.getInstance().getReference("admin/pin_hash")
                .addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snapshot) {
                        String masterHash = snapshot.getValue(String.class);
                        Intent intent = new Intent(DeviceListActivity.this, PinActivity.class);
                        intent.putExtra("mode", masterHash == null ? PinActivity.MODE_SET : PinActivity.MODE_VERIFY);
                        startActivityForResult(intent, PIN_REQUEST);
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                        Toast.makeText(DeviceListActivity.this, "Connection failed: " + error.getMessage(), Toast.LENGTH_LONG).show();
                        finish();
                    }
                });
    }

    @SuppressWarnings("unchecked")
    private void initDeviceList() {
        initialized = true;
        setContentView(R.layout.activity_device_list);
        setTitle("🛡 Devices");

        findViewById(R.id.btnChangePin).setOnClickListener(v -> {
            Intent intent = new Intent(this, PinActivity.class);
            intent.putExtra("mode", PinActivity.MODE_CHANGE_VERIFY);
            startActivity(intent);
        });

        // Setup update UI
        setupUpdateUI();

        RecyclerView rv = findViewById(R.id.rvDevices);
        rv.setLayoutManager(new LinearLayoutManager(this));

        adapter = new RecyclerView.Adapter<DeviceViewHolder>() {
            @NonNull
            @Override
            public DeviceViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
                View v = LayoutInflater.from(parent.getContext())
                        .inflate(R.layout.item_device, parent, false);
                return new DeviceViewHolder(v);
            }

            @Override
            public void onBindViewHolder(@NonNull DeviceViewHolder holder, int position) {
                String deviceId = deviceIds.get(position);
                Map<String, Object> status = deviceStatuses.get(position);

                String nickname = status.containsKey("nickname") ? (String) status.get("nickname") : null;
                String model = status.containsKey("model") ? (String) status.get("model") : null;
                String displayName = nickname != null ? nickname : (model != null ? model : deviceId);
                holder.tvName.setText(displayName);

                String state = "unknown";
                if (status.containsKey("status") && status.get("status") instanceof Map) {
                    Map<String, Object> statusMap = (Map<String, Object>) status.get("status");
                    if (statusMap.containsKey("state")) {
                        state = (String) statusMap.get("state");
                    }
                }

                if (nickname == null || model == null) {
                    holder.tvState.setText(state);
                } else {
                    holder.tvState.setText(model + " • " + state);
                }
                boolean online = "online".equals(state) || "streaming".equals(state)
                        || "fetching_location".equals(state);
                holder.tvDot.setText(online ? "🟢" : "🔴");

                holder.itemView.setOnClickListener(v -> {
                    Intent intent = new Intent(DeviceListActivity.this, AdminActivity.class);
                    intent.putExtra("device_id", deviceId);
                    intent.putExtra("device_name", displayName);
                    startActivity(intent);
                });

                holder.itemView.setOnLongClickListener(v -> {
                    showDeviceOptionsDialog(deviceId, displayName);
                    return true;
                });
            }

            @Override
            public int getItemCount() { return deviceIds.size(); }
        };
        rv.setAdapter(adapter);

        devicesRef = FirebaseDatabase.getInstance().getReference("devices");
        devicesListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                deviceIds.clear();
                deviceStatuses.clear();
                for (DataSnapshot child : snapshot.getChildren()) {
                    deviceIds.add(child.getKey());
                    Map<String, Object> data = (Map<String, Object>) child.getValue();
                    deviceStatuses.add(data != null ? data : new java.util.HashMap<>());
                }
                adapter.notifyDataSetChanged();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {}
        };
        devicesRef.addValueEventListener(devicesListener);
    }

    // ==================== AUTO UPDATE ====================

    private void setupUpdateUI() {
        appUpdater = new AppUpdater(this);

        cardUpdate = findViewById(R.id.cardUpdate);
        tvUpdateVersion = findViewById(R.id.tvUpdateVersion);
        tvUpdateNotes = findViewById(R.id.tvUpdateNotes);
        tvDownloadStatus = findViewById(R.id.tvDownloadStatus);
        tvVersionInfo = findViewById(R.id.tvVersionInfo);
        btnDownloadUpdate = findViewById(R.id.btnDownloadUpdate);
        btnDismissUpdate = findViewById(R.id.btnDismissUpdate);
        layoutDownloadProgress = findViewById(R.id.layoutDownloadProgress);
        progressDownload = findViewById(R.id.progressDownload);

        // Show current version
        tvVersionInfo.setText("v" + appUpdater.getCurrentVersion());

        // Long press version to force check for updates
        tvVersionInfo.setOnLongClickListener(v -> {
            Toast.makeText(this, "Checking for updates...", Toast.LENGTH_SHORT).show();
            checkForUpdates();
            return true;
        });

        btnDismissUpdate.setOnClickListener(v -> cardUpdate.setVisibility(View.GONE));

        btnDownloadUpdate.setOnClickListener(v -> {
            // Check if we can install packages
            if (!appUpdater.canInstallPackages()) {
                new AlertDialog.Builder(this)
                        .setTitle("Permission Required")
                        .setMessage("To install updates, you need to allow installing from this app.")
                        .setPositiveButton("Open Settings", (d, w) -> appUpdater.requestInstallPermission())
                        .setNegativeButton("Cancel", null)
                        .show();
                return;
            }
            startDownload();
        });

        // Check for updates
        checkForUpdates();
    }

    private void checkForUpdates() {
        appUpdater.checkForUpdate(new AppUpdater.UpdateCheckListener() {
            @Override
            public void onUpdateAvailable(String newVersion, String currentVersion, String releaseNotes) {
                cardUpdate.setVisibility(View.VISIBLE);
                tvUpdateVersion.setText("v" + currentVersion + " → v" + newVersion);

                // Truncate release notes for display
                String notes = releaseNotes;
                if (notes.length() > 100) {
                    notes = notes.substring(0, 97) + "...";
                }
                tvUpdateNotes.setText(notes);

                // Reset UI state
                btnDownloadUpdate.setVisibility(View.VISIBLE);
                btnDismissUpdate.setVisibility(View.VISIBLE);
                layoutDownloadProgress.setVisibility(View.GONE);
            }

            @Override
            public void onNoUpdateAvailable(String currentVersion) {
                cardUpdate.setVisibility(View.GONE);
            }

            @Override
            public void onError(String message) {
                // Silent failure
            }
        });
    }

    private void startDownload() {
        btnDownloadUpdate.setVisibility(View.GONE);
        btnDismissUpdate.setVisibility(View.GONE);
        layoutDownloadProgress.setVisibility(View.VISIBLE);
        progressDownload.setProgress(0);
        tvDownloadStatus.setText("Starting download...");

        appUpdater.downloadAndInstall(new AppUpdater.DownloadListener() {
            @Override
            public void onDownloadStarted() {
                tvDownloadStatus.setText("Downloading...");
            }

            @Override
            public void onDownloadProgress(int percent) {
                progressDownload.setProgress(percent);
                tvDownloadStatus.setText("Downloading... " + percent + "%");
            }

            @Override
            public void onDownloadComplete(File apkFile) {
                tvDownloadStatus.setText("Download complete! Installing...");
                progressDownload.setProgress(100);
            }

            @Override
            public void onDownloadFailed(String error) {
                tvDownloadStatus.setText("Failed: " + error);
                btnDownloadUpdate.setVisibility(View.VISIBLE);
                btnDismissUpdate.setVisibility(View.VISIBLE);
                Toast.makeText(DeviceListActivity.this, "Download failed: " + error, Toast.LENGTH_LONG).show();
            }
        });
    }

    // ==================== DEVICE MANAGEMENT ====================

    private void showDeviceOptionsDialog(String deviceId, String currentName) {
        String[] options = {"✏️ Set Nickname", "🗑️ Delete Device"};
        
        new AlertDialog.Builder(this)
                .setTitle(currentName)
                .setItems(options, (dialog, which) -> {
                    if (which == 0) {
                        showNicknameDialog(deviceId, currentName);
                    } else if (which == 1) {
                        showDeleteConfirmDialog(deviceId, currentName);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showNicknameDialog(String deviceId, String currentName) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setText(currentName);
        input.setSelectAllOnFocus(true);
        input.setPadding(48, 32, 48, 16);

        new AlertDialog.Builder(this)
                .setTitle("Set Nickname")
                .setMessage("Device ID: " + deviceId)
                .setView(input)
                .setPositiveButton("Save", (d, w) -> {
                    String nickname = input.getText().toString().trim();
                    if (!nickname.isEmpty()) {
                        FirebaseDatabase.getInstance().getReference("devices/" + deviceId + "/nickname")
                                .setValue(nickname);
                        Toast.makeText(this, "Nickname saved", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNeutralButton("Clear", (d, w) -> {
                    FirebaseDatabase.getInstance().getReference("devices/" + deviceId + "/nickname")
                            .removeValue();
                    Toast.makeText(this, "Nickname removed", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showDeleteConfirmDialog(String deviceId, String displayName) {
        new AlertDialog.Builder(this)
                .setTitle("🗑️ Delete Device")
                .setMessage("Are you sure you want to delete \"" + displayName + "\"?\n\nThis will remove all data for this device including:\n• Location history\n• Recordings\n• Photos\n• Notifications\n\nThis action cannot be undone.")
                .setPositiveButton("Delete", (d, w) -> deleteDevice(deviceId, displayName))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void deleteDevice(String deviceId, String displayName) {
        FirebaseDatabase.getInstance().getReference("devices/" + deviceId)
                .removeValue()
                .addOnSuccessListener(aVoid -> {
                    Toast.makeText(this, "Device \"" + displayName + "\" deleted", Toast.LENGTH_SHORT).show();
                })
                .addOnFailureListener(e -> {
                    Toast.makeText(this, "Failed to delete: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (devicesRef != null && devicesListener != null) {
            devicesRef.removeEventListener(devicesListener);
        }
    }

    static class DeviceViewHolder extends RecyclerView.ViewHolder {
        TextView tvName, tvState, tvDot;
        DeviceViewHolder(View v) {
            super(v);
            tvName = v.findViewById(R.id.tvDeviceName);
            tvState = v.findViewById(R.id.tvDeviceState);
            tvDot = v.findViewById(R.id.tvStatusDot);
        }
    }
}
