
package com.liveapp.sharer;

import android.content.Context;
import android.content.Intent;
import android.util.DisplayMetrics;

import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.ScreenCapturerAndroid;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;

public class WebRTCManager {

    private EglBase eglBase;
    private PeerConnectionFactory factory;
    private SurfaceTextureHelper surfaceTextureHelper;
    private ScreenCapturerAndroid screenCapturer;
    private VideoSource videoSource;
    private VideoTrack videoTrack;

    public void startCapture(Context context, Intent permissionData) {

        Context appContext = context.getApplicationContext();

        PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions
                        .builder(appContext)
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

        surfaceTextureHelper = SurfaceTextureHelper.create(
                "LiveAppCaptureThread",
                eglBase.getEglBaseContext()
        );

        videoSource = factory.createVideoSource(true);

        screenCapturer = new ScreenCapturerAndroid(
                permissionData,
                new android.media.projection.MediaProjection.Callback() {
                    @Override
                    public void onStop() {
                        stopCapture();
                    }
                }
        );

        screenCapturer.initialize(
                surfaceTextureHelper,
                appContext,
                videoSource.getCapturerObserver()
        );

        DisplayMetrics metrics =
                appContext.getResources().getDisplayMetrics();

        int width = metrics.widthPixels;
        int height = metrics.heightPixels;

        width = width - (width % 2);
        height = height - (height % 2);

        screenCapturer.startCapture(width, height, 15);

        videoTrack = factory.createVideoTrack(
                "LiveAppScreen",
                videoSource
        );
    }

    public VideoTrack getVideoTrack() {
        return videoTrack;
    }

    public void stopCapture() {

        try {
            if (screenCapturer != null) {
                screenCapturer.stopCapture();
                screenCapturer.dispose();
                screenCapturer = null;
            }

            if (videoTrack != null) {
                videoTrack.dispose();
                videoTrack = null;
            }

            if (videoSource != null) {
                videoSource.dispose();
                videoSource = null;
            }

            if (surfaceTextureHelper != null) {
                surfaceTextureHelper.dispose();
                surfaceTextureHelper = null;
            }

            if (factory != null) {
                factory.dispose();
                factory = null;
            }

            if (eglBase != null) {
                eglBase.release();
                eglBase = null;
            }

        } catch (Exception e) {
            android.util.Log.e(
                    "LiveApp",
                    "Error stopping screen capture",
                    e
            );
        }
    }
}
