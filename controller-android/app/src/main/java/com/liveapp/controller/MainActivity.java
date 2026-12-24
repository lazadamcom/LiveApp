package com.liveapp.controller;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.firebase.FirebaseApp;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.database.ChildEventListener;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import org.webrtc.DataChannel;
import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.MediaStreamTrack;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RendererCommon;
import org.webrtc.RtpReceiver;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.SurfaceViewRenderer;
import org.webrtc.VideoSink;
import org.webrtc.VideoTrack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

public class MainActivity extends Activity {

    private static final String TAG = "LiveAppController";
    private static final long DISCONNECT_GRACE_MS = 5000;
    private static final long AUTO_RECOVERY_INTERVAL_MS = 3000;

    private final Handler handler = new Handler(Looper.getMainLooper());

    private FrameLayout rootContainer;
    private LinearLayout controlsPanel;
    private EditText pairingInput;
    private TextView statusText;
    private Button connectButton;
    private Button disconnectButton;
    private Button exitFullscreenButton;

    private FrameLayout videoContainer;
    private SurfaceViewRenderer videoRenderer;
    private View touchOverlay;

    private float touchStartX;
    private float touchStartY;
    private float lastMoveX;
    private float lastMoveY;
    private boolean touchStarted = false;

    private FirebaseAuth auth;
    private DatabaseReference database;
    private DatabaseReference roomRef;

    private ValueEventListener metaListener;
    private ValueEventListener offerListener;
    private ChildEventListener candidateListener;
    private ValueEventListener connectedListener;

    private PeerConnectionFactory factory;
    private PeerConnection peerConnection;
    private EglBase eglBase;

    private VideoTrack remoteVideoTrack;

    private volatile int remoteVideoWidth = 0;
    private volatile int remoteVideoHeight = 0;

    private volatile boolean videoReady = false;
    private volatile boolean iceConnected = false;
    private volatile boolean remoteDescriptionSet = false;

    private final VideoSink sizeObserver = frame -> {
        remoteVideoWidth = frame.getRotatedWidth();
        remoteVideoHeight = frame.getRotatedHeight();
        if (!videoReady && remoteVideoWidth > 0 && remoteVideoHeight > 0) {
            videoReady = true;
            if (iceConnected) {
                setFullscreenMode(true);
                setStatus("Connected. Receiving Sharer's screen.");
            }
        }
    };

    private final List<IceCandidate> pendingCandidates = new ArrayList<>();

    private boolean connectionStarted = false;
    private boolean offerProcessing = false;
    private boolean answerCreated = false;
    private boolean rendererInitialized = false;
    private boolean disconnecting = false;
    private boolean autoRecoveryScheduled = false;

    private String roomId;
    private String activeUid;
    private String activeSessionId;
    private String lastAppliedOfferSdp;

    private final Runnable disconnectStatusRunnable = () -> {
        if (!disconnecting && connectionStarted && !iceConnected) {
            setStatus("Connection interrupted. Waiting for Sharer recovery...");
        }
    };

    private final Runnable autoRecoveryRunnable = new Runnable() {
        @Override
        public void run() {
            autoRecoveryScheduled = false;
            if (disconnecting || roomRef == null || activeUid == null || roomId == null) {
                return;
            }
            if (iceConnected && videoReady) {
                return;
            }

            if (peerConnection != null) {
                try {
                    peerConnection.restartIce();
                } catch (Exception ignored) {
                }
            }

            reassertJoinRequest();

            if (activeSessionId != null) {
                reattachSignalingListeners();
            }

            scheduleAutoRecovery();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        buildInterface();

        FirebaseApp.initializeApp(this);
        auth = FirebaseAuth.getInstance();

        database = FirebaseDatabase.getInstance(
                "https://liveapp-a8a39-default-rtdb.asia-southeast1.firebasedatabase.app/"
        ).getReference();

        try {
            initializeWebRTC();
        } catch (Exception e) {
            Log.e(TAG, "WebRTC initialization failed", e);
            setStatus("Video system initialization failed");
            connectButton.setEnabled(false);
            return;
        }

        attachConnectionStateListener();

        auth.signInAnonymously()
                .addOnSuccessListener(result -> {
                    activeUid = result.getUser().getUid();
                    setStatus("Ready to connect");
                    connectButton.setEnabled(true);
                })
                .addOnFailureListener(error -> {
                    setStatus("Authentication failed");
                    Log.e(TAG, "Firebase authentication failed", error);
                });
    }

    private void attachConnectionStateListener() {
        if (connectedListener != null) return;
        connectedListener = new ValueEventListener() {
            @Override
            public void onDataChange(DataSnapshot snapshot) {
                Boolean connected = snapshot.getValue(Boolean.class);
                if (Boolean.TRUE.equals(connected) && !disconnecting && roomRef != null && activeUid != null) {
                    reassertJoinRequest();
                    if (connectionStarted && !iceConnected) {
                        handler.removeCallbacks(autoRecoveryRunnable);
                        autoRecoveryScheduled = false;
                        handler.post(autoRecoveryRunnable);
                    }
                }
            }

            @Override
            public void onCancelled(DatabaseError error) {}
        };
        database.getRoot().child(".info/connected").addValueEventListener(connectedListener);
    }

    private void scheduleAutoRecovery() {
        if (disconnecting || autoRecoveryScheduled || roomRef == null) return;
        autoRecoveryScheduled = true;
        handler.postDelayed(autoRecoveryRunnable, AUTO_RECOVERY_INTERVAL_MS);
    }

    private void cancelAutoRecovery() {
        autoRecoveryScheduled = false;
        handler.removeCallbacks(autoRecoveryRunnable);
        handler.removeCallbacks(disconnectStatusRunnable);
    }

    private void reassertJoinRequest() {
        if (roomId == null || activeUid == null) return;
        database.child("joinRequests")
                .child(roomId)
                .child(activeUid)
                .setValue(new RequestData(System.currentTimeMillis(), "auto"));
    }

    private void buildInterface() {
        rootContainer = new FrameLayout(this);
        rootContainer.setBackgroundColor(Color.BLACK);

        videoContainer = new FrameLayout(this);
        videoContainer.setBackgroundColor(Color.BLACK);
        rootContainer.addView(
                videoContainer,
                new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                )
        );

        controlsPanel = new LinearLayout(this);
        controlsPanel.setOrientation(LinearLayout.VERTICAL);
        controlsPanel.setPadding(24, 32, 24, 24);
        controlsPanel.setBackgroundColor(Color.argb(235, 12, 14, 20));

        TextView heading = new TextView(this);
        heading.setText("LiveApp");
        heading.setTextSize(28);
        heading.setTextColor(Color.WHITE);
        heading.setGravity(Gravity.CENTER);
        heading.setPadding(0, 12, 0, 18);

        pairingInput = new EditText(this);
        pairingInput.setSingleLine(true);
        pairingInput.setHint("Enter pairing ID");
        pairingInput.setTextColor(Color.WHITE);
        pairingInput.setHintTextColor(Color.GRAY);
        pairingInput.setPadding(20, 14, 20, 14);
        pairingInput.setBackgroundColor(Color.rgb(35, 38, 48));

        connectButton = new Button(this);
        connectButton.setText("Connect");
        connectButton.setEnabled(false);

        disconnectButton = new Button(this);
        disconnectButton.setText("Disconnect");
        disconnectButton.setEnabled(false);

        statusText = new TextView(this);
        statusText.setText("Starting LiveApp...");
        statusText.setTextSize(14);
        statusText.setTextColor(Color.LTGRAY);
        statusText.setGravity(Gravity.CENTER);
        statusText.setPadding(0, 10, 0, 10);

        controlsPanel.addView(heading);
        controlsPanel.addView(pairingInput);
        controlsPanel.addView(connectButton);
        controlsPanel.addView(disconnectButton);
        controlsPanel.addView(statusText);

        rootContainer.addView(
                controlsPanel,
                new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP
                )
        );

        exitFullscreenButton = new Button(this);
        exitFullscreenButton.setText("Exit");
        exitFullscreenButton.setTextColor(Color.WHITE);
        exitFullscreenButton.setBackgroundColor(Color.argb(170, 20, 20, 26));
        exitFullscreenButton.setVisibility(View.GONE);

        FrameLayout.LayoutParams exitParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END
        );
        exitParams.setMargins(20, 48, 20, 20);
        rootContainer.addView(exitFullscreenButton, exitParams);

        setContentView(rootContainer);

        connectButton.setOnClickListener(v -> connect());
        disconnectButton.setOnClickListener(v -> disconnect());
        exitFullscreenButton.setOnClickListener(v -> disconnect());
    }

    private void setFullscreenMode(boolean enabled) {
        runOnUiThread(() -> {
            controlsPanel.setVisibility(enabled ? View.GONE : View.VISIBLE);
            exitFullscreenButton.setVisibility(enabled ? View.VISIBLE : View.GONE);

            View decorView = getWindow().getDecorView();
            if (enabled) {
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                decorView.setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                                | View.SYSTEM_UI_FLAG_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                );
            } else {
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                decorView.setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
            }
        });
    }

    private void initializeWebRTC() {
        PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions
                        .builder(getApplicationContext())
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

        videoRenderer = new SurfaceViewRenderer(this);
        videoRenderer.init(eglBase.getEglBaseContext(), null);
        videoRenderer.setEnableHardwareScaler(true);
        videoRenderer.setMirror(false);
        videoRenderer.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL);

        videoContainer.addView(
                videoRenderer,
                new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                )
        );

        touchOverlay = new View(this);
        touchOverlay.setBackgroundColor(Color.TRANSPARENT);

        videoContainer.addView(
                touchOverlay,
                new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                )
        );

        touchOverlay.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    touchStarted = false;
                    if (!videoReady || !iceConnected) return true;

                    float[] point = mapToVideo(event.getX(), event.getY());
                    if (point == null) return true;

                    touchStartX = point[0];
                    touchStartY = point[1];
                    lastMoveX = point[0];
                    lastMoveY = point[1];
                    touchStarted = true;
                    return true;
                }

                case MotionEvent.ACTION_MOVE: {
                    if (!touchStarted || !videoReady || !iceConnected) return true;
                    float[] point = mapToVideo(event.getX(), event.getY());
                    if (point != null) {
                        lastMoveX = point[0];
                        lastMoveY = point[1];
                    }
                    return true;
                }

                case MotionEvent.ACTION_UP: {
                    if (!touchStarted) return true;
                    touchStarted = false;
                    if (!videoReady || !iceConnected) return true;

                    float[] point = mapToVideo(event.getX(), event.getY());
                    float endX = point != null ? point[0] : lastMoveX;
                    float endY = point != null ? point[1] : lastMoveY;

                    float distanceX = Math.abs(endX - touchStartX);
                    float distanceY = Math.abs(endY - touchStartY);

                    String type = (distanceX > 0.015f || distanceY > 0.015f)
                            ? "SWIPE" : "TAP";

                    sendTouchCommand(type, touchStartX, touchStartY, endX, endY);
                    return true;
                }

                case MotionEvent.ACTION_CANCEL:
                    touchStarted = false;
                    return true;

                default:
                    return true;
            }
        });

        rendererInitialized = true;
    }

    private float[] mapToVideo(float x, float y) {
        int viewWidth = videoContainer.getWidth();
        int viewHeight = videoContainer.getHeight();
        if (viewWidth <= 0 || viewHeight <= 0) return null;

        return new float[]{
                clamp(x / viewWidth),
                clamp(y / viewHeight)
        };
    }

    private float clamp(float value) {
        return Math.max(0f, Math.min(1f, value));
    }

    private void sendTouchCommand(String type, float x, float y, float x2, float y2) {
        if (!connectionStarted || !videoReady || !iceConnected
                || disconnecting || roomRef == null
                || peerConnection == null || remoteVideoTrack == null
                || activeUid == null || activeSessionId == null) {
            return;
        }

        HashMap<String, Object> command = new HashMap<>();
        command.put("type", type);
        command.put("x", x);
        command.put("y", y);
        command.put("x2", x2);
        command.put("y2", y2);
        command.put("controllerUid", activeUid);
        command.put("createdAt", System.currentTimeMillis());
        command.put("sessionId", activeSessionId);

        roomRef.child("controlCommands")
                .push()
                .setValue(command)
                .addOnFailureListener(error -> Log.e(TAG, "Touch command failed", error));
    }

    private void connect() {
        if (activeUid == null) {
            setStatus("Connecting to Firebase...");
            return;
        }

        roomId = pairingInput.getText().toString().trim();
        if (roomId.isEmpty()) {
            setStatus("Enter a pairing ID first.");
            return;
        }

        if (connectionStarted || roomRef != null) {
            cleanupConnection();
            resetSessionState();
        }

        disconnecting = false;
        lastAppliedOfferSdp = null;
        connectButton.setEnabled(false);
        disconnectButton.setEnabled(true);
        setStatus("Auto-connecting to Sharer...");

        roomRef = database.child("rooms").child(roomId);

        database.child("joinRequests")
                .child(roomId)
                .child(activeUid)
                .setValue(new RequestData(System.currentTimeMillis(), "auto"))
                .addOnSuccessListener(unused -> {
                    if (disconnecting) return;

                    HashMap<String, Object> metaPatch = new HashMap<>();
                    metaPatch.put("controllerUid", activeUid);
                    metaPatch.put("status", "approved");

                    roomRef.child("meta")
                            .updateChildren(metaPatch)
                            .addOnSuccessListener(v -> {
                                if (!disconnecting) listenForApproval();
                            })
                            .addOnFailureListener(error -> {
                                Log.w(TAG, "Meta auto-approve blocked by rules, listening instead", error);
                                if (!disconnecting) listenForApproval();
                            });
                })
                .addOnFailureListener(error -> {
                    Log.e(TAG, "Join request failed", error);
                    setStatus("Could not request connection. Check the pairing ID.");
                    resetSession();
                });
    }

    private void listenForApproval() {
        if (roomRef == null) return;

        if (metaListener != null) {
            roomRef.child("meta").removeEventListener(metaListener);
            metaListener = null;
        }

        metaListener = new ValueEventListener() {
            @Override
            public void onDataChange(DataSnapshot snapshot) {
                if (disconnecting || roomRef == null) return;

                if (!snapshot.exists()) {
                    Log.w(TAG, "meta missing for roomId=" + roomId + ", uid=" + activeUid);
                    setStatus("Waiting for Sharer session...");
                    scheduleAutoRecovery();
                    return;
                }

                String sessionId = snapshot.child("sessionId").getValue(String.class);
                if (sessionId == null || sessionId.trim().isEmpty()) {
                    sessionId = roomId;
                }

                String controllerUid = snapshot.child("controllerUid").getValue(String.class);
                String status = snapshot.child("status").getValue(String.class);

                if (activeUid.equals(controllerUid) && "approved".equals(status)) {
                    if (!connectionStarted) {
                        activeSessionId = sessionId;
                        connectionStarted = true;
                        setStatus("Connected. Starting stream...");
                        startPeerConnection();
                    } else if (!sessionId.equals(activeSessionId)) {
                        cleanupPeerConnection();
                        lastAppliedOfferSdp = null;
                        activeSessionId = sessionId;
                        connectionStarted = true;
                        setStatus("Sharer session updated. Reconnecting...");
                        startPeerConnection();
                    } else if (!iceConnected) {
                        scheduleAutoRecovery();
                    }
                } else if ("waiting".equals(status)) {
                    setStatus("Waiting for Sharer...");
                    reassertJoinRequest();
                } else if ("rejected".equals(status)) {
                    setStatus("Connection request rejected.");
                    resetSession();
                }
            }

            @Override
            public void onCancelled(DatabaseError error) {
                Log.e(TAG, "Approval listener failed", error.toException());
                setStatus("Approval check interrupted. Retrying...");
                scheduleAutoRecovery();
            }
        };

        roomRef.child("meta").addValueEventListener(metaListener);
    }

    private void startPeerConnection() {
        if (factory == null || disconnecting || activeSessionId == null) {
            setStatus("Video system or session is unavailable.");
            return;
        }

        if (peerConnection != null) {
            cleanupPeerConnection();
        }

        offerProcessing = false;
        answerCreated = false;
        remoteDescriptionSet = false;
        videoReady = false;
        iceConnected = false;

        List<PeerConnection.IceServer> servers = new ArrayList<>();
        servers.add(PeerConnection.IceServer.builder("stun:stun.relay.metered.ca:80").createIceServer());

        String turnUsername = BuildConfig.METERED_TURN_USERNAME;
        String turnPassword = BuildConfig.METERED_TURN_CREDENTIAL;

        if (turnUsername == null || turnUsername.trim().isEmpty()
                || turnPassword == null || turnPassword.trim().isEmpty()) {
            setStatus("TURN credentials missing. Check GitHub Actions Secrets.");
            Log.e(TAG, "TURN credentials were not injected into BuildConfig.");
            return;
        }

        String[] turnUrls = {
                "turn:standard.relay.metered.ca:80",
                "turn:standard.relay.metered.ca:80?transport=tcp",
                "turn:standard.relay.metered.ca:443",
                "turns:standard.relay.metered.ca:443?transport=tcp"
        };

        for (String url : turnUrls) {
            servers.add(
                    PeerConnection.IceServer.builder(url)
                            .setUsername(turnUsername)
                            .setPassword(turnPassword)
                            .createIceServer()
            );
        }

        PeerConnection.RTCConfiguration config = new PeerConnection.RTCConfiguration(servers);

        peerConnection = factory.createPeerConnection(
                config,
                new PeerConnection.Observer() {
                    @Override
                    public void onSignalingChange(PeerConnection.SignalingState state) {}

                    @Override
                    public void onIceConnectionChange(PeerConnection.IceConnectionState state) {
                        runOnUiThread(() -> {
                            if (disconnecting) return;

                            iceConnected = state == PeerConnection.IceConnectionState.CONNECTED
                                    || state == PeerConnection.IceConnectionState.COMPLETED;

                            if (iceConnected) {
                                cancelAutoRecovery();
                                if (videoReady) {
                                    setFullscreenMode(true);
                                }
                                setStatus(videoReady
                                        ? "Connected. Receiving Sharer's screen."
                                        : "Connected. Waiting for screen video...");
                            } else if (state == PeerConnection.IceConnectionState.DISCONNECTED) {
                                setStatus("Connection interrupted. Waiting for recovery...");
                                handler.removeCallbacks(disconnectStatusRunnable);
                                handler.postDelayed(disconnectStatusRunnable, DISCONNECT_GRACE_MS);
                                scheduleAutoRecovery();
                            } else if (state == PeerConnection.IceConnectionState.FAILED) {
                                setFullscreenMode(false);
                                setStatus("Reconnecting to Sharer...");
                                handler.removeCallbacks(disconnectStatusRunnable);
                                handler.removeCallbacks(autoRecoveryRunnable);
                                autoRecoveryScheduled = false;
                                handler.post(autoRecoveryRunnable);
                            } else if (state == PeerConnection.IceConnectionState.CLOSED) {
                                setFullscreenMode(false);
                                setStatus("Reconnecting to Sharer...");
                                scheduleAutoRecovery();
                            }
                        });
                    }

                    @Override
                    public void onIceConnectionReceivingChange(boolean receiving) {}

                    @Override
                    public void onIceGatheringChange(PeerConnection.IceGatheringState state) {}

                    @Override
                    public void onIceCandidate(IceCandidate candidate) {
                        if (disconnecting || roomRef == null || activeSessionId == null) return;

                        CandidateData data = new CandidateData(
                                candidate.sdpMid,
                                candidate.sdpMLineIndex,
                                candidate.sdp,
                                activeSessionId
                        );

                        roomRef.child("controllerCandidates")
                                .push()
                                .setValue(data)
                                .addOnFailureListener(error ->
                                        Log.e(TAG, "Could not publish ICE candidate", error));
                    }

                    @Override
                    public void onIceCandidatesRemoved(IceCandidate[] candidates) {}

                    @Override
                    public void onAddStream(MediaStream stream) {}

                    @Override
                    public void onRemoveStream(MediaStream stream) {}

                    @Override
                    public void onDataChannel(DataChannel channel) {}

                    @Override
                    public void onRenegotiationNeeded() {}

                    @Override
                    public void onAddTrack(RtpReceiver receiver, MediaStream[] streams) {
                        MediaStreamTrack track = receiver.track();
                        if (track instanceof VideoTrack) {
                            VideoTrack receivedTrack = (VideoTrack) track;
                            runOnUiThread(() -> {
                                if (disconnecting || peerConnection == null) return;
                                if (remoteVideoTrack == receivedTrack) return;

                                if (remoteVideoTrack != null) {
                                    remoteVideoTrack.removeSink(videoRenderer);
                                    remoteVideoTrack.removeSink(sizeObserver);
                                }

                                remoteVideoTrack = receivedTrack;
                                remoteVideoWidth = 0;
                                remoteVideoHeight = 0;

                                remoteVideoTrack.addSink(videoRenderer);
                                remoteVideoTrack.addSink(sizeObserver);
                            });
                        }
                    }
                }
        );

        if (peerConnection == null) {
            setStatus("Could not create WebRTC connection.");
            scheduleAutoRecovery();
            return;
        }

        reattachSignalingListeners();
    }

    private void reattachSignalingListeners() {
        if (roomRef == null) return;
        if (offerListener != null) {
            roomRef.child("offer").removeEventListener(offerListener);
            offerListener = null;
        }
        if (candidateListener != null) {
            roomRef.child("ownerCandidates").removeEventListener(candidateListener);
            candidateListener = null;
        }
        listenForOwnerCandidates();
        listenForOffer();
    }

    private void listenForOffer() {
        if (roomRef == null || peerConnection == null) return;

        offerListener = new ValueEventListener() {
            @Override
            public void onDataChange(DataSnapshot snapshot) {
                if (!snapshot.exists()
                        || peerConnection == null
                        || disconnecting
                        || offerProcessing) {
                    return;
                }

                String offerSession = snapshot.child("sessionId").getValue(String.class);
                if (offerSession != null && !offerSession.trim().isEmpty()) {
                    if (activeSessionId != null && !activeSessionId.equals(offerSession)) {
                        lastAppliedOfferSdp = null;
                        cleanupPeerConnection();
                        activeSessionId = offerSession;
                        connectionStarted = true;
                        startPeerConnection();
                        return;
                    }
                    activeSessionId = offerSession;
                }

                String sdp = snapshot.child("sdp").getValue(String.class);
                if (sdp == null) return;

                if (remoteDescriptionSet && sdp.equals(lastAppliedOfferSdp)) {
                    return;
                }

                offerProcessing = true;
                PeerConnection pc = peerConnection;
                SessionDescription offer = new SessionDescription(SessionDescription.Type.OFFER, sdp);

                pc.setRemoteDescription(new SimpleSdpObserver() {
                    @Override
                    public void onSetSuccess() {
                        if (disconnecting || peerConnection != pc) return;
                        lastAppliedOfferSdp = sdp;
                        remoteDescriptionSet = true;
                        flushCandidates();
                        createAnswer();
                    }

                    @Override
                    public void onSetFailure(String error) {
                        offerProcessing = false;
                        runOnUiThread(() -> setStatus("Offer error: " + error));
                    }
                }, offer);
            }

            @Override
            public void onCancelled(DatabaseError error) {
                setStatus("Offer listener interrupted. Retrying...");
                scheduleAutoRecovery();
            }
        };

        roomRef.child("offer").addValueEventListener(offerListener);
    }

    private void createAnswer() {
        PeerConnection pc = peerConnection;
        if (pc == null || disconnecting || answerCreated) return;

        answerCreated = true;
        pc.createAnswer(new SimpleSdpObserver() {
            @Override
            public void onCreateSuccess(SessionDescription answer) {
                if (disconnecting || peerConnection != pc) return;

                pc.setLocalDescription(new SimpleSdpObserver() {
                    @Override
                    public void onSetSuccess() {
                        if (disconnecting || peerConnection != pc || roomRef == null) return;

                        DescriptionData data = new DescriptionData("answer", answer.description, activeSessionId);
                        roomRef.child("answer")
                                .setValue(data)
                                .addOnSuccessListener(unused -> setStatus("Answer sent. Connecting..."))
                                .addOnFailureListener(error -> setStatus("Answer failed: " + error.getMessage()));
                    }

                    @Override
                    public void onSetFailure(String error) {
                        setStatus("Local answer error: " + error);
                    }
                }, answer);
            }

            @Override
            public void onCreateFailure(String error) {
                answerCreated = false;
                setStatus("Could not create answer: " + error);
            }
        }, new MediaConstraints());
    }

    private void listenForOwnerCandidates() {
        if (roomRef == null) return;

        candidateListener = new ChildEventListener() {
            @Override
            public void onChildAdded(DataSnapshot snapshot, String previousChildName) {
                if (disconnecting || peerConnection == null) return;

                String candidateSession = snapshot.child("sessionId").getValue(String.class);
                if (candidateSession != null
                        && activeSessionId != null
                        && !activeSessionId.equals(candidateSession)) {
                    return;
                }

                String mid = snapshot.child("mid").getValue(String.class);
                String candidate = snapshot.child("candidate").getValue(String.class);
                Number line = readNumber(snapshot.child("line"));
                if (mid == null || line == null || candidate == null) return;

                IceCandidate iceCandidate = new IceCandidate(mid, line.intValue(), candidate);
                synchronized (pendingCandidates) {
                    if (!remoteDescriptionSet) {
                        pendingCandidates.add(iceCandidate);
                        return;
                    }
                }

                PeerConnection pc = peerConnection;
                if (pc != null) pc.addIceCandidate(iceCandidate);
            }

            @Override
            public void onChildChanged(DataSnapshot snapshot, String previousChildName) {}

            @Override
            public void onChildRemoved(DataSnapshot snapshot) {}

            @Override
            public void onChildMoved(DataSnapshot snapshot, String previousChildName) {}

            @Override
            public void onCancelled(DatabaseError error) {
                setStatus("ICE listener interrupted. Retrying...");
                scheduleAutoRecovery();
            }
        };

        roomRef.child("ownerCandidates").addChildEventListener(candidateListener);
    }

    private Number readNumber(DataSnapshot snapshot) {
        Object value = snapshot.getValue();
        return value instanceof Number ? (Number) value : null;
    }

    private void flushCandidates() {
        PeerConnection pc = peerConnection;
        if (pc == null || disconnecting) return;

        List<IceCandidate> candidates;
        synchronized (pendingCandidates) {
            candidates = new ArrayList<>(pendingCandidates);
            pendingCandidates.clear();
        }
        for (IceCandidate candidate : candidates) {
            pc.addIceCandidate(candidate);
        }
    }

    private void cleanupPeerConnection() {
        cancelAutoRecovery();

        DatabaseReference currentRoom = roomRef;
        if (currentRoom != null) {
            if (offerListener != null) {
                currentRoom.child("offer").removeEventListener(offerListener);
                offerListener = null;
            }
            if (candidateListener != null) {
                currentRoom.child("ownerCandidates").removeEventListener(candidateListener);
                candidateListener = null;
            }
        }

        if (remoteVideoTrack != null) {
            remoteVideoTrack.removeSink(videoRenderer);
            remoteVideoTrack.removeSink(sizeObserver);
            remoteVideoTrack = null;
        }

        remoteVideoWidth = 0;
        remoteVideoHeight = 0;
        videoReady = false;
        iceConnected = false;
        remoteDescriptionSet = false;
        offerProcessing = false;
        answerCreated = false;
        touchStarted = false;

        PeerConnection oldPeer = peerConnection;
        peerConnection = null;

        if (oldPeer != null) {
            try {
                oldPeer.close();
                oldPeer.dispose();
            } catch (Exception e) {
                Log.e(TAG, "Peer cleanup failed", e);
            }
        }

        synchronized (pendingCandidates) {
            pendingCandidates.clear();
        }

        if (videoRenderer != null) {
            videoRenderer.clearImage();
        }
    }

    private void cleanupConnection() {
        cancelAutoRecovery();
        if (roomRef != null && metaListener != null) {
            roomRef.child("meta").removeEventListener(metaListener);
            metaListener = null;
        }
        cleanupPeerConnection();
    }

    private void disconnect() {
        disconnecting = true;
        cancelAutoRecovery();
        setFullscreenMode(false);
        cleanupConnection();

        if (roomId != null && activeUid != null) {
            database.child("joinRequests")
                    .child(roomId)
                    .child(activeUid)
                    .removeValue();
        }

        resetSessionState();
        setStatus("Disconnected");
        connectButton.setEnabled(activeUid != null);
        disconnectButton.setEnabled(false);
    }

    private void resetSession() {
        disconnecting = true;
        cancelAutoRecovery();
        setFullscreenMode(false);
        cleanupConnection();

        if (roomId != null && activeUid != null) {
            database.child("joinRequests")
                    .child(roomId)
                    .child(activeUid)
                    .removeValue();
        }

        resetSessionState();
        connectButton.setEnabled(activeUid != null);
        disconnectButton.setEnabled(false);
    }

    private void resetSessionState() {
        roomId = null;
        roomRef = null;
        activeSessionId = null;
        lastAppliedOfferSdp = null;

        connectionStarted = false;
        remoteDescriptionSet = false;
        offerProcessing = false;
        answerCreated = false;

        videoReady = false;
        iceConnected = false;
        touchStarted = false;
        disconnecting = false;
    }

    private void setStatus(String message) {
        runOnUiThread(() -> {
            if (statusText != null) {
                statusText.setText(message);
            }
        });
    }

    @Override
    protected void onDestroy() {
        disconnecting = true;
        cancelAutoRecovery();
        if (database != null && connectedListener != null) {
            database.getRoot().child(".info/connected").removeEventListener(connectedListener);
            connectedListener = null;
        }
        cleanupConnection();

        if (videoRenderer != null && rendererInitialized) {
            videoRenderer.release();
            rendererInitialized = false;
        }
        if (factory != null) {
            factory.dispose();
            factory = null;
        }
        if (eglBase != null) {
            eglBase.release();
            eglBase = null;
        }
        super.onDestroy();
    }

    public static class RequestData {
        public long createdAt;
        public String status;

        public RequestData() {}

        public RequestData(long createdAt, String status) {
            this.createdAt = createdAt;
            this.status = status;
        }
    }

    public static class CandidateData {
        public String mid;
        public int line;
        public String candidate;
        public String sessionId;

        public CandidateData() {}

        public CandidateData(String mid, int line, String candidate, String sessionId) {
            this.mid = mid;
            this.line = line;
            this.candidate = candidate;
            this.sessionId = sessionId;
        }
    }

    public static class DescriptionData {
        public String type;
        public String sdp;
        public String sessionId;

        public DescriptionData() {}

        public DescriptionData(String type, String sdp, String sessionId) {
            this.type = type;
            this.sdp = sdp;
            this.sessionId = sessionId;
        }
    }

    private static class SimpleSdpObserver implements SdpObserver {
        @Override
        public void onCreateSuccess(SessionDescription description) {}

        @Override
        public void onSetSuccess() {}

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
