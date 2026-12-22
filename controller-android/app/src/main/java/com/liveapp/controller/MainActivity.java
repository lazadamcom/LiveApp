
package com.liveapp.controller;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.graphics.Color;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.FrameLayout;
import android.util.Log;

import org.webrtc.*;

import com.google.firebase.FirebaseApp;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.database.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

public class MainActivity extends Activity {

    private static final String TAG = "LiveAppController";
    private static final long DISCONNECT_GRACE_MS = 5000;

    private final Handler handler = new Handler(Looper.getMainLooper());

    private EditText pairingInput;
    private TextView statusText;
    private Button connectButton;
    private Button disconnectButton;

    private FrameLayout videoContainer;
    private SurfaceViewRenderer videoRenderer;
    private View touchOverlay;

    private float touchStartX;
    private float touchStartY;
    private boolean touchStarted = false;

    private FirebaseAuth auth;
    private DatabaseReference database;
    private DatabaseReference roomRef;

    private ValueEventListener metaListener;
    private ValueEventListener offerListener;
    private ChildEventListener candidateListener;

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
    };

    private final List<IceCandidate> pendingCandidates =
            new ArrayList<>();

    private boolean connectionStarted = false;
    private boolean offerProcessing = false;
    private boolean answerCreated = false;
    private boolean rendererInitialized = false;
    private boolean disconnecting = false;

    private String roomId;
    private String activeUid;
    private String activeSessionId;

    private final Runnable disconnectStatusRunnable = () -> {
        if (!disconnecting && connectionStarted && !iceConnected) {
            setStatus("Connection interrupted. Waiting for Sharer recovery...");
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

    private void buildInterface() {

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(16, 16, 16, 16);
        root.setBackgroundColor(Color.rgb(12, 14, 20));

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

        videoContainer = new FrameLayout(this);
        videoContainer.setBackgroundColor(Color.BLACK);

        LinearLayout.LayoutParams videoParams =
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        0,
                        1
                );

        videoParams.setMargins(0, 8, 0, 8);

        root.addView(heading);
        root.addView(pairingInput);
        root.addView(connectButton);
        root.addView(disconnectButton);
        root.addView(statusText);
        root.addView(videoContainer, videoParams);

        setContentView(root);

        connectButton.setOnClickListener(v -> connect());
        disconnectButton.setOnClickListener(v -> disconnect());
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
        videoRenderer.setScalingType(
                RendererCommon.ScalingType.SCALE_ASPECT_FIT
        );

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

                    float[] point =
                            mapToVideo(event.getX(), event.getY());

                    if (point == null) return true;

                    touchStartX = point[0];
                    touchStartY = point[1];
                    touchStarted = true;

                    return true;
                }

                case MotionEvent.ACTION_MOVE:
                    return true;

                case MotionEvent.ACTION_UP: {

                    if (!touchStarted) return true;

                    touchStarted = false;

                    if (!videoReady || !iceConnected) return true;

                    float[] point =
                            mapToVideo(event.getX(), event.getY());

                    if (point == null) return true;

                    float endX = point[0];
                    float endY = point[1];

                    float distanceX =
                            Math.abs(endX - touchStartX);

                    float distanceY =
                            Math.abs(endY - touchStartY);

                    String type =
                            (distanceX > 0.015f || distanceY > 0.015f)
                                    ? "SWIPE" : "TAP";

                    sendTouchCommand(
                            type,
                            touchStartX,
                            touchStartY,
                            endX,
                            endY
                    );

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

        int frameWidth = remoteVideoWidth;
        int frameHeight = remoteVideoHeight;

        if (viewWidth <= 0 || viewHeight <= 0
                || frameWidth <= 0 || frameHeight <= 0) {
            return null;
        }

        float videoAspect = (float) frameWidth / frameHeight;
        float viewAspect = (float) viewWidth / viewHeight;

        float displayedWidth;
        float displayedHeight;
        float offsetX;
        float offsetY;

        if (videoAspect > viewAspect) {
            displayedWidth = viewWidth;
            displayedHeight = viewWidth / videoAspect;
            offsetX = 0;
            offsetY = (viewHeight - displayedHeight) / 2f;
        } else {
            displayedHeight = viewHeight;
            displayedWidth = viewHeight * videoAspect;
            offsetX = (viewWidth - displayedWidth) / 2f;
            offsetY = 0;
        }

        if (x < offsetX || x > offsetX + displayedWidth
                || y < offsetY || y > offsetY + displayedHeight) {
            return null;
        }

        return new float[] {
                clamp((x - offsetX) / displayedWidth),
                clamp((y - offsetY) / displayedHeight)
        };
    }

    private float clamp(float value) {
        return Math.max(0f, Math.min(1f, value));
    }

    private void sendTouchCommand(
            String type,
            float x,
            float y,
            float x2,
            float y2) {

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
                .addOnFailureListener(error ->
                        Log.e(TAG, "Touch command failed", error));
    }

    private void connect() {

        if (activeUid == null) {
            setStatus("Connecting to Firebase...");
            return;
        }

        if (connectionStarted || roomRef != null) {
            setStatus("Disconnect before starting another session.");
            return;
        }

        roomId = pairingInput.getText().toString().trim();

        if (roomId.isEmpty()) {
            setStatus("Enter a pairing ID first.");
            return;
        }

        disconnecting = false;
        connectButton.setEnabled(false);
        disconnectButton.setEnabled(true);

        setStatus("Requesting Sharer approval...");

        roomRef = database.child("rooms").child(roomId);

        database.child("joinRequests")
                .child(roomId)
                .child(activeUid)
                .setValue(new RequestData(
                        System.currentTimeMillis(),
                        "pending"
                ))
                .addOnSuccessListener(unused -> {
                    if (!disconnecting) listenForApproval();
                })
                .addOnFailureListener(error -> {
                    Log.e(TAG, "Join request failed", error);
                    setStatus("Could not request connection. Check the pairing ID.");
                    resetSession();
                });
    }

    private void listenForApproval() {

        if (roomRef == null) return;

        metaListener = new ValueEventListener() {

            @Override
            public void onDataChange(DataSnapshot snapshot) {

                if (disconnecting || roomRef == null) return;

                if (!snapshot.exists()) {
                    setStatus("Session not found or expired.");
                    resetSession();
                    return;
                }

                String controllerUid =
                        snapshot.child("controllerUid").getValue(String.class);

                String status =
                        snapshot.child("status").getValue(String.class);

                String sessionId =
                        snapshot.child("sessionId").getValue(String.class);

                if (activeUid.equals(controllerUid)
                        && "approved".equals(status)) {

                    if (sessionId == null || sessionId.trim().isEmpty()) {
                        setStatus("Approved. Waiting for Sharer session...");
                        return;
                    }

                    if (!connectionStarted) {

                        activeSessionId = sessionId;
                        connectionStarted = true;

                        setStatus("Approved. Connecting...");
                        startPeerConnection();

                    } else if (!sessionId.equals(activeSessionId)) {

                        Log.i(TAG, "New Sharer session detected.");

                        setStatus("Sharer restarted. Reconnecting...");

                        cleanupPeerConnection();

                        activeSessionId = sessionId;
                        connectionStarted = true;

                        startPeerConnection();
                    }

                } else if ("waiting".equals(status)) {

                    setStatus("Waiting for Sharer approval...");

                } else if ("rejected".equals(status)) {

                    setStatus("Connection request rejected.");
                    resetSession();
                }
            }

            @Override
            public void onCancelled(DatabaseError error) {
                Log.e(TAG, "Approval listener failed", error.toException());
                setStatus("Approval check failed.");
                resetSession();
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

        servers.add(
                PeerConnection.IceServer.builder(
                        "stun:stun.relay.metered.ca:80"
                ).createIceServer()
        );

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

        PeerConnection.RTCConfiguration config =
                new PeerConnection.RTCConfiguration(servers);

        peerConnection = factory.createPeerConnection(
                config,
                new PeerConnection.Observer() {

                    @Override
                    public void onSignalingChange(
                            PeerConnection.SignalingState state) {
                        Log.d(TAG, "Signaling: " + state);
                    }

                    @Override
                    public void onIceConnectionChange(
                            PeerConnection.IceConnectionState state) {

                        Log.d(TAG, "ICE connection: " + state);

                        runOnUiThread(() -> {

                            if (disconnecting) return;

                            iceConnected =
                                    state == PeerConnection.IceConnectionState.CONNECTED
                                    || state == PeerConnection.IceConnectionState.COMPLETED;

                            if (iceConnected) {

                                handler.removeCallbacks(disconnectStatusRunnable);

                                setStatus(videoReady
                                        ? "Connected. Receiving Sharer's screen."
                                        : "Connected. Waiting for screen video...");

                            } else if (state ==
                                    PeerConnection.IceConnectionState.DISCONNECTED) {

                                setStatus("Connection interrupted. Waiting for recovery...");

                                handler.removeCallbacks(disconnectStatusRunnable);
                                handler.postDelayed(
                                        disconnectStatusRunnable,
                                        DISCONNECT_GRACE_MS
                                );

                            } else if (state ==
                                    PeerConnection.IceConnectionState.FAILED) {

                                setStatus("Connection failed. Waiting for Sharer to restart...");

                                handler.removeCallbacks(disconnectStatusRunnable);

                            } else if (state ==
                                    PeerConnection.IceConnectionState.CLOSED) {

                                setStatus("Connection closed.");

                            } else {

                                setStatus("Connection: " + state);
                            }
                        });
                    }

                    @Override
                    public void onIceConnectionReceivingChange(boolean receiving) {
                    }

                    @Override
                    public void onIceGatheringChange(
                            PeerConnection.IceGatheringState state) {
                        Log.d(TAG, "ICE gathering: " + state);
                    }

                    @Override
                    public void onIceCandidate(IceCandidate candidate) {

                        if (disconnecting || roomRef == null
                                || activeSessionId == null) return;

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
                                        Log.e(TAG,
                                                "Could not publish ICE candidate",
                                                error));
                    }

                    @Override
                    public void onIceCandidatesRemoved(IceCandidate[] candidates) {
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

                        MediaStreamTrack track = receiver.track();

                        if (track instanceof VideoTrack) {

                            VideoTrack receivedTrack = (VideoTrack) track;

                            runOnUiThread(() -> {

                                if (disconnecting || peerConnection == null) {
                                    return;
                                }

                                if (remoteVideoTrack != null) {
                                    remoteVideoTrack.removeSink(videoRenderer);
                                    remoteVideoTrack.removeSink(sizeObserver);
                                }

                                remoteVideoTrack = receivedTrack;
                                remoteVideoWidth = 0;
                                remoteVideoHeight = 0;

                                remoteVideoTrack.addSink(videoRenderer);
                                remoteVideoTrack.addSink(sizeObserver);

                                videoReady = true;

                                setStatus(iceConnected
                                        ? "Connected. Receiving Sharer's screen."
                                        : "Screen video received. Establishing connection...");
                            });
                        }
                    }
                }
        );

        if (peerConnection == null) {
            setStatus("Could not create WebRTC connection.");
            Log.e(TAG, "PeerConnection creation returned null.");
            return;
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
                        || offerProcessing
                        || remoteDescriptionSet) {
                    return;
                }

                String offerSession =
                        snapshot.child("sessionId").getValue(String.class);

                if (!activeSessionId.equals(offerSession)) {
                    Log.d(TAG, "Ignored offer from another session.");
                    return;
                }

                String sdp = snapshot.child("sdp").getValue(String.class);

                if (sdp == null) return;

                offerProcessing = true;

                PeerConnection pc = peerConnection;

                SessionDescription offer =
                        new SessionDescription(
                                SessionDescription.Type.OFFER,
                                sdp
                        );

                pc.setRemoteDescription(
                        new SimpleSdpObserver() {

                            @Override
                            public void onSetSuccess() {

                                if (disconnecting || peerConnection != pc) return;

                                remoteDescriptionSet = true;
                                flushCandidates();
                                createAnswer();
                            }

                            @Override
                            public void onSetFailure(String error) {

                                Log.e(TAG, "Remote offer failed",
                                        new Exception(error));

                                offerProcessing = false;
                                runOnUiThread(() ->
                                        setStatus("Offer error: " + error));
                            }
                        },
                        offer
                );
            }

            @Override
            public void onCancelled(DatabaseError error) {
                setStatus("Offer listener failed.");
                Log.e(TAG, "Offer listener", error.toException());
            }
        };

        roomRef.child("offer").addValueEventListener(offerListener);
    }

    private void createAnswer() {

        PeerConnection pc = peerConnection;

        if (pc == null || disconnecting || answerCreated) return;

        answerCreated = true;

        pc.createAnswer(
                new SimpleSdpObserver() {

                    @Override
                    public void onCreateSuccess(SessionDescription answer) {

                        if (disconnecting || peerConnection != pc) return;

                        pc.setLocalDescription(
                                new SimpleSdpObserver() {

                                    @Override
                                    public void onSetSuccess() {

                                        if (disconnecting
                                                || peerConnection != pc
                                                || roomRef == null) {
                                            return;
                                        }

                                        DescriptionData data =
                                                new DescriptionData(
                                                        "answer",
                                                        answer.description,
                                                        activeSessionId
                                                );

                                        roomRef.child("answer")
                                                .setValue(data)
                                                .addOnSuccessListener(unused ->
                                                        setStatus("Answer sent. Connecting..."))
                                                .addOnFailureListener(error ->
                                                        setStatus("Answer failed: " +
                                                                error.getMessage()));
                                    }

                                    @Override
                                    public void onSetFailure(String error) {
                                        setStatus("Local answer error: " + error);
                                    }
                                },
                                answer
                        );
                    }

                    @Override
                    public void onCreateFailure(String error) {
                        answerCreated = false;
                        setStatus("Could not create answer: " + error);
                        Log.e(TAG, "Answer creation failed: " + error);
                    }
                },
                new MediaConstraints()
        );
    }

    private void listenForOwnerCandidates() {

        if (roomRef == null) return;

        candidateListener = new ChildEventListener() {

            @Override
            public void onChildAdded(
                    DataSnapshot snapshot,
                    String previousChildName) {

                if (disconnecting || peerConnection == null) return;

                String candidateSession =
                        snapshot.child("sessionId").getValue(String.class);

                if (!activeSessionId.equals(candidateSession)) return;

                String mid = snapshot.child("mid").getValue(String.class);
                String candidate =
                        snapshot.child("candidate").getValue(String.class);

                Number line = readNumber(snapshot.child("line"));

                if (mid == null || line == null || candidate == null) return;

                IceCandidate iceCandidate =
                        new IceCandidate(mid, line.intValue(), candidate);

                synchronized (pendingCandidates) {

                    if (!remoteDescriptionSet) {
                        pendingCandidates.add(iceCandidate);
                        return;
                    }
                }

                PeerConnection pc = peerConnection;

                if (pc != null && !pc.addIceCandidate(iceCandidate)) {
                    Log.w(TAG, "Could not add owner ICE candidate");
                }
            }

            @Override
            public void onChildChanged(
                    DataSnapshot snapshot,
                    String previousChildName) {
            }

            @Override
            public void onChildRemoved(DataSnapshot snapshot) {
            }

            @Override
            public void onChildMoved(
                    DataSnapshot snapshot,
                    String previousChildName) {
            }

            @Override
            public void onCancelled(DatabaseError error) {
                setStatus("ICE listener failed.");
                Log.e(TAG, "ICE listener", error.toException());
            }
        };

        roomRef.child("ownerCandidates")
                .addChildEventListener(candidateListener);
    }

    private Number readNumber(DataSnapshot snapshot) {

        Object value = snapshot.getValue();

        if (value instanceof Number) {
            return (Number) value;
        }

        return null;
    }

    private void flushCandidates() {

        PeerConnection pc = peerConnection;

        if (pc == null || disconnecting) return;

        List<IceCandidate> candidates;

        synchronized (pendingCandidates) {
            candidates = new ArrayList<>(pendingCandidates);
            pendingCandidates.clear();
        }

        int applied = 0;

        for (IceCandidate candidate : candidates) {
            if (pc.addIceCandidate(candidate)) applied++;
        }

        Log.d(TAG, "Applied queued candidates: "
                + applied + "/" + candidates.size());
    }

    private void cleanupPeerConnection() {

        handler.removeCallbacks(disconnectStatusRunnable);

        DatabaseReference currentRoom = roomRef;

        if (currentRoom != null) {

            if (offerListener != null) {
                currentRoom.child("offer").removeEventListener(offerListener);
                offerListener = null;
            }

            if (candidateListener != null) {
                currentRoom.child("ownerCandidates")
                        .removeEventListener(candidateListener);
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

        if (roomRef != null && metaListener != null) {
            roomRef.child("meta").removeEventListener(metaListener);
            metaListener = null;
        }

        cleanupPeerConnection();
    }

    private void disconnect() {

        disconnecting = true;

        cleanupConnection();

        if (roomId != null && activeUid != null) {
            database.child("joinRequests")
                    .child(roomId)
                    .child(activeUid)
                    .removeValue()
                    .addOnFailureListener(error ->
                            Log.e(TAG, "Could not remove join request", error));
        }

        resetSessionState();

        setStatus("Disconnected");
        connectButton.setEnabled(activeUid != null);
        disconnectButton.setEnabled(false);
    }

    private void resetSession() {

        disconnecting = true;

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

        public CandidateData(
                String mid,
                int line,
                String candidate,
                String sessionId) {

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

        public DescriptionData(
                String type,
                String sdp,
                String sessionId) {

            this.type = type;
            this.sdp = sdp;
            this.sessionId = sessionId;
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
