package com.voicerecorder.app;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.net.Uri;
import android.os.Bundle;
import android.util.Base64;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class AdminActivity extends AppCompatActivity {

    private String deviceId;
    private DatabaseReference deviceRef;
    private TextView tvStatus, tvLocation;
    private View layoutLocationButtons, cardLiveListen;
    private double lastLat, lastLng;
    private boolean hasLocation = false;
    private boolean isListening = false;

    private AudioTrack audioTrack;
    private ValueEventListener streamListener;
    private DatabaseReference streamRef;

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
        layoutLocationButtons = findViewById(R.id.layoutLocationButtons);
        cardLiveListen = findViewById(R.id.cardLiveListen);

        // Location buttons
        findViewById(R.id.btnCopyLocation).setOnClickListener(v -> {
            if (!hasLocation) return;
            String coords = lastLat + "," + lastLng;
            ClipboardManager clip = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            clip.setPrimaryClip(ClipData.newPlainText("location", coords));
            Toast.makeText(this, "Copied: " + coords, Toast.LENGTH_SHORT).show();
        });

        findViewById(R.id.btnOpenMaps).setOnClickListener(v -> {
            if (!hasLocation) return;
            String uri = "geo:" + lastLat + "," + lastLng + "?q=" + lastLat + "," + lastLng;
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(uri)));
        });

        // Commands
        findViewById(R.id.btnGetLocation).setOnClickListener(v -> sendCommand("get_location"));

        // Live Listen
        findViewById(R.id.btnLiveListen).setOnClickListener(v -> startLiveListening());
        findViewById(R.id.btnStopListen).setOnClickListener(v -> stopLiveListening());

        // Notifications
        findViewById(R.id.btnViewNotifications).setOnClickListener(v -> {
            Intent intent = new Intent(this, NotificationListActivity.class);
            intent.putExtra("device_id", deviceId);
            startActivity(intent);
        });

        listenStatus();
        listenLocation();
    }

    private void sendCommand(String cmd) {
        deviceRef.child("command").setValue(cmd);
        Toast.makeText(this, "Command sent: " + cmd, Toast.LENGTH_SHORT).show();
    }

    private void startLiveListening() {
        if (isListening) return;
        isListening = true;

        // Send command to start streaming
        sendCommand("start_stream");

        // Show live listen card
        cardLiveListen.setVisibility(View.VISIBLE);

        // Init AudioTrack for playback
        int sampleRate = 8000;
        int bufferSize = AudioTrack.getMinBufferSize(sampleRate,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);

        audioTrack = new AudioTrack(AudioManager.STREAM_MUSIC, sampleRate,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                bufferSize, AudioTrack.MODE_STREAM);
        audioTrack.play();

        // Listen for audio chunks
        streamRef = deviceRef.child("audio_stream/chunk");
        streamListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!snapshot.exists() || !isListening) return;
                String encoded = snapshot.child("data").getValue(String.class);
                if (encoded == null) return;

                try {
                    byte[] pcm = Base64.decode(encoded, Base64.NO_WRAP);
                    if (audioTrack != null && audioTrack.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) {
                        audioTrack.write(pcm, 0, pcm.length);
                    }
                } catch (Exception e) {
                    // Skip bad chunk
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {}
        };
        streamRef.addValueEventListener(streamListener);
    }

    private void stopLiveListening() {
        if (!isListening) return;
        isListening = false;

        // Send stop command
        sendCommand("stop_stream");

        // Remove listener
        if (streamRef != null && streamListener != null) {
            streamRef.removeEventListener(streamListener);
        }

        // Stop AudioTrack
        if (audioTrack != null) {
            try {
                audioTrack.stop();
            } catch (Exception e) {}
            audioTrack.release();
            audioTrack = null;
        }

        cardLiveListen.setVisibility(View.GONE);
    }

    private void listenStatus() {
        deviceRef.child("status").addValueEventListener(new ValueEventListener() {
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
        });
    }

    private void listenLocation() {
        deviceRef.child("location").addValueEventListener(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snap) {
                if (!snap.exists()) return;
                Double lat = snap.child("latitude").getValue(Double.class);
                Double lng = snap.child("longitude").getValue(Double.class);
                Float acc = snap.child("accuracy").getValue(Float.class);
                String provider = snap.child("provider").getValue(String.class);
                Long ts = snap.child("timestamp").getValue(Long.class);

                if (lat != null && lng != null) {
                    lastLat = lat;
                    lastLng = lng;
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
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        AdminSession.get().onAdminScreenResumed();
        if (!AdminSession.get().isAuthenticated()) {
            finish(); // Kick back to device list which will ask for PIN
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        AdminSession.get().onAdminScreenPaused();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (isListening) stopLiveListening();
    }
}
