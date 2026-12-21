
package com.liveapp.sharer;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.firebase.FirebaseApp;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;

public class MainActivity extends Activity {

    private static final int SCREEN_CAPTURE_REQUEST = 1001;

    private MediaProjectionManager projectionManager;
    private TextView statusText;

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

        Button shareButton = new Button(this);
        shareButton.setText("Share Screen");

        shareButton.setOnClickListener(v -> {
            if (projectionManager != null) {
                startActivityForResult(
                        projectionManager.createScreenCaptureIntent(),
                        SCREEN_CAPTURE_REQUEST
                );
            }
        });

        statusText = new TextView(this);
        statusText.setText("Connecting...");
        statusText.setTextColor(0xFFAAAAAA);
        statusText.setTextSize(14);
        statusText.setGravity(Gravity.CENTER);

        layout.addView(heading);
        layout.addView(shareButton);
        layout.addView(statusText);

        setContentView(layout);
    }

    private void signInAnonymously() {
        FirebaseAuth.getInstance()
                .signInAnonymously()
                .addOnCompleteListener(this, task -> {
                    if (task.isSuccessful()) {
                        FirebaseUser user =
                                FirebaseAuth.getInstance().getCurrentUser();

                        if (user != null) {
                            statusText.setText("Connected");
                        }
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

    @Override
    protected void onActivityResult(
            int requestCode,
            int resultCode,
            Intent data
    ) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == SCREEN_CAPTURE_REQUEST) {

            if (resultCode == RESULT_OK && data != null) {

                Intent serviceIntent = new Intent(
                        this,
                        ScreenCaptureService.class
                );

                serviceIntent.putExtra(
                        "resultCode",
                        resultCode
                );

                serviceIntent.putExtra(
                        "data",
                        data
                );

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(serviceIntent);
                } else {
                    startService(serviceIntent);
                }

                Toast.makeText(
                        this,
                        "Screen sharing service started.",
                        Toast.LENGTH_LONG
                ).show();

            } else {
                Toast.makeText(
                        this,
                        "Screen sharing permission was not granted.",
                        Toast.LENGTH_LONG
                ).show();
            }
        }
    }
}
