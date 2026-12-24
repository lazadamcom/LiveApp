package com.liveapp.sharer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;
import android.widget.Toast;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.ChildEventListener;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class ScreenCaptureService extends Service {

    private static final String TAG = "LiveApp";
    private static final String CHANNEL_ID = "liveapp_screen_sharing";
    private static final int NOTIFICATION_ID = 1001;

    private static final long COMMAND_MAX_AGE_MS = 15000;
    private static final long DISCONNECTED_GRACE_MS = 10000;
    private static final long RECONNECT_COOLDOWN_MS = 15000;

    private WebRTCManager webRTCManager;
    private DatabaseReference roomRef;

    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;

    private ValueEventListener answerListener;
    private ChildEventListener candidateListener;
    private ChildEventListener controlCommandListener;

    private final Handler mainHandler = new Handler();

    private String sessionId;

    private boolean reconnectInProgress = false;
    private long lastReconnectTime = 0;

    private final Runnable reconnectRunnable = () -> {
        if (webRTCManager != null && !reconnectInProgress) {
            reconnectSession();
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "LiveApp Screen Sharing",
                    NotificationManager.IMPORTANCE_LOW
            );

            getSystemService(NotificationManager.class)
                    .createNotificationChannel(channel);
        }
    }

    private Notification createNotification() {
        Notification.Builder builder;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
        }

        return builder
                .setContentTitle("LiveApp")
                .setContentText("Screen sharing session is active")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true)
                .build();
    }

    private void acquireKeepAliveLocks() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && (wakeLock == null || !wakeLock.isHeld())) {
                wakeLock = pm.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK,
                        "LiveApp:CaptureWakeLock"
                );
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire();
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not acquire WakeLock", e);
        }

        try {
            WifiManager wm = (WifiManager) getApplicationContext()
                    .getSystemService(WIFI_SERVICE);
            if (wm != null && (wifiLock == null || !wifiLock.isHeld())) {
                int mode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                        ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                        : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                wifiLock = wm.createWifiLock(mode, "LiveApp:WifiLock");
                wifiLock.setReferenceCounted(false);
                wifiLock.acquire();
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not acquire WifiLock", e);
        }
    }

    private void releaseKeepAliveLocks() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not release WakeLock", e);
        }
        wakeLock = null;

        try {
            if (wifiLock != null && wifiLock.isHeld()) {
                wifiLock.release();
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not release WifiLock", e);
        }
        wifiLock = null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {

        if (webRTCManager != null) {
            acquireKeepAliveLocks();
            return START_STICKY;
        }

        if (intent == null) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        String roomId = intent.getStringExtra("roomId");
        int resultCode = intent.getIntExtra("resultCode", 0);

        Intent permissionData;

        if (Build.VERSION.SDK_INT >= 33) {
            permissionData = intent.getParcelableExtra("data", Intent.class);
        } else {
            permissionData = intent.getParcelableExtra("data");
        }

        if (roomId == null || roomId.isEmpty()
                || resultCode != android.app.Activity.RESULT_OK
                || permissionData == null) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                        NOTIFICATION_ID,
                        createNotification(),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                );
            } else {
                startForeground(NOTIFICATION_ID, createNotification());
            }

            acquireKeepAliveLocks();

            roomRef = FirebaseDatabase.getInstance()
                    .getReference("rooms")
                    .child(roomId);

            sessionId = UUID.randomUUID().toString();

            Map<String, Object> sessionUpdate = new HashMap<>();
            sessionUpdate.put("sessionId", sessionId);

            roomRef.child("meta")
                    .updateChildren(sessionUpdate)
                    .addOnSuccessListener(unused ->
                            startWebRTC(permissionData, startId))
                    .addOnFailureListener(error -> {
                        Log.e(TAG, "Could not initialise session ID", error);
                        stopSelf(startId);
                    });

        } catch (Exception e) {
            Log.e(TAG, "WebRTC startup failed", e);
            stopSelf(startId);
        }

        return START_STICKY;
    }

    private void startWebRTC(Intent permissionData, int startId) {

        if (roomRef == null || sessionId == null) {
            stopSelf(startId);
            return;
        }

        try {
            webRTCManager = new WebRTCManager();

            webRTCManager.setSignalingListener(
                    new WebRTCManager.SignalingListener() {

                @Override
                public void onLocalDescription(String type, String sdp) {

                    if (roomRef == null || sessionId == null) return;

                    Map<String, Object> description = new HashMap<>();
                    description.put("type", type);
                    description.put("sdp", sdp);
                    description.put("sessionId", sessionId);

                    String path = type.equals("offer")
                            ? "offer"
                            : "answer";

                    roomRef.child(path)
                            .setValue(description)
                            .addOnFailureListener(error ->
                                    Log.e(TAG,
                                            "Could not publish " + type,
                                            error));
                }

                @Override
                public void onLocalIceCandidate(
                        String mid,
                        int line,
                        String candidate) {

                    if (roomRef == null || sessionId == null) return;

                    Map<String, Object> data = new HashMap<>();
                    data.put("mid", mid);
                    data.put("line", line);
                    data.put("candidate", candidate);
                    data.put("sessionId", sessionId);

                    roomRef.child("ownerCandidates")
                            .push()
                            .setValue(data)
                            .addOnFailureListener(error ->
                                    Log.e(TAG,
                                            "Could not publish ICE candidate",
                                            error));
                }

                @Override
                public void onConnectionState(String state) {

                    Log.d(TAG,
                            "Sharer WebRTC connection state: " + state);

                    if ("SCREEN_CAPTURE_STOPPED".equals(state)) {
                        mainHandler.post(() -> {
                            Toast.makeText(
                                    ScreenCaptureService.this,
                                    "Screen sharing has stopped.",
                                    Toast.LENGTH_LONG
                            ).show();

                            stopSelf();
                        });
                        return;
                    }

                    if ("FAILED".equals(state)) {
                        mainHandler.post(() -> {
                            mainHandler.removeCallbacks(reconnectRunnable);
                            reconnectSession();
                        });
                    } else if ("DISCONNECTED".equals(state)) {
                        mainHandler.post(() -> {
                            mainHandler.removeCallbacks(reconnectRunnable);
                            mainHandler.postDelayed(
                                    reconnectRunnable,
                                    DISCONNECTED_GRACE_MS
                            );
                        });
                    } else if ("CONNECTED".equals(state)
                            || "COMPLETED".equals(state)) {
                        mainHandler.post(() -> {
                            mainHandler.removeCallbacks(reconnectRunnable);
                            reconnectInProgress = false;
                        });
                    }

                    mainHandler.post(() ->
                            Toast.makeText(
                                    ScreenCaptureService.this,
                                    "WebRTC: " + state,
                                    Toast.LENGTH_SHORT
                            ).show()
                    );
                }
            });

            listenForControllerAnswer();
            listenForControllerCandidates();
            listenForControlCommands();

            webRTCManager.startCapture(this, permissionData);
            webRTCManager.createOffer();

            Toast.makeText(
                    this,
                    "LiveApp screen sharing started.",
                    Toast.LENGTH_LONG
            ).show();

        } catch (Exception e) {
            Log.e(TAG, "WebRTC startup failed", e);
            stopSelf(startId);
        }
    }

    private void reconnectSession() {

        if (roomRef == null || webRTCManager == null
                || sessionId == null || reconnectInProgress) {
            return;
        }

        long now = System.currentTimeMillis();

        if (now - lastReconnectTime < RECONNECT_COOLDOWN_MS) {
            Log.d(TAG, "Reconnect cooldown active.");
            return;
        }

        reconnectInProgress = true;
        lastReconnectTime = now;

        String newSessionId = UUID.randomUUID().toString();

        Log.d(TAG, "Starting new WebRTC session.");

        Map<String, Object> updates = new HashMap<>();

        updates.put("meta/sessionId", newSessionId);
        updates.put("offer", null);
        updates.put("answer", null);
        updates.put("ownerCandidates", null);
        updates.put("controllerCandidates", null);
        updates.put("controlCommands", null);

        roomRef.updateChildren(updates)
                .addOnSuccessListener(unused -> {

                    if (webRTCManager == null || roomRef == null) {
                        reconnectInProgress = false;
                        return;
                    }

                    sessionId = newSessionId;

                    try {
                        webRTCManager.restartPeerConnection();

                        Log.d(TAG,
                                "New WebRTC offer requested.");

                    } catch (Exception e) {
                        Log.e(TAG,
                                "Could not restart WebRTC",
                                e);

                        reconnectInProgress = false;
                    }
                })
                .addOnFailureListener(error -> {
                    Log.e(TAG,
                            "Could not update reconnect session",
                            error);

                    reconnectInProgress = false;
                });
    }

    private void listenForControllerAnswer() {

        answerListener = new ValueEventListener() {

            @Override
            public void onDataChange(DataSnapshot snapshot) {

                if (webRTCManager == null || !snapshot.exists()) return;

                String answerSession =
                        snapshot.child("sessionId").getValue(String.class);

                if (sessionId == null || !sessionId.equals(answerSession)) {
                    Log.d(TAG, "Ignored answer from an old session.");
                    return;
                }

                String sdp = snapshot.child("sdp").getValue(String.class);

                if (sdp != null) {
                    webRTCManager.acceptAnswer(sdp);
                }
            }

            @Override
            public void onCancelled(DatabaseError error) {
                Log.e(TAG, "Answer listener failed", error.toException());
            }
        };

        roomRef.child("answer").addValueEventListener(answerListener);
    }

    private void listenForControllerCandidates() {

        candidateListener = new ChildEventListener() {

            @Override
            public void onChildAdded(
                    DataSnapshot snapshot,
                    String previousChildName) {

                if (webRTCManager == null) return;

                String candidateSession =
                        snapshot.child("sessionId").getValue(String.class);

                if (sessionId == null || !sessionId.equals(candidateSession)) {
                    return;
                }

                String mid = snapshot.child("mid").getValue(String.class);
                String candidate = snapshot.child("candidate")
                        .getValue(String.class);

                Number line = readNumber(snapshot.child("line"));

                if (mid != null && candidate != null && line != null) {
                    webRTCManager.addRemoteIceCandidate(
                            mid,
                            line.intValue(),
                            candidate
                    );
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
                Log.e(TAG,
                        "Candidate listener failed",
                        error.toException());
            }
        };

        roomRef.child("controllerCandidates")
                .addChildEventListener(candidateListener);
    }

    private void listenForControlCommands() {

        controlCommandListener = new ChildEventListener() {

            @Override
            public void onChildAdded(
                    DataSnapshot snapshot,
                    String previousChildName) {

                if (webRTCManager == null || roomRef == null) return;

                String commandSession =
                        snapshot.child("sessionId").getValue(String.class);

                if (sessionId == null || !sessionId.equals(commandSession)) {
                    return;
                }

                String type = snapshot.child("type")
                        .getValue(String.class);

                String controllerUid = snapshot.child("controllerUid")
                        .getValue(String.class);

                Number x = readNumber(snapshot.child("x"));
                Number y = readNumber(snapshot.child("y"));
                Number x2 = readNumber(snapshot.child("x2"));
                Number y2 = readNumber(snapshot.child("y2"));
                Number createdAt = readNumber(snapshot.child("createdAt"));

                if (type == null || controllerUid == null
                        || x == null || y == null
                        || x2 == null || y2 == null
                        || createdAt == null) {
                    Log.w(TAG, "Ignored incomplete control command.");
                    return;
                }

                long age = System.currentTimeMillis()
                        - createdAt.longValue();

                if (age < -5000 || age > COMMAND_MAX_AGE_MS) {
                    Log.w(TAG, "Ignored expired control command.");
                    return;
                }

                boolean isNavigation =
                        "NAV_BACK".equals(type) || "NAV_HOME".equals(type);

                if (!"TAP".equals(type)
                        && !"SWIPE".equals(type)
                        && !isNavigation) {
                    return;
                }

                float startX = x.floatValue();
                float startY = y.floatValue();
                float endX = x2.floatValue();
                float endY = y2.floatValue();

                if (!validCoordinate(startX)
                        || !validCoordinate(startY)
                        || !validCoordinate(endX)
                        || !validCoordinate(endY)) {
                    Log.w(TAG, "Ignored invalid control coordinates.");
                    return;
                }

                verifyAndExecuteCommand(
                        type,
                        controllerUid,
                        startX,
                        startY,
                        endX,
                        endY
                );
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
                Log.e(TAG,
                        "Control command listener failed",
                        error.toException());
            }
        };

        roomRef.child("controlCommands")
                .addChildEventListener(controlCommandListener);
    }

    private Number readNumber(DataSnapshot snapshot) {
        Object value = snapshot.getValue();

        if (value instanceof Number) {
            return (Number) value;
        }

        return null;
    }

    private boolean validCoordinate(float value) {
        return !Float.isNaN(value)
                && !Float.isInfinite(value)
                && value >= 0f
                && value <= 1f;
    }

    private void verifyAndExecuteCommand(
            String type,
            String controllerUid,
            float x,
            float y,
            float x2,
            float y2) {

        DatabaseReference activeRoom = roomRef;
        String activeSession = sessionId;

        if (activeRoom == null || webRTCManager == null
                || activeSession == null) return;

        activeRoom.child("meta")
                .addListenerForSingleValueEvent(
                        new ValueEventListener() {

                    @Override
                    public void onDataChange(DataSnapshot snapshot) {

                        if (roomRef != activeRoom
                                || webRTCManager == null
                                || !activeSession.equals(sessionId)
                                || !snapshot.exists()) {
                            return;
                        }

                        FirebaseUser currentUser =
                                FirebaseAuth.getInstance().getCurrentUser();

                        if (currentUser == null) return;

                        String ownerUid = snapshot.child("ownerUid")
                                .getValue(String.class);

                        String approvedControllerUid =
                                snapshot.child("controllerUid")
                                        .getValue(String.class);

                        String status = snapshot.child("status")
                                .getValue(String.class);

                        String savedSession =
                                snapshot.child("sessionId")
                                        .getValue(String.class);

                        if (!currentUser.getUid().equals(ownerUid)
                                || !controllerUid.equals(approvedControllerUid)
                                || !"approved".equals(status)
                                || !activeSession.equals(savedSession)) {

                            Log.w(TAG,
                                    "Rejected unapproved or stale command.");
                            return;
                        }

                        if (!RemoteControlAccessibilityService.isAvailable()) {
                            Log.w(TAG,
                                    "Accessibility service is unavailable.");
                            return;
                        }

                        boolean dispatched =
                                RemoteControlAccessibilityService.performCommand(
                                        type,
                                        x,
                                        y,
                                        x2,
                                        y2
                                );

                        Log.d(TAG,
                                "Remote command result: " + dispatched);
                    }

                    @Override
                    public void onCancelled(DatabaseError error) {
                        Log.e(TAG,
                                "Could not verify control permission",
                                error.toException());
                    }
                });
    }

    @Override
    public void onDestroy() {

        mainHandler.removeCallbacksAndMessages(null);

        reconnectInProgress = false;

        if (roomRef != null) {

            if (answerListener != null) {
                roomRef.child("answer")
                        .removeEventListener(answerListener);
            }

            if (candidateListener != null) {
                roomRef.child("controllerCandidates")
                        .removeEventListener(candidateListener);
            }

            if (controlCommandListener != null) {
                roomRef.child("controlCommands")
                        .removeEventListener(controlCommandListener);
            }
        }

        if (webRTCManager != null) {
            webRTCManager.stopCapture();
            webRTCManager = null;
        }

        releaseKeepAliveLocks();

        stopForeground(true);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
