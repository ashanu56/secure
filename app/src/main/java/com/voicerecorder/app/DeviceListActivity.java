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

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PIN_REQUEST) {
            if (resultCode == RESULT_OK) {
                initDeviceList();
            } else {
                finish();
            }
        }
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
