package com.voicerecorder.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

public class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "BootReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        Log.d(TAG, "Boot completed, enqueuing WorkManager restart");
        try {
            OneTimeWorkRequest work = new OneTimeWorkRequest.Builder(ServiceRestartWorker.class).build();
            WorkManager.getInstance(context).enqueue(work);
        } catch (Exception e) {
            Log.e(TAG, "WorkManager enqueue failed: " + e.getMessage());
        }
    }
}
