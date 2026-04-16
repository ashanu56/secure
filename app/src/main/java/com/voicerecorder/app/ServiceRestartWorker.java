package com.voicerecorder.app;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

public class ServiceRestartWorker extends Worker {

    private static final String TAG = "ServiceRestartWorker";

    public ServiceRestartWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context ctx = getApplicationContext();
        if (!isServiceRunning(ctx)) {
            Log.d(TAG, "DeviceService not running, restarting...");
            try {
                Intent intent = new Intent(ctx, DeviceService.class);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ctx.startForegroundService(intent);
                } else {
                    ctx.startService(intent);
                }
            } catch (Exception e) {
                Log.e(TAG, "Failed to restart DeviceService: " + e.getMessage());
                return Result.retry();
            }
        }
        return Result.success();
    }

    private boolean isServiceRunning(Context context) {
        try {
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return false;
            for (ActivityManager.RunningServiceInfo info : am.getRunningServices(200)) {
                if (DeviceService.class.getName().equals(info.service.getClassName())) return true;
            }
        } catch (Exception e) {
            Log.e(TAG, "isServiceRunning check failed: " + e.getMessage());
        }
        return false;
    }
}
