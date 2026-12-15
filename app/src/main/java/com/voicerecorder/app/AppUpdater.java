package com.voicerecorder.app;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.core.content.FileProvider;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * AppUpdater - Simple update system using raw GitHub files
 * 
 * Setup in your GitHub repo:
 * 1. Create folder: apk/
 * 2. Add version.txt with just the version number (e.g., "1.1")
 * 3. Add app-release.apk (the APK file)
 * 
 * To release an update:
 * 1. Update version.txt with new version
 * 2. Replace app-release.apk with new APK
 * 3. git add, commit, push - done!
 */
public class AppUpdater {

    private static final String TAG = "AppUpdater";
    
    // GitHub repository details
    private static final String GITHUB_OWNER = "ashanu56";
    private static final String GITHUB_REPO = "secure";
    private static final String BRANCH = "master";
    
    // Raw GitHub URLs for direct file access
    private static final String VERSION_URL = "https://raw.githubusercontent.com/" + GITHUB_OWNER + "/" + GITHUB_REPO + "/" + BRANCH + "/apk/version.txt";
    private static final String APK_URL = "https://raw.githubusercontent.com/" + GITHUB_OWNER + "/" + GITHUB_REPO + "/" + BRANCH + "/apk/app-release.apk";
    
    private final Context context;
    private final ExecutorService executor;
    private final Handler mainHandler;
    
    private String latestVersion;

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
     * Check for updates by reading version.txt from GitHub
     */
    public void checkForUpdate(UpdateCheckListener listener) {
        executor.execute(() -> {
            try {
                URL url = new URL(VERSION_URL);
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setRequestProperty("User-Agent", "VoiceRecorderApp");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(10000);
                // Disable caching to always get latest version
                conn.setRequestProperty("Cache-Control", "no-cache");
                conn.setUseCaches(false);

                int responseCode = conn.getResponseCode();
                if (responseCode != 200) {
                    postError(listener, "Failed to check version: " + responseCode);
                    return;
                }

                BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream()));
                latestVersion = reader.readLine().trim();
                reader.close();
                conn.disconnect();

                String currentVersion = getCurrentVersion();
                boolean updateAvailable = isNewerVersion(latestVersion, currentVersion);

                mainHandler.post(() -> {
                    if (updateAvailable) {
                        listener.onUpdateAvailable(latestVersion, currentVersion, "New version available!");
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
            return !newVersion.equals(currentVersion);
        }
    }

    private int parseVersionPart(String part) {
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
     * Download APK directly from GitHub raw URL
     */
    public void downloadAndInstall(DownloadListener listener) {
        if (latestVersion == null) {
            listener.onDownloadFailed("Check for updates first.");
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

        listener.onDownloadStarted();
        
        executor.execute(() -> {
            HttpURLConnection connection = null;
            java.io.InputStream input = null;
            java.io.FileOutputStream output = null;
            
            try {
                URL url = new URL(APK_URL);
                connection = (HttpURLConnection) url.openConnection();
                connection.setRequestMethod("GET");
                connection.setRequestProperty("User-Agent", "VoiceRecorderApp/1.0");
                connection.setRequestProperty("Accept", "*/*");
                connection.setRequestProperty("Cache-Control", "no-cache");
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(120000);
                connection.setUseCaches(false);
                
                int responseCode = connection.getResponseCode();
                if (responseCode != HttpURLConnection.HTTP_OK) {
                    final String error = "Server returned: " + responseCode;
                    mainHandler.post(() -> listener.onDownloadFailed(error));
                    return;
                }
                
                long fileLength = connection.getContentLength();
                input = connection.getInputStream();
                output = new java.io.FileOutputStream(apkFile);
                
                // 64KB buffer for fast download
                byte[] buffer = new byte[65536];
                long total = 0;
                int count;
                int lastProgress = 0;
                
                while ((count = input.read(buffer)) != -1) {
                    total += count;
                    output.write(buffer, 0, count);
                    
                    if (fileLength > 0) {
                        int progress = (int) ((total * 100) / fileLength);
                        if (progress != lastProgress) {
                            lastProgress = progress;
                            final int p = progress;
                            mainHandler.post(() -> listener.onDownloadProgress(p));
                        }
                    }
                }
                
                output.flush();
                output.close();
                output = null;
                
                mainHandler.post(() -> {
                    listener.onDownloadComplete(apkFile);
                    installApk(apkFile);
                });
                
            } catch (Exception e) {
                Log.e(TAG, "Download failed", e);
                if (apkFile.exists()) {
                    apkFile.delete();
                }
                final String error = "Download failed: " + e.getMessage();
                mainHandler.post(() -> listener.onDownloadFailed(error));
            } finally {
                try {
                    if (output != null) output.close();
                    if (input != null) input.close();
                    if (connection != null) connection.disconnect();
                } catch (Exception ignored) {}
            }
        });
    }

    /**
     * Install APK using FileProvider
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

    public boolean canInstallPackages() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return context.getPackageManager().canRequestPackageInstalls();
        }
        return true;
    }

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
}
