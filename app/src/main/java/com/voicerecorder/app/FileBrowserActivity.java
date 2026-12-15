package com.voicerecorder.app;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.cardview.widget.CardView;
import androidx.core.content.FileProvider;
import androidx.recyclerview.widget.DividerItemDecoration;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import org.webrtc.DataChannel;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.RtpReceiver;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;

import java.io.File;
import java.text.DecimalFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class FileBrowserActivity extends AppCompatActivity implements FileTransferManager.AdminSide {

    private static final String TAG = "FileBrowserActivity";
    private static final String ROOT_PATH = "/sdcard";

    // ─── UI ───────────────────────────────────────────────────────────────────
    private LinearLayout layoutConnecting, layoutBreadcrumb, layoutSelectBar;
    private TextView tvConnectStatus, tvEmpty, tvSelectedCount;
    private TextView tvDownloadFileName, tvDownloadPercent, tvDownloadBytes;
    private ProgressBar progressConnect, progressDownload;
    private RecyclerView rvFiles;
    private CardView cardDownloadProgress;
    private CheckBox cbSelectAll;
    private Button btnDownloadSelected, btnCancelDownload;
    private FloatingActionButton fabSelect;

    // ─── state ────────────────────────────────────────────────────────────────
    private String deviceId;
    private String currentPath = ROOT_PATH;
    private final List<String> pathStack = new ArrayList<>(); // breadcrumb history
    private FileAdapter adapter;
    private boolean selectMode = false;

    // active download tracking
    private String activeTransferId = null;
    private long downloadTotal = 0;
    private long downloadReceived = 0;
    private String downloadFileName = "";

    // queue for multi-file download
    private final List<String> downloadQueue = new ArrayList<>();
    private int downloadQueueIndex = 0;

    // ─── WebRTC + FileTransferManager ─────────────────────────────────────────
    private PeerConnection peerConnection;
    private DataChannel dataChannel;
    private FileTransferManager ftm;
    private DatabaseReference rtcRef;
    private ValueEventListener answerListener;
    private ValueEventListener iceListener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    // ─── download directory ───────────────────────────────────────────────────
    private File downloadDir;

    // ══════════════════════════════════════════════════════════════════════════
    // Lifecycle
    // ══════════════════════════════════════════════════════════════════════════

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_file_browser);
        setTitle("📂 File Browser");

        deviceId = getIntent().getStringExtra("device_id");
        if (deviceId == null) { finish(); return; }

        rtcRef = FirebaseDatabase.getInstance().getReference("devices/" + deviceId + "/file_rtc");

        // Download directory: app's private Downloads folder
        downloadDir = new File(getExternalFilesDir(null), "Downloads");
        if (!downloadDir.exists()) downloadDir.mkdirs();

        bindViews();
        setupRecyclerView();
        setupSelectBar();
        setupFab();

        // Start WebRTC peer connection (data-channel only, no video/audio)
        startDataChannelConnection();
    }

    @Override
    public void onBackPressed() {
        if (selectMode) {
            exitSelectMode();
            return;
        }
        if (pathStack.size() > 0) {
            currentPath = pathStack.remove(pathStack.size() - 1);
            refreshListing();
            updateBreadcrumb();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        cleanupWebRTC();
    }

    // ══════════════════════════════════════════════════════════════════════════
    // View binding
    // ══════════════════════════════════════════════════════════════════════════

    private void bindViews() {
        layoutConnecting   = findViewById(R.id.layoutConnecting);
        layoutBreadcrumb   = findViewById(R.id.layoutBreadcrumb);
        layoutSelectBar    = findViewById(R.id.layoutSelectBar);
        tvConnectStatus    = findViewById(R.id.tvConnectStatus);
        tvEmpty            = findViewById(R.id.tvEmpty);
        tvSelectedCount    = findViewById(R.id.tvSelectedCount);
        tvDownloadFileName = findViewById(R.id.tvDownloadFileName);
        tvDownloadPercent  = findViewById(R.id.tvDownloadPercent);
        tvDownloadBytes    = findViewById(R.id.tvDownloadBytes);
        progressConnect    = findViewById(R.id.progressConnect);
        progressDownload   = findViewById(R.id.progressDownload);
        rvFiles            = findViewById(R.id.rvFiles);
        cardDownloadProgress = findViewById(R.id.cardDownloadProgress);
        cbSelectAll        = findViewById(R.id.cbSelectAll);
        btnDownloadSelected = findViewById(R.id.btnDownloadSelected);
        btnCancelDownload  = findViewById(R.id.btnCancelDownload);
        fabSelect          = findViewById(R.id.fabSelect);

        btnCancelDownload.setOnClickListener(v -> {
            if (activeTransferId != null && ftm != null) {
                ftm.cancelTransfer(activeTransferId);
            }
            cardDownloadProgress.setVisibility(View.GONE);
            activeTransferId = null;
            downloadQueue.clear();
        });
    }

    // ══════════════════════════════════════════════════════════════════════════
    // RecyclerView
    // ══════════════════════════════════════════════════════════════════════════

    private void setupRecyclerView() {
        adapter = new FileAdapter();
        rvFiles.setLayoutManager(new LinearLayoutManager(this));
        rvFiles.addItemDecoration(new DividerItemDecoration(this, DividerItemDecoration.VERTICAL));
        rvFiles.setAdapter(adapter);
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Select bar
    // ══════════════════════════════════════════════════════════════════════════

    private void setupSelectBar() {
        cbSelectAll.setOnCheckedChangeListener((btn, checked) -> {
            adapter.setAllSelected(checked);
            updateSelectedCount();
        });

        btnDownloadSelected.setOnClickListener(v -> {
            List<String> paths = adapter.getSelectedFilePaths(currentPath);
            if (paths.isEmpty()) return;
            startDownloadQueue(paths);
            exitSelectMode();
        });

        findViewById(R.id.btnCancelSelect).setOnClickListener(v -> exitSelectMode());
    }

    private void setupFab() {
        fabSelect.setOnClickListener(v -> {
            if (!selectMode) enterSelectMode();
            else exitSelectMode();
        });
    }

    private void enterSelectMode() {
        selectMode = true;
        layoutSelectBar.setVisibility(View.VISIBLE);
        adapter.setSelectMode(true);
        updateSelectedCount();
    }

    private void exitSelectMode() {
        selectMode = false;
        layoutSelectBar.setVisibility(View.GONE);
        adapter.setSelectMode(false);
        adapter.clearSelection();
    }

    private void updateSelectedCount() {
        int count = adapter.getSelectedCount();
        tvSelectedCount.setText(count + " selected");
        btnDownloadSelected.setEnabled(count > 0);
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Breadcrumb
    // ══════════════════════════════════════════════════════════════════════════

    private void updateBreadcrumb() {
        layoutBreadcrumb.removeAllViews();
        // Split path into segments
        String[] parts = currentPath.split("/");
        StringBuilder builtPath = new StringBuilder();

        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (part.isEmpty()) {
                builtPath.append("/");
                addBreadcrumbSegment("/ ", builtPath.toString());
                continue;
            }
            builtPath.append(part).append("/");
            final String segPath = builtPath.toString().replaceAll("/$", "");

            if (i < parts.length - 1) {
                addBreadcrumbSegment(part + " › ", segPath);
            } else {
                // Last segment — current, not clickable
                TextView tv = new TextView(this);
                tv.setText(part);
                tv.setTextSize(13);
                tv.setTextColor(0xFF1565C0);
                tv.setTypeface(null, android.graphics.Typeface.BOLD);
                tv.setPadding(4, 0, 4, 0);
                layoutBreadcrumb.addView(tv);
            }
        }
    }

    private void addBreadcrumbSegment(String label, String path) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(13);
        tv.setTextColor(0xFF555555);
        tv.setPadding(4, 0, 4, 0);
        tv.setOnClickListener(v -> navigateTo(path));
        layoutBreadcrumb.addView(tv);
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Navigation
    // ══════════════════════════════════════════════════════════════════════════

    private void navigateTo(String path) {
        if (!path.equals(currentPath)) {
            pathStack.add(currentPath);
            currentPath = path;
        }
        refreshListing();
        updateBreadcrumb();
    }

    private void refreshListing() {
        if (ftm == null || !ftm.isOpen()) {
            Toast.makeText(this, "Not connected yet", Toast.LENGTH_SHORT).show();
            return;
        }
        adapter.clear();
        tvEmpty.setVisibility(View.GONE);
        rvFiles.setVisibility(View.VISIBLE);
        ftm.requestListing(currentPath);
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Download queue
    // ══════════════════════════════════════════════════════════════════════════

    private void startDownloadQueue(List<String> paths) {
        downloadQueue.clear();
        downloadQueue.addAll(paths);
        downloadQueueIndex = 0;
        downloadNextInQueue();
    }

    private void downloadNextInQueue() {
        if (downloadQueueIndex >= downloadQueue.size()) {
            mainHandler.post(() -> {
                cardDownloadProgress.setVisibility(View.GONE);
                Toast.makeText(this, "✅ All downloads complete\nSaved to: " + downloadDir.getAbsolutePath(),
                        Toast.LENGTH_LONG).show();
            });
            return;
        }
        if (ftm == null || !ftm.isOpen()) return;

        String path = downloadQueue.get(downloadQueueIndex);
        activeTransferId = UUID.randomUUID().toString();
        ftm.requestFile(activeTransferId, path);
    }

    // ══════════════════════════════════════════════════════════════════════════
    // FileTransferManager.AdminSide callbacks
    // ══════════════════════════════════════════════════════════════════════════

    @Override
    public void onListResult(String path, List<FileTransferManager.FileItem> items) {
        mainHandler.post(() -> {
            adapter.setItems(items);
            tvEmpty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
            rvFiles.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        });
    }

    @Override
    public void onFileStart(String transferId, String name, long size) {
        mainHandler.post(() -> {
            downloadFileName = name;
            downloadTotal = size;
            downloadReceived = 0;
            cardDownloadProgress.setVisibility(View.VISIBLE);
            tvDownloadFileName.setText("⬇ " + name);
            tvDownloadPercent.setText("0%");
            progressDownload.setProgress(0);
            tvDownloadBytes.setText("0 KB / " + formatSize(size));
        });
    }

    @Override
    public void onFileChunk(String transferId, byte[] data, int length) {
        downloadReceived += length;
        final long received = downloadReceived;
        final long total = downloadTotal;
        mainHandler.post(() -> {
            int pct = total > 0 ? (int) ((received * 100) / total) : 0;
            tvDownloadPercent.setText(pct + "%");
            progressDownload.setProgress(pct);
            tvDownloadBytes.setText(formatSize(received) + " / " + formatSize(total));
        });
    }

    @Override
    public void onFileEnd(String transferId) {
        mainHandler.post(() -> {
            Toast.makeText(this, "✅ " + downloadFileName + " saved", Toast.LENGTH_SHORT).show();
            cardDownloadProgress.setVisibility(View.GONE);
            activeTransferId = null;
            downloadQueueIndex++;
            downloadNextInQueue();
        });
    }

    @Override
    public void onError(String msg) {
        mainHandler.post(() -> {
            Toast.makeText(this, "Error: " + msg, Toast.LENGTH_LONG).show();
            cardDownloadProgress.setVisibility(View.GONE);
            activeTransferId = null;
        });
    }

    // ══════════════════════════════════════════════════════════════════════════
    // WebRTC — data-channel-only peer connection
    // ══════════════════════════════════════════════════════════════════════════

    private void startDataChannelConnection() {
        setConnectStatus("Connecting peer-to-peer…", true);

        try {
            WebRTCHelper.initialize(this);
        } catch (Exception e) {
            setConnectStatus("WebRTC init failed: " + e.getMessage(), false);
            return;
        }

        PeerConnection.RTCConfiguration config =
                new PeerConnection.RTCConfiguration(WebRTCHelper.ICE_SERVERS);
        config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;

        peerConnection = WebRTCHelper.getFactory().createPeerConnection(config,
                new PeerConnection.Observer() {
                    @Override
                    public void onIceCandidate(IceCandidate candidate) {
                        Map<String, Object> data = new HashMap<>();
                        data.put("sdpMid", candidate.sdpMid);
                        data.put("sdpMLineIndex", candidate.sdpMLineIndex);
                        data.put("sdp", candidate.sdp);
                        rtcRef.child("admin_candidates").push().setValue(data);
                    }

                    @Override
                    public void onIceConnectionChange(PeerConnection.IceConnectionState state) {
                        Log.d(TAG, "ICE state: " + state);
                        if (state == PeerConnection.IceConnectionState.CONNECTED ||
                                state == PeerConnection.IceConnectionState.COMPLETED) {
                            mainHandler.post(() -> setConnectStatus("Connected ✓", false));
                        } else if (state == PeerConnection.IceConnectionState.FAILED ||
                                state == PeerConnection.IceConnectionState.DISCONNECTED) {
                            mainHandler.post(() -> setConnectStatus("Connection lost. Go back and retry.", false));
                        }
                    }

                    @Override public void onSignalingChange(PeerConnection.SignalingState s) {}
                    @Override public void onIceConnectionReceivingChange(boolean b) {}
                    @Override public void onIceGatheringChange(PeerConnection.IceGatheringState s) {}
                    @Override public void onAddStream(MediaStream s) {}
                    @Override public void onRemoveStream(MediaStream s) {}
                    @Override public void onDataChannel(DataChannel dc) {}
                    @Override public void onRenegotiationNeeded() {}
                    @Override public void onAddTrack(RtpReceiver r, MediaStream[] s) {}
                    @Override public void onIceCandidatesRemoved(IceCandidate[] c) {}
                });

        if (peerConnection == null) {
            setConnectStatus("Failed to create peer connection", false);
            return;
        }

        // Create the data channel (admin is the offerer)
        DataChannel.Init dcInit = new DataChannel.Init();
        dcInit.ordered = true;
        dataChannel = peerConnection.createDataChannel("file_transfer", dcInit);

        dataChannel.registerObserver(new DataChannel.Observer() {
            @Override public void onBufferedAmountChange(long l) {}
            @Override public void onStateChange() {
                Log.d(TAG, "DataChannel state: " + dataChannel.state());
                if (dataChannel.state() == DataChannel.State.OPEN) {
                    // Attach FileTransferManager now that channel is open
                    ftm = new FileTransferManager(dataChannel, FileBrowserActivity.this, downloadDir);
                    mainHandler.post(() -> {
                        setConnectStatus("Connected ✓", false);
                        // Navigate to root on connect
                        navigateTo(ROOT_PATH);
                    });
                }
            }
            @Override public void onMessage(DataChannel.Buffer buffer) {
                // Messages handled by FileTransferManager after it's attached
                // This observer is replaced when ftm attaches its own observer
            }
        });

        // Create offer
        peerConnection.createOffer(new SdpObserver() {
            @Override
            public void onCreateSuccess(SessionDescription offer) {
                peerConnection.setLocalDescription(new SimpleSdpObserver("setLocal"), offer);
                Map<String, Object> data = new HashMap<>();
                data.put("type", "offer");
                data.put("sdp", offer.description);
                data.put("timestamp", System.currentTimeMillis());
                rtcRef.child("offer").setValue(data);
                listenForAnswer();
                listenForDeviceCandidates();
            }
            @Override public void onSetSuccess() {}
            @Override public void onCreateFailure(String s) {
                mainHandler.post(() -> setConnectStatus("Offer failed: " + s, false));
            }
            @Override public void onSetFailure(String s) {}
        }, new MediaConstraints());
    }

    private void listenForAnswer() {
        answerListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!snapshot.exists()) return;
                String type = snapshot.child("type").getValue(String.class);
                String sdp  = snapshot.child("sdp").getValue(String.class);
                if (!"answer".equals(type) || sdp == null) return;
                if (peerConnection == null) return;
                peerConnection.setRemoteDescription(
                        new SimpleSdpObserver("setRemote"),
                        new SessionDescription(SessionDescription.Type.ANSWER, sdp));
            }
            @Override public void onCancelled(@NonNull DatabaseError e) {}
        };
        rtcRef.child("answer").addValueEventListener(answerListener);
    }

    private void listenForDeviceCandidates() {
        iceListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (peerConnection == null) return;
                for (DataSnapshot child : snapshot.getChildren()) {
                    String sdpMid = child.child("sdpMid").getValue(String.class);
                    Integer idx   = child.child("sdpMLineIndex").getValue(Integer.class);
                    String cSdp   = child.child("sdp").getValue(String.class);
                    if (sdpMid != null && idx != null && cSdp != null) {
                        peerConnection.addIceCandidate(new IceCandidate(sdpMid, idx, cSdp));
                    }
                }
            }
            @Override public void onCancelled(@NonNull DatabaseError e) {}
        };
        rtcRef.child("device_candidates").addValueEventListener(iceListener);
    }

    private void cleanupWebRTC() {
        try {
            if (answerListener != null) rtcRef.child("answer").removeEventListener(answerListener);
            if (iceListener != null)    rtcRef.child("device_candidates").removeEventListener(iceListener);
            rtcRef.removeValue();
        } catch (Exception ignored) {}
        try { if (ftm != null) ftm.close(); } catch (Exception ignored) {}
        try { if (dataChannel != null) dataChannel.close(); } catch (Exception ignored) {}
        try { if (peerConnection != null) peerConnection.close(); } catch (Exception ignored) {}
    }

    private void setConnectStatus(String msg, boolean showProgress) {
        mainHandler.post(() -> {
            tvConnectStatus.setText(msg);
            progressConnect.setVisibility(showProgress ? View.VISIBLE : View.GONE);
            layoutConnecting.setVisibility(View.VISIBLE);
            if (!showProgress && msg.contains("Connected")) {
                // Auto-hide after 2s when connected
                mainHandler.postDelayed(() -> layoutConnecting.setVisibility(View.GONE), 2000);
            }
        });
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Helpers
    // ══════════════════════════════════════════════════════════════════════════

    private String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return new DecimalFormat("0.0").format(bytes / 1024.0) + " KB";
        if (bytes < 1024L * 1024 * 1024) return new DecimalFormat("0.0").format(bytes / (1024.0 * 1024)) + " MB";
        return new DecimalFormat("0.0").format(bytes / (1024.0 * 1024 * 1024)) + " GB";
    }

    private String formatDate(long ms) {
        return new SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(new Date(ms));
    }

    private String iconFor(FileTransferManager.FileItem item) {
        if (item.isDir) return "📁";
        String n = item.name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".gif")
                || n.endsWith(".webp") || n.endsWith(".bmp")) return "🖼";
        if (n.endsWith(".mp4") || n.endsWith(".mkv") || n.endsWith(".avi") || n.endsWith(".mov")
                || n.endsWith(".3gp")) return "🎬";
        if (n.endsWith(".mp3") || n.endsWith(".aac") || n.endsWith(".ogg") || n.endsWith(".wav")
                || n.endsWith(".flac") || n.endsWith(".m4a")) return "🎵";
        if (n.endsWith(".pdf")) return "📕";
        if (n.endsWith(".doc") || n.endsWith(".docx") || n.endsWith(".txt") || n.endsWith(".odt")) return "📝";
        if (n.endsWith(".zip") || n.endsWith(".rar") || n.endsWith(".tar") || n.endsWith(".gz")) return "📦";
        if (n.endsWith(".apk")) return "📲";
        return "📄";
    }

    private static class SimpleSdpObserver implements SdpObserver {
        private final String tag;
        SimpleSdpObserver(String tag) { this.tag = tag; }
        @Override public void onCreateSuccess(SessionDescription sd) {}
        @Override public void onSetSuccess() { Log.d(TAG, tag + " success"); }
        @Override public void onCreateFailure(String s) { Log.e(TAG, tag + " create fail: " + s); }
        @Override public void onSetFailure(String s) { Log.e(TAG, tag + " set fail: " + s); }
    }

    // ══════════════════════════════════════════════════════════════════════════
    // RecyclerView Adapter
    // ══════════════════════════════════════════════════════════════════════════

    private class FileAdapter extends RecyclerView.Adapter<FileAdapter.VH> {

        private final List<FileTransferManager.FileItem> items = new ArrayList<>();
        private final Set<Integer> selected = new HashSet<>();
        private boolean selectMode = false;

        void setItems(List<FileTransferManager.FileItem> newItems) {
            items.clear();
            items.addAll(newItems);
            selected.clear();
            notifyDataSetChanged();
        }

        void clear() {
            items.clear();
            selected.clear();
            notifyDataSetChanged();
        }

        void setSelectMode(boolean on) {
            selectMode = on;
            selected.clear();
            notifyDataSetChanged();
        }

        void setAllSelected(boolean all) {
            selected.clear();
            if (all) {
                for (int i = 0; i < items.size(); i++) {
                    if (!items.get(i).isDir) selected.add(i);
                }
            }
            notifyDataSetChanged();
        }

        void clearSelection() {
            selected.clear();
            notifyDataSetChanged();
        }

        int getSelectedCount() {
            return selected.size();
        }

        List<String> getSelectedFilePaths(String dirPath) {
            List<String> paths = new ArrayList<>();
            for (int idx : selected) {
                paths.add(dirPath + "/" + items.get(idx).name);
            }
            return paths;
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_file, parent, false);
            return new VH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int pos) {
            FileTransferManager.FileItem item = items.get(pos);

            h.tvIcon.setText(iconFor(item));
            h.tvName.setText(item.name);

            if (item.isDir) {
                h.tvMeta.setText("Folder · " + formatDate(item.modified));
            } else {
                h.tvMeta.setText(formatSize(item.size) + " · " + formatDate(item.modified));
            }

            // Checkbox visibility
            if (selectMode && !item.isDir) {
                h.cbSelect.setVisibility(View.VISIBLE);
                h.cbSelect.setChecked(selected.contains(pos));
            } else {
                h.cbSelect.setVisibility(View.GONE);
            }

            h.itemView.setOnClickListener(v -> {
                if (selectMode) {
                    if (item.isDir) return; // can't select folders
                    int p = h.getAdapterPosition();
                    if (selected.contains(p)) selected.remove(p);
                    else selected.add(p);
                    notifyItemChanged(p);
                    updateSelectedCount();
                } else {
                    if (item.isDir) {
                        navigateTo(currentPath + "/" + item.name);
                    } else {
                        // Single tap on file → download immediately
                        List<String> single = new ArrayList<>();
                        single.add(currentPath + "/" + item.name);
                        startDownloadQueue(single);
                    }
                }
            });

            h.itemView.setOnLongClickListener(v -> {
                if (!item.isDir) {
                    if (!selectMode) enterSelectMode();
                    int p = h.getAdapterPosition();
                    selected.add(p);
                    notifyItemChanged(p);
                    updateSelectedCount();
                }
                return true;
            });
        }

        @Override
        public int getItemCount() { return items.size(); }

        class VH extends RecyclerView.ViewHolder {
            TextView tvIcon, tvName, tvMeta;
            CheckBox cbSelect;
            VH(@NonNull View v) {
                super(v);
                tvIcon   = v.findViewById(R.id.tvFileIcon);
                tvName   = v.findViewById(R.id.tvFileName);
                tvMeta   = v.findViewById(R.id.tvFileMeta);
                cbSelect = v.findViewById(R.id.cbFileSelect);
            }
        }
    }
}
