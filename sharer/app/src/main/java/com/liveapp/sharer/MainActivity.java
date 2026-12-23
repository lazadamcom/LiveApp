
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

    private Button shareButton;
    private Button copyButton;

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
    private final int WHITE = 0xFFFFFFFF;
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
        button.setMinHeight(dp(52));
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
        layout.setPadding(dp(22), dp(25), dp(22), dp(25));
        layout.setBackgroundColor(BG);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER);
        header.setOrientation(LinearLayout.HORIZONTAL);

        TextView logo = makeText("L", 21, WHITE);
        logo.setTypeface(null, Typeface.BOLD);
        logo.setBackground(shape(BLUE));
        header.addView(logo, new LinearLayout.LayoutParams(dp(42), dp(42)));

        TextView brand = makeText("LiveApp", 23, WHITE);
        brand.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams brandParams =
                new LinearLayout.LayoutParams(-2, dp(45));
        brandParams.leftMargin = dp(10);
        header.addView(brand, brandParams);

        layout.addView(header);

        addGap(layout, 35);

        statusText = makeText("Connecting...", 14, MUTED);
        statusText.setPadding(dp(12), dp(10), dp(12), dp(10));
        statusText.setBackground(shape(CARD));
        layout.addView(statusText, new LinearLayout.LayoutParams(-1, -2));

        addGap(layout, 22);

        LinearLayout pairingCard = new LinearLayout(this);
        pairingCard.setOrientation(LinearLayout.VERTICAL);
        pairingCard.setGravity(Gravity.CENTER);
        pairingCard.setPadding(dp(17), dp(20), dp(17), dp(17));
        pairingCard.setBackground(shape(CARD));

        TextView pairingLabel = makeText("PAIRING ID", 11, MUTED);
        pairingLabel.setTypeface(null, Typeface.BOLD);
        pairingCard.addView(pairingLabel);

        addGap(pairingCard, 12);

        roomText = makeText("Connecting...", 13, WHITE);
        roomText.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        roomText.setPadding(dp(4), dp(4), dp(4), dp(4));
        pairingCard.addView(roomText);

        addGap(pairingCard, 13);

        copyButton = makeButton("Copy ID", 0xFF292A35);
        copyButton.setVisibility(View.GONE);
        copyButton.setOnClickListener(v -> copyPairingId());

        pairingCard.addView(copyButton,
                new LinearLayout.LayoutParams(-1, -2));

        layout.addView(pairingCard,
                new LinearLayout.LayoutParams(-1, -2));

        addGap(layout, 18);

        shareButton = makeButton("Share Screen", BLUE);
        shareButton.setEnabled(false);
        shareButton.setAlpha(0.6f);
        shareButton.setOnClickListener(v -> openOrRestoreRoom());

        layout.addView(shareButton,
                new LinearLayout.LayoutParams(-1, -2));

        addGap(layout, 25);

        LinearLayout assistanceCard = new LinearLayout(this);
        assistanceCard.setOrientation(LinearLayout.VERTICAL);
        assistanceCard.setGravity(Gravity.CENTER);
        assistanceCard.setPadding(dp(17), dp(17), dp(17), dp(17));
        assistanceCard.setBackground(shape(CARD));

        TextView assistanceTitle = makeText(
                "REMOTE ASSISTANCE", 12, WHITE);
        assistanceTitle.setTypeface(null, Typeface.BOLD);
        assistanceCard.addView(assistanceTitle);

        addGap(assistanceCard, 8);

        remoteControlStatus = makeText(
                "Remote Assistance: OFF", 13, 0xFFFF8888);
        assistanceCard.addView(remoteControlStatus);

        addGap(assistanceCard, 12);

        TextView instruction = makeText(
                "To enable remote assistance:\n\n" +
                "1. Open your phone Settings.\n" +
                "2. Go to Accessibility.\n" +
                "3. Find LiveApp Remote Control.\n" +
                "4. Turn it ON and allow the permission.\n\n" +
                "You can turn it OFF again anytime in Settings.",
                13, MUTED);

        instruction.setGravity(Gravity.START);
        instruction.setLineSpacing(dp(4), 1f);
        assistanceCard.addView(instruction,
                new LinearLayout.LayoutParams(-1, -2));

        layout.addView(assistanceCard,
                new LinearLayout.LayoutParams(-1, -2));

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
        statusText.setText("Connected");
        shareButton.setEnabled(true);
        shareButton.setAlpha(1f);
        restoreSavedRoom();
    }

    private void restoreSavedRoom() {

        SharedPreferences preferences =
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE);

        String savedId = preferences.getString(PREF_ROOM_ID, null);

        if (savedId == null || savedId.trim().isEmpty()) {
            statusText.setText("Ready");
            return;
        }

        roomId = savedId;
        roomRef = database.child("rooms").child(roomId);

        statusText.setText("Restoring pairing...");

        roomRef.child("meta").get()
                .addOnSuccessListener(snapshot -> {

                    FirebaseUser user =
                            FirebaseAuth.getInstance().getCurrentUser();

                    if (user == null) {
                        statusText.setText("Authentication unavailable");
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

                        statusText.setText("Controller approved");

                    } else {

                        approvedControllerUid = null;
                        waitingForApproval = true;

                        shareButton.setText("Share Screen");
                        shareButton.setEnabled(true);
                        shareButton.setAlpha(1f);

                        statusText.setText("Waiting for Controller");
                        listenForRequests();
                    }
                })
                .addOnFailureListener(error -> {
                    android.util.Log.e(TAG,
                            "Could not restore room", error);
                    statusText.setText("Pairing restore failed");
                });
    }

    private void openOrRestoreRoom() {

        if (screenPermissionPending) return;

        if (roomId == null) {

            FirebaseUser user =
                    FirebaseAuth.getInstance().getCurrentUser();

            if (user == null) {
                statusText.setText("Not connected");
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
            statusText.setText("Waiting for Controller");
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

                    statusText.setText("Waiting for Controller");
                    listenForRequests();
                })
                .addOnFailureListener(error -> {

                    android.util.Log.e(TAG,
                            "Could not create session", error);

                    statusText.setText("Session creation failed");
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
                statusText.setText("Request listener failed");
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
                    statusText.setText("Request rejected");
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
                    statusText.setText("Controller approved");
                    requestScreenCapture();
                })
                .addOnFailureListener(error -> {
                    android.util.Log.e(TAG,
                            "Approval failed", error);
                    resetApproval("Approval failed");
                });
    }

    private void requestScreenCapture() {

        if (projectionManager == null) {
            resetApproval("Screen capture unavailable");
            return;
        }

        if (approvedControllerUid == null) {
            statusText.setText("Approval required");
            return;
        }

        if (screenPermissionPending || sharingStarted) return;

        screenPermissionPending = true;
        shareButton.setEnabled(false);
        shareButton.setAlpha(0.6f);

        statusText.setText("Approve screen-sharing permission");

        try {
            startActivityForResult(
                    projectionManager.createScreenCaptureIntent(),
                    SCREEN_CAPTURE_REQUEST);
        } catch (Exception e) {
            screenPermissionPending = false;
            android.util.Log.e(TAG,
                    "Could not request screen capture", e);
            resetApproval("Screen permission request failed");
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

                statusText.setText("Screen sharing active");

            } catch (Exception e) {
                android.util.Log.e(TAG,
                        "Could not start sharing service", e);
                resetApproval("Could not start screen sharing");
            }

        } else {
            resetApproval("Screen permission not granted");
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

        statusText.setText(message);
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

    @Override
    protected void onResume() {

        super.onResume();

        if (remoteControlStatus != null) {

            if (isAccessibilityServiceEnabled()) {
                remoteControlStatus.setText(
                        "Remote Assistance: ON");
                remoteControlStatus.setTextColor(GREEN);
            } else {
                remoteControlStatus.setText(
                        "Remote Assistance: OFF");
                remoteControlStatus.setTextColor(0xFFFF8888);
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
