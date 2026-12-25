package org.libre.launcher.game.render;

import static org.libre.launcher.CallbackBridge.windowHeight;
import static org.libre.launcher.CallbackBridge.windowWidth;

import android.content.Context;
import android.os.Build;
import android.graphics.SurfaceTexture;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;

import androidx.annotation.NonNull;

import org.libre.launcher.Tools;

public class TextureViewSurfaceProvider implements SurfaceProvider {
    private TextureView mTextureView;
    private SurfaceCallback mCallback;

    @Override
    public View create(Context context, SurfaceCallback callback) {
        mCallback = callback;
        mTextureView = new TextureView(context);
        mTextureView.setOpaque(true);
        mTextureView.setAlpha(1.0f);
        mTextureView.setTransform(null);
        mTextureView.setSurfaceTextureListener(new CallbackAdapter());
        callback.onPrepareSurfaceSize(0, 0);
        return mTextureView;
    }

    @Override
    public void updateSize() {
        if (mTextureView == null || windowWidth <= 0 || windowHeight <= 0) return;
        mTextureView.setTransform(null);
        SurfaceTexture surfaceTexture = mTextureView.getSurfaceTexture();
        if (surfaceTexture != null) {
            surfaceTexture.setDefaultBufferSize(windowWidth, windowHeight);
            Tools.runOnUiThread(() -> {
                if (mCallback != null) mCallback.onSurfaceBufferUpdated();
            });
        }
    }

    private class CallbackAdapter implements TextureView.SurfaceTextureListener {

        @Override
        public void onSurfaceTextureAvailable(@NonNull SurfaceTexture surfaceTexture, int i, int i1) {
            mTextureView.setTransform(null);
            mCallback.onPrepareSurfaceSize(i, i1);
            if (windowWidth > 0 && windowHeight > 0)
                surfaceTexture.setDefaultBufferSize(windowWidth, windowHeight);
            Surface surface = new Surface(surfaceTexture);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && surface.isValid()) {
                try {
                    surface.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
                } catch (Throwable ignored) {}
            }
            mCallback.onSurfaceAvailable(surface);
            mTextureView.post(() -> {
                if (mTextureView == null) return;
                mTextureView.setTransform(null);
                SurfaceTexture st = mTextureView.getSurfaceTexture();
                if (st != null && windowWidth > 0 && windowHeight > 0) {
                    st.setDefaultBufferSize(windowWidth, windowHeight);
                }
                if (mCallback != null) mCallback.onSurfaceBufferUpdated();
            });
        }

        @Override
        public boolean onSurfaceTextureDestroyed(@NonNull SurfaceTexture surfaceTexture) {
            mCallback.onSurfaceDestroyed();
            return true;
        }

        @Override
        public void onSurfaceTextureSizeChanged(@NonNull SurfaceTexture surfaceTexture, int i, int i1) {
            mTextureView.setTransform(null);
            mCallback.onPrepareSurfaceSize(i, i1);
            if (windowWidth > 0 && windowHeight > 0) {
                surfaceTexture.setDefaultBufferSize(windowWidth, windowHeight);
            }
            mCallback.onSurfaceResized(windowWidth, windowHeight);
            mTextureView.post(() -> {
                if (mTextureView == null) return;
                mTextureView.setTransform(null);
                SurfaceTexture st = mTextureView.getSurfaceTexture();
                if (st != null && windowWidth > 0 && windowHeight > 0) {
                    st.setDefaultBufferSize(windowWidth, windowHeight);
                }
                if (mCallback != null) mCallback.onSurfaceBufferUpdated();
            });
        }

        @Override
        public void onSurfaceTextureUpdated(@NonNull SurfaceTexture surfaceTexture) {

        }
    }
}
