package com.liveapp.sharer;

import android.app.Activity;
import android.media.projection.MediaProjectionManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.graphics.Color;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {

    private static final int SCREEN_CAPTURE_REQUEST = 1001;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER);
        layout.setPadding(32, 32, 32, 32);
        layout.setBackgroundColor(Color.rgb(9, 9, 11));

        TextView heading = new TextView(this);
        heading.setText("LiveApp");
        heading.setTextColor(Color.WHITE);
        heading.setTextSize(32);
        heading.setGravity(Gravity.CENTER);

        Button shareButton = new Button(this);
        shareButton.setText("Share Screen");

        LinearLayout.LayoutParams buttonParams =
            new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            );

        buttonParams.topMargin = 40;

        layout.addView(heading);
        layout.addView(shareButton, buttonParams);

        setContentView(layout);

        shareButton.setOnClickListener(v -> requestScreenPermission());
    }

    private void requestScreenPermission() {
        MediaProjectionManager manager =
            (MediaProjectionManager) getSystemService(
                Context.MEDIA_PROJECTION_SERVICE
            );

        Intent captureIntent = manager.createScreenCaptureIntent();

        startActivityForResult(
            captureIntent,
            SCREEN_CAPTURE_REQUEST
        );
    }

    @Override
    protected void onActivityResult(
        int requestCode,
        int resultCode,
        Intent data
    ) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == SCREEN_CAPTURE_REQUEST) {
            if (resultCode == RESULT_OK) {
                Toast.makeText(
                    this,
                    "Permission granted. Connection setup comes next.",
                    Toast.LENGTH_LONG
                ).show();
            } else {
                Toast.makeText(
                    this,
                    "Screen sharing permission was not granted.",
                    Toast.LENGTH_SHORT
                ).show();
            }
        }
    }
}
