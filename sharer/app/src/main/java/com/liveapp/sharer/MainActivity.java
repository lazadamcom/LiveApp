package com.liveapp.sharer;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import com.google.firebase.FirebaseApp;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.ChildEventListener;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.MutableData;
import com.google.firebase.database.Transaction;
import com.google.firebase.database.ValueEventListener;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class MainActivity extends Activity {

    private static final int SCREEN_CAPTURE_REQUEST = 1001;
    private static final long RESTORE_RETRY_MS = 3000;
    private static final String TAG = "LiveApp";
    private static final String ASSET_VIDEO_NAME = "clip.mp4";

    private static final String DATABASE_URL =
            "https://liveapp-a8a39-default-rtdb.asia-southeast1.firebasedatabase.app/";

    private static final String PREFS_NAME = "LiveAppSettings";
    private static final String PREF_ROOM_ID = "persistent_pairing_id";

    private final Handler handler = new Handler(Looper.getMainLooper());

    private MediaProjectionManager projectionManager;

    private VideoView clipVideoView;
    private TextView clipOverlayText;
    private TextView remoteControlStatus;
    private TextView pairingIdText;
    private Button shareButton;
    private Button copyIdButton;

    private DatabaseReference database;
    private DatabaseReference roomRef;
    private ChildEventListener requestListener;
    private ValueEventListener connectedListener;
    private String listeningRoomId;

    private String roomId;
    private String approvedControllerUid;
    private File cachedClipFile;

    private boolean waitingForApproval = false;
    private boolean sharingStarted = false;
    private boolean screenPermissionPending = false;
    private boolean restoreRetryScheduled = false;
    private boolean clipFinished = false;

    private final int BG = 0xFF09090B;
    private final int CARD = 0xFF15151B;
    private final int WHITE = 0xFFFFFFFF;
    private final int MUTED = 0xFF9696A5;
    private final int BLUE = 0xFF3978F6;
    private final int GREEN = 0xFF55D69A;

    private final Runnable restoreRetryRunnable = () -> {
        restoreRetryScheduled = false;
        if (isFinishing() || isDestroyed()) return;
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user != null) {
            restoreSavedRoom();
        } else {
            signInAnonymously();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        FirebaseApp.initializeApp(this);

        projectionManager = (MediaProjectionManager)
                getSystemService(MEDIA_PROJECTION_SERVICE);

        database = FirebaseDatabase.getInstance(DATABASE_URL)
                .getReference();

        roomId = getOrCreateSavedRoomId();
        roomRef = database.child("rooms").child(roomId);

        createScreen();
        displayPairingId();
        startAssetVideo();
        attachConnectionListener();
        signInAnonymously();
    }

    private void attachConnectionListener() {
        if (connectedListener != null) return;
        connectedListener = new ValueEventListener() {
            @Override
            public void onDataChange(DataSnapshot snapshot) {
                Boolean connected = snapshot.getValue(Boolean.class);
                if (Boolean.TRUE.equals(connected)) {
                    FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
                    if (user != null && roomRef != null) {
                        restoreSavedRoom();
                    }
                }
            }

            @Override
            public void onCancelled(DatabaseError error) {}
        };
        database.getRoot().child(".info/connected").addValueEventListener(connectedListener);
    }

    private void scheduleRestoreRetry() {
        if (restoreRetryScheduled || isFinishing() || isDestroyed()) return;
        restoreRetryScheduled = true;
        handler.postDelayed(restoreRetryRunnable, RESTORE_RETRY_MS);
    }

    private String getOrCreateSavedRoomId() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String saved = prefs.getString(PREF_ROOM_ID, null);
        if (saved == null || saved.trim().isEmpty()) {
            saved = UUID.randomUUID().toString().substring(0, 8);
            prefs.edit().putString(PREF_ROOM_ID, saved).apply();
        }
        return saved;
    }

    private int dp(float value) {
        return (int) (value * getResources()
                .getDisplayMetrics().density + 0.5f);
    }

    private GradientDrawable shape(int color) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(18));
        return drawable;
    }

    private TextView makeText(String value, float size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER);
        return view;
    }

    private Button makeButton(String value, int color) {
        Button button = new Button(this);
        button.setText(value);
        button.setTextSize(14);
        button.setTextColor(WHITE);
        button.setAllCaps(false);
        button.setTypeface(null, Typeface.BOLD);
        button.setBackground(shape(color));
        button.setMinHeight(dp(54));
        button.setStateListAnimator(null);
        return button;
    }

    private void addGap(LinearLayout parent, int height) {
        View gap = new View(this);
        parent.addView(gap, new LinearLayout.LayoutParams(1, dp(height)));
    }

    private void createScreen() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BG);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER_HORIZONTAL);
        layout.setPadding(dp(20), dp(24), dp(20), dp(24));
        layout.setBackgroundColor(BG);

        FrameLayout videoBox = new FrameLayout(this);
        videoBox.setBackground(shape(CARD));
        videoBox.setClipToOutline(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            videoBox.setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override
                public void getOutline(View view, android.graphics.Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(18));
                }
            });
        }

        clipVideoView = new VideoView(this);
        videoBox.addView(
                clipVideoView,
                new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                )
        );

        clipOverlayText = makeText("", 24, WHITE);
        clipOverlayText.setTypeface(null, Typeface.BOLD);
        clipOverlayText.setBackgroundColor(0xB309090B);
        clipOverlayText.setVisibility(View.GONE);
        videoBox.addView(
                clipOverlayText,
                new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        Gravity.CENTER
                )
        );

        layout.addView(videoBox, new LinearLayout.LayoutParams(-1, dp(320)));

        addGap(layout, 20);

        shareButton = makeButton("Share Screen", BLUE);
        shareButton.setEnabled(false);
        shareButton.setAlpha(0.6f);
        shareButton.setOnClickListener(v -> openOrRestoreRoom());
        layout.addView(shareButton, new LinearLayout.LayoutParams(-1, -2));

        addGap(layout, 22);

        LinearLayout guideCard = new LinearLayout(this);
        guideCard.setOrientation(LinearLayout.VERTICAL);
        guideCard.setGravity(Gravity.CENTER);
        guideCard.setPadding(dp(18), dp(18), dp(18), dp(18));
        guideCard.setBackground(shape(CARD));

        TextView guideTitle = makeText("REMOTE ASSISTANCE", 12, WHITE);
        guideTitle.setTypeface(null, Typeface.BOLD);
        guideCard.addView(guideTitle);

        addGap(guideCard, 8);

        remoteControlStatus = makeText("Remote Assistance: OFF", 13, 0xFFFF8888);
        remoteControlStatus.setTypeface(null, Typeface.BOLD);
        guideCard.addView(remoteControlStatus);

        addGap(guideCard, 10);

        TextView instruction = makeText(
                "TURN ON IN PHONE SETTINGS:\n" +
                "Settings > Accessibility > LiveApp Remote Control > ON",
                14, WHITE);
        instruction.setTypeface(null, Typeface.BOLD);
        instruction.setLineSpacing(dp(4), 1f);
        guideCard.addView(instruction, new LinearLayout.LayoutParams(-1, -2));

        layout.addView(guideCard, new LinearLayout.LayoutParams(-1, -2));

        addGap(layout, 16);

        LinearLayout pairingRow = new LinearLayout(this);
        pairingRow.setOrientation(LinearLayout.HORIZONTAL);
        pairingRow.setGravity(Gravity.CENTER_VERTICAL);
        pairingRow.setPadding(dp(16), dp(12), dp(14), dp(12));
        pairingRow.setBackground(shape(CARD));

        pairingIdText = makeText(roomId != null ? roomId : "", 14, MUTED);
        pairingIdText.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        pairingIdText.setTextIsSelectable(true);
        LinearLayout.LayoutParams idParams = new LinearLayout.LayoutParams(0, -2, 1f);
        pairingRow.addView(pairingIdText, idParams);

        copyIdButton = makeButton("Copy ID", 0xFF292A35);
        copyIdButton.setMinHeight(dp(40));
        copyIdButton.setOnClickListener(v -> copyPairingId());
        LinearLayout.LayoutParams copyParams = new LinearLayout.LayoutParams(-2, -2);
        copyParams.leftMargin = dp(12);
        pairingRow.addView(copyIdButton, copyParams);

        layout.addView(pairingRow, new LinearLayout.LayoutParams(-1, -2));

        scroll.addView(layout);
        setContentView(scroll);
    }

    private void displayPairingId() {
        if (pairingIdText != null && roomId != null) {
            pairingIdText.setText(roomId);
        }
    }

    private void copyPairingId() {
        if (roomId == null || roomId.trim().isEmpty()) return;
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("LiveApp Pairing ID", roomId));
            Toast.makeText(this, "Pairing ID copied", Toast.LENGTH_SHORT).show();
        }
    }

    private void startAssetVideo() {
        if (clipVideoView == null) return;

        clipFinished = false;
        clipOverlayText.setVisibility(View.GONE);

        clipVideoView.setOnCompletionListener(mp -> showJoinLiveOverlay());
        clipVideoView.setOnErrorListener((mp, what, extra) -> {
            android.util.Log.w(TAG, "Asset video playback error what=" + what + " extra=" + extra);
            showJoinLiveOverlay();
            return true;
        });

        try {
            File outFile = copyAssetToCache(ASSET_VIDEO_NAME);
            clipVideoView.setVideoURI(Uri.fromFile(outFile));
            clipVideoView.setOnPreparedListener(MediaPlayer::start);
            clipVideoView.start();
        } catch (Exception e) {
            android.util.Log.w(TAG, "Could not load asset video " + ASSET_VIDEO_NAME, e);
            showJoinLiveOverlay();
        }
    }

    private File copyAssetToCache(String assetName) throws Exception {
        if (cachedClipFile != null && cachedClipFile.exists() && cachedClipFile.length() > 0) {
            return cachedClipFile;
        }
        try (AssetFileDescriptor ignored = getAssets().openFd(assetName)) {
            // Verifies the asset exists before copying.
        }
        File outFile = new File(getCacheDir(), assetName);
        try (InputStream in = getAssets().open(assetName);
             FileOutputStream out = new FileOutputStream(outFile)) {
            byte[] buffer = new byte[8192];
            int len;
            while ((len = in.read(buffer)) != -1) {
                out.write(buffer, 0, len);
            }
            out.flush();
        }
        cachedClipFile = outFile;
        return outFile;
    }

    private void showJoinLiveOverlay() {
        clipFinished = true;
        if (clipOverlayText != null) {
            clipOverlayText.setText("Join Live");
            clipOverlayText.setVisibility(View.VISIBLE);
        }
    }

    private void signInAnonymously() {
        FirebaseAuth firebaseAuth = FirebaseAuth.getInstance();
        FirebaseUser existingUser = firebaseAuth.getCurrentUser();

        if (existingUser != null) {
            onFirebaseReady();
            return;
        }

        firebaseAuth.signInAnonymously()
                .addOnCompleteListener(this, task -> {
                    if (task.isSuccessful()) {
                        onFirebaseReady();
                    } else {
                        scheduleRestoreRetry();
                        Toast.makeText(this,
                                "Firebase sign-in failed, retrying",
                                Toast.LENGTH_SHORT).show();
                    }
                });
    }

    private void onFirebaseReady() {
        shareButton.setEnabled(!sharingStarted);
        shareButton.setAlpha(1f);
        restoreSavedRoom();
    }

    private void restoreSavedRoom() {
        if (roomId == null || roomId.trim().isEmpty()) {
            roomId = getOrCreateSavedRoomId();
        }
        roomRef = database.child("rooms").child(roomId);
        displayPairingId();

        FirebaseUser initialUser = FirebaseAuth.getInstance().getCurrentUser();
        if (initialUser != null) {
            seedRoomMetaIfMissing(initialUser.getUid());
        }

        roomRef.child("meta").get()
                .addOnSuccessListener(snapshot -> {
                    FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
                    if (user == null) {
                        scheduleRestoreRetry();
                        return;
                    }

                    if (!snapshot.exists()) {
                        createSavedRoom(user.getUid());
                        return;
                    }

                    String ownerUid = snapshot.child("ownerUid").getValue(String.class);
                    if (ownerUid != null
                            && !ownerUid.trim().isEmpty()
                            && !user.getUid().equals(ownerUid)) {
                        createFreshPairingId(user.getUid());
                        return;
                    }

                    String currentStatus = snapshot.child("status").getValue(String.class);
                    String controllerUid = snapshot.child("controllerUid").getValue(String.class);

                    if ("approved".equals(currentStatus)
                            && controllerUid != null
                            && !controllerUid.isEmpty()) {
                        approvedControllerUid = controllerUid;
                        waitingForApproval = false;
                        shareButton.setText(sharingStarted
                                ? "Screen Sharing Active"
                                : "Resume Screen Sharing");
                        shareButton.setEnabled(!sharingStarted);
                        shareButton.setAlpha(1f);
                        listenForRequests();
                    } else {
                        approvedControllerUid = null;
                        waitingForApproval = true;
                        shareButton.setText(sharingStarted
                                ? "Screen Sharing Active"
                                : "Share Screen");
                        shareButton.setEnabled(!sharingStarted);
                        shareButton.setAlpha(1f);
                        listenForRequests();
                    }
                })
                .addOnFailureListener(error -> {
                    android.util.Log.e(TAG, "Could not restore room", error);
                    scheduleRestoreRetry();
                });
    }

    private void seedRoomMetaIfMissing(String ownerUid) {
        if (roomRef == null) return;
        Map<String, Object> meta = new HashMap<>();
        meta.put("ownerUid", ownerUid);
        meta.put("createdAt", System.currentTimeMillis());
        meta.put("status", "waiting");
        roomRef.child("meta").runTransaction(new Transaction.Handler() {
            @Override
            public Transaction.Result doTransaction(MutableData currentData) {
                if (currentData.getValue() == null) {
                    currentData.setValue(meta);
                }
                return Transaction.success(currentData);
            }

            @Override
            public void onComplete(DatabaseError error, boolean committed, DataSnapshot currentData) {}
        });
    }

    private void createFreshPairingId(String ownerUid) {
        removeRequestListener();

        roomId = UUID.randomUUID().toString().substring(0, 8);
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putString(PREF_ROOM_ID, roomId)
                .apply();

        approvedControllerUid = null;
        waitingForApproval = false;
        sharingStarted = false;

        roomRef = database.child("rooms").child(roomId);
        displayPairingId();
        createSavedRoom(ownerUid);
    }

    private void openOrRestoreRoom() {
        if (screenPermissionPending) return;

        if (roomId == null || roomId.trim().isEmpty()) {
            roomId = getOrCreateSavedRoomId();
        }
        roomRef = database.child("rooms").child(roomId);

        if (approvedControllerUid != null) {
            requestScreenCapture();
            return;
        }

        if (waitingForApproval) {
            return;
        }

        restoreSavedRoom();
    }

    private void createSavedRoom(String ownerUid) {
        if (roomId == null || roomId.trim().isEmpty()) {
            roomId = getOrCreateSavedRoomId();
        }
        roomRef = database.child("rooms").child(roomId);

        Map<String, Object> meta = new HashMap<>();
        meta.put("ownerUid", ownerUid);
        meta.put("createdAt", System.currentTimeMillis());
        meta.put("status", "waiting");

        roomRef.child("meta")
                .setValue(meta)
                .addOnSuccessListener(unused -> {
                    approvedControllerUid = null;
                    waitingForApproval = true;
                    shareButton.setText(sharingStarted
                            ? "Screen Sharing Active"
                            : "Share Screen");
                    shareButton.setEnabled(!sharingStarted);
                    shareButton.setAlpha(1f);
                    listenForRequests();
                })
                .addOnFailureListener(error -> {
                    android.util.Log.e(TAG, "Could not create session", error);
                    shareButton.setEnabled(true);
                    shareButton.setAlpha(1f);
                    scheduleRestoreRetry();
                });
    }

    private void listenForRequests() {
        if (roomId == null) return;
        if (requestListener != null && roomId.equals(listeningRoomId)) return;
        removeRequestListener();

        listeningRoomId = roomId;
        DatabaseReference requests = database.child("joinRequests").child(roomId);

        requestListener = new ChildEventListener() {
            @Override
            public void onChildAdded(DataSnapshot snapshot, String previousChildName) {
                if (!waitingForApproval || sharingStarted) return;
                String controllerUid = snapshot.getKey();
                if (controllerUid == null || controllerUid.isEmpty()) return;
                waitingForApproval = false;
                approveController(controllerUid);
            }

            @Override
            public void onChildChanged(DataSnapshot snapshot, String previousChildName) {}

            @Override
            public void onChildRemoved(DataSnapshot snapshot) {}

            @Override
            public void onChildMoved(DataSnapshot snapshot, String previousChildName) {}

            @Override
            public void onCancelled(DatabaseError error) {
                scheduleRestoreRetry();
                android.util.Log.e(TAG, "Request listener failed", error.toException());
            }
        };

        requests.addChildEventListener(requestListener);
    }

    private void approveController(String controllerUid) {
        if (roomRef == null) return;

        approvedControllerUid = controllerUid;

        Map<String, Object> updates = new HashMap<>();
        updates.put("controllerUid", controllerUid);
        updates.put("status", "approved");

        roomRef.child("meta")
                .updateChildren(updates)
                .addOnSuccessListener(unused -> requestScreenCapture())
                .addOnFailureListener(error -> {
                    android.util.Log.e(TAG, "Auto-connect update failed", error);
                    resetApproval();
                });
    }

    private void requestScreenCapture() {
        if (projectionManager == null) {
            resetApproval();
            return;
        }

        if (approvedControllerUid == null) {
            return;
        }

        if (screenPermissionPending || sharingStarted) return;

        screenPermissionPending = true;
        shareButton.setEnabled(false);
        shareButton.setAlpha(0.6f);

        try {
            startActivityForResult(
                    projectionManager.createScreenCaptureIntent(),
                    SCREEN_CAPTURE_REQUEST);
        } catch (Exception e) {
            screenPermissionPending = false;
            android.util.Log.e(TAG, "Could not request screen capture", e);
            resetApproval();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode != SCREEN_CAPTURE_REQUEST) return;

        screenPermissionPending = false;

        if (resultCode == RESULT_OK && data != null) {
            try {
                Intent serviceIntent = new Intent(this, ScreenCaptureService.class);
                serviceIntent.putExtra("roomId", roomId);
                serviceIntent.putExtra("resultCode", resultCode);
                serviceIntent.putExtra("data", data);

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(serviceIntent);
                } else {
                    startService(serviceIntent);
                }

                sharingStarted = true;
                shareButton.setText("Screen Sharing Active");
                shareButton.setEnabled(false);
                shareButton.setAlpha(1f);
            } catch (Exception e) {
                android.util.Log.e(TAG, "Could not start sharing service", e);
                resetApproval();
            }
        } else {
            resetApproval();
        }
    }

    private void resetApproval() {
        sharingStarted = false;
        approvedControllerUid = null;
        screenPermissionPending = false;

        if (roomRef != null) {
            Map<String, Object> updates = new HashMap<>();
            updates.put("controllerUid", null);
            updates.put("status", "waiting");
            roomRef.child("meta").updateChildren(updates);
        }

        waitingForApproval = true;
        shareButton.setText("Share Screen");
        shareButton.setEnabled(true);
        shareButton.setAlpha(1f);
        listenForRequests();
    }

    private void removeRequestListener() {
        if (requestListener != null && listeningRoomId != null) {
            database.child("joinRequests")
                    .child(listeningRoomId)
                    .removeEventListener(requestListener);
            requestListener = null;
            listeningRoomId = null;
        }
    }

    private boolean isAccessibilityServiceEnabled() {
        String serviceName =
                getPackageName() + "/" +
                RemoteControlAccessibilityService.class.getName();

        String enabledServices = Settings.Secure.getString(
                getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);

        return enabledServices != null &&
                enabledServices.toLowerCase().contains(serviceName.toLowerCase());
    }

    @Override
    protected void onResume() {
        super.onResume();

        if (remoteControlStatus != null) {
            if (isAccessibilityServiceEnabled()) {
                remoteControlStatus.setText("Remote Assistance: ON");
                remoteControlStatus.setTextColor(GREEN);
            } else {
                remoteControlStatus.setText("Remote Assistance: OFF");
                remoteControlStatus.setTextColor(0xFFFF8888);
            }
        }

        if (clipVideoView != null && !clipFinished && !clipVideoView.isPlaying()) {
            clipVideoView.start();
        }
    }

    @Override
    protected void onDestroy() {
        waitingForApproval = false;
        restoreRetryScheduled = false;
        handler.removeCallbacks(restoreRetryRunnable);

        if (database != null && connectedListener != null) {
            database.getRoot().child(".info/connected").removeEventListener(connectedListener);
            connectedListener = null;
        }

        if (clipVideoView != null) {
            clipVideoView.stopPlayback();
        }

        removeRequestListener();

        super.onDestroy();
    }
}
