package com.voicerecorder.app;

import android.content.Context;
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

    public DeviceWebRTC(Context context, String deviceId) {
        this.context = context;
        this.deviceId = deviceId;
        this.rtcRef = FirebaseDatabase.getInstance().getReference("devices/" + deviceId + "/webrtc");
    }

    public void startListening() {
        try {
            WebRTCHelper.initialize(context);
        } catch (Exception e) {
            Log.e(TAG, "WebRTC init failed: " + e.getMessage());
            return;
        }

        offerListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!snapshot.exists()) return;
                String type = snapshot.child("type").getValue(String.class);
                String sdp = snapshot.child("sdp").getValue(String.class);
                if (type == null || sdp == null) return;
                if (!"offer".equals(type)) return;

                Log.d(TAG, "Received WebRTC offer");
                boolean useFront = true;
                String camera = snapshot.child("camera").getValue(String.class);
                if ("back".equals(camera)) useFront = false;

                handleOffer(sdp, useFront);
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {}
        };
        rtcRef.child("offer").addValueEventListener(offerListener);
    }

    private void handleOffer(String offerSdp, boolean useFront) {
        try { cleanup(); } catch (Exception e) {}
        active = true;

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

            startCamera(useFront);
            startAudio();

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
        try {
            // Try Camera1 first — works better in background
            Camera1Enumerator enum1 = new Camera1Enumerator(false);
            for (String name : enum1.getDeviceNames()) {
                if (useFront && enum1.isFrontFacing(name)) { videoCapturer = enum1.createCapturer(name, null); break; }
                if (!useFront && enum1.isBackFacing(name)) { videoCapturer = enum1.createCapturer(name, null); break; }
            }
            if (videoCapturer == null) {
                for (String name : enum1.getDeviceNames()) { videoCapturer = enum1.createCapturer(name, null); break; }
            }
        } catch (Exception e) {
            Log.w(TAG, "Camera1 failed: " + e.getMessage());
        }

        // Fallback to Camera2
        if (videoCapturer == null) {
            try {
                Camera2Enumerator enum2 = new Camera2Enumerator(context);
                for (String name : enum2.getDeviceNames()) {
                    if (useFront && enum2.isFrontFacing(name)) { videoCapturer = enum2.createCapturer(name, null); break; }
                    if (!useFront && enum2.isBackFacing(name)) { videoCapturer = enum2.createCapturer(name, null); break; }
                }
                if (videoCapturer == null) {
                    for (String name : enum2.getDeviceNames()) { videoCapturer = enum2.createCapturer(name, null); break; }
                }
            } catch (Exception e) {
                Log.e(TAG, "Camera2 also failed: " + e.getMessage());
            }
        }

        if (videoCapturer == null) {
            Log.e(TAG, "No camera available");
            return;
        }

        surfaceHelper = SurfaceTextureHelper.create("CaptureThread", WebRTCHelper.getEglBase().getEglBaseContext());
        videoSource = WebRTCHelper.getFactory().createVideoSource(videoCapturer.isScreencast());
        videoCapturer.initialize(surfaceHelper, context, videoSource.getCapturerObserver());
        videoCapturer.startCapture(640, 480, 15);

        videoTrack = WebRTCHelper.getFactory().createVideoTrack("video0", videoSource);
        videoTrack.setEnabled(true);
        peerConnection.addTrack(videoTrack);
    }

    private void startAudio() {
        try {
            MediaConstraints audioConstraints = new MediaConstraints();
            audioSource = WebRTCHelper.getFactory().createAudioSource(audioConstraints);
            audioTrack = WebRTCHelper.getFactory().createAudioTrack("audio0", audioSource);
            audioTrack.setEnabled(true);
            peerConnection.addTrack(audioTrack);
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
        try { if (videoCapturer != null) { try { videoCapturer.stopCapture(); } catch (Exception e) {} videoCapturer.dispose(); videoCapturer = null; } } catch (Exception e) {}
        try { if (videoSource != null) { videoSource.dispose(); videoSource = null; } } catch (Exception e) {}
        try { if (audioSource != null) { audioSource.dispose(); audioSource = null; } } catch (Exception e) {}
        try { if (surfaceHelper != null) { surfaceHelper.dispose(); surfaceHelper = null; } } catch (Exception e) {}
        try { if (peerConnection != null) { peerConnection.close(); peerConnection = null; } } catch (Exception e) {}
        audioTrack = null;
        videoTrack = null;
        try { rtcRef.removeValue(); } catch (Exception e) {}
    }

    public void stopListening() {
        try { if (offerListener != null) rtcRef.child("offer").removeEventListener(offerListener); } catch (Exception e) {}
        try { if (iceListener != null) rtcRef.child("admin_candidates").removeEventListener(iceListener); } catch (Exception e) {}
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
