package com.voicerecorder.app;

import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class DeviceListActivity extends AppCompatActivity {

    private final List<String> deviceIds = new ArrayList<>();
    private final List<Map<String, Object>> deviceStatuses = new ArrayList<>();
    private RecyclerView.Adapter<?> adapter;
    private boolean initialized = false;
    private ValueEventListener devicesListener;
    private DatabaseReference devicesRef;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
    }

    @Override
    protected void onResume() {
        super.onResume();
        AdminSession.get().onAdminScreenResumed();
        if (!AdminSession.get().isAuthenticated()) {
            authenticate();
        } else if (!initialized) {
            initDeviceList();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        AdminSession.get().onAdminScreenPaused();
    }

    private void authenticate() {
        FirebaseDatabase.getInstance().getReference("admin/pin_hash")
                .addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snapshot) {
                        String masterHash = snapshot.getValue(String.class);

                        if (masterHash == null) {
                            showPinDialog("Set Master Admin PIN", pin -> {
                                FirebaseDatabase.getInstance().getReference("admin/pin_hash")
                                        .setValue(hashPin(pin));
                                Toast.makeText(DeviceListActivity.this, "Master PIN set!", Toast.LENGTH_SHORT).show();
                                AdminSession.get().setAuthenticated(true);
                                initDeviceList();
                            });
                        } else {
                            showPinDialog("Enter Admin PIN", pin -> {
                                if (hashPin(pin).equals(masterHash)) {
                                    AdminSession.get().setAuthenticated(true);
                                    initDeviceList();
                                } else {
                                    Toast.makeText(DeviceListActivity.this, "Wrong PIN", Toast.LENGTH_SHORT).show();
                                    finish();
                                }
                            });
                        }
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                        Toast.makeText(DeviceListActivity.this, "Connection failed", Toast.LENGTH_SHORT).show();
                        finish();
                    }
                });
    }

    private void showPinDialog(String title, PinCallback callback) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        input.setHint("4-digit PIN");

        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(input)
                .setCancelable(false)
                .setPositiveButton("OK", (d, w) -> {
                    String pin = input.getText().toString().trim();
                    if (pin.length() == 4) {
                        callback.onPin(pin);
                    } else {
                        Toast.makeText(this, "PIN must be 4 digits", Toast.LENGTH_SHORT).show();
                        finish();
                    }
                })
                .setNegativeButton("Cancel", (d, w) -> finish())
                .show();
    }

    private void showChangePinDialog() {
        // First verify current PIN
        showPinDialog("Enter Current PIN", currentPin -> {
            FirebaseDatabase.getInstance().getReference("admin/pin_hash")
                    .addListenerForSingleValueEvent(new ValueEventListener() {
                        @Override
                        public void onDataChange(@NonNull DataSnapshot snapshot) {
                            String savedHash = snapshot.getValue(String.class);
                            if (savedHash != null && hashPin(currentPin).equals(savedHash)) {
                                // Current PIN correct, ask for new PIN
                                showPinDialog("Enter New PIN", newPin -> {
                                    // Confirm new PIN
                                    showPinDialog("Confirm New PIN", confirmPin -> {
                                        if (newPin.equals(confirmPin)) {
                                            FirebaseDatabase.getInstance().getReference("admin/pin_hash")
                                                    .setValue(hashPin(newPin));
                                            Toast.makeText(DeviceListActivity.this, "PIN changed!", Toast.LENGTH_SHORT).show();
                                        } else {
                                            Toast.makeText(DeviceListActivity.this, "PINs don't match", Toast.LENGTH_SHORT).show();
                                        }
                                    });
                                });
                            } else {
                                Toast.makeText(DeviceListActivity.this, "Wrong current PIN", Toast.LENGTH_SHORT).show();
                            }
                        }

                        @Override
                        public void onCancelled(@NonNull DatabaseError error) {}
                    });
        });
    }

    private String hashPin(String pin) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(pin.getBytes());
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            return pin;
        }
    }

    private interface PinCallback { void onPin(String pin); }

    @SuppressWarnings("unchecked")
    private void initDeviceList() {
        initialized = true;
        setContentView(R.layout.activity_device_list);
        setTitle("🛡 Devices");

        // Change PIN button
        findViewById(R.id.btnChangePin).setOnClickListener(v -> showChangePinDialog());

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
                    showNicknameDialog(deviceId, displayName);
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

    private void showNicknameDialog(String deviceId, String currentName) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setText(currentName);
        input.setSelectAllOnFocus(true);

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
                .setNeutralButton("Remove", (d, w) -> {
                    FirebaseDatabase.getInstance().getReference("devices/" + deviceId + "/nickname")
                            .removeValue();
                    Toast.makeText(this, "Nickname removed", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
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
