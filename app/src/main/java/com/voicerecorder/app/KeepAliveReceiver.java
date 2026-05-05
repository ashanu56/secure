package com.voicerecorder.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

public class KeepAliveReceiver extends BroadcastReceiver {

    private static final String TAG = "KeepAliveReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        // Try direct start
        try {
            Intent service = new Intent(context, DeviceService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(service);
            } else {
                context.startService(service);
            }
        } catch (Exception e) {
            // Fallback to WorkManager
            try {
                OneTimeWorkRequest work = new OneTimeWorkRequest.Builder(ServiceRestartWorker.class).build();
                WorkManager.getInstance(context).enqueue(work);
            } catch (Exception e2) {
                Log.e(TAG, "All restart methods failed");
            }
        }
    }
}
