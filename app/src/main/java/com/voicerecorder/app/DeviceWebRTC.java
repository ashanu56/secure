package com.voicerecorder.app;

import android.content.Context;
import android.os.PowerManager;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import org.webrtc.*;

import java.util.HashMap;
import java.util.Map;

public class DeviceWebRTC {

    private static final String TAG = "DeviceWebRTC";

    private final Context context;
    private final String deviceId;
    private final DatabaseReference rtcRef;
    private PeerConnection peerConnection;
    private VideoCapturer videoCapturer;
    private VideoSource videoSource;
    private VideoTrack videoTrack;
    private AudioSource audioSource;
    private org.webrtc.AudioTrack audioTrack;
    private SurfaceTextureHelper surfaceHelper;
    private ValueEventListener offerListener;
    private ValueEventListener iceListener;
    private boolean active = false;
    private volatile boolean isListening = false; // guard: only one listener set at a time
    private PowerManager.WakeLock cpuLock;

    // ── File transfer data channel ────────────────────────────────────────────
    private final DatabaseReference fileRtcRef;
    private PeerConnection filePeerConnection;
    private DataChannel fileDataChannel;
    private FileTransferManager fileTransferManager;
    private ValueEventListener fileOfferListener;
    private ValueEventListener fileIceListener;
    private volatile boolean isFileListening = false;
    private FileTransferManager.DeviceSide fileDeviceSide; // set by DeviceService

    /**
     * When the admin and target are the same device, LiveVideoActivity registers
     * this callback so DeviceWebRTC can ask it to release the camera before
     * opening its own capture session. Without this, Camera2 throws
     * "CameraDevice is already in use" and the stream never starts.
     */
    public interface CameraReleaseCallback {
        /** Called on main thread. Must release any open camera/PeerConnection, then invoke done.run(). */
        void releaseCamera(Runnable done);
    }

    static volatile CameraReleaseCallback cameraReleaseCallback = null;

    public static void registerCameraReleaseCallback(CameraReleaseCallback cb) {
        cameraReleaseCallback = cb;
    }

    public static void unregisterCameraReleaseCallback() {
        cameraReleaseCallback = null;
    }

    public DeviceWebRTC(Context context, String deviceId) {
        this.context = context;
        this.deviceId = deviceId;
        this.rtcRef     = FirebaseDatabase.getInstance().getReference("devices/" + deviceId + "/webrtc");
        this.fileRtcRef = FirebaseDatabase.getInstance().getReference("devices/" + deviceId + "/file_rtc");
    }

    /** Called by DeviceService to register the file-serving callbacks. */
    public void setFileDeviceSide(FileTransferManager.DeviceSide side) {
        this.fileDeviceSide = side;
    }

    /** Optional callback so DeviceService can hold the FileTransferManager reference. */
    public interface FileTransferReadyCallback {
        void onReady(FileTransferManager ftm);
    }
    private FileTransferReadyCallback fileReadyCallback;
    public void setFileTransferReadyCallback(FileTransferReadyCallback cb) {
        this.fileReadyCallback = cb;
    }

    public void startListening() {
        // Guard: don't stack multiple listeners on the same instance
        if (isListening) {
            Log.d(TAG, "Already listening, skipping duplicate startListening()");
            return;
        }
        isListening = true;

        try {
            WebRTCHelper.initialize(context);
        } catch (Exception e) {
            Log.e(TAG, "WebRTC init failed: " + e.getMessage());
            isListening = false;
            return;
        }

        startVideoOfferListener();
        startFileOfferListener();
    }

    private void startVideoOfferListener() {
        offerListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!snapshot.exists()) return;
                String type = snapshot.child("type").getValue(String.class);
                String sdp = snapshot.child("sdp").getValue(String.class);
                if (type == null || sdp == null) return;
                if (!"offer".equals(type)) return;

                // Reject stale offers — if the offer is older than 60 seconds it's
                // left over from a previous session. Without this check the device
                // would open the camera and stream video to nobody at ~300 KB/sec
                // every time the service restarts.
                Long offerTimestamp = snapshot.child("timestamp").getValue(Long.class);
                if (offerTimestamp != null) {
                    long ageMs = System.currentTimeMillis() - offerTimestamp;
                    if (ageMs > 60_000) {
                        Log.w(TAG, "Ignoring stale WebRTC offer (age: " + (ageMs / 1000) + "s) — cleaning up");
                        rtcRef.removeValue();
                        return;
                    }
                }

                Log.d(TAG, "Received fresh WebRTC offer");
                boolean useFront = true;
                String camera = snapshot.child("camera").getValue(String.class);
                if ("back".equals(camera)) useFront = false;

                // Same-device detection: if LiveVideoActivity registered a camera-release
                // callback, the admin panel is running on this same device. Ask it to
                // release its PeerConnection (and camera) before we open ours —
                // Camera2 only allows one session at a time.
                final boolean finalFront = useFront;
                final String finalSdp = sdp;
                CameraReleaseCallback cb = cameraReleaseCallback;
                if (cb != null) {
                    Log.d(TAG, "Same-device mode: requesting camera handoff from LiveVideoActivity");
                    new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                        cb.releaseCamera(() ->
                            new android.os.Handler(android.os.Looper.getMainLooper())
                                .postDelayed(() -> handleOffer(finalSdp, finalFront), 300)
                        )
                    );
                } else {
                    handleOffer(finalSdp, finalFront);
                }
            }@Override
            public void onCancelled(@NonNull DatabaseError error) {
                // DO NOT self-respawn here — that's what caused the exponential leak.
                // The heartbeat in DeviceService will re-register this listener
                // every 5 minutes via stopListening() + startListening().
                Log.w(TAG, "Offer listener cancelled: " + error.getMessage() + " (heartbeat will re-register)");
                isListening = false;
            }
        };
        rtcRef.child("offer").addValueEventListener(offerListener);
    } // end startVideoOfferListener

    // ── File transfer offer listener (device is answerer) ────────────────────

    private void startFileOfferListener() {
        if (isFileListening) return;
        isFileListening = true;

        fileOfferListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!snapshot.exists()) return;
                String type = snapshot.child("type").getValue(String.class);
                String sdp  = snapshot.child("sdp").getValue(String.class);
                if (!"offer".equals(type) || sdp == null) return;

                // Ignore stale offers (older than 60s)
                Long ts = snapshot.child("timestamp").getValue(Long.class);
                if (ts != null && System.currentTimeMillis() - ts > 60_000) {
                    Log.w(TAG, "Ignoring stale file_rtc offer");
                    fileRtcRef.removeValue();
                    return;
                }

                Log.d(TAG, "File transfer offer received");
                handleFileOffer(sdp);
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.w(TAG, "File offer listener cancelled: " + error.getMessage());
                isFileListening = false;
            }
        };
        fileRtcRef.child("offer").addValueEventListener(fileOfferListener);
    }

    private void handleFileOffer(String offerSdp) {
        cleanupFilePeer();

        PeerConnection.RTCConfiguration config =
                new PeerConnection.RTCConfiguration(WebRTCHelper.ICE_SERVERS);
        config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;

        filePeerConnection = WebRTCHelper.getFactory().createPeerConnection(config,
                new PeerConnection.Observer() {
                    @Override
                    public void onIceCandidate(IceCandidate candidate) {
                        Map<String, Object> data = new HashMap<>();
                        data.put("sdpMid", candidate.sdpMid);
                        data.put("sdpMLineIndex", candidate.sdpMLineIndex);
                        data.put("sdp", candidate.sdp);
                        fileRtcRef.child("device_candidates").push().setValue(data);
                    }

                    @Override
                    public void onIceConnectionChange(PeerConnection.IceConnectionState state) {
                        Log.d(TAG, "File ICE state: " + state);
                        if (state == PeerConnection.IceConnectionState.DISCONNECTED ||
                                state == PeerConnection.IceConnectionState.FAILED) {
                            cleanupFilePeer();
                        }
                    }

                    @Override
                    public void onDataChannel(DataChannel dc) {
                        // Admin created the data channel — we receive it here
                        Log.d(TAG, "File DataChannel received from admin");
                        fileDataChannel = dc;
                        attachFileTransferManager();
                    }

                    @Override public void onSignalingChange(PeerConnection.SignalingState s) {}
                    @Override public void onIceConnectionReceivingChange(boolean b) {}
                    @Override public void onIceGatheringChange(PeerConnection.IceGatheringState s) {}
                    @Override public void onAddStream(MediaStream s) {}
                    @Override public void onRemoveStream(MediaStream s) {}
                    @Override public void onRenegotiationNeeded() {}
                    @Override public void onAddTrack(RtpReceiver r, MediaStream[] s) {}
                    @Override public void onIceCandidatesRemoved(IceCandidate[] c) {}
                });

        if (filePeerConnection == null) {
            Log.e(TAG, "Failed to create file PeerConnection");
            return;
        }

        SessionDescription offer = new SessionDescription(SessionDescription.Type.OFFER, offerSdp);
        filePeerConnection.setRemoteDescription(new SimpleSdpObserver("fileSetRemote"), offer);

        filePeerConnection.createAnswer(new SdpObserver() {
            @Override
            public void onCreateSuccess(SessionDescription answer) {
                filePeerConnection.setLocalDescription(new SimpleSdpObserver("fileSetLocal"), answer);
                Map<String, Object> data = new HashMap<>();
                data.put("type", "answer");
                data.put("sdp", answer.description);
                fileRtcRef.child("answer").setValue(data);
                listenFileAdminCandidates();
                Log.d(TAG, "File transfer answer sent");
            }
            @Override public void onSetSuccess() {}
            @Override public void onCreateFailure(String s) { Log.e(TAG, "File answer create failed: " + s); }
            @Override public void onSetFailure(String s) { Log.e(TAG, "File set failed: " + s); }
        }, new MediaConstraints());
    }

    private void attachFileTransferManager() {
        if (fileDataChannel == null) return;
        FileTransferManager.DeviceSide side = fileDeviceSide != null ? fileDeviceSide
                : new FileTransferManager.DeviceSide() {
            @Override public void onListRequest(String path) {
                Log.w(TAG, "No DeviceSide registered, ignoring ls: " + path);
            }
            @Override public void onGetRequest(String id, String path) {
                Log.w(TAG, "No DeviceSide registered, ignoring get: " + path);
            }
            @Override public void onCancelRequest(String id) {}
        };
        fileTransferManager = new FileTransferManager(fileDataChannel, side);
        Log.d(TAG, "FileTransferManager attached on device side");
        if (fileReadyCallback != null) fileReadyCallback.onReady(fileTransferManager);
    }

    private void listenFileAdminCandidates() {
        fileIceListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (filePeerConnection == null) return;
                for (DataSnapshot child : snapshot.getChildren()) {
                    String sdpMid = child.child("sdpMid").getValue(String.class);
                    Integer idx   = child.child("sdpMLineIndex").getValue(Integer.class);
                    String cSdp   = child.child("sdp").getValue(String.class);
                    if (sdpMid != null && idx != null && cSdp != null) {
                        filePeerConnection.addIceCandidate(new IceCandidate(sdpMid, idx, cSdp));
                    }
                }
            }
            @Override public void onCancelled(@NonNull DatabaseError error) {}
        };
        fileRtcRef.child("admin_candidates").addValueEventListener(fileIceListener);
    }

    private void cleanupFilePeer() {
        try { if (fileTransferManager != null) { fileTransferManager.close(); fileTransferManager = null; } } catch (Exception e) {}
        try { if (fileDataChannel != null) { fileDataChannel.close(); fileDataChannel = null; } } catch (Exception e) {}
        try { if (filePeerConnection != null) { filePeerConnection.close(); filePeerConnection = null; } } catch (Exception e) {}
    }

    private void acquireCpuLock() {
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (pm != null && cpuLock == null) {
                cpuLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "voicerecorder:webrtc_cpu");
                cpuLock.acquire(30 * 60 * 1000L); // 30 min max
            }
        } catch (Exception e) {
            Log.e(TAG, "CPU lock failed: " + e.getMessage());
        }
    }

    private void releaseCpuLock() {
        try { if (cpuLock != null && cpuLock.isHeld()) cpuLock.release(); } catch (Exception e) {}
        cpuLock = null;
    }

    private void handleOffer(String offerSdp, boolean useFront) {
        try { cleanup(); } catch (Exception e) {}
        active = true;
        acquireCpuLock();

        try {
            PeerConnection.RTCConfiguration config = new PeerConnection.RTCConfiguration(WebRTCHelper.ICE_SERVERS);
            config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;

            peerConnection = WebRTCHelper.getFactory().createPeerConnection(config, new PeerConnection.Observer() {
                @Override
                public void onIceCandidate(IceCandidate candidate) {
                    Map<String, Object> data = new HashMap<>();
                    data.put("sdpMid", candidate.sdpMid);
                    data.put("sdpMLineIndex", candidate.sdpMLineIndex);
                    data.put("sdp", candidate.sdp);
                    rtcRef.child("device_candidates").push().setValue(data);
                }

                @Override
                public void onIceConnectionChange(PeerConnection.IceConnectionState state) {
                    Log.d(TAG, "ICE state: " + state);
                    if (state == PeerConnection.IceConnectionState.DISCONNECTED ||
                            state == PeerConnection.IceConnectionState.FAILED) {
                        cleanup();
                    }
                }

                @Override public void onSignalingChange(PeerConnection.SignalingState s) {}
                @Override public void onIceConnectionReceivingChange(boolean b) {}
                @Override public void onIceGatheringChange(PeerConnection.IceGatheringState s) {}
                @Override public void onAddStream(MediaStream s) {}
                @Override public void onRemoveStream(MediaStream s) {}
                @Override public void onDataChannel(DataChannel d) {}
                @Override public void onRenegotiationNeeded() {}
                @Override public void onAddTrack(RtpReceiver r, MediaStream[] s) {}
                @Override public void onIceCandidatesRemoved(IceCandidate[] candidates) {}
            });

            if (peerConnection == null) {
                Log.e(TAG, "Failed to create PeerConnection");
                return;
            }

            // Add audio first, then video
            startCamera(useFront);

            SessionDescription offer = new SessionDescription(SessionDescription.Type.OFFER, offerSdp);
            peerConnection.setRemoteDescription(new SimpleSdpObserver("setRemote"), offer);

            peerConnection.createAnswer(new SdpObserver() {
                @Override
                public void onCreateSuccess(SessionDescription answer) {
                    peerConnection.setLocalDescription(new SimpleSdpObserver("setLocal"), answer);
                    Map<String, Object> data = new HashMap<>();
                    data.put("type", "answer");
                    data.put("sdp", answer.description);
                    rtcRef.child("answer").setValue(data);
                    Log.d(TAG, "Answer sent");
                }

                @Override public void onSetSuccess() {}
                @Override public void onCreateFailure(String s) { Log.e(TAG, "Create answer failed: " + s); }
                @Override public void onSetFailure(String s) { Log.e(TAG, "Set failed: " + s); }
            }, new MediaConstraints());

            listenAdminCandidates();
        } catch (Exception e) {
            Log.e(TAG, "handleOffer failed: " + e.getMessage());
            try { cleanup(); } catch (Exception ex) {}
        }
    }

    private void startCamera(boolean useFront) {
        // Try Camera2 first (works on most modern devices)
        try {
            Camera2Enumerator enumerator = new Camera2Enumerator(context);
            String[] devices = enumerator.getDeviceNames();
            for (String name : devices) {
                if (useFront && enumerator.isFrontFacing(name)) { videoCapturer = enumerator.createCapturer(name, null); break; }
                if (!useFront && enumerator.isBackFacing(name)) { videoCapturer = enumerator.createCapturer(name, null); break; }
            }
            if (videoCapturer == null && devices.length > 0) {
                videoCapturer = enumerator.createCapturer(devices[0], null);
            }
            Log.d(TAG, "Using Camera2");
        } catch (Exception e) {
            Log.w(TAG, "Camera2 failed: " + e.getMessage());
        }

        // Fallback to Camera1
        if (videoCapturer == null) {
            try {
                Camera1Enumerator enumerator = new Camera1Enumerator(true);
                String[] devices = enumerator.getDeviceNames();
                for (String name : devices) {
                    if (useFront && enumerator.isFrontFacing(name)) { videoCapturer = enumerator.createCapturer(name, null); break; }
                    if (!useFront && enumerator.isBackFacing(name)) { videoCapturer = enumerator.createCapturer(name, null); break; }
                }
                if (videoCapturer == null && devices.length > 0) {
                    videoCapturer = enumerator.createCapturer(devices[0], null);
                }
                Log.d(TAG, "Using Camera1 fallback");
            } catch (Exception e) {
                Log.e(TAG, "Camera1 also failed: " + e.getMessage());
            }
        }

        if (videoCapturer == null) {
            Log.e(TAG, "No camera available");
            return;
        }

        try {
            surfaceHelper = SurfaceTextureHelper.create("CaptureThread", WebRTCHelper.getEglBase().getEglBaseContext());
            videoSource = WebRTCHelper.getFactory().createVideoSource(false);
            videoCapturer.initialize(surfaceHelper, context, videoSource.getCapturerObserver());
            videoCapturer.startCapture(640, 480, 15);

            videoTrack = WebRTCHelper.getFactory().createVideoTrack("video0", videoSource);
            videoTrack.setEnabled(true);
            peerConnection.addTrack(videoTrack);
            Log.d(TAG, "Camera started successfully");
        } catch (Exception e) {
            Log.e(TAG, "Camera start failed: " + e.getMessage());
        }
    }

    private void startAudio() {
        try {
            MediaConstraints audioConstraints = new MediaConstraints();
            audioConstraints.mandatory.add(new MediaConstraints.KeyValuePair("googEchoCancellation", "false"));
            audioConstraints.mandatory.add(new MediaConstraints.KeyValuePair("googAutoGainControl", "true"));
            audioConstraints.mandatory.add(new MediaConstraints.KeyValuePair("googNoiseSuppression", "false"));
            audioConstraints.mandatory.add(new MediaConstraints.KeyValuePair("googHighpassFilter", "false"));

            audioSource = WebRTCHelper.getFactory().createAudioSource(audioConstraints);
            audioTrack = WebRTCHelper.getFactory().createAudioTrack("audio0", audioSource);
            audioTrack.setEnabled(true);
            peerConnection.addTrack(audioTrack);
            Log.d(TAG, "Audio track added");
        } catch (Exception e) {
            Log.e(TAG, "Failed to start audio: " + e.getMessage());
        }
    }

    private void listenAdminCandidates() {
        iceListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (peerConnection == null) return;
                for (DataSnapshot child : snapshot.getChildren()) {
                    String sdpMid = child.child("sdpMid").getValue(String.class);
                    Integer sdpMLineIndex = child.child("sdpMLineIndex").getValue(Integer.class);
                    String sdp = child.child("sdp").getValue(String.class);
                    if (sdpMid != null && sdpMLineIndex != null && sdp != null) {
                        peerConnection.addIceCandidate(new IceCandidate(sdpMid, sdpMLineIndex, sdp));
                    }
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {}
        };
        rtcRef.child("admin_candidates").addValueEventListener(iceListener);
    }

    public void cleanup() {
        active = false;
        isListening = false;
        try { if (videoCapturer != null) { try { videoCapturer.stopCapture(); } catch (Exception e) {} videoCapturer.dispose(); videoCapturer = null; } } catch (Exception e) {}
        try { if (videoSource != null) { videoSource.dispose(); videoSource = null; } } catch (Exception e) {}
        try { if (audioSource != null) { audioSource.dispose(); audioSource = null; } } catch (Exception e) {}
        try { if (surfaceHelper != null) { surfaceHelper.dispose(); surfaceHelper = null; } } catch (Exception e) {}
        try { if (peerConnection != null) { peerConnection.close(); peerConnection = null; } } catch (Exception e) {}
        audioTrack = null;
        videoTrack = null;
        try { rtcRef.removeValue(); } catch (Exception e) {}
        cleanupFilePeer();
        releaseCpuLock();
    }

    public void stopListening() {
        isListening = false;
        isFileListening = false;
        try {
            if (offerListener != null) {
                rtcRef.child("offer").removeEventListener(offerListener);
                offerListener = null;
            }
        } catch (Exception e) {
            Log.e(TAG, "stopListening offer removal failed: " + e.getMessage());
        }
        try {
            if (iceListener != null) {
                rtcRef.child("admin_candidates").removeEventListener(iceListener);
                iceListener = null;
            }
        } catch (Exception e) {
            Log.e(TAG, "stopListening ice removal failed: " + e.getMessage());
        }
        // File channel listeners
        try {
            if (fileOfferListener != null) {
                fileRtcRef.child("offer").removeEventListener(fileOfferListener);
                fileOfferListener = null;
            }
        } catch (Exception e) {
            Log.e(TAG, "stopListening fileOffer removal failed: " + e.getMessage());
        }
        try {
            if (fileIceListener != null) {
                fileRtcRef.child("admin_candidates").removeEventListener(fileIceListener);
                fileIceListener = null;
            }
        } catch (Exception e) {
            Log.e(TAG, "stopListening fileIce removal failed: " + e.getMessage());
        }
        try { cleanup(); } catch (Exception e) {}
    }

    private static class SimpleSdpObserver implements SdpObserver {
        private final String tag;
        SimpleSdpObserver(String tag) { this.tag = tag; }
        @Override public void onCreateSuccess(SessionDescription sd) {}
        @Override public void onSetSuccess() { Log.d(TAG, tag + " success"); }
        @Override public void onCreateFailure(String s) { Log.e(TAG, tag + " create fail: " + s); }
        @Override public void onSetFailure(String s) { Log.e(TAG, tag + " set fail: " + s); }
    }
}
