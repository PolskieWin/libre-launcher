package org.libre.launcher.game.render;

import static org.libre.launcher.CallbackBridge.windowHeight;
import static org.libre.launcher.CallbackBridge.windowWidth;

import android.content.Context;
import android.os.Build;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;

import androidx.annotation.NonNull;

public class SurfaceViewSurfaceProvider implements SurfaceProvider {
    private SurfaceView mSurfaceView;
    @Override
    public View create(Context context, SurfaceCallback callback) {
        mSurfaceView = new SurfaceView(context);
        mSurfaceView.getHolder().addCallback(new CallbackAdapter(callback));
        callback.onPrepareSurfaceSize(0, 0);
        if (windowWidth > 0 && windowHeight > 0)
            mSurfaceView.getHolder().setFixedSize(windowWidth, windowHeight);
        return mSurfaceView;
    }

    @Override
    public void updateSize() {
        if (mSurfaceView != null && windowWidth > 0 && windowHeight > 0)
            mSurfaceView.getHolder().setFixedSize(windowWidth, windowHeight);
    }

    private static class CallbackAdapter implements SurfaceHolder.Callback {
        private final SurfaceCallback mCallback;
        private int mLastRequestedW = 0;
        private int mLastRequestedH = 0;

        private CallbackAdapter(SurfaceCallback mCallback) {
            this.mCallback = mCallback;
        }

        @Override
        public void surfaceChanged(@NonNull SurfaceHolder surfaceHolder, int fmt, int width, int height) {
            Surface surface = surfaceHolder.getSurface();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && surface != null && surface.isValid()) {
                try {
                    surface.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
                } catch (Throwable ignored) {}
            }
            mCallback.onPrepareSurfaceSize(width, height);
            if (windowWidth > 0 && windowHeight > 0 && (width != windowWidth || height != windowHeight)) {
                if (mLastRequestedW != windowWidth || mLastRequestedH != windowHeight) {
                    mLastRequestedW = windowWidth;
                    mLastRequestedH = windowHeight;
                    surfaceHolder.setFixedSize(windowWidth, windowHeight);
                    // Wait for the follow-up surfaceChanged carrying the actual resized surface
                    return;
                }
            }
            mLastRequestedW = 0;
            mLastRequestedH = 0;
            mCallback.onSurfaceResized(width, height);
        }

        @Override
        public void surfaceCreated(@NonNull SurfaceHolder surfaceHolder) {
            mLastRequestedW = 0;
            mLastRequestedH = 0;
            Surface surface = surfaceHolder.getSurface();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && surface != null && surface.isValid()) {
                try {
                    surface.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
                } catch (Throwable ignored) {}
            }
            mCallback.onPrepareSurfaceSize(0, 0);
            if (windowWidth > 0 && windowHeight > 0) {
                surfaceHolder.setFixedSize(windowWidth, windowHeight);
            }
            mCallback.onSurfaceAvailable(surface);
        }

        @Override
        public void surfaceDestroyed(@NonNull SurfaceHolder surfaceHolder) {
            mLastRequestedW = 0;
            mLastRequestedH = 0;
            mCallback.onSurfaceDestroyed();
        }
    }
}
