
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

    private boolean remoteDescriptionSet = false;

    public void setSignalingListener(SignalingListener listener) {
        signalingListener = listener;
    }

    public void startCapture(Context context, Intent permissionData) {

        Context appContext = context.getApplicationContext();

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
                        stopCapture();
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

        videoTrack = factory.createVideoTrack(
                "LiveAppScreen",
                videoSource
        );

        videoTrack.setEnabled(true);

        screenCapturer.startCapture(width, height, 15);

        createPeerConnection();
    }

    private void createPeerConnection() {

        if (factory == null || videoTrack == null) {
            return;
        }

        
String turnUsername = "b8f1a70f0c881240f1becb55";
String turnPassword = "pOLac957Aup5ca4h";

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

                        if (signalingListener != null) {
                            signalingListener.onConnectionState(
                                    state.toString()
                            );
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
                        if (signalingListener != null) {
                            signalingListener.onLocalIceCandidate(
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

    public void createOffer() {

        if (peerConnection == null) return;

        peerConnection.createOffer(new SimpleSdpObserver() {

            @Override
            public void onCreateSuccess(SessionDescription description) {

                peerConnection.setLocalDescription(
                        new SimpleSdpObserver() {

                            @Override
                            public void onSetSuccess() {
                                Log.d(TAG, "Local offer is ready");

                                if (signalingListener != null) {
                                    signalingListener.onLocalDescription(
                                            "offer",
                                            description.description
                                    );
                                }
                            }

                            @Override
                            public void onSetFailure(String error) {
                                Log.e(TAG, "Setting local offer failed: " + error);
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

    public void acceptOffer(String sdp) {

        if (peerConnection == null) return;

        SessionDescription offer = new SessionDescription(
                SessionDescription.Type.OFFER,
                sdp
        );

        peerConnection.setRemoteDescription(
                new SimpleSdpObserver() {

                    @Override
                    public void onSetSuccess() {
                        remoteDescriptionSet = true;
                        flushRemoteCandidates();
                        createAnswer();
                    }

                    @Override
                    public void onSetFailure(String error) {
                        Log.e(TAG, "Applying remote offer failed: " + error);
                    }
                },
                offer
        );
    }

    private void createAnswer() {

        if (peerConnection == null) return;

        peerConnection.createAnswer(new SimpleSdpObserver() {

            @Override
            public void onCreateSuccess(SessionDescription description) {

                peerConnection.setLocalDescription(
                        new SimpleSdpObserver() {

                            @Override
                            public void onSetSuccess() {
                                Log.d(TAG, "Local answer is ready");

                                if (signalingListener != null) {
                                    signalingListener.onLocalDescription(
                                            "answer",
                                            description.description
                                    );
                                }
                            }

                            @Override
                            public void onSetFailure(String error) {
                                Log.e(TAG, "Setting local answer failed: " + error);
                            }
                        },
                        description
                );
            }

            @Override
            public void onCreateFailure(String error) {
                Log.e(TAG, "Answer creation failed: " + error);
            }

        }, new MediaConstraints());
    }

    public void acceptAnswer(String sdp) {

        if (peerConnection == null) return;

        SessionDescription answer = new SessionDescription(
                SessionDescription.Type.ANSWER,
                sdp
        );

        peerConnection.setRemoteDescription(
                new SimpleSdpObserver() {

                    @Override
                    public void onSetSuccess() {
                        remoteDescriptionSet = true;
                        flushRemoteCandidates();
                        Log.d(TAG, "Remote answer applied");
                    }

                    @Override
                    public void onSetFailure(String error) {
                        Log.e(TAG, "Applying remote answer failed: " + error);
                    }
                },
                answer
        );
    }

    public void addRemoteIceCandidate(
            String mid,
            int line,
            String candidate) {

        IceCandidate iceCandidate =
                new IceCandidate(mid, line, candidate);

        if (peerConnection == null || !remoteDescriptionSet) {
            pendingRemoteCandidates.add(iceCandidate);

            Log.d(TAG, "Remote ICE candidate queued");
            return;
        }

        peerConnection.addIceCandidate(iceCandidate);
    }

    private void flushRemoteCandidates() {

        if (peerConnection == null || !remoteDescriptionSet) {
            return;
        }

        for (IceCandidate candidate :
                new ArrayList<>(pendingRemoteCandidates)) {

            peerConnection.addIceCandidate(candidate);
        }

        Log.d(
                TAG,
                "Applied queued ICE candidates: "
                        + pendingRemoteCandidates.size()
        );

        pendingRemoteCandidates.clear();
    }

    public VideoTrack getVideoTrack() {
        return videoTrack;
    }

    public void stopCapture() {

        try {
            remoteDescriptionSet = false;
            pendingRemoteCandidates.clear();

            if (peerConnection != null) {
                peerConnection.close();
                peerConnection.dispose();
                peerConnection = null;
            }

            if (screenCapturer != null) {
                screenCapturer.stopCapture();
                screenCapturer.dispose();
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

        } catch (Exception e) {
            Log.e(TAG, "Error stopping WebRTC", e);
        }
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
