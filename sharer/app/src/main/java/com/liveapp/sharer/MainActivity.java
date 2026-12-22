
package com.liveapp.sharer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.provider.Settings;
import com.google.firebase.FirebaseApp;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.ChildEventListener;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import android.provider.Settings;
import android.text.TextUtils;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class MainActivity extends Activity {

    private static final int SCREEN_CAPTURE_REQUEST = 1001;
    private static final String TAG = "LiveApp";

    private MediaProjectionManager projectionManager;

    private TextView statusText;
    private TextView roomText;

    private Button shareButton;
    private Button copyButton;
    private Button remoteControlButton;
private TextView remoteControlStatus;

private boolean remoteControlEnabled = false;

    private DatabaseReference roomRef;
    private ChildEventListener requestListener;

    private String roomId;
    private String approvedControllerUid;

    private boolean waitingForApproval = false;
    private boolean approvalDialogOpen = false;
    private boolean sharingStarted = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        FirebaseApp.initializeApp(this);

        projectionManager = (MediaProjectionManager)
                getSystemService(MEDIA_PROJECTION_SERVICE);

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
        shareButton.setOnClickListener(v -> createRoom());

        roomText = new TextView(this);
        roomText.setText("");
        roomText.setTextColor(0xFFFFFFFF);
        roomText.setTextSize(14);
        roomText.setGravity(Gravity.CENTER);
        roomText.setPadding(0, 24, 0, 12);

        copyButton = new Button(this);
        copyButton.setText("Copy Pairing ID");
        copyButton.setVisibility(android.view.View.GONE);
        copyButton.setOnClickListener(v -> copyPairingId());

        statusText = new TextView(this);
        statusText.setText("Connecting...");
        statusText.setTextColor(0xFFAAAAAA);
        statusText.setTextSize(14);
        statusText.setGravity(Gravity.CENTER);
        statusText.setPadding(0, 16, 0, 0);

        layout.addView(heading);
        layout.addView(shareButton);
        layout.addView(roomText);
        layout.addView(copyButton);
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

layout.addView(remoteControlStatus);
layout.addView(remoteControlButton);
        layout.addView(statusText);

        setContentView(layout);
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
        Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
        startActivity(intent);
    } catch (Exception e) {
        Toast.makeText(
                this,
                "Could not open Accessibility Settings.",
                Toast.LENGTH_LONG
        ).show();
    }
}
    
    private void signInAnonymously() {

        FirebaseAuth.getInstance()
                .signInAnonymously()
                .addOnCompleteListener(this, task -> {

                    if (task.isSuccessful()) {
                        statusText.setText("Connected");
                        shareButton.setEnabled(true);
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

    private void createRoom() {

        FirebaseUser user =
                FirebaseAuth.getInstance().getCurrentUser();

        if (user == null) {
            statusText.setText("Not connected");
            return;
        }

        removeRequestListener();

        roomId = UUID.randomUUID().toString();
        approvedControllerUid = null;

        waitingForApproval = false;
        approvalDialogOpen = false;
        sharingStarted = false;
        remoteControlEnabled = false;

if (remoteControlStatus != null) {
    remoteControlStatus.setText("Remote assistance: OFF");
    remoteControlStatus.setTextColor(0xFFFF7777);
}

if (remoteControlButton != null) {
    remoteControlButton.setText("Enable Remote Assistance");
}

        shareButton.setEnabled(false);
        copyButton.setVisibility(android.view.View.GONE);

        roomText.setText("");
        statusText.setText("Creating private session...");

        roomRef = FirebaseDatabase.getInstance()
                .getReference("rooms")
                .child(roomId);

        Map<String, Object> meta = new HashMap<>();

        meta.put("ownerUid", user.getUid());
        meta.put("createdAt", System.currentTimeMillis());
        meta.put("status", "waiting");

        roomRef.child("meta")
                .setValue(meta)
                .addOnSuccessListener(unused -> {

                    roomText.setText("Pairing ID:\n" + roomId);

                    copyButton.setVisibility(android.view.View.VISIBLE);

                    statusText.setText(
                            "Waiting for Controller approval request..."
                    );

                    waitingForApproval = true;

                    listenForRequests();
                })
                .addOnFailureListener(error -> {

                    LogError("Could not create session", error);

                    statusText.setText("Could not create session");
                    shareButton.setEnabled(true);
                });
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

        if (roomId == null) return;

        DatabaseReference requests =
                FirebaseDatabase.getInstance()
                        .getReference("joinRequests")
                        .child(roomId);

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

                String requestStatus = snapshot.child("status")
                        .getValue(String.class);

                if (controllerUid == null
                        || controllerUid.isEmpty()) {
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
                LogError("Request listener failed", error.toException());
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
                        "A device is requesting access to your LiveApp session. "
                                + "Only approve if you recognise this connection."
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

                    if (projectionManager != null) {

                        startActivityForResult(
                                projectionManager.createScreenCaptureIntent(),
                                SCREEN_CAPTURE_REQUEST
                        );

                    } else {
                        resetApproval(
                                "Screen capture is unavailable."
                        );
                    }
                })
                .addOnFailureListener(error -> {

                    LogError("Approval failed", error);

                    resetApproval("Approval failed.");
                });
    }

    @Override
    protected void onActivityResult(
            int requestCode,
            int resultCode,
            Intent data) {

        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode != SCREEN_CAPTURE_REQUEST) return;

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
                statusText.setText("Screen sharing started");

            } catch (Exception e) {

                LogError("Could not start sharing service", e);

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

        if (roomRef != null) {

            Map<String, Object> updates = new HashMap<>();

            updates.put("controllerUid", null);
            updates.put("status", "waiting");

            roomRef.child("meta").updateChildren(updates);
        }

        waitingForApproval = true;

        statusText.setText(message + " Waiting for another request.");
    }

    private void removeRequestListener() {

        if (requestListener != null && roomId != null) {

            FirebaseDatabase.getInstance()
                    .getReference("joinRequests")
                    .child(roomId)
                    .removeEventListener(requestListener);

            requestListener = null;
        }
    }

    private void LogError(String message, Exception error) {

        android.util.Log.e(TAG, message, error);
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
