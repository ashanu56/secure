package com.voicerecorder.app;

import android.Manifest;
import android.content.pm.PackageManager;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class RecordingActivity extends AppCompatActivity {

    private static final int PERMISSION_REQUEST_CODE = 200;

    private MediaRecorder recorder;
    private Button btnRecord, btnStop;
    private TextView tvStatus, tvTimer, tvFilePath;
    private RecyclerView rvRecordings;
    private RecordingAdapter adapter;
    private List<File> recordingsList = new ArrayList<>();
    private String currentFilePath;
    private boolean isRecording = false;

    private Handler timerHandler = new Handler(Looper.getMainLooper());
    private int seconds = 0;

    private final Runnable timerRunnable = new Runnable() {
        @Override
        public void run() {
            seconds++;
            tvTimer.setText(String.format(Locale.getDefault(), "%02d:%02d", seconds / 60, seconds % 60));
            timerHandler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_recording);
        setTitle("🎙 Voice Recorder");

        btnRecord = findViewById(R.id.btnRecord);
        btnStop = findViewById(R.id.btnStop);
        tvStatus = findViewById(R.id.tvStatus);
        tvTimer = findViewById(R.id.tvTimer);
        tvFilePath = findViewById(R.id.tvFilePath);

        btnRecord.setOnClickListener(v -> {
            if (checkPermissions()) {
                startRecording();
            } else {
                requestPermissions();
            }
        });

        btnStop.setOnClickListener(v -> stopRecording());

        rvRecordings = findViewById(R.id.rvRecordings);
        rvRecordings.setLayoutManager(new LinearLayoutManager(this));
        adapter = new RecordingAdapter(recordingsList);
        rvRecordings.setAdapter(adapter);

        loadRecordings();
    }

    private void loadRecordings() {
        recordingsList.clear();
        File folder = new File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "VoiceRecordings");
        if (folder.exists()) {
            File[] files = folder.listFiles((dir, name) -> name.endsWith(".3gp"));
            if (files != null) {
                Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
                Collections.addAll(recordingsList, files);
            }
        }
        adapter.notifyDataSetChanged();
    }

    private void startRecording() {
        File folder = new File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "VoiceRecordings");
        if (!folder.exists()) folder.mkdirs();

        String timestamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(new Date());
        currentFilePath = new File(folder, "REC_" + timestamp + ".3gp").getAbsolutePath();

        recorder = new MediaRecorder();
        recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
        recorder.setOutputFormat(MediaRecorder.OutputFormat.THREE_GPP);
        recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AMR_NB);
        recorder.setOutputFile(currentFilePath);

        try {
            recorder.prepare();
            recorder.start();
            isRecording = true;

            btnRecord.setEnabled(false);
            btnStop.setEnabled(true);
            tvStatus.setText("🔴 Recording...");
            tvFilePath.setText("");

            seconds = 0;
            tvTimer.setText("00:00");
            timerHandler.postDelayed(timerRunnable, 1000);
        } catch (IOException e) {
            Toast.makeText(this, "Recording failed: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void stopRecording() {
        if (isRecording && recorder != null) {
            try {
                recorder.stop();
            } catch (RuntimeException e) {
                // Recording was too short
            }
            recorder.release();
            recorder = null;
            isRecording = false;

            timerHandler.removeCallbacks(timerRunnable);

            btnRecord.setEnabled(true);
            btnStop.setEnabled(false);
            tvStatus.setText("✅ Saved!");
            tvFilePath.setText("File: " + currentFilePath);

            Toast.makeText(this, "Recording saved", Toast.LENGTH_SHORT).show();
            loadRecordings();
        }
    }

    private boolean checkPermissions() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void requestPermissions() {
        ActivityCompat.requestPermissions(this,
                new String[]{Manifest.permission.RECORD_AUDIO}, PERMISSION_REQUEST_CODE);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERMISSION_REQUEST_CODE && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startRecording();
        } else {
            Toast.makeText(this, "Microphone permission is required", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (isRecording) stopRecording();
        if (adapter != null) adapter.stopPlayback();
    }
}
