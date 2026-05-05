package com.voicerecorder.app;

import android.app.AlarmManager;
import android.app.Application;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

public class App extends Application {

    private static final String TAG = "App";
    private static final int MAX_CRASHES = 5;
    private static final long CRASH_WINDOW_MS = 60000;

    @Override
    public void onCreate() {
        super.onCreate();

        final Thread.UncaughtExceptionHandler defaultHandler = Thread.getDefaultUncaughtExceptionHandler();

        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            Log.e(TAG, "Uncaught exception", throwable);

            try {
                SharedPreferences prefs = getSharedPreferences("crash_tracker", MODE_PRIVATE);
                long now = System.currentTimeMillis();
                int count = prefs.getInt("crash_count", 0);
                long lastCrash = prefs.getLong("last_crash", 0);

                if (now - lastCrash > CRASH_WINDOW_MS) count = 0;
                count++;
                prefs.edit().putInt("crash_count", count).putLong("last_crash", now).apply();

                if (count <= MAX_CRASHES) {
                    // Method 1: AlarmManager
                    try {
                        Intent restartIntent = new Intent(this, DeviceService.class);
                        PendingIntent pi = PendingIntent.getService(this, 99, restartIntent,
                                PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_IMMUTABLE);
                        AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
                        if (am != null) {
                            am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                                    SystemClock.elapsedRealtime() + 3000, pi);
                        }
                    } catch (Exception e) {}

                    // Method 2: WorkManager (backup)
                    try {
                        OneTimeWorkRequest work = new OneTimeWorkRequest.Builder(ServiceRestartWorker.class).build();
                        WorkManager.getInstance(this).enqueue(work);
                    } catch (Exception e) {}
                }
            } catch (Exception e) {}

            if (defaultHandler != null) {
                defaultHandler.uncaughtException(thread, throwable);
            } else {
                System.exit(1);
            }
        });

        // Also ensure service is running on every app process start
        try {
            OneTimeWorkRequest work = new OneTimeWorkRequest.Builder(ServiceRestartWorker.class).build();
            WorkManager.getInstance(this).enqueue(work);
        } catch (Exception e) {}
    }
}
