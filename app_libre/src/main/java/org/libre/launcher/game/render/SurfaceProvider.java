package org.libre.launcher.game.render;

import android.content.Context;
import android.view.Surface;
import android.view.View;

public interface SurfaceProvider{
    View create(Context context, SurfaceCallback callback);
    void updateSize();

    interface SurfaceCallback {
        void onPrepareSurfaceSize(int fallbackWidth, int fallbackHeight);
        void onSurfaceAvailable(Surface surface);
        void onSurfaceResized(int surfaceWidth, int surfaceHeight);
        void onSurfaceBufferUpdated();
        void onSurfaceDestroyed();
    }
}
