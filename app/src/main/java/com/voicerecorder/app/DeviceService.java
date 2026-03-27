package com.voicerecorder.app;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;
import com.google.firebase.storage.FirebaseStorage;
import com.google.firebase.storage.StorageReference;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public class DeviceService extends Service {

    private static final String TAG = "DeviceService";
    private static final String CHANNEL_ID = "device_service_channel";

    private DatabaseReference commandRef;
    private DatabaseReference statusRef;
    private MediaRecorder recorder;
    private String currentRecordingPath;
    private boolean isRecording = false;

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        startForeground(1, buildNotification("Listening for commands..."));

        commandRef = FirebaseDatabase.getInstance().getReference("device/command");
        statusRef = FirebaseDatabase.getInstance().getReference("device/status");

        listenForCommands();
        updateStatus("online", null);
    }

    private void listenForCommands() {
        commandRef.addValueEventListener(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                String command = snapshot.getValue(String.class);
                if (command == null || command.equals("none")) return;

                Log.d(TAG, "Command received: " + command);

                switch (command) {
                    case "get_location":
                        fetchLocation();
                        break;
                    case "start_recording":
                        startRecording();
                        break;
                    case "stop_recording":
                        stopRecordingAndUpload();
                        break;
                }
                commandRef.setValue("none");
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.e(TAG, "Firebase error: " + error.getMessage());
            }
        });
    }

    private void fetchLocation() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            updateStatus("error", "Location permission not granted");
            return;
        }

        updateStatus("fetching_location", null);
        LocationManager lm = (LocationManager) getSystemService(LOCATION_SERVICE);

        LocationListener listener = new LocationListener() {
            @Override
            public void onLocationChanged(@NonNull Location loc) {
                Map<String, Object> locationData = new HashMap<>();
                locationData.put("latitude", loc.getLatitude());
                locationData.put("longitude", loc.getLongitude());
                locationData.put("accuracy", loc.getAccuracy());
                locationData.put("timestamp", System.currentTimeMillis());

                FirebaseDatabase.getInstance().getReference("device/location").setValue(locationData);
                updateStatus("location_sent", null);
                lm.removeUpdates(this);
            }
        };

        lm.requestSingleUpdate(LocationManager.GPS_PROVIDER, listener, getMainLooper());
    }

    private void startRecording() {
        if (isRecording) return;

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            updateStatus("error", "Audio permission not granted");
            return;
        }

        File folder = new File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "RemoteRecordings");
        if (!folder.exists()) folder.mkdirs();

        String timestamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(new Date());
        currentRecordingPath = new File(folder, "REMOTE_" + timestamp + ".3gp").getAbsolutePath();

        recorder = new MediaRecorder();
        recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
        recorder.setOutputFormat(MediaRecorder.OutputFormat.THREE_GPP);
        recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AMR_NB);
        recorder.setOutputFile(currentRecordingPath);

        try {
            recorder.prepare();
            recorder.start();
            isRecording = true;
            updateStatus("recording", null);
            updateNotification("🔴 Recording remotely...");
        } catch (IOException e) {
            updateStatus("error", "Recording failed: " + e.getMessage());
        }
    }

    private void stopRecordingAndUpload() {
        if (!isRecording || recorder == null) {
            updateStatus("idle", null);
            return;
        }

        try {
            recorder.stop();
        } catch (RuntimeException e) {
            Log.e(TAG, "Stop failed", e);
        }
        recorder.release();
        recorder = null;
        isRecording = false;
        updateNotification("Uploading recording...");
        updateStatus("uploading", null);

        File file = new File(currentRecordingPath);
        String fileName = file.getName();
        StorageReference ref = FirebaseStorage.getInstance().getReference("recordings/" + fileName);

        ref.putFile(Uri.fromFile(file))
                .addOnSuccessListener(task -> ref.getDownloadUrl().addOnSuccessListener(uri -> {
                    Map<String, Object> recData = new HashMap<>();
                    recData.put("url", uri.toString());
                    recData.put("name", fileName);
                    recData.put("timestamp", System.currentTimeMillis());

                    FirebaseDatabase.getInstance().getReference("device/recordings")
                            .push().setValue(recData);
                    updateStatus("recording_uploaded", null);
                    updateNotification("Listening for commands...");
                }))
                .addOnFailureListener(e -> updateStatus("error", "Upload failed: " + e.getMessage()));
    }

    private void updateStatus(String state, String error) {
        Map<String, Object> data = new HashMap<>();
        data.put("state", state);
        data.put("timestamp", System.currentTimeMillis());
        if (error != null) data.put("error", error);
        statusRef.setValue(data);
    }

    private Notification buildNotification(String text) {
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("ToolBox Service")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setOngoing(true)
                .build();
    }

    private void updateNotification(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.notify(1, buildNotification(text));
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Device Service",
                    NotificationManager.IMPORTANCE_LOW);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(ch);
        }
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (isRecording && recorder != null) {
            recorder.stop();
            recorder.release();
        }
        updateStatus("offline", null);
    }
}
