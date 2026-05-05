package com.voicerecorder.app;

import android.content.Intent;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

public class FCMService extends FirebaseMessagingService {

    private static final String TAG = "FCMService";

    @Override
    public void onMessageReceived(@NonNull RemoteMessage message) {
        Log.d(TAG, "FCM message received, ensuring DeviceService is alive");
        startDeviceService();
    }

    @Override
    public void onNewToken(@NonNull String token) {
        Log.d(TAG, "FCM token: " + token);
        // Save token to Firebase so admin can send pushes
        try {
            String deviceId = Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID);
            FirebaseDatabase.getInstance().getReference("devices/" + deviceId + "/fcm_token").setValue(token);
        } catch (Exception e) {
            Log.e(TAG, "Failed to save FCM token: " + e.getMessage());
        }
    }

    private void startDeviceService() {
        // Try direct start
        try {
            Intent intent = new Intent(this, DeviceService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent);
            } else {
                startService(intent);
            }
        } catch (Exception e) {
            // Fallback to WorkManager
            try {
                OneTimeWorkRequest work = new OneTimeWorkRequest.Builder(ServiceRestartWorker.class).build();
                WorkManager.getInstance(this).enqueue(work);
            } catch (Exception e2) {
                Log.e(TAG, "All restart methods failed");
            }
        }
    }
}
