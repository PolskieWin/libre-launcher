package org.libre.launcher.home

import android.graphics.Bitmap
import android.graphics.RectF
import android.view.View
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.max

/**
 * A small, already blurred copy of the wallpaper. The tiles draw the part of it that is behind
 * them, which gives the frosted glass look without blurring what is behind a view for real.
 */
object WallpaperBackdrop {
    fun interface Listener {
        fun onBackdropChanged()
    }

    private val sListeners = CopyOnWriteArrayList<Listener>()
    @Volatile
    private var sBitmap: Bitmap? = null
    private var sHost: WeakReference<View>? = null
    private val sHostLocation = IntArray(2)
    private val sViewLocation = IntArray(2)

    @JvmStatic
    fun set(bitmap: Bitmap?, host: View?) {
        sBitmap = bitmap
        sHost = host?.let { WeakReference(it) }
        for (listener in sListeners) listener.onBackdropChanged()
    }

    @JvmStatic
    fun addListener(listener: Listener) {
        sListeners.add(listener)
    }

    @JvmStatic
    fun removeListener(listener: Listener) {
        sListeners.remove(listener)
    }

    @JvmStatic
    fun getBitmap(): Bitmap? = sBitmap

    /**
     * Where the backdrop is drawn in view coordinates so it lines up with the wallpaper.
     * @return false when the wallpaper isn't on screen.
     */
    @JvmStatic
    fun mapTo(view: View, out: RectF): Boolean {
        val bitmap = sBitmap ?: return false
        val host = sHost?.get() ?: return false
        if (host.visibility != View.VISIBLE) return false
        val hostW = host.width
        val hostH = host.height
        if (hostW <= 0 || hostH <= 0) return false
        host.getLocationInWindow(sHostLocation)
        view.getLocationInWindow(sViewLocation)
        val scale = max(hostW / bitmap.width.toFloat(), hostH / bitmap.height.toFloat())
        val width = bitmap.width * scale
        val height = bitmap.height * scale
        val left = (hostW - width) / 2f + sHostLocation[0] - sViewLocation[0]
        val top = (hostH - height) / 2f + sHostLocation[1] - sViewLocation[1]
        out.set(left, top, left + width, top + height)
        return true
    }
}
