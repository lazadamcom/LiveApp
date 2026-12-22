
package com.liveapp.sharer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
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

    private void createScreen() {

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER);
        layout.setPadding(32, 32, 32, 32);
        layout.setBackgroundColor(0xFF09090B);

        TextView heading = new TextView(this);
        heading.setText("LiveApp");
        heading.setTextSize(32);
        heading.setTextColor(0xFFFFFFFF);
        heading.setGravity(Gravity.CENTER);
        heading.setPadding(0, 0, 0, 24);

        shareButton = new Button(this);
        shareButton.setText("Share Screen");
        shareButton.setEnabled(false);
        shareButton.setOnClickListener(v -> openOrRestoreRoom());

        roomText = new TextView(this);
        roomText.setText("");
        roomText.setTextColor(0xFFFFFFFF);
        roomText.setTextSize(14);
        roomText.setGravity(Gravity.CENTER);
        roomText.setPadding(0, 24, 0, 12);

        copyButton = new Button(this);
        copyButton.setText("Copy Pairing ID");
        copyButton.setVisibility(View.GONE);
        copyButton.setOnClickListener(v -> copyPairingId());

        statusText = new TextView(this);
        statusText.setText("Connecting...");
        statusText.setTextColor(0xFFAAAAAA);
        statusText.setTextSize(14);
        statusText.setGravity(Gravity.CENTER);
        statusText.setPadding(0, 16, 0, 0);

        remoteControlStatus = new TextView(this);
        remoteControlStatus.setText("Remote assistance: OFF");
        remoteControlStatus.setTextColor(0xFFFF7777);
        remoteControlStatus.setTextSize(14);
        remoteControlStatus.setGravity(Gravity.CENTER);
        remoteControlStatus.setPadding(0, 20, 0, 8);

        remoteControlButton = new Button(this);
        remoteControlButton.setText("Enable Remote Assistance");
        remoteControlButton.setOnClickListener(v ->
                openAccessibilitySettings()
        );

        layout.addView(heading);
        layout.addView(shareButton);
        layout.addView(roomText);
        layout.addView(copyButton);
        layout.addView(remoteControlStatus);
        layout.addView(remoteControlButton);
        layout.addView(statusText);

        setContentView(layout);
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

                        Toast.makeText(
                                this,
                                "Firebase sign-in failed",
                                Toast.LENGTH_LONG
                        ).show();
                    }
                });
    }

    private void onFirebaseReady() {

        statusText.setText("Connected");

        shareButton.setEnabled(true);

        // Restore the saved pairing ID and existing room.
        restoreSavedRoom();
    }

    private void restoreSavedRoom() {

        SharedPreferences preferences =
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE);

        String savedId = preferences.getString(PREF_ROOM_ID, null);

        if (savedId == null || savedId.trim().isEmpty()) {
            statusText.setText("Ready. Tap Share Screen to create your pairing ID.");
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

                        // The old anonymous account is no longer available.
                        // Create a new private pairing identity.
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

                        statusText.setText(
                                "Previously approved Controller found. " +
                                "Tap Resume Screen Sharing to authorize screen capture again."
                        );

                    } else {

                        approvedControllerUid = null;
                        waitingForApproval = true;

                        shareButton.setText("Share Screen");
                        shareButton.setEnabled(true);

                        statusText.setText(
                                "Your pairing ID has been restored. Waiting for Controller..."
                        );

                        listenForRequests();
                    }
                })
                .addOnFailureListener(error -> {

                    android.util.Log.e(TAG,
                            "Could not restore room", error);

                    statusText.setText(
                            "Could not restore pairing. Check your connection."
                    );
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
                    PREFS_NAME,
                    MODE_PRIVATE
            ).getString(PREF_ROOM_ID, null);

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
            statusText.setText("Waiting for Controller approval request...");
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

                    statusText.setText(
                            "Pairing created. Waiting for Controller..."
                    );

                    listenForRequests();
                })
                .addOnFailureListener(error -> {

                    android.util.Log.e(TAG,
                            "Could not create session", error);

                    statusText.setText("Could not create session.");
                    shareButton.setEnabled(true);
                });
    }

    private void displayPairingId() {

        if (roomId == null) return;

        roomText.setText("Your permanent Pairing ID:\n" + roomId);

        copyButton.setVisibility(View.VISIBLE);
    }

    private void copyPairingId() {

        if (roomId == null) return;

        ClipboardManager clipboard =
                (ClipboardManager) getSystemService(
                        Context.CLIPBOARD_SERVICE
                );

        clipboard.setPrimaryClip(
                ClipData.newPlainText(
                        "LiveApp Pairing ID",
                        roomId
                )
        );

        Toast.makeText(
                this,
                "Pairing ID copied",
                Toast.LENGTH_SHORT
        ).show();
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
                        || sharingStarted) {
                    return;
                }

                String controllerUid = snapshot.getKey();

                String requestStatus =
                        snapshot.child("status").getValue(String.class);

                if (controllerUid == null || controllerUid.isEmpty()) {
                    return;
                }

                if (requestStatus != null
                        && !"pending".equals(requestStatus)) {
                    return;
                }

                askForApproval(controllerUid);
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
                        "Only approve if you recognise this connection."
                )
                .setPositiveButton(
                        "Approve",
                        (dialog, which) -> {

                            approvalDialogOpen = false;

                            approveController(controllerUid);
                        }
                )
                .setNegativeButton(
                        "Reject",
                        (dialog, which) -> {

                            approvalDialogOpen = false;
                            waitingForApproval = true;

                            statusText.setText(
                                    "Request rejected. Waiting for another request."
                            );
                        }
                )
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
                            "Controller approved. Requesting screen permission..."
                    );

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

        statusText.setText(
                "Please approve Android's screen-sharing permission."
        );

        try {

            startActivityForResult(
                    projectionManager.createScreenCaptureIntent(),
                    SCREEN_CAPTURE_REQUEST
            );

        } catch (Exception e) {

            screenPermissionPending = false;

            android.util.Log.e(TAG,
                    "Could not request screen capture", e);

            resetApproval("Could not request screen capture permission.");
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

                statusText.setText("Screen sharing started.");

            } catch (Exception e) {

                android.util.Log.e(TAG,
                        "Could not start sharing service", e);

                resetApproval("Could not start screen sharing.");
            }

        } else {

            resetApproval(
                    "Screen sharing permission was not granted."
            );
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

        statusText.setText(
                message + " Waiting for another request."
        );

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
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        );

        return enabledServices != null &&
                enabledServices.toLowerCase().contains(
                        serviceName.toLowerCase()
                );
    }

    private void openAccessibilitySettings() {

        try {

            Intent intent = new Intent(
                    Settings.ACTION_ACCESSIBILITY_SETTINGS
            );

            startActivity(intent);

        } catch (Exception e) {

            Toast.makeText(
                    this,
                    "Could not open Accessibility Settings.",
                    Toast.LENGTH_LONG
            ).show();
        }
    }

    @Override
    protected void onResume() {

        super.onResume();

        if (remoteControlStatus != null) {

            if (isAccessibilityServiceEnabled()) {

                remoteControlStatus.setText(
                        "Accessibility permission: ENABLED"
                );

                remoteControlStatus.setTextColor(0xFF66CC88);

            } else {

                remoteControlStatus.setText(
                        "Accessibility permission: NOT ENABLED"
                );

                remoteControlStatus.setTextColor(0xFFFF7777);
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
