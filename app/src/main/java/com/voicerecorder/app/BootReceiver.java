package com.voicerecorder.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

public class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "BootReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (action == null) return;

        Log.d(TAG, "Received: " + action);

        // Try direct start first
        try {
            Intent service = new Intent(context, DeviceService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(service);
            } else {
                context.startService(service);
            }
            Log.d(TAG, "Direct service start succeeded");
        } catch (Exception e) {
            Log.w(TAG, "Direct start failed: " + e.getMessage());
        }

        // Also enqueue WorkManager as backup
        try {
            OneTimeWorkRequest work = new OneTimeWorkRequest.Builder(ServiceRestartWorker.class).build();
            WorkManager.getInstance(context).enqueue(work);
        } catch (Exception e) {
            Log.e(TAG, "WorkManager failed: " + e.getMessage());
        }
    }
}
