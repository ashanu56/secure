package com.voicerecorder.app;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.core.content.FileProvider;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * AppUpdater - Hash-based update system using raw GitHub files.
 *
 * GitHub repo layout:
 *   apk/app-release.apk   — the latest APK
 *   apk/hash.txt          — MD5 hash of that APK (one line)
 *
 * Update logic:
 *   1. Fetch apk/hash.txt from GitHub
 *   2. Compute MD5 of the currently installed APK
 *   3. If hashes differ → new build available → offer download
 *   4. Download apk/app-release.apk and prompt install
 */
public class AppUpdater {

    private static final String TAG = "AppUpdater";

    private static final String GITHUB_OWNER = "ashanu56";
    private static final String GITHUB_REPO  = "secure";
    private static final String BRANCH       = "master";

    private static final String HASH_URL = "https://raw.githubusercontent.com/"
            + GITHUB_OWNER + "/" + GITHUB_REPO + "/" + BRANCH + "/apk/hash.txt";
    private static final String APK_URL  = "https://raw.githubusercontent.com/"
            + GITHUB_OWNER + "/" + GITHUB_REPO + "/" + BRANCH + "/apk/app-release.apk";

    private final Context context;
    private final ExecutorService executor;
    private final Handler mainHandler;

    private String remoteHash; // set after checkForUpdate succeeds

    // ─── callbacks ────────────────────────────────────────────────────────────

    public interface UpdateCheckListener {
        /** Called when the remote APK differs from the installed one. */
        void onUpdateAvailable(String remoteHash, String localHash);
        /** Called when both hashes match — already up to date. */
        void onNoUpdateAvailable();
        /** Network or other error. */
        void onError(String message);
    }

    public interface DownloadListener {
        void onDownloadStarted();
        void onDownloadProgress(int percent);
        void onDownloadComplete(File apkFile);
        void onDownloadFailed(String error);
    }

    // ─── init ─────────────────────────────────────────────────────────────────

    public AppUpdater(Context context) {
        this.context     = context.getApplicationContext();
        this.executor    = Executors.newSingleThreadExecutor();
        this.mainHandler = new Handler(Looper.getMainLooper());
    }

    // ─── check ────────────────────────────────────────────────────────────────

    /**
     * Fetches hash.txt from GitHub and compares with the MD5 of the installed APK.
     * Calls listener on the main thread.
     */
    public void checkForUpdate(UpdateCheckListener listener) {
        executor.execute(() -> {
            try {
                // 1. Fetch remote hash
                remoteHash = fetchRemoteHash();
                if (remoteHash == null || remoteHash.isEmpty()) {
                    postError(listener, "Could not read remote hash");
                    return;
                }
                remoteHash = remoteHash.trim().toLowerCase();

                // 2. Compute local installed APK hash
                String localHash = getInstalledApkHash();
                if (localHash == null) {
                    postError(listener, "Could not compute local APK hash");
                    return;
                }
                localHash = localHash.trim().toLowerCase();

                Log.d(TAG, "Remote hash: " + remoteHash);
                Log.d(TAG, "Local  hash: " + localHash);

                final String finalLocal = localHash;
                final String finalRemote = remoteHash;

                mainHandler.post(() -> {
                    if (!finalRemote.equals(finalLocal)) {
                        listener.onUpdateAvailable(finalRemote, finalLocal);
                    } else {
                        listener.onNoUpdateAvailable();
                    }
                });

            } catch (Exception e) {
                Log.e(TAG, "checkForUpdate failed", e);
                postError(listener, "Update check failed: " + e.getMessage());
            }
        });
    }

    // ─── download & install ───────────────────────────────────────────────────

    public void downloadAndInstall(DownloadListener listener) {
        cleanupOldApks();

        File updatesDir = new File(context.getExternalFilesDir(null), "updates");
        if (!updatesDir.exists()) updatesDir.mkdirs();

        String hashSuffix = (remoteHash != null) ? remoteHash.substring(0, 8) : "latest";
        File apkFile = new File(updatesDir, "update-" + hashSuffix + ".apk");

        // Already downloaded and hash matches → install directly
        if (apkFile.exists() && apkFile.length() > 0) {
            try {
                String downloadedHash = md5(apkFile);
                if (remoteHash != null && remoteHash.equals(downloadedHash)) {
                    listener.onDownloadComplete(apkFile);
                    installApk(apkFile);
                    return;
                }
            } catch (Exception ignored) {}
            apkFile.delete(); // hash mismatch — redownload
        }

        listener.onDownloadStarted();

        final File finalApkFile = apkFile;
        executor.execute(() -> {
            HttpURLConnection connection = null;
            java.io.InputStream input = null;
            java.io.FileOutputStream output = null;

            try {
                URL url = new URL(APK_URL);
                connection = (HttpURLConnection) url.openConnection();
                connection.setRequestMethod("GET");
                connection.setRequestProperty("User-Agent", "VoiceRecorderApp");
                connection.setRequestProperty("Cache-Control", "no-cache");
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(120000);
                connection.setUseCaches(false);

                int code = connection.getResponseCode();
                if (code != HttpURLConnection.HTTP_OK) {
                    postDownloadError(listener, "Server returned: " + code);
                    return;
                }

                long fileLength = connection.getContentLength();
                input  = connection.getInputStream();
                output = new java.io.FileOutputStream(finalApkFile);

                byte[] buffer = new byte[65536];
                long total = 0;
                int count;
                int lastProgress = -1;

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
                    listener.onDownloadComplete(finalApkFile);
                    installApk(finalApkFile);
                });

            } catch (Exception e) {
                Log.e(TAG, "Download failed", e);
                if (finalApkFile.exists()) finalApkFile.delete();
                postDownloadError(listener, "Download failed: " + e.getMessage());
            } finally {
                try { if (output != null) output.close(); } catch (Exception ignored) {}
                try { if (input != null) input.close(); } catch (Exception ignored) {}
                try { if (connection != null) connection.disconnect(); } catch (Exception ignored) {}
            }
        });
    }

    // ─── install ──────────────────────────────────────────────────────────────

    public void installApk(File apkFile) {
        try {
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
        } catch (Exception e) {
            Log.e(TAG, "installApk failed: " + e.getMessage());
        }
    }

    // ─── helpers ──────────────────────────────────────────────────────────────

    /** Fetches the one-line hash from GitHub hash.txt */
    private String fetchRemoteHash() throws Exception {
        URL url = new URL(HASH_URL);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent", "VoiceRecorderApp");
        conn.setRequestProperty("Cache-Control", "no-cache");
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(10000);
        conn.setUseCaches(false);

        int code = conn.getResponseCode();
        if (code != 200) throw new Exception("HTTP " + code);

        BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream()));
        String line = reader.readLine();
        reader.close();
        conn.disconnect();
        return line;
    }

    /**
     * Computes MD5 of the currently installed APK by reading the APK file
     * directly from the package source path.
     */
    public String getInstalledApkHash() {
        try {
            String apkPath = context.getPackageManager()
                    .getApplicationInfo(context.getPackageName(), 0).sourceDir;
            return md5(new File(apkPath));
        } catch (Exception e) {
            Log.e(TAG, "getInstalledApkHash failed: " + e.getMessage());
            return null;
        }
    }

    /** Computes MD5 hex string of a file */
    public static String md5(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("MD5");
        FileInputStream fis = new FileInputStream(file);
        byte[] buffer = new byte[65536];
        int count;
        while ((count = fis.read(buffer)) != -1) {
            digest.update(buffer, 0, count);
        }
        fis.close();
        byte[] bytes = digest.digest();
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private void cleanupOldApks() {
        try {
            File updatesDir = new File(context.getExternalFilesDir(null), "updates");
            if (updatesDir.exists()) {
                File[] files = updatesDir.listFiles();
                if (files != null) {
                    for (File f : files) {
                        if (f.getName().endsWith(".apk")) f.delete();
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "cleanupOldApks failed: " + e.getMessage());
        }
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

    private void postError(UpdateCheckListener l, String msg) {
        mainHandler.post(() -> l.onError(msg));
    }

    private void postDownloadError(DownloadListener l, String msg) {
        mainHandler.post(() -> l.onDownloadFailed(msg));
    }
}
