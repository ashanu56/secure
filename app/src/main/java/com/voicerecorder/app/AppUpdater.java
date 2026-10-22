package com.voicerecorder.app;

import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * AppUpdater - Handles checking for updates from GitHub Releases and installing APKs
 * 
 * Usage:
 * 1. Set your GitHub repo: AppUpdater.GITHUB_OWNER and AppUpdater.GITHUB_REPO
 * 2. Call checkForUpdate() to check if a new version is available
 * 3. Call downloadAndInstall() to download and install the update
 */
public class AppUpdater {

    private static final String TAG = "AppUpdater";
    
    // GitHub repository details
    public static final String GITHUB_OWNER = "ashanu56";
    public static final String GITHUB_REPO = "secure";
    
    private static final String GITHUB_API_URL = "https://api.github.com/repos/%s/%s/releases/latest";
    
    private final Context context;
    private final ExecutorService executor;
    private final Handler mainHandler;
    
    private String latestVersion;
    private String latestDownloadUrl;
    private String releaseNotes;
    private long downloadId = -1;
    private BroadcastReceiver downloadReceiver;

    public interface UpdateCheckListener {
        void onUpdateAvailable(String newVersion, String currentVersion, String releaseNotes);
        void onNoUpdateAvailable(String currentVersion);
        void onError(String message);
    }

    public interface DownloadListener {
        void onDownloadStarted();
        void onDownloadProgress(int percent);
        void onDownloadComplete(File apkFile);
        void onDownloadFailed(String error);
    }

    public AppUpdater(Context context) {
        this.context = context.getApplicationContext();
        this.executor = Executors.newSingleThreadExecutor();
        this.mainHandler = new Handler(Looper.getMainLooper());
    }

    /**
     * Get current app version name
     */
    public String getCurrentVersion() {
        try {
            PackageInfo pInfo = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return pInfo.versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "1.0";
        }
    }

    /**
     * Check GitHub releases for updates
     */
    public void checkForUpdate(UpdateCheckListener listener) {
        executor.execute(() -> {
            try {
                String apiUrl = String.format(GITHUB_API_URL, GITHUB_OWNER, GITHUB_REPO);
                URL url = new URL(apiUrl);
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setRequestProperty("Accept", "application/vnd.github.v3+json");
                conn.setRequestProperty("User-Agent", "VoiceRecorderApp");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(10000);

                int responseCode = conn.getResponseCode();
                if (responseCode != 200) {
                    postError(listener, "GitHub API error: " + responseCode);
                    return;
                }

                BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream()));
                StringBuilder response = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    response.append(line);
                }
                reader.close();

                JSONObject release = new JSONObject(response.toString());
                String tagName = release.getString("tag_name");
                // Remove 'v' prefix if present (e.g., "v1.2" -> "1.2")
                latestVersion = tagName.startsWith("v") ? tagName.substring(1) : tagName;
                releaseNotes = release.optString("body", "No release notes");

                // Find APK asset
                JSONArray assets = release.getJSONArray("assets");
                latestDownloadUrl = null;
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.getJSONObject(i);
                    String name = asset.getString("name");
                    if (name.endsWith(".apk")) {
                        latestDownloadUrl = asset.getString("browser_download_url");
                        break;
                    }
                }

                if (latestDownloadUrl == null) {
                    postError(listener, "No APK found in latest release");
                    return;
                }

                String currentVersion = getCurrentVersion();
                boolean updateAvailable = isNewerVersion(latestVersion, currentVersion);

                mainHandler.post(() -> {
                    if (updateAvailable) {
                        listener.onUpdateAvailable(latestVersion, currentVersion, releaseNotes);
                    } else {
                        listener.onNoUpdateAvailable(currentVersion);
                    }
                });

            } catch (Exception e) {
                Log.e(TAG, "Update check failed", e);
                postError(listener, "Failed to check for updates: " + e.getMessage());
            }
        });
    }

    /**
     * Compare version strings (supports semantic versioning)
     */
    private boolean isNewerVersion(String newVersion, String currentVersion) {
        try {
            String[] newParts = newVersion.split("\\.");
            String[] currentParts = currentVersion.split("\\.");
            
            int length = Math.max(newParts.length, currentParts.length);
            for (int i = 0; i < length; i++) {
                int newPart = i < newParts.length ? parseVersionPart(newParts[i]) : 0;
                int currentPart = i < currentParts.length ? parseVersionPart(currentParts[i]) : 0;
                
                if (newPart > currentPart) return true;
                if (newPart < currentPart) return false;
            }
            return false;
        } catch (Exception e) {
            // Fallback to simple string comparison
            return !newVersion.equals(currentVersion);
        }
    }

    private int parseVersionPart(String part) {
        // Extract numeric portion (handles "1-beta", "2rc1", etc.)
        StringBuilder num = new StringBuilder();
        for (char c : part.toCharArray()) {
            if (Character.isDigit(c)) {
                num.append(c);
            } else {
                break;
            }
        }
        return num.length() > 0 ? Integer.parseInt(num.toString()) : 0;
    }

    /**
     * Download the latest APK and install it
     */
    public void downloadAndInstall(DownloadListener listener) {
        if (latestDownloadUrl == null) {
            listener.onDownloadFailed("No download URL available. Check for updates first.");
            return;
        }

        // Clean up old APKs
        cleanupOldApks();

        // Create updates directory
        File updatesDir = new File(context.getExternalFilesDir(null), "updates");
        if (!updatesDir.exists()) {
            updatesDir.mkdirs();
        }

        String fileName = "VoiceRecorderApp-" + latestVersion + ".apk";
        File apkFile = new File(updatesDir, fileName);

        // If already downloaded, install directly
        if (apkFile.exists() && apkFile.length() > 0) {
            listener.onDownloadComplete(apkFile);
            installApk(apkFile);
            return;
        }

        // Use DownloadManager for reliable background downloading
        DownloadManager downloadManager = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
        
        DownloadManager.Request request = new DownloadManager.Request(Uri.parse(latestDownloadUrl));
        request.setTitle("Downloading Update");
        request.setDescription("VoiceRecorderApp v" + latestVersion);
        request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
        request.setDestinationUri(Uri.fromFile(apkFile));
        request.setMimeType("application/vnd.android.package-archive");

        // Register receiver for download completion
        if (downloadReceiver != null) {
            try {
                context.unregisterReceiver(downloadReceiver);
            } catch (Exception ignored) {}
        }

        downloadReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                if (id == downloadId) {
                    DownloadManager.Query query = new DownloadManager.Query();
                    query.setFilterById(downloadId);
                    Cursor cursor = downloadManager.query(query);
                    
                    if (cursor != null && cursor.moveToFirst()) {
                        int statusIndex = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS);
                        int status = cursor.getInt(statusIndex);
                        
                        if (status == DownloadManager.STATUS_SUCCESSFUL) {
                            mainHandler.post(() -> {
                                listener.onDownloadComplete(apkFile);
                                installApk(apkFile);
                            });
                        } else {
                            int reasonIndex = cursor.getColumnIndex(DownloadManager.COLUMN_REASON);
                            int reason = cursor.getInt(reasonIndex);
                            mainHandler.post(() -> listener.onDownloadFailed("Download failed: " + reason));
                        }
                        cursor.close();
                    }
                    
                    try {
                        context.unregisterReceiver(downloadReceiver);
                    } catch (Exception ignored) {}
                }
            }
        };

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(downloadReceiver, 
                new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                Context.RECEIVER_EXPORTED);
        } else {
            context.registerReceiver(downloadReceiver, 
                new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE));
        }

        downloadId = downloadManager.enqueue(request);
        listener.onDownloadStarted();

        // Monitor download progress
        monitorDownloadProgress(downloadManager, listener);
    }

    private void monitorDownloadProgress(DownloadManager downloadManager, DownloadListener listener) {
        executor.execute(() -> {
            boolean downloading = true;
            while (downloading) {
                DownloadManager.Query query = new DownloadManager.Query();
                query.setFilterById(downloadId);
                Cursor cursor = downloadManager.query(query);
                
                if (cursor != null && cursor.moveToFirst()) {
                    int statusIndex = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS);
                    int bytesDownloadedIndex = cursor.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR);
                    int bytesTotalIndex = cursor.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES);
                    
                    int status = cursor.getInt(statusIndex);
                    long bytesDownloaded = cursor.getLong(bytesDownloadedIndex);
                    long bytesTotal = cursor.getLong(bytesTotalIndex);
                    
                    if (status == DownloadManager.STATUS_SUCCESSFUL || 
                        status == DownloadManager.STATUS_FAILED) {
                        downloading = false;
                    } else if (bytesTotal > 0) {
                        int progress = (int) ((bytesDownloaded * 100) / bytesTotal);
                        mainHandler.post(() -> listener.onDownloadProgress(progress));
                    }
                    cursor.close();
                }
                
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    downloading = false;
                }
            }
        });
    }

    /**
     * Install APK using FileProvider for Android 7+
     */
    public void installApk(File apkFile) {
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        
        Uri apkUri;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            apkUri = FileProvider.getUriForFile(context, 
                context.getPackageName() + ".fileprovider", apkFile);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } else {
            apkUri = Uri.fromFile(apkFile);
        }
        
        intent.setDataAndType(apkUri, "application/vnd.android.package-archive");
        context.startActivity(intent);
    }

    /**
     * Clean up old downloaded APKs
     */
    private void cleanupOldApks() {
        try {
            File updatesDir = new File(context.getExternalFilesDir(null), "updates");
            if (updatesDir.exists()) {
                File[] files = updatesDir.listFiles();
                if (files != null) {
                    for (File file : files) {
                        if (file.getName().endsWith(".apk")) {
                            file.delete();
                        }
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to cleanup old APKs", e);
        }
    }

    private void postError(UpdateCheckListener listener, String message) {
        mainHandler.post(() -> listener.onError(message));
    }

    /**
     * Check if the app can install packages (required for Android 8+)
     */
    public boolean canInstallPackages() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return context.getPackageManager().canRequestPackageInstalls();
        }
        return true;
    }

    /**
     * Open settings to allow installing from unknown sources
     */
    public void requestInstallPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent intent = new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
            intent.setData(Uri.parse("package:" + context.getPackageName()));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        }
    }

    public String getLatestVersion() {
        return latestVersion;
    }

    public String getReleaseNotes() {
        return releaseNotes;
    }
}
