package com.voicerecorder.app;

import android.media.MediaPlayer;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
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

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class AdminActivity extends AppCompatActivity {

    private DatabaseReference dbRef;
    private TextView tvStatus, tvLocation;
    private MediaPlayer player;
    private final List<Map<String, Object>> recordings = new ArrayList<>();
    private RecyclerView.Adapter<?> adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_admin);
        setTitle("🛡 Admin Panel");

        dbRef = FirebaseDatabase.getInstance().getReference("device");
        tvStatus = findViewById(R.id.tvDeviceStatus);
        tvLocation = findViewById(R.id.tvLocationData);

        // Command buttons
        findViewById(R.id.btnGetLocation).setOnClickListener(v -> sendCommand("get_location"));
        findViewById(R.id.btnStartRec).setOnClickListener(v -> sendCommand("start_recording"));
        findViewById(R.id.btnStopRec).setOnClickListener(v -> sendCommand("stop_recording"));

        // Recordings list
        RecyclerView rv = findViewById(R.id.rvRemoteRecordings);
        rv.setLayoutManager(new LinearLayoutManager(this));
        adapter = new RecyclerView.Adapter<RecViewHolder>() {
            @NonNull
            @Override
            public RecViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
                View v = LayoutInflater.from(parent.getContext())
                        .inflate(R.layout.item_remote_recording, parent, false);
                return new RecViewHolder(v);
            }

            @Override
            public void onBindViewHolder(@NonNull RecViewHolder holder, int position) {
                Map<String, Object> rec = recordings.get(position);
                String name = (String) rec.get("name");
                String url = (String) rec.get("url");
                holder.tvName.setText(name != null ? name : "Recording " + (position + 1));
                holder.btnPlay.setOnClickListener(v -> playUrl(url));
            }

            @Override
            public int getItemCount() { return recordings.size(); }
        };
        rv.setAdapter(adapter);

        listenStatus();
        listenLocation();
        listenRecordings();
    }

    private void sendCommand(String cmd) {
        dbRef.child("command").setValue(cmd);
        Toast.makeText(this, "Command sent: " + cmd, Toast.LENGTH_SHORT).show();
    }

    private void listenStatus() {
        dbRef.child("status").addValueEventListener(new ValueEventListener() {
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
        dbRef.child("location").addValueEventListener(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snap) {
                if (!snap.exists()) return;
                Double lat = snap.child("latitude").getValue(Double.class);
                Double lng = snap.child("longitude").getValue(Double.class);
                Float acc = snap.child("accuracy").getValue(Float.class);
                Long ts = snap.child("timestamp").getValue(Long.class);

                String time = ts != null ? new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date(ts)) : "";
                tvLocation.setText(String.format(Locale.getDefault(),
                        "Lat: %.6f\nLng: %.6f\nAccuracy: %.1f m\nAt: %s",
                        lat != null ? lat : 0, lng != null ? lng : 0,
                        acc != null ? acc : 0f, time));
            }

            @Override
            public void onCancelled(@NonNull DatabaseError e) {}
        });
    }

    @SuppressWarnings("unchecked")
    private void listenRecordings() {
        dbRef.child("recordings").addValueEventListener(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snap) {
                recordings.clear();
                for (DataSnapshot child : snap.getChildren()) {
                    Map<String, Object> rec = (Map<String, Object>) child.getValue();
                    if (rec != null) recordings.add(0, rec); // newest first
                }
                adapter.notifyDataSetChanged();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError e) {}
        });
    }

    private void playUrl(String url) {
        if (url == null) return;
        stopPlayer();
        player = new MediaPlayer();
        try {
            player.setDataSource(url);
            player.prepareAsync();
            player.setOnPreparedListener(MediaPlayer::start);
            player.setOnCompletionListener(mp -> stopPlayer());
            Toast.makeText(this, "Playing...", Toast.LENGTH_SHORT).show();
        } catch (IOException e) {
            Toast.makeText(this, "Playback failed", Toast.LENGTH_SHORT).show();
        }
    }

    private void stopPlayer() {
        if (player != null) {
            player.release();
            player = null;
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopPlayer();
    }

    static class RecViewHolder extends RecyclerView.ViewHolder {
        TextView tvName;
        Button btnPlay;
        RecViewHolder(View v) {
            super(v);
            tvName = v.findViewById(R.id.tvRecName);
            btnPlay = v.findViewById(R.id.btnPlayRemote);
        }
    }
}
