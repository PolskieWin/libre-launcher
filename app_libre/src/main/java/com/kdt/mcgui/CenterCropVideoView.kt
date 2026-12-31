package com.kdt.mcgui

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.util.AttributeSet
import android.view.Surface
import android.view.TextureView

/**
 * Plays a video file looped and muted, scaled like ImageView's center crop so that it fills the view.
 * It is a TextureView and not a SurfaceView, so that it follows the rounded corners of its parent.
 */
class CenterCropVideoView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : TextureView(context, attrs), TextureView.SurfaceTextureListener {

    fun interface ErrorListener {
        fun onVideoError()
    }

    private var mPlayer: MediaPlayer? = null
    private var mSurface: Surface? = null
    private var mPath: String? = null
    private var mPrepared: Boolean = false
    private var mShouldPlay: Boolean = true
    private var mVideoWidth: Int = 0
    private var mVideoHeight: Int = 0
    private var mErrorListener: ErrorListener? = null
    private val mMatrix = Matrix()

    init {
        surfaceTextureListener = this
    }

    fun setErrorListener(listener: ErrorListener?) {
        mErrorListener = listener
    }

    /** Starts playing the video, replacing the current one. */
    fun setVideoPath(path: String) {
        mPath = path
        releasePlayer()
        if (isAvailable) startPlayer(surfaceTexture)
    }

    /** Stops playback and frees the player. */
    fun release() {
        mPath = null
        releasePlayer()
    }

    fun pausePlayback() {
        mShouldPlay = false
        val player = mPlayer
        if (player != null && mPrepared && player.isPlaying) {
            player.pause()
        }
    }

    fun resumePlayback() {
        mShouldPlay = true
        val player = mPlayer
        if (player != null && mPrepared && !player.isPlaying) {
            player.start()
        }
    }

    private fun startPlayer(texture: SurfaceTexture?) {
        val path = mPath ?: return
        if (texture == null) return
        releasePlayer()
        try {
            val surface = Surface(texture)
            mSurface = surface
            val player = MediaPlayer().apply {
                setDataSource(path)
                setSurface(surface)
                isLooping = true
                setVolume(0f, 0f)
                setOnPreparedListener { mp ->
                    mPrepared = true
                    mVideoWidth = mp.videoWidth
                    mVideoHeight = mp.videoHeight
                    updateCropTransform()
                    if (mShouldPlay) mp.start()
                }
                setOnErrorListener { _, _, _ ->
                    releasePlayer()
                    mErrorListener?.onVideoError()
                    true
                }
                prepareAsync()
            }
            mPlayer = player
        } catch (_: Exception) {
            releasePlayer()
            mErrorListener?.onVideoError()
        }
    }

    private fun releasePlayer() {
        mPrepared = false
        mPlayer?.let { player ->
            try {
                player.release()
            } catch (_: Exception) {
            }
        }
        mPlayer = null
        mSurface?.release()
        mSurface = null
    }

    private fun updateCropTransform() {
        val viewWidth = width
        val viewHeight = height
        if (mVideoWidth <= 0 || mVideoHeight <= 0 || viewWidth <= 0 || viewHeight <= 0) return
        val viewRatio = viewWidth.toFloat() / viewHeight.toFloat()
        val videoRatio = mVideoWidth.toFloat() / mVideoHeight.toFloat()
        var scaleX = 1f
        var scaleY = 1f
        if (videoRatio > viewRatio) {
            scaleX = videoRatio / viewRatio
        } else {
            scaleY = viewRatio / videoRatio
        }
        mMatrix.reset()
        mMatrix.setScale(scaleX, scaleY, viewWidth / 2f, viewHeight / 2f)
        setTransform(mMatrix)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateCropTransform()
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        if (mPath != null) startPlayer(surface)
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        updateCropTransform()
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        releasePlayer()
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
}
