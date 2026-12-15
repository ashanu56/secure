package com.voicerecorder.app;

import android.content.Context;
import android.util.Log;

import org.webrtc.*;

import java.util.ArrayList;
import java.util.List;

public class WebRTCHelper {

    private static final String TAG = "WebRTCHelper";

    public static final List<PeerConnection.IceServer> ICE_SERVERS = new ArrayList<PeerConnection.IceServer>() {{
        add(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer());
        add(PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer());
    }};

    private static PeerConnectionFactory factory;
    private static EglBase eglBase;
    private static boolean initialized = false;

    public static synchronized void initialize(Context context) {
        if (initialized) return;
        try {
            PeerConnectionFactory.InitializationOptions options =
                    PeerConnectionFactory.InitializationOptions.builder(context.getApplicationContext())
                            .setEnableInternalTracer(false)
                            .createInitializationOptions();
            PeerConnectionFactory.initialize(options);

            eglBase = EglBase.create();

            PeerConnectionFactory.Options factoryOptions = new PeerConnectionFactory.Options();
            factory = PeerConnectionFactory.builder()
                    .setOptions(factoryOptions)
                    .setVideoEncoderFactory(new DefaultVideoEncoderFactory(
                            eglBase.getEglBaseContext(), true, true))
                    .setVideoDecoderFactory(new DefaultVideoDecoderFactory(
                            eglBase.getEglBaseContext()))
                    .createPeerConnectionFactory();

            initialized = true;
            Log.d(TAG, "WebRTC initialized");
        } catch (Exception e) {
            Log.e(TAG, "WebRTC initialization failed: " + e.getMessage());
            throw e;
        }
    }

    /**
     * Dispose the factory and EGL context, resetting the initialized flag.
     * Must be called from DeviceService.onDestroy() so the native audio device
     * module and network threads don't survive service restarts.
     */
    public static synchronized void dispose() {
        try {
            if (factory != null) {
                factory.dispose();
                factory = null;
            }
        } catch (Exception e) {
            Log.e(TAG, "factory dispose failed: " + e.getMessage());
        }
        try {
            if (eglBase != null) {
                eglBase.release();
                eglBase = null;
            }
        } catch (Exception e) {
            Log.e(TAG, "eglBase release failed: " + e.getMessage());
        }
        initialized = false;
        Log.d(TAG, "WebRTC disposed");
    }

    public static PeerConnectionFactory getFactory() {
        return factory;
    }

    public static EglBase getEglBase() {
        return eglBase;
    }
}
