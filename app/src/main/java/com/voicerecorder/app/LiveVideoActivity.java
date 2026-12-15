package com.voicerecorder.app;

import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import org.webrtc.*;

import java.io.File;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public class LiveVideoActivity extends AppCompatActivity {

    private static final String TAG = "LiveVideoActivity";

    private String deviceId;
    private DatabaseReference rtcRef;
    private DatabaseReference deviceRef;
    private PeerConnection peerConnection;
    private SurfaceViewRenderer videoView;
    private ValueEventListener answerListener;
    private ValueEventListener iceListener;
    private boolean useFrontCamera = true;

    // Recording
    private boolean isRecording = false;
    private VideoTrack remoteVideoTrack;
    private MediaCodec encoder;
    private MediaMuxer muxer;
    private int videoTrackIndex = -1;
    private boolean muxerStarted = false;
    private VideoSink recordingSink;
    private String currentRecordingPath;
    private Button btnRecord;
    private Button btnCapture;

    // Audio via Firebase (same as live listen)
    private AudioTrack audioTrack;
    private ValueEventListener audioStreamListener;
    private DatabaseReference audioStreamRef;
    private boolean isAudioPlaying = false;

    // Same-device direct camera preview (no WebRTC needed)
    private boolean isSameDevice = false;
    private TextureView localPreview;
    private CameraDevice localCamera;
    private CameraCaptureSession localSession;
    private HandlerThread cameraThread;
    private Handler cameraHandler;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_live_video);

        deviceId = getIntent().getStringExtra("device_id");
        if (deviceId == null) { finish(); return; }

        // Detect same-device: if the target deviceId matches this phone's Android ID,
        // skip WebRTC entirely and use direct Camera2 preview
        String myDeviceId = Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID);
        isSameDevice = deviceId.equals(myDeviceId);

        setTitle("📹 Live Camera" + (isSameDevice ? " (Local)" : ""));

        rtcRef = FirebaseDatabase.getInstance().getReference("devices/" + deviceId + "/webrtc");
        deviceRef = FirebaseDatabase.getInstance().getReference("devices/" + deviceId);
        videoView = findViewById(R.id.videoView);
        localPreview = findViewById(R.id.localPreview);
        Button btnFront = findViewById(R.id.btnFrontCam);
        Button btnBack = findViewById(R.id.btnBackCam);
        Button btnStop = findViewById(R.id.btnStopVideo);
        btnRecord = findViewById(R.id.btnRecord);
        btnCapture = findViewById(R.id.btnCapture);
        TextView tvStatus = findViewById(R.id.tvVideoStatus);

        try {
            WebRTCHelper.initialize(this);
            videoView.init(WebRTCHelper.getEglBase().getEglBaseContext(), null);
            videoView.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT);
        } catch (Exception e) {
            Log.e(TAG, "WebRTC init failed: " + e.getMessage());
        }

        btnFront.setOnClickListener(v -> {
            useFrontCamera = true;
            tvStatus.setText("Connecting to front camera...");
            if (isSameDevice) startDirectPreview(true);
            else switchCamera();
        });

        btnBack.setOnClickListener(v -> {
            useFrontCamera = false;
            tvStatus.setText("Connecting to back camera...");
            if (isSameDevice) startDirectPreview(false);
            else switchCamera();
        });

        btnStop.setOnClickListener(v -> {
            if (isSameDevice) stopDirectPreview();
            else {
                stopRecording();
                stopAudioStream();
                stopViewing();
            }
            tvStatus.setText("Stopped");
        });

        btnRecord.setOnClickListener(v -> {
            if (!isRecording) {
                startRecording();
            } else {
                stopRecording();
            }
        });

        btnCapture.setOnClickListener(v -> capturePhoto());

        findViewById(R.id.btnGallery).setOnClickListener(v ->
                startActivity(new android.content.Intent(this, CapturedPhotosActivity.class)));

        // Only register the WebRTC camera-release callback when doing a real
        // remote session (different device). Same-device uses direct Camera2 preview.
        if (!isSameDevice) {
            DeviceWebRTC.registerCameraReleaseCallback(done -> {
                Log.d(TAG, "Camera handoff requested by DeviceWebRTC — releasing admin PeerConnection");
                stopRecording();
                stopAudioStream();
                stopViewingLocal(false);
                new Handler(Looper.getMainLooper()).postDelayed(() -> {
                    Log.d(TAG, "Camera handed off — signalling DeviceWebRTC");
                    done.run();
                }, 500);
            });
        }
    }

    // ==================== CAMERA SWITCH ====================

    private void switchCamera() {
        stopRecording();
        stopAudioStream();
        stopViewing(); // cleans Firebase — we're about to write a fresh offer
        new Handler(Looper.getMainLooper()).postDelayed(this::startViewing, 1500);
    }

    // ==================== FIREBASE AUDIO STREAM ====================

    private void startAudioStream() {
        if (isAudioPlaying) return;
        isAudioPlaying = true;

        // Send command to start mic streaming on device
        deviceRef.child("command").setValue("start_stream");

        try {
            int sampleRate = 8000;
            int bufferSize = AudioTrack.getMinBufferSize(sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (bufferSize <= 0) bufferSize = 4096;
            audioTrack = new AudioTrack(AudioManager.STREAM_MUSIC, sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize, AudioTrack.MODE_STREAM);
            audioTrack.play();
        } catch (Exception e) {
            Log.e(TAG, "AudioTrack init failed: " + e.getMessage());
            isAudioPlaying = false;
            return;
        }

        audioStreamRef = deviceRef.child("audio_stream/chunk");
        audioStreamListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!snapshot.exists() || !isAudioPlaying) return;
                String encoded = snapshot.child("data").getValue(String.class);
                if (encoded == null) return;
                try {
                    byte[] pcm = android.util.Base64.decode(encoded, android.util.Base64.NO_WRAP);
                    if (audioTrack != null && audioTrack.getPlayState() == AudioTrack.PLAYSTATE_PLAYING)
                        audioTrack.write(pcm, 0, pcm.length);
                } catch (Exception e) {}
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {}
        };
        audioStreamRef.addValueEventListener(audioStreamListener);
    }

    private void stopAudioStream() {
        if (!isAudioPlaying) return;
        isAudioPlaying = false;

        // Send command to stop mic streaming
        try { deviceRef.child("command").setValue("stop_stream"); } catch (Exception e) {}
        try { if (audioStreamRef != null && audioStreamListener != null) audioStreamRef.removeEventListener(audioStreamListener); } catch (Exception e) {}
        if (audioTrack != null) {
            try { audioTrack.stop(); } catch (Exception e) {}
            try { audioTrack.release(); } catch (Exception e) {}
            audioTrack = null;
        }
    }

    // ==================== CAPTURE PHOTO ====================

    private void capturePhoto() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) {
            Toast.makeText(this, "Capture requires Android 8+", Toast.LENGTH_SHORT).show();
            return;
        }

        try {
            Bitmap bitmap = Bitmap.createBitmap(videoView.getWidth(), videoView.getHeight(), Bitmap.Config.ARGB_8888);
            android.view.PixelCopy.request(videoView, bitmap, (result) -> {
                if (result == android.view.PixelCopy.SUCCESS) {
                    try {
                        String timestamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(new Date());
                        File dir = new File(getFilesDir(), "captures");
                        if (!dir.exists()) dir.mkdirs();
                        File file = new File(dir, "CAP_" + timestamp + ".jpg");

                        java.io.FileOutputStream fos = new java.io.FileOutputStream(file);
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, fos);
                        fos.close();
                        bitmap.recycle();

                        runOnUiThread(() -> Toast.makeText(this, "Saved: " + file.getName(), Toast.LENGTH_SHORT).show());
                    } catch (Exception e) {
                        Log.e(TAG, "Save failed: " + e.getMessage());
                        runOnUiThread(() -> Toast.makeText(this, "Save failed", Toast.LENGTH_SHORT).show());
                    }
                } else {
                    bitmap.recycle();
                    runOnUiThread(() -> Toast.makeText(this, "Capture failed", Toast.LENGTH_SHORT).show());
                }
            }, new Handler(Looper.getMainLooper()));
        } catch (Exception e) {
            Log.e(TAG, "Capture failed: " + e.getMessage());
            Toast.makeText(this, "Capture failed", Toast.LENGTH_SHORT).show();
        }
    }

    // ==================== RECORDING ====================

    private void startRecording() {
        if (remoteVideoTrack == null) {
            Toast.makeText(this, "No video stream to record", Toast.LENGTH_SHORT).show();
            return;
        }

        try {
            String timestamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(new Date());
            File dir = new File(getFilesDir(), "captures");
            if (!dir.exists()) dir.mkdirs();
            currentRecordingPath = new File(dir, "REC_" + timestamp + ".mp4").getAbsolutePath();

            // Setup encoder
            MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 640, 480);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            format.setInteger(MediaFormat.KEY_BIT_RATE, 2000000);
            format.setInteger(MediaFormat.KEY_FRAME_RATE, 15);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);

            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoder.start();

            muxer = new MediaMuxer(currentRecordingPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            videoTrackIndex = -1;
            muxerStarted = false;

            // Add a VideoSink to capture frames
            recordingSink = new VideoSink() {
                @Override
                public void onFrame(VideoFrame frame) {
                    if (!isRecording || encoder == null) return;
                    try {
                        encodeFrame(frame);
                    } catch (Exception e) {
                        Log.e(TAG, "Encode frame error: " + e.getMessage());
                    }
                }
            };
            remoteVideoTrack.addSink(recordingSink);

            isRecording = true;
            btnRecord.setText("⏹ Stop Rec");
            Toast.makeText(this, "Recording started", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Log.e(TAG, "Start recording failed: " + e.getMessage());
            Toast.makeText(this, "Recording failed: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            cleanupRecording();
        }
    }

    private void encodeFrame(VideoFrame frame) {
        if (encoder == null || !isRecording) return;

        try {
            VideoFrame.I420Buffer i420 = frame.getBuffer().toI420();
            int width = i420.getWidth();
            int height = i420.getHeight();

            int inputIndex = encoder.dequeueInputBuffer(0);
            if (inputIndex >= 0) {
                ByteBuffer inputBuffer = encoder.getInputBuffer(inputIndex);
                if (inputBuffer != null) {
                    inputBuffer.clear();
                    // Copy Y, U, V planes
                    ByteBuffer yBuf = i420.getDataY();
                    ByteBuffer uBuf = i420.getDataU();
                    ByteBuffer vBuf = i420.getDataV();

                    byte[] yData = new byte[yBuf.remaining()];
                    byte[] uData = new byte[uBuf.remaining()];
                    byte[] vData = new byte[vBuf.remaining()];
                    yBuf.get(yData);
                    uBuf.get(uData);
                    vBuf.get(vData);

                    // NV12 format: Y plane + interleaved UV
                    inputBuffer.put(yData);
                    for (int i = 0; i < uData.length; i++) {
                        inputBuffer.put(uData[i]);
                        if (i < vData.length) inputBuffer.put(vData[i]);
                    }

                    long pts = frame.getTimestampNs() / 1000; // ns to us
                    encoder.queueInputBuffer(inputIndex, 0, inputBuffer.position(), pts, 0);
                }
            }
            i420.release();

            // Drain output
            MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
            int outputIndex;
            while ((outputIndex = encoder.dequeueOutputBuffer(bufferInfo, 0)) >= 0) {
                ByteBuffer outputBuffer = encoder.getOutputBuffer(outputIndex);
                if (outputBuffer != null && bufferInfo.size > 0) {
                    if (!muxerStarted) {
                        MediaFormat outputFormat = encoder.getOutputFormat();
                        videoTrackIndex = muxer.addTrack(outputFormat);
                        muxer.start();
                        muxerStarted = true;
                    }
                    outputBuffer.position(bufferInfo.offset);
                    outputBuffer.limit(bufferInfo.offset + bufferInfo.size);
                    muxer.writeSampleData(videoTrackIndex, outputBuffer, bufferInfo);
                }
                encoder.releaseOutputBuffer(outputIndex, false);
            }
        } catch (Exception e) {
            Log.e(TAG, "encodeFrame error: " + e.getMessage());
        }
    }

    private void stopRecording() {
        if (!isRecording) return;
        isRecording = false;

        try {
            if (remoteVideoTrack != null && recordingSink != null) {
                remoteVideoTrack.removeSink(recordingSink);
            }
        } catch (Exception e) {}
        recordingSink = null;

        cleanupRecording();

        runOnUiThread(() -> {
            btnRecord.setText("🔴 Record");
            if (currentRecordingPath != null) {
                Toast.makeText(this, "Saved: " + currentRecordingPath, Toast.LENGTH_LONG).show();
            }
        });
    }

    private void cleanupRecording() {
        try { if (encoder != null) { encoder.stop(); encoder.release(); } } catch (Exception e) {}
        encoder = null;
        try { if (muxer != null && muxerStarted) { muxer.stop(); muxer.release(); } } catch (Exception e) {}
        muxer = null;
        muxerStarted = false;
        videoTrackIndex = -1;
    }

    // ==================== WEBRTC ====================

    private void startViewing() {
        stopRecording();
        stopViewing();

        PeerConnection.RTCConfiguration config = new PeerConnection.RTCConfiguration(WebRTCHelper.ICE_SERVERS);
        config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;

        peerConnection = WebRTCHelper.getFactory().createPeerConnection(config, new PeerConnection.Observer() {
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
                runOnUiThread(() -> {
                    TextView tv = findViewById(R.id.tvVideoStatus);
                    switch (state) {
                        case CONNECTED:
                            tv.setText("🟢 Connected - Live");
                            btnRecord.setVisibility(View.VISIBLE);
                            btnCapture.setVisibility(View.VISIBLE);
                            startAudioStream();
                            break;
                        case DISCONNECTED:
                        case FAILED:
                            tv.setText("🔴 Disconnected");
                            stopRecording();
                            stopAudioStream();
                            stopViewing();
                            // Same-device mode: DeviceWebRTC stream just ended,
                            // restart our own viewer so the screen isn't blank
                            if (DeviceWebRTC.cameraReleaseCallback != null) {
                                tv.setText("Stream ended — restarting viewer...");
                                new Handler(Looper.getMainLooper()).postDelayed(
                                    () -> startViewing(), 1500);
                            }
                            break;
                        case CHECKING:
                            tv.setText("Connecting...");
                            break;
                    }
                });
            }

            @Override
            public void onAddTrack(RtpReceiver receiver, MediaStream[] streams) {
                MediaStreamTrack track = receiver.track();
                if (track instanceof VideoTrack) {
                    Log.d(TAG, "Video track received");
                    remoteVideoTrack = (VideoTrack) track;
                    runOnUiThread(() -> {
                        remoteVideoTrack.addSink(videoView);
                        videoView.setVisibility(View.VISIBLE);
                        findViewById(R.id.tvNoVideo).setVisibility(View.GONE);
                    });
                }
            }

            @Override public void onSignalingChange(PeerConnection.SignalingState s) {}
            @Override public void onIceConnectionReceivingChange(boolean b) {}
            @Override public void onIceGatheringChange(PeerConnection.IceGatheringState s) {}
            @Override public void onAddStream(MediaStream s) {}
            @Override public void onRemoveStream(MediaStream s) {}
            @Override public void onDataChannel(DataChannel d) {}
            @Override public void onRenegotiationNeeded() {}
            @Override public void onIceCandidatesRemoved(IceCandidate[] candidates) {}
        });

        if (peerConnection == null) {
            Toast.makeText(this, "Failed to create connection", Toast.LENGTH_SHORT).show();
            return;
        }

        peerConnection.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
                new RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY));

        peerConnection.createOffer(new SdpObserver() {
            @Override
            public void onCreateSuccess(SessionDescription offer) {
                peerConnection.setLocalDescription(new SimpleSdpObserver(), offer);
                Map<String, Object> data = new HashMap<>();
                data.put("type", "offer");
                data.put("sdp", offer.description);
                data.put("camera", useFrontCamera ? "front" : "back");
                data.put("timestamp", System.currentTimeMillis()); // needed for stale-offer rejection
                rtcRef.child("offer").setValue(data);
                listenForAnswer();
                listenDeviceCandidates();
            }

            @Override public void onSetSuccess() {}
            @Override public void onCreateFailure(String s) { Log.e(TAG, "Create offer failed: " + s); }
            @Override public void onSetFailure(String s) {}
        }, new MediaConstraints());
    }

    private void listenForAnswer() {
        answerListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!snapshot.exists() || peerConnection == null) return;
                String type = snapshot.child("type").getValue(String.class);
                String sdp = snapshot.child("sdp").getValue(String.class);
                if (!"answer".equals(type) || sdp == null) return;
                peerConnection.setRemoteDescription(new SimpleSdpObserver(),
                        new SessionDescription(SessionDescription.Type.ANSWER, sdp));
                rtcRef.child("offer").removeValue();
                rtcRef.child("answer").removeValue();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {}
        };
        rtcRef.child("answer").addValueEventListener(answerListener);
    }

    private void listenDeviceCandidates() {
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
        rtcRef.child("device_candidates").addValueEventListener(iceListener);
    }

    private void stopViewing() {
        stopViewingLocal(true); // normal stop — also cleans Firebase
    }

    private void stopViewingLocal(boolean cleanFirebase) {
        remoteVideoTrack = null;
        try { if (answerListener != null) { rtcRef.child("answer").removeEventListener(answerListener); answerListener = null; } } catch (Exception e) {}
        try { if (iceListener != null) { rtcRef.child("device_candidates").removeEventListener(iceListener); iceListener = null; } } catch (Exception e) {}
        try { if (peerConnection != null) { peerConnection.close(); peerConnection = null; } } catch (Exception e) {}
        // Only wipe Firebase when explicitly stopping, not during camera handoff —
        // the offer must stay so DeviceWebRTC can pick it up
        if (cleanFirebase) {
            try { rtcRef.removeValue(); } catch (Exception e) {}
        }
        runOnUiThread(() -> {
            btnRecord.setVisibility(View.GONE);
            btnCapture.setVisibility(View.GONE);
            try {
                videoView.setVisibility(View.GONE);
                findViewById(R.id.tvNoVideo).setVisibility(View.VISIBLE);
            } catch (Exception e) {}
        });
    }

    // ==================== DIRECT CAMERA PREVIEW (same-device mode) ====================

    private void startDirectPreview(boolean front) {
        stopDirectPreview(); // stop any existing session first

        TextView tvStatus = findViewById(R.id.tvVideoStatus);

        if (androidx.core.content.ContextCompat.checkSelfPermission(this,
                android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            tvStatus.setText("Camera permission not granted");
            return;
        }

        cameraThread = new HandlerThread("DirectCameraThread");
        cameraThread.start();
        cameraHandler = new Handler(cameraThread.getLooper());

        localPreview.setVisibility(View.VISIBLE);
        videoView.setVisibility(View.GONE);
        findViewById(R.id.tvNoVideo).setVisibility(View.GONE);
        btnCapture.setVisibility(View.VISIBLE);

        // Open camera once the TextureView surface is ready
        if (localPreview.isAvailable()) {
            openDirectCamera(front, localPreview.getSurfaceTexture());
        } else {
            localPreview.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                @Override
                public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                    openDirectCamera(front, st);
                }
                @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {}
                @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) { return true; }
                @Override public void onSurfaceTextureUpdated(SurfaceTexture st) {}
            });
        }
    }

    private void openDirectCamera(boolean front, SurfaceTexture surfaceTexture) {
        TextView tvStatus = findViewById(R.id.tvVideoStatus);
        try {
            CameraManager cm = (CameraManager) getSystemService(CAMERA_SERVICE);
            String cameraId = null;
            int sensorOrientation = 0;
            for (String id : cm.getCameraIdList()) {
                CameraCharacteristics ch = cm.getCameraCharacteristics(id);
                Integer facing = ch.get(CameraCharacteristics.LENS_FACING);
                if (front && facing == CameraCharacteristics.LENS_FACING_FRONT) {
                    cameraId = id;
                    sensorOrientation = ch.get(CameraCharacteristics.SENSOR_ORIENTATION);
                    break;
                }
                if (!front && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    cameraId = id;
                    sensorOrientation = ch.get(CameraCharacteristics.SENSOR_ORIENTATION);
                    break;
                }
            }
            if (cameraId == null) {
                runOnUiThread(() -> tvStatus.setText("Camera not found"));
                return;
            }

            // Apply rotation to TextureView
            final int rotation = sensorOrientation;
            final boolean isFront = front;
            runOnUiThread(() -> {
                Matrix matrix = new Matrix();
                matrix.postRotate(rotation, localPreview.getWidth() / 2f, localPreview.getHeight() / 2f);
                if (isFront) matrix.postScale(-1, 1, localPreview.getWidth() / 2f, localPreview.getHeight() / 2f);
                localPreview.setTransform(matrix);
            });

            surfaceTexture.setDefaultBufferSize(1280, 720);
            Surface surface = new Surface(surfaceTexture);

            final String finalId = cameraId;
            cm.openCamera(finalId, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice camera) {
                    localCamera = camera;
                    try {
                        CaptureRequest.Builder builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                        builder.addTarget(surface);
                        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);

                        camera.createCaptureSession(java.util.Arrays.asList(surface),
                            new CameraCaptureSession.StateCallback() {
                                @Override
                                public void onConfigured(CameraCaptureSession session) {
                                    localSession = session;
                                    try {
                                        session.setRepeatingRequest(builder.build(), null, cameraHandler);
                                        runOnUiThread(() -> {
                                            tvStatus.setText("🟢 Live — " + (isFront ? "Front" : "Back") + " Camera");
                                        });
                                    } catch (Exception e) {
                                        runOnUiThread(() -> tvStatus.setText("Preview failed: " + e.getMessage()));
                                    }
                                }
                                @Override
                                public void onConfigureFailed(CameraCaptureSession session) {
                                    runOnUiThread(() -> tvStatus.setText("Camera session failed"));
                                }
                            }, cameraHandler);
                    } catch (Exception e) {
                        runOnUiThread(() -> tvStatus.setText("Camera error: " + e.getMessage()));
                    }
                }
                @Override public void onDisconnected(CameraDevice camera) { camera.close(); localCamera = null; }
                @Override public void onError(CameraDevice camera, int error) {
                    camera.close(); localCamera = null;
                    runOnUiThread(() -> tvStatus.setText("Camera error code: " + error));
                }
            }, cameraHandler);

        } catch (Exception e) {
            Log.e(TAG, "openDirectCamera failed: " + e.getMessage());
            runOnUiThread(() -> tvStatus.setText("Failed: " + e.getMessage()));
        }
    }

    private void stopDirectPreview() {
        try { if (localSession != null) { localSession.close(); localSession = null; } } catch (Exception e) {}
        try { if (localCamera != null) { localCamera.close(); localCamera = null; } } catch (Exception e) {}
        try { if (cameraThread != null) { cameraThread.quitSafely(); cameraThread = null; } } catch (Exception e) {}
        cameraHandler = null;
        runOnUiThread(() -> {
            localPreview.setVisibility(View.GONE);
            btnCapture.setVisibility(View.GONE);
            try { findViewById(R.id.tvNoVideo).setVisibility(View.VISIBLE); } catch (Exception e) {}
        });
    }

    @Override
    protected void onDestroy() {
        DeviceWebRTC.unregisterCameraReleaseCallback();
        try { stopDirectPreview(); } catch (Exception e) {}
        try { stopRecording(); } catch (Exception e) {}
        try { stopAudioStream(); } catch (Exception e) {}
        try { stopViewing(); } catch (Exception e) {}
        try { if (videoView != null) videoView.release(); } catch (Exception e) {}
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        AdminSession.get().onAdminScreenResumed();
        if (!AdminSession.get().isAuthenticated()) finish();
    }

    @Override
    protected void onPause() {
        super.onPause();
        AdminSession.get().onAdminScreenPaused();
    }

    private static class SimpleSdpObserver implements SdpObserver {
        @Override public void onCreateSuccess(SessionDescription sd) {}
        @Override public void onSetSuccess() {}
        @Override public void onCreateFailure(String s) { Log.e(TAG, "SDP fail: " + s); }
        @Override public void onSetFailure(String s) { Log.e(TAG, "SDP set fail: " + s); }
    }
}
