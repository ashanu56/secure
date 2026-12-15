package com.voicerecorder.app;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.net.Uri;
import android.os.Bundle;
import android.util.Base64;
import android.util.Log;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.google.android.material.switchmaterial.SwitchMaterial;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public class AdminActivity extends AppCompatActivity {

    private String deviceId;
    private DatabaseReference deviceRef;
    private TextView tvStatus, tvLocation, tvBattery;
    private View layoutLocationButtons, cardLiveListen;
    private double lastLat, lastLng;
    private boolean hasLocation = false;
    private boolean isListening = false;
    private boolean isRinging = false;
    private boolean isLocked = false;
    private boolean isTracking = false;
    private boolean isStealth = false;

    private AudioTrack audioTrack;
    private ValueEventListener streamListener;
    private DatabaseReference streamRef;

    // Track all listeners for cleanup
    private ValueEventListener statusListener;
    private ValueEventListener locationListener;
    private ValueEventListener batteryListener;
    private ValueEventListener proximityListener;
    private boolean listenersAttached = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        deviceId = getIntent().getStringExtra("device_id");
        String deviceName = getIntent().getStringExtra("device_name");

        if (deviceId == null) {
            Toast.makeText(this, "No device selected", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        setContentView(R.layout.activity_admin);
        setTitle("🛡 " + (deviceName != null ? deviceName : deviceId));

        deviceRef = FirebaseDatabase.getInstance().getReference("devices/" + deviceId);
        tvStatus = findViewById(R.id.tvDeviceStatus);
        tvLocation = findViewById(R.id.tvLocationData);
        tvBattery = findViewById(R.id.tvBattery);
        layoutLocationButtons = findViewById(R.id.layoutLocationButtons);
        cardLiveListen = findViewById(R.id.cardLiveListen);

        // Location
        findViewById(R.id.btnGetLocation).setOnClickListener(v -> sendCommand("get_location"));
        findViewById(R.id.btnCopyLocation).setOnClickListener(v -> {
            if (!hasLocation) return;
            String coords = lastLat + "," + lastLng;
            ClipboardManager clip = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            clip.setPrimaryClip(ClipData.newPlainText("location", coords));
            Toast.makeText(this, "Copied: " + coords, Toast.LENGTH_SHORT).show();
        });
        findViewById(R.id.btnOpenMaps).setOnClickListener(v -> {
            if (!hasLocation) return;
            startActivity(new Intent(Intent.ACTION_VIEW,
                    Uri.parse("geo:" + lastLat + "," + lastLng + "?q=" + lastLat + "," + lastLng)));
        });

        // Live Listen
        findViewById(R.id.btnLiveListen).setOnClickListener(v -> startLiveListening());
        findViewById(R.id.btnStopListen).setOnClickListener(v -> stopLiveListening());

        // Ring
        findViewById(R.id.btnRing).setOnClickListener(v -> {
            if (!isRinging) {
                sendCommand("ring");
                isRinging = true;
                ((android.widget.Button) v).setText("🔕 Stop Ring");
            } else {
                sendCommand("stop_ring");
                isRinging = false;
                ((android.widget.Button) v).setText("🔔 Ring");
            }
        });

        // Lock
        findViewById(R.id.btnLock).setOnClickListener(v -> {
            if (!isLocked) {
                new AlertDialog.Builder(this)
                        .setTitle("Lock Device")
                        .setMessage("This will lock the remote device with a full-screen overlay.")
                        .setPositiveButton("Lock", (d, w) -> {
                            sendCommand("lock");
                            isLocked = true;
                            ((android.widget.Button) v).setText("🔓 Unlock");
                        })
                        .setNegativeButton("Cancel", null)
                        .show();
            } else {
                sendCommand("unlock");
                isLocked = false;
                ((android.widget.Button) v).setText("🔒 Lock");
            }
        });

        // Camera
        findViewById(R.id.btnPhotos).setOnClickListener(v -> {
            Intent intent = new Intent(this, PhotoListActivity.class);
            intent.putExtra("device_id", deviceId);
            startActivity(intent);
        });

        // Live Tracking
        findViewById(R.id.btnTrack).setOnClickListener(v -> {
            if (!isTracking) {
                sendCommand("start_tracking");
                isTracking = true;
                ((android.widget.Button) v).setText("⏹ Stop Track");
            } else {
                sendCommand("stop_tracking");
                isTracking = false;
                ((android.widget.Button) v).setText("📡 Live Track");
            }
        });

        // Stealth
        findViewById(R.id.btnStealth).setOnClickListener(v -> {
            if (!isStealth) {
                new AlertDialog.Builder(this)
                        .setTitle("Enable Stealth")
                        .setMessage("This will hide the app from the device's app drawer. The service will keep running.")
                        .setPositiveButton("Hide", (d, w) -> {
                            sendCommand("stealth_on");
                            isStealth = true;
                            ((android.widget.Button) v).setText("👁 Show App");
                        })
                        .setNegativeButton("Cancel", null)
                        .show();
            } else {
                sendCommand("stealth_off");
                isStealth = false;
                ((android.widget.Button) v).setText("👻 Stealth");
            }
        });

        // Notifications
        findViewById(R.id.btnViewNotifications).setOnClickListener(v -> {
            Intent intent = new Intent(this, NotificationListActivity.class);
            intent.putExtra("device_id", deviceId);
            startActivity(intent);
        });

        // Notification sync toggle
        SwitchMaterial switchNotif = findViewById(R.id.switchNotifSync);
        deviceRef.child("notif_sync_enabled").addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                Boolean enabled = snapshot.getValue(Boolean.class);
                switchNotif.setChecked(enabled == null || enabled);
            }
            @Override
            public void onCancelled(@NonNull DatabaseError error) {}
        });
        switchNotif.setOnCheckedChangeListener((btn, isChecked) -> {
            deviceRef.child("notif_sync_enabled").setValue(isChecked);
            Toast.makeText(this, isChecked ? "Notification sync ON" : "Notification sync OFF", Toast.LENGTH_SHORT).show();
        });

        // Live Video
        findViewById(R.id.btnLiveVideo).setOnClickListener(v -> {
            // Send FCM wake push before opening live video
            wakeRemoteDevice();
            Intent intent = new Intent(this, LiveVideoActivity.class);
            intent.putExtra("device_id", deviceId);
            startActivity(intent);
        });

        // Terminal
        findViewById(R.id.btnTerminal).setOnClickListener(v -> {
            Intent intent = new Intent(this, TerminalActivity.class);
            intent.putExtra("device_id", deviceId);
            startActivity(intent);
        });

        // App Manager
        findViewById(R.id.btnAppManager).setOnClickListener(v -> {
            Intent intent = new Intent(this, AppManagerActivity.class);
            intent.putExtra("device_id", deviceId);
            startActivity(intent);
        });

        // File Browser
        findViewById(R.id.btnFileBrowser).setOnClickListener(v -> {
            Intent intent = new Intent(this, FileBrowserActivity.class);
            intent.putExtra("device_id", deviceId);
            startActivity(intent);
        });

        setupSmsWakeKeyword();
        setupProximityAlert();

        // Wake remote device on admin panel open
        wakeRemoteDevice();
        
        // Note: listeners are attached in onResume() for proper lifecycle management
    }

    // ==================== SMS WAKE KEYWORD ====================

    private static final String DEFAULT_SMS_KEYWORD = "#WAKE#";

    private void setupSmsWakeKeyword() {
        TextView tvKeyword = findViewById(R.id.tvSmsKeyword);

        // Load current keyword from Firebase and display it
        deviceRef.child("sms_wake_keyword").addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                String keyword = snapshot.getValue(String.class);
                if (keyword == null || keyword.trim().isEmpty()) {
                    keyword = DEFAULT_SMS_KEYWORD;
                }
                tvKeyword.setText(keyword);
            }
            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                tvKeyword.setText(DEFAULT_SMS_KEYWORD);
            }
        });

        // Change button — show dialog with current keyword pre-filled
        findViewById(R.id.btnEditSmsKeyword).setOnClickListener(v -> {
            android.widget.EditText input = new android.widget.EditText(this);
            input.setHint("Enter wake keyword");
            input.setText(tvKeyword.getText().toString());
            input.setSingleLine(true);
            input.setPadding(40, 20, 40, 20);
            input.selectAll();

            new AlertDialog.Builder(this)
                    .setTitle("SMS Wake Keyword")
                    .setMessage("Device wakes when it receives an SMS containing this keyword. The SMS is silently deleted from inbox.")
                    .setView(input)
                    .setPositiveButton("Save", (d, w) -> {
                        String newKeyword = input.getText().toString().trim();
                        if (newKeyword.isEmpty()) {
                            Toast.makeText(this, "Keyword cannot be empty", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        // Save to Firebase
                        deviceRef.child("sms_wake_keyword").setValue(newKeyword)
                                .addOnSuccessListener(unused -> {
                                    tvKeyword.setText(newKeyword);
                                    Toast.makeText(this, "Keyword saved: " + newKeyword, Toast.LENGTH_SHORT).show();
                                })
                                .addOnFailureListener(e ->
                                        Toast.makeText(this, "Failed to save: " + e.getMessage(), Toast.LENGTH_SHORT).show());
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
        });
    }

    // ==================== PROXIMITY ALERT ====================

    private void setupProximityAlert() {
        SwitchMaterial switchProximity = findViewById(R.id.switchProximity);
        TextView tvProximityStatus = findViewById(R.id.tvProximityStatus);

        // Load current state
        deviceRef.child("proximity_alert/enabled").addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                Boolean enabled = snapshot.getValue(Boolean.class);
                switchProximity.setChecked(enabled != null && enabled);
            }
            @Override
            public void onCancelled(@NonNull DatabaseError error) {}
        });

        switchProximity.setOnCheckedChangeListener((btn, isChecked) -> {
            deviceRef.child("proximity_alert/enabled").setValue(isChecked);
            Toast.makeText(this, isChecked ? "Proximity alert ON" : "Proximity alert OFF", Toast.LENGTH_SHORT).show();
        });

        // Set my location button
        findViewById(R.id.btnSetProximity).setOnClickListener(v -> {
            if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_FINE_LOCATION)
                    != PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Location permission needed", Toast.LENGTH_SHORT).show();
                return;
            }

            // Ask for radius
            android.widget.EditText input = new android.widget.EditText(this);
            input.setHint("Radius in meters (e.g. 100)");
            input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            input.setText("100");
            input.setPadding(40, 20, 40, 20);

            new AlertDialog.Builder(this)
                    .setTitle("Set Proximity Radius")
                    .setMessage("Alert when device is within this distance (meters):")
                    .setView(input)
                    .setPositiveButton("Set", (d, w) -> {
                        String radiusStr = input.getText().toString().trim();
                        int radius = 100;
                        try { radius = Integer.parseInt(radiusStr); } catch (Exception e) {}
                        if (radius < 10) radius = 10;

                        Map<String, Object> data = new HashMap<>();
                        data.put("enabled", true);
                        data.put("radius", radius);
                        deviceRef.child("proximity_alert").setValue(data);
                        switchProximity.setChecked(true);
                        Toast.makeText(this, "Proximity alert set: " + radius + "m", Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
        });

        // Listen for proximity status - store listener for cleanup
        proximityListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!snapshot.exists()) return;
                Boolean isClose = snapshot.child("is_close").getValue(Boolean.class);
                Long distance = snapshot.child("distance_meters").getValue(Long.class);
                if (isClose != null && distance != null) {
                    if (isClose) {
                        tvProximityStatus.setText("⚠️ DEVICE IS NEARBY! (" + distance + "m away)");
                        tvProximityStatus.setTextColor(0xFFE74C3C);
                    } else {
                        tvProximityStatus.setText("Device is " + distance + "m away");
                        tvProximityStatus.setTextColor(0xFF888888);
                    }
                }
            }
            @Override
            public void onCancelled(@NonNull DatabaseError error) {}
        };
        deviceRef.child("proximity_status").addValueEventListener(proximityListener);
    }

    private void wakeRemoteDevice() {
        // Write a wake ping to Firebase — the device's command listener will pick it up
        // Also triggers FCM if the device has the token registered
        deviceRef.child("wake_ping").setValue(System.currentTimeMillis());
    }

    private void sendCommand(String cmd) {
        deviceRef.child("command").setValue(cmd);
        Toast.makeText(this, "Command sent: " + cmd, Toast.LENGTH_SHORT).show();
    }

    // ==================== LIVE LISTEN ====================

    private void startLiveListening() {
        if (isListening) return;
        isListening = true;
        sendCommand("start_stream");
        cardLiveListen.setVisibility(View.VISIBLE);

        try {
            int sampleRate = 8000;
            int bufferSize = AudioTrack.getMinBufferSize(sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (bufferSize <= 0) bufferSize = 4096;
            audioTrack = new AudioTrack(AudioManager.STREAM_MUSIC, sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize, AudioTrack.MODE_STREAM);
            audioTrack.play();
        } catch (Exception e) {
            Log.e("AdminActivity", "AudioTrack init failed: " + e.getMessage());
            isListening = false;
            cardLiveListen.setVisibility(View.GONE);
            return;
        }

        streamRef = deviceRef.child("audio_stream/chunk");
        streamListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!snapshot.exists() || !isListening) return;
                String encoded = snapshot.child("data").getValue(String.class);
                if (encoded == null) return;
                try {
                    byte[] pcm = Base64.decode(encoded, Base64.NO_WRAP);
                    if (audioTrack != null && audioTrack.getPlayState() == AudioTrack.PLAYSTATE_PLAYING)
                        audioTrack.write(pcm, 0, pcm.length);
                } catch (Exception e) {}
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {}
        };
        streamRef.addValueEventListener(streamListener);
    }

    private void stopLiveListening() {
        if (!isListening) return;
        isListening = false;
        sendCommand("stop_stream");
        try { if (streamRef != null && streamListener != null) streamRef.removeEventListener(streamListener); } catch (Exception e) {}
        if (audioTrack != null) {
            try { audioTrack.stop(); } catch (Exception e) {}
            try { audioTrack.release(); } catch (Exception e) {}
            audioTrack = null;
        }
        cardLiveListen.setVisibility(View.GONE);
    }

    // ==================== LISTENERS ====================

    private void attachListeners() {
        if (listenersAttached) return;
        listenersAttached = true;
        listenStatus();
        listenLocation();
        listenBattery();
    }

    private void detachListeners() {
        if (!listenersAttached) return;
        listenersAttached = false;
        
        if (statusListener != null) {
            deviceRef.child("status").removeEventListener(statusListener);
            statusListener = null;
        }
        if (locationListener != null) {
            deviceRef.child("location").removeEventListener(locationListener);
            locationListener = null;
        }
        if (batteryListener != null) {
            deviceRef.child("battery").removeEventListener(batteryListener);
            batteryListener = null;
        }
        if (proximityListener != null) {
            deviceRef.child("proximity_status").removeEventListener(proximityListener);
            proximityListener = null;
        }
    }

    private void listenStatus() {
        statusListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snap) {
                if (!snap.exists()) { tvStatus.setText("No data"); return; }
                String state = snap.child("state").getValue(String.class);
                Long ts = snap.child("timestamp").getValue(Long.class);
                String time = ts != null ? new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date(ts)) : "";
                String error = snap.child("error").getValue(String.class);
                String display = "● " + (state != null ? state : "unknown") + "  (" + time + ")";
                if (error != null) display += "\n⚠ " + error;
                tvStatus.setText(display);
            }

            @Override
            public void onCancelled(@NonNull DatabaseError e) {}
        };
        deviceRef.child("status").addValueEventListener(statusListener);
    }

    private void listenLocation() {
        locationListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snap) {
                if (!snap.exists()) return;
                Double lat = snap.child("latitude").getValue(Double.class);
                Double lng = snap.child("longitude").getValue(Double.class);
                Float acc = snap.child("accuracy").getValue(Float.class);
                String provider = snap.child("provider").getValue(String.class);
                Long ts = snap.child("timestamp").getValue(Long.class);

                if (lat != null && lng != null) {
                    lastLat = lat; lastLng = lng;
                    hasLocation = true;
                    layoutLocationButtons.setVisibility(View.VISIBLE);
                }

                String time = ts != null ? new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date(ts)) : "";
                tvLocation.setText(String.format(Locale.getDefault(),
                        "Lat: %.6f\nLng: %.6f\nAccuracy: %.1f m\nProvider: %s\nAt: %s",
                        lat != null ? lat : 0, lng != null ? lng : 0,
                        acc != null ? acc : 0f,
                        provider != null ? provider : "unknown", time));
            }

            @Override
            public void onCancelled(@NonNull DatabaseError e) {}
        };
        deviceRef.child("location").addValueEventListener(locationListener);
    }

    private void listenBattery() {
        batteryListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snap) {
                if (!snap.exists()) return;
                Long level = snap.child("level").getValue(Long.class);
                Boolean charging = snap.child("charging").getValue(Boolean.class);
                String icon = (charging != null && charging) ? "⚡" : "🔋";
                tvBattery.setText(icon + " Battery: " + (level != null ? level + "%" : "--")
                        + (charging != null && charging ? " (Charging)" : ""));
            }

            @Override
            public void onCancelled(@NonNull DatabaseError e) {}
        };
        deviceRef.child("battery").addValueEventListener(batteryListener);
    }

    // ==================== LIFECYCLE ====================

    @Override
    protected void onResume() {
        super.onResume();
        AdminSession.get().onAdminScreenResumed();
        AdminSession.get().setCurrentActivity(this);
        
        if (!AdminSession.get().isAuthenticated()) {
            // Show PIN overlay instead of finishing
            AdminSession.get().requestReauth(this, 
                () -> {
                    // Success - continue normally
                    AdminSession.get().clearPendingReauth();
                    attachListeners();
                },
                () -> {
                    // Cancel - go back
                    finish();
                }
            );
        } else {
            attachListeners();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == AdminSession.REQUEST_REAUTH) {
            AdminSession.get().handleReauthResult(resultCode);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        AdminSession.get().onAdminScreenPaused();
        // Detach listeners when activity is not visible to save resources
        detachListeners();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        detachListeners();
        if (isListening) stopLiveListening();
    }
}
