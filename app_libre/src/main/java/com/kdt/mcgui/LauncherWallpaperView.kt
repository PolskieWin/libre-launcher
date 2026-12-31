package com.kdt.mcgui

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.preference.PreferenceManager
import org.libre.launcher.LibreApplication
import org.libre.launcher.home.WallpaperBackdrop
import org.libre.launcher.utils.LauncherBackground
import org.libre.launcher.utils.ThemeColors
import java.io.File
import kotlin.math.roundToInt

/**
 * The custom launcher background drawn behind the whole launcher: an image, animated GIF, or
 * looping video, optionally blurred. Android 12+ uses RenderEffect; older versions downscale
 * still images and dim animated media.
 */
class LauncherWallpaperView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val mImage: ImageView
    private val mVideo: CenterCropVideoView
    private val mScrim: View

    private var mDecoded: Drawable? = null
    private var mHasMedia: Boolean = false
    private var mIsVideo: Boolean = false
    private var mActive: Boolean = true
    private var mFocused: Boolean = true
    private var mPane: Boolean = false
    private var mWindowVisible: Boolean = true
    private var mBackdrop: Bitmap? = null
    private var mPublished: Boolean = false
    private var mLoadId: Int = 0
    private var mStamp: String? = null
    private var mLastAppliedBlur: Int = -1
    private var mLastAppliedIsVideo: Boolean = false

    private val mPrefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            LauncherBackground.PREF_BLUR -> post { applyBlur() }
            LauncherBackground.PREF_KIND -> post { reloadIfChanged() }
            LauncherBackground.PREF_FULLSCREEN, LauncherBackground.PREF_OTHER_SCREENS -> post {
                reloadIfChanged()
                applyBlur()
                applyState()
            }
        }
    }

    init {
        mImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = GONE
        }
        mVideo = CenterCropVideoView(context).apply {
            visibility = GONE
            setErrorListener { clear() }
        }
        mScrim = View(context).apply {
            setBackgroundColor(Color.BLACK)
            alpha = 0f
        }
        val match = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        addView(mImage, match)
        addView(mVideo, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(mScrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        visibility = GONE
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        PreferenceManager.getDefaultSharedPreferences(context)
            .registerOnSharedPreferenceChangeListener(mPrefListener)
        reloadIfChanged()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        PreferenceManager.getDefaultSharedPreferences(context)
            .unregisterOnSharedPreferenceChangeListener(mPrefListener)
        mLoadId++
        mVideo.release()
        mStamp = null
        unpublishBackdrop()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        mWindowVisible = visibility == VISIBLE
        applyState()
    }

    fun setPane(pane: Boolean) {
        if (mPane == pane) return
        mPane = pane
        reloadIfChanged()
        applyBlur()
        applyState()
    }

    private fun modeMatches(): Boolean = LauncherBackground.isFullscreen(context) != mPane

    private fun visibleWhenUnfocused(): Boolean = mPane || LauncherBackground.showOnOtherScreens(context)

    private fun unpublishBackdrop() {
        if (!mPublished) return
        mPublished = false
        WallpaperBackdrop.set(null, null)
    }

    fun setActive(active: Boolean) {
        if (mActive == active) return
        mActive = active
        if (active) reloadIfChanged()
        applyState()
    }

    fun setFocused(focused: Boolean) {
        if (mFocused == focused) return
        mFocused = focused
        applyBlur()
        applyState()
    }

    private fun currentStamp(): String {
        val kind = LauncherBackground.getKind(context) ?: return "none"
        return "$kind:${LauncherBackground.getFile().lastModified()}"
    }

    fun reloadIfChanged() {
        if (!modeMatches()) {
            if (mHasMedia) clear()
            mLoadId++
            mStamp = null
            return
        }
        if (currentStamp() != mStamp) reload()
    }

    private fun reload() {
        val loadId = ++mLoadId
        mStamp = currentStamp()
        mLastAppliedBlur = -1
        val kind = LauncherBackground.getKind(context)
        if (kind == null) {
            clear()
            return
        }
        val file: File = LauncherBackground.getFile()
        if (LauncherBackground.KIND_VIDEO == kind) {
            mDecoded = null
            mImage.setImageDrawable(null)
            mImage.visibility = GONE
            mVideo.visibility = VISIBLE
            val oldBackdrop = mBackdrop
            mBackdrop = null
            if (mPublished) WallpaperBackdrop.set(null, this)
            if (oldBackdrop != null && !oldBackdrop.isRecycled) oldBackdrop.recycle()
            mVideo.setVideoPath(file.absolutePath)
            mIsVideo = true
            mHasMedia = true
            applyBlur()
            applyState()
            return
        }
        mVideo.release()
        mVideo.visibility = GONE
        LibreApplication.sExecutorService.execute {
            val drawable = LauncherBackground.decodeImage(file)
            val backdrop = if (drawable == null) null else buildBackdrop(drawable)
            post {
                if (loadId != mLoadId) {
                    if (backdrop != null && !backdrop.isRecycled) backdrop.recycle()
                    return@post
                }
                if (drawable == null) {
                    clear()
                    return@post
                }
                val oldBackdrop = mBackdrop
                mBackdrop = backdrop
                if (mPublished) WallpaperBackdrop.set(backdrop, this)
                if (oldBackdrop != null && oldBackdrop !== backdrop && !oldBackdrop.isRecycled) {
                    oldBackdrop.recycle()
                }
                mDecoded = drawable
                mIsVideo = false
                mHasMedia = true
                mImage.visibility = VISIBLE
                applyBlur()
                applyState()
            }
        }
    }

    private fun clear() {
        unpublishBackdrop()
        mBackdrop?.let { if (!it.isRecycled) it.recycle() }
        mBackdrop = null
        mLastAppliedBlur = -1
        stopAnimation()
        mDecoded = null
        mHasMedia = false
        mIsVideo = false
        mImage.setImageDrawable(null)
        mImage.visibility = GONE
        mVideo.release()
        mVideo.visibility = GONE
        visibility = GONE
    }

    private fun applyState() {
        val show = mHasMedia && mActive && mWindowVisible && modeMatches() && (mFocused || visibleWhenUnfocused())
        val keepBase = !mPane && mHasMedia && modeMatches()
        setBackgroundColor(if (keepBase) ThemeColors.surface(context) else Color.TRANSPARENT)
        visibility = if (show || keepBase) VISIBLE else GONE
        mImage.visibility = if (show && !mIsVideo) VISIBLE else GONE
        mVideo.visibility = if (show && mIsVideo) VISIBLE else GONE
        mScrim.visibility = if (show) VISIBLE else GONE

        if (show && !mPublished) {
            mPublished = true
            WallpaperBackdrop.set(mBackdrop, this)
        } else if (!show) {
            unpublishBackdrop()
        }

        if (mIsVideo) {
            if (show) mVideo.resumePlayback() else mVideo.pausePlayback()
        } else if (show) {
            startAnimation()
        } else {
            stopAnimation()
        }
    }

    private fun applyBlur() {
        if (!mHasMedia) return
        val setting = LauncherBackground.getBlur(context)
        val blur = if (mFocused || mPane) setting else maxOf(setting, UNFOCUSED_BLUR)
        if (blur == mLastAppliedBlur && mIsVideo == mLastAppliedIsVideo) return
        mLastAppliedBlur = blur
        mLastAppliedIsVideo = mIsVideo

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val effect = if (blur > 0) {
                val radius = blur / 100f * MAX_BLUR_RADIUS_PX
                RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)
            } else null
            mImage.setRenderEffect(effect)
            mVideo.setRenderEffect(effect)
            if (!mIsVideo) mImage.setImageDrawable(mDecoded)
            mScrim.alpha = 0f
            return
        }

        val decoded = mDecoded
        if (!mIsVideo && decoded is BitmapDrawable) {
            val source = decoded.bitmap
            mImage.setImageDrawable(
                if (blur > 0 && source != null) BitmapDrawable(resources, downscaleBlur(source, blur))
                else decoded
            )
            mScrim.alpha = 0f
            return
        }

        if (!mIsVideo) mImage.setImageDrawable(decoded)
        mScrim.alpha = setting / 100f * MAX_DIM_ALPHA
    }

    private fun startAnimation() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val animated = mImage.drawable as? AnimatedImageDrawable ?: return
        animated.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
        animated.start()
    }

    private fun stopAnimation() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        (mImage.drawable as? AnimatedImageDrawable)?.stop()
    }

    companion object {
        private const val MAX_BLUR_RADIUS_PX = 40f
        private const val MAX_DIM_ALPHA = 0.6f
        private const val UNFOCUSED_BLUR = 60
        private const val BACKDROP_WIDTH = 48

        private fun buildBackdrop(drawable: Drawable): Bitmap? {
            return try {
                val source: Bitmap = when {
                    drawable is BitmapDrawable -> drawable.bitmap ?: return null
                    drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0 -> {
                        val width = minOf(drawable.intrinsicWidth, 256)
                        val height = maxOf(1, (drawable.intrinsicHeight * (width.toFloat() / drawable.intrinsicWidth)).roundToInt())
                        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                            drawable.setBounds(0, 0, width, height)
                            drawable.draw(Canvas(it))
                        }
                    }
                    else -> return null
                }
                val small = downscaleToWidth(source, BACKDROP_WIDTH)
                if (small === source) small.copy(Bitmap.Config.ARGB_8888, false) else small
            } catch (_: RuntimeException) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
        }

        private fun downscaleToWidth(source: Bitmap, width: Int): Bitmap {
            val height = maxOf(1, (source.height * (width.toFloat() / source.width)).roundToInt())
            var current = source
            while (current.width / 2 > width) {
                val next = Bitmap.createScaledBitmap(current, current.width / 2, maxOf(1, current.height / 2), true)
                if (current !== source) current.recycle()
                current = next
            }
            val result = Bitmap.createScaledBitmap(current, width, height, true)
            if (current !== source && current !== result) current.recycle()
            return result
        }

        private fun downscaleBlur(source: Bitmap, blur: Int): Bitmap {
            val factor = 1f + blur / 100f * 15f
            val targetW = maxOf(8, (source.width / factor).roundToInt())
            val targetH = maxOf(8, (source.height / factor).roundToInt())
            var current = source
            while (current.width / 2 > targetW && current.height / 2 > targetH) {
                val next = Bitmap.createScaledBitmap(current, current.width / 2, current.height / 2, true)
                if (current !== source) current.recycle()
                current = next
            }
            val result = Bitmap.createScaledBitmap(current, targetW, targetH, true)
            if (current !== source && current !== result) current.recycle()
            return result
        }
    }
}
