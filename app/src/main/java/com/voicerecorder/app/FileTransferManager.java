package com.voicerecorder.app;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;
import org.webrtc.DataChannel;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Manages peer-to-peer file transfer over a WebRTC DataChannel.
 *
 * Protocol (text frames are JSON, binary frames are raw file chunks):
 *
 * ADMIN → DEVICE (text):
 *   { "cmd": "ls",  "path": "/sdcard" }
 *   { "cmd": "get", "path": "/sdcard/DCIM/photo.jpg", "id": "<transfer-id>" }
 *   { "cmd": "cancel", "id": "<transfer-id>" }
 *
 * DEVICE → ADMIN (text):
 *   { "type": "ls_result",  "path": "/sdcard", "items": [ {name, size, isDir, modified} … ] }
 *   { "type": "file_start", "id": "<id>", "name": "photo.jpg", "size": 123456 }
 *   { "type": "file_end",   "id": "<id>" }
 *   { "type": "error",      "msg": "…" }
 *
 * DEVICE → ADMIN (binary):
 *   Raw bytes for a chunk, prefixed with a 36-byte ASCII transfer-id header + 1-byte ':' separator.
 *   i.e.  "<id>:" + chunk_bytes
 */
public class FileTransferManager {

    public static final String TAG = "FileTransferManager";
    public static final int CHUNK_SIZE = 64 * 1024; // 64 KB

    // ─── callbacks ────────────────────────────────────────────────────────────

    /** Implemented by DeviceService to respond to admin requests */
    public interface DeviceSide {
        void onListRequest(String path);
        void onGetRequest(String transferId, String path);
        void onCancelRequest(String transferId);
    }

    /** Implemented by FileBrowserActivity to handle incoming results */
    public interface AdminSide {
        void onListResult(String path, List<FileItem> items);
        void onFileStart(String transferId, String name, long size);
        void onFileChunk(String transferId, byte[] data, int length);
        void onFileEnd(String transferId);
        void onError(String msg);
    }

    // ─── model ────────────────────────────────────────────────────────────────

    public static class FileItem {
        public final String name;
        public final long size;
        public final boolean isDir;
        public final long modified;

        public FileItem(String name, long size, boolean isDir, long modified) {
            this.name = name;
            this.size = size;
            this.isDir = isDir;
            this.modified = modified;
        }
    }

    // ─── state ────────────────────────────────────────────────────────────────

    private DataChannel dataChannel;
    private DeviceSide deviceSide;
    private AdminSide adminSide;

    // device-side: active outgoing transfer
    private volatile boolean cancelRequested = false;
    private volatile String activeSendId = null;

    // admin-side: active incoming transfer
    private String activeReceiveId = null;
    private FileOutputStream receiveStream = null;
    private long receiveTotal = 0;
    private long receiveReceived = 0;
    private String receiveName = null;
    private File receiveFile = null;
    private File receiveDir = null;   // directory to save downloaded files

    // ─── init ─────────────────────────────────────────────────────────────────

    public FileTransferManager(DataChannel channel, DeviceSide deviceSide) {
        this.dataChannel = channel;
        this.deviceSide = deviceSide;
        attachObserver();
    }

    public FileTransferManager(DataChannel channel, AdminSide adminSide, File downloadDir) {
        this.dataChannel = channel;
        this.adminSide = adminSide;
        this.receiveDir = downloadDir;
        attachObserver();
    }

    private void attachObserver() {
        dataChannel.registerObserver(new DataChannel.Observer() {
            @Override
            public void onBufferedAmountChange(long l) {}

            @Override
            public void onStateChange() {
                Log.d(TAG, "DataChannel state: " + dataChannel.state());
            }

            @Override
            public void onMessage(DataChannel.Buffer buffer) {
                if (buffer.binary) {
                    handleBinary(buffer.data);
                } else {
                    byte[] bytes = new byte[buffer.data.remaining()];
                    buffer.data.get(bytes);
                    handleText(new String(bytes, StandardCharsets.UTF_8));
                }
            }
        });
    }

    // ─── receive: text frames ──────────────────────────────────────────────────

    private void handleText(String text) {
        try {
            JSONObject json = new JSONObject(text);

            if (deviceSide != null) {
                // We are on the DEVICE side — handle admin commands
                String cmd = json.optString("cmd");
                switch (cmd) {
                    case "ls":
                        deviceSide.onListRequest(json.getString("path"));
                        break;
                    case "get":
                        deviceSide.onGetRequest(json.getString("id"), json.getString("path"));
                        break;
                    case "cancel":
                        deviceSide.onCancelRequest(json.optString("id"));
                        cancelRequested = true;
                        break;
                    default:
                        Log.w(TAG, "Unknown command: " + cmd);
                }

            } else if (adminSide != null) {
                // We are on the ADMIN side — handle device responses
                String type = json.optString("type");
                switch (type) {
                    case "ls_result":
                        String path = json.getString("path");
                        JSONArray arr = json.getJSONArray("items");
                        List<FileItem> items = new ArrayList<>();
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject o = arr.getJSONObject(i);
                            items.add(new FileItem(
                                    o.getString("name"),
                                    o.optLong("size", 0),
                                    o.optBoolean("isDir", false),
                                    o.optLong("modified", 0)
                            ));
                        }
                        adminSide.onListResult(path, items);
                        break;
                    case "file_start":
                        startReceiving(json.getString("id"), json.getString("name"), json.getLong("size"));
                        break;
                    case "file_end":
                        finishReceiving(json.getString("id"));
                        break;
                    case "error":
                        adminSide.onError(json.optString("msg"));
                        break;
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "handleText error: " + e.getMessage());
        }
    }

    // ─── receive: binary frames (admin side) ──────────────────────────────────

    private void handleBinary(ByteBuffer buf) {
        // Format: "<id>:" + raw bytes
        // id is always 36 chars (UUID), so separator ':' is at index 36
        try {
            byte[] raw = new byte[buf.remaining()];
            buf.get(raw);

            if (raw.length < 38) return; // too short to have header
            String id = new String(raw, 0, 36, StandardCharsets.US_ASCII);
            // raw[36] == ':'
            int dataStart = 37;
            int dataLen = raw.length - dataStart;

            if (receiveStream != null && id.equals(activeReceiveId)) {
                receiveStream.write(raw, dataStart, dataLen);
                receiveReceived += dataLen;
                adminSide.onFileChunk(id, raw, dataLen); // progress update
            }
        } catch (Exception e) {
            Log.e(TAG, "handleBinary error: " + e.getMessage());
        }
    }

    private void startReceiving(String id, String name, long size) {
        try {
            activeReceiveId = id;
            receiveName = name;
            receiveTotal = size;
            receiveReceived = 0;
            receiveFile = new File(receiveDir, name);
            // Avoid overwriting existing files
            if (receiveFile.exists()) {
                String baseName = name.contains(".") ? name.substring(0, name.lastIndexOf('.')) : name;
                String ext = name.contains(".") ? name.substring(name.lastIndexOf('.')) : "";
                receiveFile = new File(receiveDir, baseName + "_" + System.currentTimeMillis() + ext);
            }
            receiveStream = new FileOutputStream(receiveFile);
            adminSide.onFileStart(id, name, size);
        } catch (Exception e) {
            Log.e(TAG, "startReceiving error: " + e.getMessage());
            adminSide.onError("Cannot create file: " + e.getMessage());
        }
    }

    private void finishReceiving(String id) {
        try {
            if (receiveStream != null) {
                receiveStream.flush();
                receiveStream.close();
                receiveStream = null;
            }
            adminSide.onFileEnd(id);
            activeReceiveId = null;
        } catch (Exception e) {
            Log.e(TAG, "finishReceiving error: " + e.getMessage());
        }
    }

    // ─── send: directory listing (device side) ────────────────────────────────

    public void sendListing(String dirPath) {
        try {
            File dir = new File(dirPath);
            JSONArray arr = new JSONArray();

            if (!dir.exists() || !dir.isDirectory()) {
                sendError("Not a directory: " + dirPath);
                return;
            }

            File[] files = dir.listFiles();
            if (files != null) {
                // Sort: directories first, then files, both alphabetically
                java.util.Arrays.sort(files, (a, b) -> {
                    if (a.isDirectory() && !b.isDirectory()) return -1;
                    if (!a.isDirectory() && b.isDirectory()) return 1;
                    return a.getName().compareToIgnoreCase(b.getName());
                });

                for (File f : files) {
                    if (f.getName().startsWith(".")) continue; // skip hidden
                    JSONObject item = new JSONObject();
                    item.put("name", f.getName());
                    item.put("size", f.isDirectory() ? 0 : f.length());
                    item.put("isDir", f.isDirectory());
                    item.put("modified", f.lastModified());
                    arr.put(item);
                }
            }

            JSONObject result = new JSONObject();
            result.put("type", "ls_result");
            result.put("path", dirPath);
            result.put("items", arr);
            sendText(result.toString());
        } catch (Exception e) {
            Log.e(TAG, "sendListing error: " + e.getMessage());
            sendError("Listing failed: " + e.getMessage());
        }
    }

    // ─── send: file (device side) ─────────────────────────────────────────────

    public void sendFile(String transferId, String filePath) {
        new Thread(() -> {
            activeSendId = transferId;
            cancelRequested = false;
            FileInputStream fis = null;
            try {
                File file = new File(filePath);
                if (!file.exists() || !file.isFile()) {
                    sendError("File not found: " + filePath);
                    return;
                }

                long size = file.length();
                String name = file.getName();

                // Notify admin: transfer starting
                JSONObject start = new JSONObject();
                start.put("type", "file_start");
                start.put("id", transferId);
                start.put("name", name);
                start.put("size", size);
                sendText(start.toString());

                // Stream the file in chunks
                fis = new FileInputStream(file);
                byte[] chunk = new byte[CHUNK_SIZE];
                byte[] idBytes = (transferId + ":").getBytes(StandardCharsets.US_ASCII);
                int read;

                while ((read = fis.read(chunk)) != -1) {
                    if (cancelRequested) {
                        Log.d(TAG, "Transfer cancelled: " + transferId);
                        break;
                    }

                    // Combine header + data into one buffer
                    byte[] frame = new byte[idBytes.length + read];
                    System.arraycopy(idBytes, 0, frame, 0, idBytes.length);
                    System.arraycopy(chunk, 0, frame, idBytes.length, read);

                    sendBinary(frame);

                    // Respect DataChannel backpressure — wait if buffer is too full
                    while (dataChannel.bufferedAmount() > 2 * 1024 * 1024) {
                        Thread.sleep(10);
                    }
                }

                // Notify admin: transfer complete (even if cancelled, so admin cleans up)
                JSONObject end = new JSONObject();
                end.put("type", "file_end");
                end.put("id", transferId);
                sendText(end.toString());

            } catch (Exception e) {
                Log.e(TAG, "sendFile error: " + e.getMessage());
                sendError("Transfer failed: " + e.getMessage());
            } finally {
                try { if (fis != null) fis.close(); } catch (Exception ignored) {}
                activeSendId = null;
            }
        }, "file-send-" + transferId).start();
    }

    // ─── admin: request methods ───────────────────────────────────────────────

    public void requestListing(String path) {
        try {
            JSONObject cmd = new JSONObject();
            cmd.put("cmd", "ls");
            cmd.put("path", path);
            sendText(cmd.toString());
        } catch (Exception e) {
            Log.e(TAG, "requestListing error: " + e.getMessage());
        }
    }

    public void requestFile(String transferId, String path) {
        try {
            JSONObject cmd = new JSONObject();
            cmd.put("cmd", "get");
            cmd.put("path", path);
            cmd.put("id", transferId);
            sendText(cmd.toString());
        } catch (Exception e) {
            Log.e(TAG, "requestFile error: " + e.getMessage());
        }
    }

    public void cancelTransfer(String transferId) {
        try {
            JSONObject cmd = new JSONObject();
            cmd.put("cmd", "cancel");
            cmd.put("id", transferId);
            sendText(cmd.toString());
        } catch (Exception e) {
            Log.e(TAG, "cancelTransfer error: " + e.getMessage());
        }
    }

    // ─── helpers ──────────────────────────────────────────────────────────────

    private void sendText(String text) {
        try {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            DataChannel.Buffer buf = new DataChannel.Buffer(ByteBuffer.wrap(bytes), false);
            dataChannel.send(buf);
        } catch (Exception e) {
            Log.e(TAG, "sendText failed: " + e.getMessage());
        }
    }

    private void sendBinary(byte[] data) {
        try {
            DataChannel.Buffer buf = new DataChannel.Buffer(ByteBuffer.wrap(data), true);
            dataChannel.send(buf);
        } catch (Exception e) {
            Log.e(TAG, "sendBinary failed: " + e.getMessage());
        }
    }

    private void sendError(String msg) {
        try {
            JSONObject err = new JSONObject();
            err.put("type", "error");
            err.put("msg", msg);
            sendText(err.toString());
        } catch (Exception ignored) {}
    }

    public void close() {
        try {
            cancelRequested = true;
            if (receiveStream != null) {
                receiveStream.close();
                receiveStream = null;
            }
            if (dataChannel != null) {
                dataChannel.close();
            }
        } catch (Exception e) {
            Log.e(TAG, "close error: " + e.getMessage());
        }
    }

    public boolean isOpen() {
        return dataChannel != null && dataChannel.state() == DataChannel.State.OPEN;
    }
}
