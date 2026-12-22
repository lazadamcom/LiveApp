
package com.liveapp.sharer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.firebase.FirebaseApp;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.ChildEventListener;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class MainActivity extends Activity {

    private static final int SCREEN_CAPTURE_REQUEST = 1001;
    private static final String TAG = "LiveApp";

    private static final String DATABASE_URL =
            "https://liveapp-a8a39-default-rtdb.asia-southeast1.firebasedatabase.app/";

    private static final String PREFS_NAME = "LiveAppSettings";
    private static final String PREF_ROOM_ID = "persistent_pairing_id";

    private MediaProjectionManager projectionManager;

    private TextView statusText;
    private TextView roomText;
    private TextView remoteControlStatus;
    private TextView shareButtonText;

    private Button shareButton;
    private Button copyButton;
    private Button remoteControlButton;

    private DatabaseReference database;
    private DatabaseReference roomRef;
    private ChildEventListener requestListener;

    private String roomId;
    private String approvedControllerUid;

    private boolean waitingForApproval = false;
    private boolean approvalDialogOpen = false;
    private boolean sharingStarted = false;
    private boolean screenPermissionPending = false;

    private final int BG = 0xFF09090B;
    private final int CARD = 0xFF15151B;
    private final int WHITE = 0xFFF8FAFC;
    private final int MUTED = 0xFF9696A5;
    private final int BLUE = 0xFF3978F6;
    private final int GREEN = 0xFF55D69A;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        FirebaseApp.initializeApp(this);

        projectionManager = (MediaProjectionManager)
                getSystemService(MEDIA_PROJECTION_SERVICE);

        database = FirebaseDatabase.getInstance(DATABASE_URL)
                .getReference();

        createScreen();
        signInAnonymously();
    }

    private int dp(float value) {
        return (int) (value * getResources()
                .getDisplayMetrics().density + 0.5f);
    }

    private GradientDrawable shape(int color, int strokeColor) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(20));
        if (strokeColor != 0) {
            drawable.setStroke(dp(1), strokeColor);
        }
        return drawable;
    }

    private TextView text(String value, float size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private TextView sectionLabel(String value) {
        TextView view = text(value, 12, MUTED);
        view.setTypeface(null, Typeface.BOLD);
        view.setLetterSpacing(0.08f);
        return view;
    }

    private Button styledButton(String value, int backgroundColor) {
        Button button = new Button(this);
        button.setText(value);
        button.setTextSize(14);
        button.setTextColor(Color.WHITE);
        button.setAllCaps(false);
        button.setTypeface(null, Typeface.BOLD);
        button.setBackground(shape(backgroundColor, 0));
        button.setPadding(dp(18), dp(8), dp(18), dp(8));
        button.setMinHeight(dp(54));
        button.setStateListAnimator(null);
        return button;
    }

    private LinearLayout card() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(19), dp(20), dp(19));
        box.setBackground(shape(CARD, 0xFF25252E));
        return box;
    }

    private void addGap(LinearLayout parent, int height) {
        View gap = new View(this);
        parent.addView(gap, new LinearLayout.LayoutParams(
                1, dp(height)));
    }

    private void createScreen() {

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BG);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(22), dp(24), dp(22), dp(28));
        layout.setBackgroundColor(BG);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setOrientation(LinearLayout.HORIZONTAL);

        TextView logo = text("L", 22, Color.WHITE);
        logo.setTypeface(null, Typeface.BOLD);
        logo.setGravity(Gravity.CENTER);
        logo.setBackground(shape(BLUE, 0));
        header.addView(logo, new LinearLayout.LayoutParams(
                dp(43), dp(43)));

        TextView brand = text("LiveApp", 21, WHITE);
        brand.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams brandParams =
                new LinearLayout.LayoutParams(
                        0, -2, 1);
        brandParams.leftMargin = dp(12);
        header.addView(brand, brandParams);

        TextView liveTag = text("LIVE PAGE", 10, GREEN);
        liveTag.setTypeface(null, Typeface.BOLD);
        liveTag.setPadding(dp(12), dp(8), dp(12), dp(8));
        liveTag.setBackground(shape(0xFF153328, 0));
        header.addView(liveTag);

        layout.addView(header);

        addGap(layout, 35);

        TextView eyebrow = sectionLabel("PRIVATE SCREEN CONNECTION");
        layout.addView(eyebrow);

        addGap(layout, 9);

        TextView heading = text("Your screen.\nYour connection.",
                30, WHITE);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setLineSpacing(dp(3), 1f);
        layout.addView(heading);

        addGap(layout, 9);

        TextView description = text(
                "Connect your Controller securely. You stay in control " +
                "and approve every connection request.",
                14, MUTED);
        description.setLineSpacing(dp(4), 1f);
        layout.addView(description);

        addGap(layout, 26);

        LinearLayout statusCard = card();

        LinearLayout statusHeader = new LinearLayout(this);
        statusHeader.setGravity(Gravity.CENTER_VERTICAL);

        TextView statusTitle = text("CONNECTION STATUS", 11, MUTED);
        statusTitle.setTypeface(null, Typeface.BOLD);
        statusHeader.addView(statusTitle);

        statusCard.addView(statusHeader);

        addGap(statusCard, 12);

        statusText = text("Connecting to LiveApp...",
                15, WHITE);
        statusText.setTypeface(null, Typeface.BOLD);
        statusText.setLineSpacing(dp(3), 1f);
        statusCard.addView(statusText);

        layout.addView(statusCard);

        addGap(layout, 16);

        LinearLayout pairingCard = card();

        pairingCard.addView(sectionLabel("YOUR PAIRING ID"));

        addGap(pairingCard, 12);

        roomText = text("Your ID will appear here after connection.",
                14, WHITE);
        roomText.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        roomText.setGravity(Gravity.CENTER_VERTICAL);
        roomText.setLineSpacing(dp(4), 1f);
        pairingCard.addView(roomText);

        addGap(pairingCard, 15);

        copyButton = styledButton("Copy Pairing ID", 0xFF292A35);
        copyButton.setVisibility(View.GONE);
        copyButton.setOnClickListener(v -> copyPairingId());
        pairingCard.addView(copyButton);

        layout.addView(pairingCard);

        addGap(layout, 16);

        shareButton = styledButton("Share Screen", BLUE);
        shareButton.setEnabled(false);
        shareButton.setAlpha(0.65f);
        shareButton.setOnClickListener(v -> openOrRestoreRoom());

        layout.addView(shareButton);

        addGap(layout, 9);

        TextView permissionNote = text(
                "Screen sharing starts only after you approve Android's permission.",
                12, MUTED);
        permissionNote.setGravity(Gravity.CENTER);
        permissionNote.setLineSpacing(dp(3), 1f);
        layout.addView(permissionNote);

        addGap(layout, 24);

        LinearLayout remoteCard = card();

        remoteCard.addView(sectionLabel("REMOTE ASSISTANCE"));

        addGap(remoteCard, 10);

        remoteControlStatus = text(
                "Accessibility permission: NOT ENABLED",
                14, 0xFFFF8888);
        remoteControlStatus.setTypeface(null, Typeface.BOLD);
        remoteControlStatus.setLineSpacing(dp(3), 1f);
        remoteCard.addView(remoteControlStatus);

        addGap(remoteCard, 8);

        TextView remoteDescription = text(
                "Enable this Android permission only when you want " +
                "to use LiveApp's approved remote assistance features.",
                12, MUTED);
        remoteDescription.setLineSpacing(dp(3), 1f);
        remoteCard.addView(remoteDescription);

        addGap(remoteCard, 14);

        remoteControlButton = styledButton(
                "Open Accessibility Settings", 0xFF292A35);
        remoteControlButton.setOnClickListener(v ->
                openAccessibilitySettings());
        remoteCard.addView(remoteControlButton);

        layout.addView(remoteCard);

        addGap(layout, 22);

        TextView footer = text(
                "LIVEAPP  •  PRIVATE CONNECTION  •  OWNER CONTROLLED",
                9, 0xFF686875);
        footer.setGravity(Gravity.CENTER);
        footer.setLetterSpacing(0.06f);
        layout.addView(footer);

        scroll.addView(layout);
        setContentView(scroll);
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
                        statusText.setText("Connection failed");
                        Toast.makeText(this,
                                "Firebase sign-in failed",
                                Toast.LENGTH_LONG).show();
                    }
                });
    }

    private void onFirebaseReady() {
        statusText.setText("Connected. Restoring your pairing...");
        shareButton.setEnabled(true);
        shareButton.setAlpha(1f);
        restoreSavedRoom();
    }

    private void restoreSavedRoom() {

        SharedPreferences preferences =
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE);

        String savedId = preferences.getString(PREF_ROOM_ID, null);

        if (savedId == null || savedId.trim().isEmpty()) {
            statusText.setText(
                    "Ready. Tap Share Screen to create your pairing ID.");
            return;
        }

        roomId = savedId;
        roomRef = database.child("rooms").child(roomId);

        statusText.setText("Restoring your existing pairing...");

        roomRef.child("meta").get()
                .addOnSuccessListener(snapshot -> {

                    FirebaseUser user =
                            FirebaseAuth.getInstance().getCurrentUser();

                    if (user == null) {
                        statusText.setText("Authentication unavailable.");
                        return;
                    }

                    if (!snapshot.exists()) {
                        createSavedRoom(user.getUid());
                        return;
                    }

                    String ownerUid =
                            snapshot.child("ownerUid").getValue(String.class);

                    if (!user.getUid().equals(ownerUid)) {
                        createFreshPairingId(user.getUid());
                        return;
                    }

                    String currentStatus =
                            snapshot.child("status").getValue(String.class);

                    String controllerUid =
                            snapshot.child("controllerUid").getValue(String.class);

                    displayPairingId();

                    if ("approved".equals(currentStatus)
                            && controllerUid != null
                            && !controllerUid.isEmpty()) {

                        approvedControllerUid = controllerUid;
                        waitingForApproval = false;

                        shareButton.setText("Resume Screen Sharing");
                        shareButton.setEnabled(true);
                        shareButton.setAlpha(1f);

                        statusText.setText(
                                "Previously approved Controller found. " +
                                "Tap Resume Screen Sharing to authorize capture again.");

                    } else {

                        approvedControllerUid = null;
                        waitingForApproval = true;

                        shareButton.setText("Share Screen");
                        shareButton.setEnabled(true);
                        shareButton.setAlpha(1f);

                        statusText.setText(
                                "Pairing restored. Waiting for Controller...");
                        listenForRequests();
                    }
                })
                .addOnFailureListener(error -> {
                    android.util.Log.e(TAG,
                            "Could not restore room", error);
                    statusText.setText(
                            "Could not restore pairing. Check your connection.");
                });
    }

    private void openOrRestoreRoom() {

        if (screenPermissionPending) return;

        if (roomId == null) {

            FirebaseUser user =
                    FirebaseAuth.getInstance().getCurrentUser();

            if (user == null) {
                statusText.setText("Not connected to Firebase.");
                return;
            }

            String savedId = getSharedPreferences(
                    PREFS_NAME, MODE_PRIVATE)
                    .getString(PREF_ROOM_ID, null);

            if (savedId == null || savedId.trim().isEmpty()) {
                createFreshPairingId(user.getUid());
            } else {
                roomId = savedId;
                restoreSavedRoom();
            }
            return;
        }

        if (approvedControllerUid != null) {
            requestScreenCapture();
            return;
        }

        if (waitingForApproval) {
            statusText.setText(
                    "Waiting for Controller approval request...");
            return;
        }

        restoreSavedRoom();
    }

    private void createFreshPairingId(String ownerUid) {

        removeRequestListener();

        roomId = UUID.randomUUID().toString();

        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putString(PREF_ROOM_ID, roomId)
                .apply();

        approvedControllerUid = null;
        waitingForApproval = false;
        approvalDialogOpen = false;
        sharingStarted = false;

        roomRef = database.child("rooms").child(roomId);
        createSavedRoom(ownerUid);
    }

    private void createSavedRoom(String ownerUid) {

        if (roomId == null) return;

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

                    displayPairingId();

                    shareButton.setText("Share Screen");
                    shareButton.setEnabled(true);
                    shareButton.setAlpha(1f);

                    statusText.setText(
                            "Pairing created. Waiting for Controller...");
                    listenForRequests();
                })
                .addOnFailureListener(error -> {

                    android.util.Log.e(TAG,
                            "Could not create session", error);

                    statusText.setText("Could not create session.");
                    shareButton.setEnabled(true);
                    shareButton.setAlpha(1f);
                });
    }

    private void displayPairingId() {
        if (roomId == null) return;

        roomText.setText(roomId);
        copyButton.setVisibility(View.VISIBLE);
    }

    private void copyPairingId() {

        if (roomId == null) return;

        ClipboardManager clipboard =
                (ClipboardManager) getSystemService(
                        Context.CLIPBOARD_SERVICE);

        clipboard.setPrimaryClip(
                ClipData.newPlainText("LiveApp Pairing ID", roomId));

        Toast.makeText(this,
                "Pairing ID copied",
                Toast.LENGTH_SHORT).show();
    }

    private void listenForRequests() {

        if (roomId == null || requestListener != null) return;

        DatabaseReference requests =
                database.child("joinRequests").child(roomId);

        requestListener = new ChildEventListener() {

            @Override
            public void onChildAdded(
                    DataSnapshot snapshot,
                    String previousChildName) {

                if (!waitingForApproval
                        || approvalDialogOpen
                        || sharingStarted) return;

                String controllerUid = snapshot.getKey();

                String requestStatus =
                        snapshot.child("status").getValue(String.class);

                if (controllerUid == null || controllerUid.isEmpty()) return;

                if (requestStatus != null
                        && !"pending".equals(requestStatus)) return;

                askForApproval(controllerUid);
            }

            @Override
            public void onChildChanged(
                    DataSnapshot snapshot,
                    String previousChildName) {}

            @Override
            public void onChildRemoved(DataSnapshot snapshot) {}

            @Override
            public void onChildMoved(
                    DataSnapshot snapshot,
                    String previousChildName) {}

            @Override
            public void onCancelled(DatabaseError error) {
                statusText.setText("Pairing request listener failed");
                android.util.Log.e(TAG,
                        "Request listener failed",
                        error.toException());
            }
        };

        requests.addChildEventListener(requestListener);
    }

    private void askForApproval(String controllerUid) {

        if (approvalDialogOpen || !waitingForApproval) return;

        approvalDialogOpen = true;
        waitingForApproval = false;

        new AlertDialog.Builder(this)
                .setTitle("Controller wants to connect")
                .setMessage(
                        "A device is requesting access to your LiveApp session. " +
                        "Only approve if you recognise this connection.")
                .setPositiveButton("Approve", (dialog, which) -> {
                    approvalDialogOpen = false;
                    approveController(controllerUid);
                })
                .setNegativeButton("Reject", (dialog, which) -> {
                    approvalDialogOpen = false;
                    waitingForApproval = true;
                    statusText.setText(
                            "Request rejected. Waiting for another request.");
                })
                .setOnCancelListener(dialog -> {
                    approvalDialogOpen = false;
                    waitingForApproval = true;
                })
                .setCancelable(true)
                .show();
    }

    private void approveController(String controllerUid) {

        if (roomRef == null) return;

        approvedControllerUid = controllerUid;

        Map<String, Object> updates = new HashMap<>();
        updates.put("controllerUid", controllerUid);
        updates.put("status", "approved");

        roomRef.child("meta")
                .updateChildren(updates)
                .addOnSuccessListener(unused -> {
                    statusText.setText(
                            "Controller approved. Requesting screen permission...");
                    requestScreenCapture();
                })
                .addOnFailureListener(error -> {
                    android.util.Log.e(TAG,
                            "Approval failed", error);
                    resetApproval("Approval failed.");
                });
    }

    private void requestScreenCapture() {

        if (projectionManager == null) {
            resetApproval("Screen capture is unavailable.");
            return;
        }

        if (approvedControllerUid == null) {
            statusText.setText("Controller approval is required.");
            return;
        }

        if (screenPermissionPending || sharingStarted) return;

        screenPermissionPending = true;
        shareButton.setEnabled(false);
        shareButton.setAlpha(0.65f);

        statusText.setText(
                "Please approve Android's screen-sharing permission.");

        try {
            startActivityForResult(
                    projectionManager.createScreenCaptureIntent(),
                    SCREEN_CAPTURE_REQUEST);
        } catch (Exception e) {
            screenPermissionPending = false;
            android.util.Log.e(TAG,
                    "Could not request screen capture", e);
            resetApproval(
                    "Could not request screen capture permission.");
        }
    }

    @Override
    protected void onActivityResult(
            int requestCode,
            int resultCode,
            Intent data) {

        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode != SCREEN_CAPTURE_REQUEST) return;

        screenPermissionPending = false;

        if (resultCode == RESULT_OK && data != null) {

            try {
                Intent serviceIntent =
                        new Intent(this, ScreenCaptureService.class);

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

                statusText.setText(
                        "Screen sharing started. Your session is active.");

            } catch (Exception e) {
                android.util.Log.e(TAG,
                        "Could not start sharing service", e);
                resetApproval("Could not start screen sharing.");
            }

        } else {
            resetApproval(
                    "Screen sharing permission was not granted.");
        }
    }

    private void resetApproval(String message) {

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

        statusText.setText(
                message + " Waiting for another request.");

        listenForRequests();
    }

    private void removeRequestListener() {

        if (requestListener != null && roomId != null) {
            database.child("joinRequests")
                    .child(roomId)
                    .removeEventListener(requestListener);
            requestListener = null;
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
                enabledServices.toLowerCase().contains(
                        serviceName.toLowerCase());
    }

    private void openAccessibilitySettings() {

        try {
            Intent intent = new Intent(
                    Settings.ACTION_ACCESSIBILITY_SETTINGS);
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this,
                    "Could not open Accessibility Settings.",
                    Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onResume() {

        super.onResume();

        if (remoteControlStatus != null) {

            if (isAccessibilityServiceEnabled()) {
                remoteControlStatus.setText(
                        "Accessibility permission: ENABLED");
                remoteControlStatus.setTextColor(GREEN);
                remoteControlButton.setText(
                        "Open Accessibility Settings");
            } else {
                remoteControlStatus.setText(
                        "Accessibility permission: NOT ENABLED");
                remoteControlStatus.setTextColor(0xFFFF8888);
                remoteControlButton.setText(
                        "Enable Remote Assistance");
            }
        }
    }

    @Override
    protected void onDestroy() {

        waitingForApproval = false;
        approvalDialogOpen = false;

        removeRequestListener();

        super.onDestroy();
    }
}
