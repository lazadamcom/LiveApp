
package com.liveapp.controller;

import android.app.Activity;
import android.os.Bundle;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.FrameLayout;

import org.webrtc.*;

import com.google.firebase.FirebaseApp;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.database.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class MainActivity extends Activity {

    private EditText pairingInput;
    private TextView statusText;
    private Button connectButton;
    private Button disconnectButton;

    private FrameLayout videoContainer;
    private SurfaceViewRenderer videoRenderer;

    private FirebaseAuth auth;
    private DatabaseReference database;
    private DatabaseReference roomRef;

    private ValueEventListener metaListener;
    private ValueEventListener offerListener;
    private ChildEventListener candidateListener;

    private PeerConnectionFactory factory;
    private PeerConnection peerConnection;
    private EglBase eglBase;

    private final List<IceCandidate> pendingCandidates =
            new ArrayList<>();

    private boolean remoteDescriptionSet = false;
    private boolean connectionStarted = false;
    private boolean rendererInitialized = false;

    private String roomId;
    private String activeUid;

    private static final String TAG = "LiveAppController";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        buildInterface();

        FirebaseApp.initializeApp(this);

        auth = FirebaseAuth.getInstance();

        database = FirebaseDatabase.getInstance(
                "https://liveapp-a8a39-default-rtdb.asia-southeast1.firebasedatabase.app/"
        ).getReference();

        initializeWebRTC();

        auth.signInAnonymously()
                .addOnSuccessListener(result -> {
                    activeUid = result.getUser().getUid();
                    setStatus("Ready to connect");
                })
                .addOnFailureListener(error ->
                        setStatus("Authentication failed: " +
                                error.getMessage())
                );
    }

    private void buildInterface() {

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(24, 24, 24, 24);
        root.setBackgroundColor(Color.rgb(12, 14, 20));

        TextView heading = new TextView(this);
        heading.setText("LiveApp");
        heading.setTextSize(30);
        heading.setTextColor(Color.WHITE);
        heading.setGravity(Gravity.CENTER);
        heading.setPadding(0, 20, 0, 30);

        pairingInput = new EditText(this);
        pairingInput.setSingleLine(true);
        pairingInput.setHint("Enter pairing ID");
        pairingInput.setTextColor(Color.WHITE);
        pairingInput.setHintTextColor(Color.GRAY);
        pairingInput.setPadding(20, 18, 20, 18);
        pairingInput.setBackgroundColor(Color.rgb(35, 38, 48));

        connectButton = new Button(this);
        connectButton.setText("Connect");

        disconnectButton = new Button(this);
        disconnectButton.setText("Disconnect");
        disconnectButton.setEnabled(false);

        statusText = new TextView(this);
        statusText.setText("Starting LiveApp...");
        statusText.setTextSize(15);
        statusText.setTextColor(Color.LTGRAY);
        statusText.setGravity(Gravity.CENTER);
        statusText.setPadding(0, 18, 0, 18);

        videoContainer = new FrameLayout(this);
        videoContainer.setBackgroundColor(Color.BLACK);

        LinearLayout.LayoutParams videoParams =
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        0,
                        1
                );

        videoParams.setMargins(0, 12, 0, 12);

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
        videoRenderer.init(
                eglBase.getEglBaseContext(),
                null
        );

        videoRenderer.setEnableHardwareScaler(true);
        videoRenderer.setMirror(false);

        videoContainer.addView(
                videoRenderer,
                new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                )
        );

        rendererInitialized = true;
    }

    private void connect() {

        if (activeUid == null) {
            setStatus("Please wait. Connecting to Firebase...");
            return;
        }

        roomId = pairingInput.getText().toString().trim();

        if (roomId.isEmpty()) {
            setStatus("Enter a pairing ID first.");
            return;
        }

        connectButton.setEnabled(false);
        setStatus("Requesting permission from Sharer...");

        roomRef = database.child("rooms").child(roomId);

        DatabaseReference requestRef = database
                .child("joinRequests")
                .child(roomId)
                .child(activeUid);

        requestRef.setValue(new RequestData(
                System.currentTimeMillis(),
                "pending"
        )).addOnSuccessListener(unused -> listenForApproval())
                .addOnFailureListener(error -> {
                    setStatus("Could not request connection: " +
                            error.getMessage());
                    connectButton.setEnabled(true);
                });
    }

    private void listenForApproval() {

        metaListener = new ValueEventListener() {

            @Override
            public void onDataChange(DataSnapshot snapshot) {

                if (!snapshot.exists()) {
                    setStatus("Session not found.");
                    return;
                }

                String controllerUid =
                        snapshot.child("controllerUid")
                                .getValue(String.class);

                String status =
                        snapshot.child("status")
                                .getValue(String.class);

                if (activeUid.equals(controllerUid)
                        && "approved".equals(status)) {

                    if (!connectionStarted) {
                        connectionStarted = true;
                        setStatus("Approved. Connecting...");
                        startPeerConnection();
                    }

                } else if ("waiting".equals(status)) {
                    setStatus("Waiting for Sharer approval...");
                }
            }

            @Override
            public void onCancelled(DatabaseError error) {
                setStatus("Approval check failed: " +
                        error.getMessage());
                connectButton.setEnabled(true);
            }
        };

        roomRef.child("meta").addValueEventListener(metaListener);
    }

    private void startPeerConnection() {

        
String turnUsername = "b8f1a70f0c881240f1becb55";
String turnPassword = "pOLac957Aup5ca4h";

List<PeerConnection.IceServer> servers =
        new ArrayList<>();

servers.add(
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
                    }

                    @Override
                    public void onIceConnectionChange(
                            PeerConnection.IceConnectionState state) {

                        runOnUiThread(() ->
                                setStatus("Connection: " + state)
                        );
                    }

                    @Override
                    public void onIceConnectionReceivingChange(
                            boolean receiving) {
                    }

                    @Override
                    public void onIceGatheringChange(
                            PeerConnection.IceGatheringState state) {
                    }

                    @Override
                    public void onIceCandidate(IceCandidate candidate) {

                        roomRef.child("controllerCandidates")
                                .push()
                                .setValue(new CandidateData(
                                        candidate.sdpMid,
                                        candidate.sdpMLineIndex,
                                        candidate.sdp
                                ));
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

                        MediaStreamTrack track = receiver.track();

                        if (track instanceof VideoTrack) {
                            VideoTrack videoTrack = (VideoTrack) track;

                            runOnUiThread(() -> {
                                videoTrack.addSink(videoRenderer);
                                setStatus("Receiving Sharer's screen");
                            });
                        }
                    }
                }
        );

        if (peerConnection == null) {
            setStatus("Could not create WebRTC connection.");
            return;
        }

        listenForOffer();
        listenForOwnerCandidates();
    }

    private void listenForOffer() {

        offerListener = new ValueEventListener() {

            @Override
            public void onDataChange(DataSnapshot snapshot) {

                if (!snapshot.exists()
                        || peerConnection == null
                        || remoteDescriptionSet) {
                    return;
                }

                String sdp =
                        snapshot.child("sdp").getValue(String.class);

                if (sdp == null) return;

                SessionDescription offer =
                        new SessionDescription(
                                SessionDescription.Type.OFFER,
                                sdp
                        );

                peerConnection.setRemoteDescription(
                        new SimpleSdpObserver() {

                            @Override
                            public void onSetSuccess() {

                                remoteDescriptionSet = true;
                                flushCandidates();
                                createAnswer();
                            }

                            @Override
                            public void onSetFailure(String error) {
                                runOnUiThread(() ->
                                        setStatus("Offer error: " + error)
                                );
                            }
                        },
                        offer
                );
            }

            @Override
            public void onCancelled(DatabaseError error) {
                setStatus("Offer listener error: " +
                        error.getMessage());
            }
        };

        roomRef.child("offer").addValueEventListener(offerListener);
    }

    private void createAnswer() {

        peerConnection.createAnswer(
                new SimpleSdpObserver() {

                    @Override
                    public void onCreateSuccess(
                            SessionDescription answer) {

                        peerConnection.setLocalDescription(
                                new SimpleSdpObserver() {

                                    @Override
                                    public void onSetSuccess() {

                                        roomRef.child("answer")
                                                .setValue(
                                                        new DescriptionData(
                                                                "answer",
                                                                answer.description
                                                        )
                                                )
                                                .addOnSuccessListener(unused ->
                                                        runOnUiThread(() ->
                                                                setStatus("Answer sent. Connecting...")
                                                        )
                                                )
                                                .addOnFailureListener(error ->
                                                        runOnUiThread(() ->
                                                                setStatus("Answer failed: " +
                                                                        error.getMessage())
                                                        )
                                                );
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
                        setStatus("Could not create answer: " + error);
                    }
                },
                new MediaConstraints()
        );
    }

    private void listenForOwnerCandidates() {

        candidateListener = new ChildEventListener() {

            @Override
            public void onChildAdded(
                    DataSnapshot snapshot,
                    String previousChildName) {

                String mid = snapshot.child("mid")
                        .getValue(String.class);

                Integer line = snapshot.child("line")
                        .getValue(Integer.class);

                String candidate = snapshot.child("candidate")
                        .getValue(String.class);

                if (mid == null || line == null || candidate == null) {
                    return;
                }

                IceCandidate iceCandidate =
                        new IceCandidate(mid, line, candidate);

                if (!remoteDescriptionSet) {
                    pendingCandidates.add(iceCandidate);
                } else if (peerConnection != null) {
                    peerConnection.addIceCandidate(iceCandidate);
                }
            }

            @Override
            public void onChildChanged(DataSnapshot snapshot,
                                       String previousChildName) {
            }

            @Override
            public void onChildRemoved(DataSnapshot snapshot) {
            }

            @Override
            public void onChildMoved(DataSnapshot snapshot,
                                     String previousChildName) {
            }

            @Override
            public void onCancelled(DatabaseError error) {
                setStatus("ICE listener error: " +
                        error.getMessage());
            }
        };

        roomRef.child("ownerCandidates")
                .addChildEventListener(candidateListener);
    }

    private void flushCandidates() {

        if (peerConnection == null) return;

        for (IceCandidate candidate :
                new ArrayList<>(pendingCandidates)) {

            peerConnection.addIceCandidate(candidate);
        }

        pendingCandidates.clear();
    }

    
private void disconnect() {

    cleanupConnection();

    if (roomId != null && activeUid != null) {
        database.child("joinRequests")
                .child(roomId)
                .child(activeUid)
                .removeValue();
    }

    setStatus("Disconnected");
    connectButton.setEnabled(true);
}


    private void cleanupConnection() {

        if (roomRef != null) {

            if (metaListener != null) {
                roomRef.child("meta")
                        .removeEventListener(metaListener);
            }

            if (offerListener != null) {
                roomRef.child("offer")
                        .removeEventListener(offerListener);
            }

            if (candidateListener != null) {
                roomRef.child("ownerCandidates")
                        .removeEventListener(candidateListener);
            }
        }

        if (peerConnection != null) {
            peerConnection.close();
            peerConnection.dispose();
            peerConnection = null;
        }

        pendingCandidates.clear();
        remoteDescriptionSet = false;
        connectionStarted = false;

        if (videoRenderer != null) {
            videoRenderer.clearImage();
        }
    }

    private void setStatus(String message) {
        statusText.setText(message);
    }

    @Override
    protected void onDestroy() {
        cleanupConnection();

        if (videoRenderer != null && rendererInitialized) {
            videoRenderer.release();
        }

        if (factory != null) {
            factory.dispose();
        }

        if (eglBase != null) {
            eglBase.release();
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

        public CandidateData() {}

        public CandidateData(String mid, int line, String candidate) {
            this.mid = mid;
            this.line = line;
            this.candidate = candidate;
        }
    }

    public static class DescriptionData {
        public String type;
        public String sdp;

        public DescriptionData() {}

        public DescriptionData(String type, String sdp) {
            this.type = type;
            this.sdp = sdp;
        }
    }

    private static class SimpleSdpObserver implements SdpObserver {

        @Override
        public void onCreateSuccess(SessionDescription description) {}

        @Override
        public void onSetSuccess() {}

        @Override
        public void onCreateFailure(String error) {}

        @Override
        public void onSetFailure(String error) {}
    }
}
