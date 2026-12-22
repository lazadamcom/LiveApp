
package com.liveapp.sharer;

import android.content.Context;
import android.content.Intent;
import android.util.DisplayMetrics;
import android.util.Log;

import org.webrtc.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class WebRTCManager {

    public interface SignalingListener {
        void onLocalDescription(String type, String sdp);
        void onLocalIceCandidate(String mid, int line, String candidate);
        void onConnectionState(String state);
    }

    private static final String TAG = "LiveApp";

    private EglBase eglBase;
    private PeerConnectionFactory factory;
    private SurfaceTextureHelper surfaceTextureHelper;
    private ScreenCapturerAndroid screenCapturer;
    private VideoSource videoSource;
    private VideoTrack videoTrack;
    private PeerConnection peerConnection;

    private SignalingListener signalingListener;

    private final List<IceCandidate> pendingRemoteCandidates =
            new ArrayList<>();

    private volatile boolean remoteDescriptionSet = false;
    private volatile boolean stopping = false;
    private volatile boolean projectionStopped = false;

    public void setSignalingListener(SignalingListener listener) {
        signalingListener = listener;
    }

    public void startCapture(Context context, Intent permissionData) {

        stopping = false;
        projectionStopped = false;
        remoteDescriptionSet = false;

        Context appContext = context.getApplicationContext();

        try {
            PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions
                            .builder(appContext)
                            .createInitializationOptions()
            );

            eglBase = EglBase.create();

            factory = PeerConnectionFactory.builder()
                    .setVideoEncoderFactory(
                            new DefaultVideoEncoderFactory(
                                    eglBase.getEglBaseContext(),
                                    true,
                                    true
                            )
                    )
                    .setVideoDecoderFactory(
                            new DefaultVideoDecoderFactory(
                                    eglBase.getEglBaseContext()
                            )
                    )
                    .createPeerConnectionFactory();

            surfaceTextureHelper = SurfaceTextureHelper.create(
                    "LiveAppCaptureThread",
                    eglBase.getEglBaseContext()
            );

            videoSource = factory.createVideoSource(true);

            screenCapturer = new ScreenCapturerAndroid(
                    permissionData,
                    new android.media.projection.MediaProjection.Callback() {
                        @Override
                        public void onStop() {
                            Log.d(TAG, "MediaProjection stopped");
                            projectionStopped = true;

                            SignalingListener listener =
                                    signalingListener;

                            if (listener != null) {
                                listener.onConnectionState(
                                        "SCREEN_CAPTURE_STOPPED"
                                );
                            }
                        }
                    }
            );

            screenCapturer.initialize(
                    surfaceTextureHelper,
                    appContext,
                    videoSource.getCapturerObserver()
            );

            DisplayMetrics metrics =
                    appContext.getResources().getDisplayMetrics();

            int width = metrics.widthPixels;
            int height = metrics.heightPixels;

            width -= width % 2;
            height -= height % 2;

            if (width <= 0 || height <= 0) {
                throw new IllegalStateException(
                        "Invalid screen dimensions"
                );
            }

            videoTrack = factory.createVideoTrack(
                    "LiveAppScreen",
                    videoSource
            );

            videoTrack.setEnabled(true);

            screenCapturer.startCapture(width, height, 15);

            createPeerConnection();

        } catch (Exception e) {
            Log.e(TAG, "Screen capture startup failed", e);
            stopCapture();

            throw new IllegalStateException(
                    "Could not start screen sharing",
                    e
            );
        }
    }

    private void createPeerConnection() {

        if (factory == null || videoTrack == null || stopping) {
            throw new IllegalStateException(
                    "WebRTC is not ready"
            );
        }

        String turnUsername =
                BuildConfig.METERED_TURN_USERNAME;

        String turnPassword =
                BuildConfig.METERED_TURN_CREDENTIAL;

        if (turnUsername == null || turnUsername.trim().isEmpty()
                || turnPassword == null || turnPassword.trim().isEmpty()) {

            throw new IllegalStateException(
                    "TURN credentials are missing. Check GitHub Actions secrets."
            );
        }

        List<PeerConnection.IceServer> iceServers =
                new ArrayList<>();

        iceServers.add(
                PeerConnection.IceServer.builder(
                        "stun:stun.relay.metered.ca:80"
                ).createIceServer()
        );

        String[] turnUrls = {
                "turn:standard.relay.metered.ca:80",
                "turn:standard.relay.metered.ca:80?transport=tcp",
                "turn:standard.relay.metered.ca:443",
                "turns:standard.relay.metered.ca:443?transport=tcp"
        };

        for (String url : turnUrls) {
            iceServers.add(
                    PeerConnection.IceServer.builder(url)
                            .setUsername(turnUsername)
                            .setPassword(turnPassword)
                            .createIceServer()
            );
        }

        PeerConnection.RTCConfiguration configuration =
                new PeerConnection.RTCConfiguration(iceServers);

        peerConnection = factory.createPeerConnection(
                configuration,
                new PeerConnection.Observer() {

                    @Override
                    public void onSignalingChange(
                            PeerConnection.SignalingState state) {
                        Log.d(TAG, "Signaling: " + state);
                    }

                    @Override
                    public void onIceConnectionChange(
                            PeerConnection.IceConnectionState state) {

                        Log.d(TAG, "ICE: " + state);

                        SignalingListener listener =
                                signalingListener;

                        if (listener != null && !stopping) {
                            listener.onConnectionState(state.toString());
                        }
                    }

                    @Override
                    public void onIceConnectionReceivingChange(
                            boolean receiving) {
                    }

                    @Override
                    public void onIceGatheringChange(
                            PeerConnection.IceGatheringState state) {
                        Log.d(TAG, "ICE gathering: " + state);
                    }

                    @Override
                    public void onIceCandidate(IceCandidate candidate) {

                        SignalingListener listener =
                                signalingListener;

                        if (listener != null && !stopping) {
                            listener.onLocalIceCandidate(
                                    candidate.sdpMid,
                                    candidate.sdpMLineIndex,
                                    candidate.sdp
                            );
                        }
                    }

                    @Override
                    public void onIceCandidatesRemoved(
                            IceCandidate[] candidates) {
                    }

                    @Override
                    public void onAddStream(MediaStream stream) {
                    }

                    @Override
                    public void onRemoveStream(MediaStream stream) {
                    }

                    @Override
                    public void onDataChannel(DataChannel channel) {
                    }

                    @Override
                    public void onRenegotiationNeeded() {
                    }

                    @Override
                    public void onAddTrack(
                            RtpReceiver receiver,
                            MediaStream[] streams) {
                    }
                }
        );

        if (peerConnection == null) {
            throw new IllegalStateException(
                    "Could not create WebRTC connection"
            );
        }

        peerConnection.addTrack(
                videoTrack,
                Collections.singletonList("LiveAppStream")
        );

        Log.d(TAG, "WebRTC peer connection created");
    }

    public synchronized void restartPeerConnection() {

        if (stopping || factory == null || videoTrack == null
                || projectionStopped) {
            Log.w(TAG, "Cannot restart WebRTC: capture is unavailable.");
            return;
        }

        Log.d(TAG, "Restarting WebRTC peer connection.");

        remoteDescriptionSet = false;

        synchronized (pendingRemoteCandidates) {
            pendingRemoteCandidates.clear();
        }

        if (peerConnection != null) {
            try {
                peerConnection.close();
                peerConnection.dispose();
            } catch (Exception e) {
                Log.e(TAG, "Old peer cleanup failed", e);
            }

            peerConnection = null;
        }

        try {
            createPeerConnection();
            createOffer();

        } catch (Exception e) {
            Log.e(TAG, "WebRTC reconnection failed", e);

            SignalingListener listener = signalingListener;

            if (listener != null) {
                listener.onConnectionState("RECONNECT_FAILED");
            }
        }
    }

    public void createOffer() {

        PeerConnection pc = peerConnection;

        if (pc == null || stopping) return;

        pc.createOffer(new SimpleSdpObserver() {

            @Override
            public void onCreateSuccess(
                    SessionDescription description) {

                if (stopping || peerConnection != pc) return;

                pc.setLocalDescription(
                        new SimpleSdpObserver() {

                            @Override
                            public void onSetSuccess() {

                                if (stopping || peerConnection != pc) {
                                    return;
                                }

                                Log.d(TAG, "Local offer ready");

                                SignalingListener listener =
                                        signalingListener;

                                if (listener != null) {
                                    listener.onLocalDescription(
                                            "offer",
                                            description.description
                                    );
                                }
                            }

                            @Override
                            public void onSetFailure(String error) {
                                Log.e(TAG,
                                        "Local offer failed: " + error);
                            }
                        },
                        description
                );
            }

            @Override
            public void onCreateFailure(String error) {
                Log.e(TAG, "Offer creation failed: " + error);
            }

        }, new MediaConstraints());
    }

    public void acceptAnswer(String sdp) {

        PeerConnection pc = peerConnection;

        if (pc == null || stopping || remoteDescriptionSet) return;

        SessionDescription answer = new SessionDescription(
                SessionDescription.Type.ANSWER,
                sdp
        );

        pc.setRemoteDescription(
                new SimpleSdpObserver() {

                    @Override
                    public void onSetSuccess() {

                        if (stopping || peerConnection != pc) return;

                        remoteDescriptionSet = true;
                        flushRemoteCandidates();

                        Log.d(TAG, "Remote answer applied");
                    }

                    @Override
                    public void onSetFailure(String error) {
                        Log.e(TAG,
                                "Remote answer failed: " + error);
                    }
                },
                answer
        );
    }

    public void addRemoteIceCandidate(
            String mid,
            int line,
            String candidate) {

        if (stopping) return;

        IceCandidate iceCandidate =
                new IceCandidate(mid, line, candidate);

        PeerConnection pc = peerConnection;

        synchronized (pendingRemoteCandidates) {

            if (pc == null || !remoteDescriptionSet) {
                pendingRemoteCandidates.add(iceCandidate);
                Log.d(TAG, "Remote ICE candidate queued");
                return;
            }
        }

        boolean added = pc.addIceCandidate(iceCandidate);

        if (!added) {
            Log.w(TAG, "Could not add remote ICE candidate");
        }
    }

    private void flushRemoteCandidates() {

        PeerConnection pc = peerConnection;

        if (pc == null || !remoteDescriptionSet || stopping) {
            return;
        }

        List<IceCandidate> candidates;

        synchronized (pendingRemoteCandidates) {
            candidates = new ArrayList<>(pendingRemoteCandidates);
            pendingRemoteCandidates.clear();
        }

        int applied = 0;

        for (IceCandidate candidate : candidates) {
            if (pc.addIceCandidate(candidate)) {
                applied++;
            }
        }

        Log.d(TAG,
                "Applied queued ICE candidates: "
                        + applied + "/" + candidates.size());
    }

    public VideoTrack getVideoTrack() {
        return videoTrack;
    }

    public void stopCapture() {
        stopCaptureInternal(true);
    }

    private synchronized void stopCaptureInternal(
            boolean stopScreenCapturer) {

        if (stopping) return;

        stopping = true;
        remoteDescriptionSet = false;

        synchronized (pendingRemoteCandidates) {
            pendingRemoteCandidates.clear();
        }

        if (peerConnection != null) {
            try {
                peerConnection.close();
                peerConnection.dispose();
            } catch (Exception e) {
                Log.e(TAG, "Peer cleanup failed", e);
            }

            peerConnection = null;
        }

        if (screenCapturer != null) {
            try {
                if (stopScreenCapturer && !projectionStopped) {
                    screenCapturer.stopCapture();
                }

                screenCapturer.dispose();

            } catch (Exception e) {
                Log.e(TAG, "Screen capturer cleanup failed", e);
            }

            screenCapturer = null;
        }

        if (videoTrack != null) {
            videoTrack.dispose();
            videoTrack = null;
        }

        if (videoSource != null) {
            videoSource.dispose();
            videoSource = null;
        }

        if (surfaceTextureHelper != null) {
            surfaceTextureHelper.dispose();
            surfaceTextureHelper = null;
        }

        if (factory != null) {
            factory.dispose();
            factory = null;
        }

        if (eglBase != null) {
            eglBase.release();
            eglBase = null;
        }

        Log.d(TAG, "WebRTC resources released");
    }

    private static class SimpleSdpObserver implements SdpObserver {

        @Override
        public void onCreateSuccess(SessionDescription description) {
        }

        @Override
        public void onSetSuccess() {
        }

        @Override
        public void onCreateFailure(String error) {
            Log.e(TAG, "SDP creation error: " + error);
        }

        @Override
        public void onSetFailure(String error) {
            Log.e(TAG, "SDP setting error: " + error);
        }
    }
}
