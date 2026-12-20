package git.artdeell.mojo.services

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.DisplayMetrics
import android.util.Log
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceView
import android.view.TextureView
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.preference.PreferenceManager
import git.artdeell.mojo.R
import git.artdeell.mojo.Tools
import git.artdeell.mojo.game.GameActivity
import git.artdeell.mojo.game.GameView
import git.artdeell.mojo.utils.NotificationUtils
import java.io.File
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure game-surface hardware video recorder and opt-in H.264 Replay Buffer.
 *
 * Captures ONLY the Minecraft SurfaceView/TextureView layer (zero touch controls, telemetry pill,
 * toasts, or context menu drawer) into a hardware MediaCodec (video/avc, 60 FPS / 8 Mbps with
 * 30fps / 720p30 fallbacks) via a dedicated EGL14/GLES20 InputSurface, preserving live stretched
 * aspect ratios. Supports simultaneous direct MP4 recording and an opt-in 15s/30s/60s rolling
 * encoded H.264 ring buffer muxed directly via MediaMuxer on a background thread.
 */
class ScreenRecorderService : Service() {

    private data class EncoderConfig(
        val encoder: MediaCodec,
        val width: Int,
        val height: Int,
        val fps: Int,
        val bitrate: Int
    )

    private data class OutputTarget(
        val fileName: String,
        val muxer: MediaMuxer,
        val pfd: ParcelFileDescriptor?,
        val uri: Uri?,
        val legacyFile: File?
    )

    private class EncodedPacket(
        val data: ByteArray,
        val presentationTimeUs: Long,
        val flags: Int
    ) {
        val isKeyFrame: Boolean
            get() = (flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
    }

    /**
     * Dedicated EGL14 + GLES20 renderer bound to MediaCodec's InputSurface so captured game frames
     * are uploaded on an isolated GL context with explicit monotonic eglPresentationTimeANDROID.
     */
    private class EglInputSurface(
        private val surface: Surface,
        private val width: Int,
        private val height: Int
    ) {
        private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var programId: Int = 0
        private var textureId: Int = 0
        private var posHandle: Int = -1
        private var texHandle: Int = -1
        private var samplerHandle: Int = -1
        private var texAllocated: Boolean = false
        private var texWidth: Int = 0
        private var texHeight: Int = 0
        private var lastPtsNs: Long = 0L

        private val vertexBuffer: FloatBuffer = ByteBuffer
            .allocateDirect(VERTEX_COORDS.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(VERTEX_COORDS)
                position(0)
            }

        private val texCoordBuffer: FloatBuffer = ByteBuffer
            .allocateDirect(TEX_COORDS.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(TEX_COORDS)
                position(0)
            }

        init {
            try {
                initEgl()
                initGl()
            } catch (t: Throwable) {
                release()
                throw t
            }
        }

        private fun initEgl() {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
                throw IllegalStateException("eglGetDisplay failed")
            }
            val version = IntArray(2)
            if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
                throw IllegalStateException("eglInitialize failed")
            }

            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            val recordableAttribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE
            )
            val chosen = EGL14.eglChooseConfig(
                eglDisplay, recordableAttribs, 0, configs, 0, configs.size, numConfigs, 0
            ) && numConfigs[0] > 0 && configs[0] != null

            if (!chosen) {
                val fallbackAttribs = intArrayOf(
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_NONE
                )
                if (!EGL14.eglChooseConfig(
                        eglDisplay, fallbackAttribs, 0, configs, 0, configs.size, numConfigs, 0
                    ) || numConfigs[0] <= 0 || configs[0] == null
                ) {
                    throw IllegalStateException("eglChooseConfig failed for recorder InputSurface")
                }
            }
            val config = configs[0]!!

            val ctxAttribs = intArrayOf(
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
                EGL14.EGL_NONE
            )
            eglContext = EGL14.eglCreateContext(eglDisplay, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            if (eglContext == EGL14.EGL_NO_CONTEXT) {
                throw IllegalStateException("eglCreateContext failed")
            }

            val surfAttribs = intArrayOf(EGL14.EGL_NONE)
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, config, surface, surfAttribs, 0)
            if (eglSurface == EGL14.EGL_NO_SURFACE) {
                throw IllegalStateException("eglCreateWindowSurface failed")
            }

            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                throw IllegalStateException("eglMakeCurrent failed")
            }
        }

        private fun initGl() {
            val vShader = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
            val fShader = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
            programId = GLES20.glCreateProgram()
            GLES20.glAttachShader(programId, vShader)
            GLES20.glAttachShader(programId, fShader)
            GLES20.glLinkProgram(programId)
            val linkStatus = IntArray(1)
            GLES20.glGetProgramiv(programId, GLES20.GL_LINK_STATUS, linkStatus, 0)
            GLES20.glDeleteShader(vShader)
            GLES20.glDeleteShader(fShader)
            if (linkStatus[0] != GLES20.GL_TRUE) {
                val info = GLES20.glGetProgramInfoLog(programId)
                GLES20.glDeleteProgram(programId)
                programId = 0
                throw IllegalStateException("GLES20 program link failed: $info")
            }
            posHandle = GLES20.glGetAttribLocation(programId, "aPos")
            texHandle = GLES20.glGetAttribLocation(programId, "aTexCoord")
            samplerHandle = GLES20.glGetUniformLocation(programId, "uTexture")

            val textures = IntArray(1)
            GLES20.glGenTextures(1, textures, 0)
            textureId = textures[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            GLES20.glDisable(GLES20.GL_BLEND)
        }

        private fun compileShader(type: Int, src: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, src)
            GLES20.glCompileShader(shader)
            val compiled = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
            if (compiled[0] != GLES20.GL_TRUE) {
                val info = GLES20.glGetShaderInfoLog(shader)
                GLES20.glDeleteShader(shader)
                throw IllegalStateException("Shader compile failed: $info")
            }
            return shader
        }

        fun drawBitmap(bitmap: Bitmap, ptsNs: Long) {
            if (eglDisplay == EGL14.EGL_NO_DISPLAY || eglSurface == EGL14.EGL_NO_SURFACE) return
            val safePtsNs = if (ptsNs <= lastPtsNs) lastPtsNs + 1_000_000L else ptsNs
            lastPtsNs = safePtsNs

            GLES20.glViewport(0, 0, width, height)
            GLES20.glUseProgram(programId)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)

            if (!texAllocated || bitmap.width != texWidth || bitmap.height != texHeight) {
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
                texWidth = bitmap.width
                texHeight = bitmap.height
                texAllocated = true
            } else {
                GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bitmap)
            }

            GLES20.glUniform1i(samplerHandle, 0)
            GLES20.glEnableVertexAttribArray(posHandle)
            GLES20.glVertexAttribPointer(posHandle, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer)
            GLES20.glEnableVertexAttribArray(texHandle)
            GLES20.glVertexAttribPointer(texHandle, 2, GLES20.GL_FLOAT, false, 0, texCoordBuffer)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(posHandle)
            GLES20.glDisableVertexAttribArray(texHandle)

            EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, safePtsNs)
            EGL14.eglSwapBuffers(eglDisplay, eglSurface)
        }

        fun release() {
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                try {
                    if (eglContext != EGL14.EGL_NO_CONTEXT && eglSurface != EGL14.EGL_NO_SURFACE) {
                        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
                        if (textureId != 0) {
                            GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
                            textureId = 0
                        }
                        if (programId != 0) {
                            GLES20.glDeleteProgram(programId)
                            programId = 0
                        }
                    }
                } catch (_: Throwable) {}
                try {
                    EGL14.eglMakeCurrent(
                        eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT
                    )
                } catch (_: Throwable) {}
                if (eglSurface != EGL14.EGL_NO_SURFACE) {
                    try { EGL14.eglDestroySurface(eglDisplay, eglSurface) } catch (_: Throwable) {}
                    eglSurface = EGL14.EGL_NO_SURFACE
                }
                if (eglContext != EGL14.EGL_NO_CONTEXT) {
                    try { EGL14.eglDestroyContext(eglDisplay, eglContext) } catch (_: Throwable) {}
                    eglContext = EGL14.EGL_NO_CONTEXT
                }
                try { EGL14.eglReleaseThread() } catch (_: Throwable) {}
                try { EGL14.eglTerminate(eglDisplay) } catch (_: Throwable) {}
                eglDisplay = EGL14.EGL_NO_DISPLAY
            }
        }

        companion object {
            private const val EGL_RECORDABLE_ANDROID = 0x3142
            private val VERTEX_COORDS = floatArrayOf(
                -1f, -1f,
                 1f, -1f,
                -1f,  1f,
                 1f,  1f
            )
            private val TEX_COORDS = floatArrayOf(
                0f, 1f,
                1f, 1f,
                0f, 0f,
                1f, 0f
            )
            private const val VERTEX_SHADER =
                "attribute vec2 aPos;\n" +
                "attribute vec2 aTexCoord;\n" +
                "varying vec2 vTexCoord;\n" +
                "void main() {\n" +
                "    gl_Position = vec4(aPos, 0.0, 1.0);\n" +
                "    vTexCoord = aTexCoord;\n" +
                "}\n"
            private const val FRAGMENT_SHADER =
                "precision mediump float;\n" +
                "uniform sampler2D uTexture;\n" +
                "varying vec2 vTexCoord;\n" +
                "void main() {\n" +
                "    gl_FragColor = texture2D(uTexture, vTexCoord);\n" +
                "}\n"
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val controlExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "LibreRecorderCtrl").apply { isDaemon = true }
    }
    private val replaySaveExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "LibreReplayMuxer").apply { isDaemon = true }
    }

    private var lastStartId: Int = -1
    @Volatile
    private var isForeground: Boolean = false

    // Shared encoder + surface capture pipeline state (mutated on controlExecutor)
    private var pipelineRunning: Boolean = false
    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var eglInputSurface: EglInputSurface? = null
    private var useCanvasFallback: Boolean = false
    private var encWidth: Int = 0
    private var encHeight: Int = 0
    private var encFps: Int = VIDEO_FPS

    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null
    private var drainThread: Thread? = null

    private val captureActive = AtomicBoolean(false)
    private val draining = AtomicBoolean(false)
    private var allocatedBitmaps: List<Bitmap> = emptyList()
    private val freeBitmaps = ArrayBlockingQueue<Bitmap>(2)
    private var nextCaptureTickNs: Long = 0L

    // Direct clip recording state
    private val directLock = Any()
    private var directTarget: OutputTarget? = null
    private var directMuxerStarted: Boolean = false
    private var directTrackIndex: Int = -1
    private var directWaitingForKeyFrame: Boolean = true
    private var directBasePtsUs: Long = -1L
    private var directLastPtsUs: Long = -1L
    private var directWroteAnyFrame: Boolean = false

    // Rolling H.264 replay ring buffer state
    private val ringLock = Any()
    @Volatile
    private var encoderOutputFormat: MediaFormat? = null
    private val ringBuffer = ArrayDeque<EncodedPacket>()
    private var ringBufferBytes: Long = 0L

    override fun onCreate() {
        super.onCreate()
        sActiveService = WeakReference(this)
        Tools.buildNotificationChannel(applicationContext)
        loadSavedReplayDuration(applicationContext)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val action = intent?.action
        when (action) {
            ACTION_START_RECORDING -> {
                if (!enterForeground()) {
                    stopSelfResult(startId)
                    return START_NOT_STICKY
                }
                controlExecutor.execute { handleStartDirectRecording() }
            }
            ACTION_STOP_RECORDING -> {
                controlExecutor.execute { handleStopDirectRecording() }
            }
            ACTION_START_REPLAY -> {
                if (!enterForeground()) {
                    stopSelfResult(startId)
                    return START_NOT_STICKY
                }
                val duration = normalizeDuration(
                    intent.getIntExtra(EXTRA_REPLAY_DURATION_SEC, sReplayDurationSec.get())
                )
                sReplayDurationSec.set(duration)
                controlExecutor.execute { handleStartReplayBuffer() }
            }
            ACTION_STOP_REPLAY -> {
                controlExecutor.execute { handleStopReplayBuffer() }
            }
            ACTION_SAVE_REPLAY -> {
                handleSaveReplayClip()
            }
            ACTION_UPDATE_REPLAY_DURATION -> {
                val duration = normalizeDuration(
                    intent.getIntExtra(EXTRA_REPLAY_DURATION_SEC, sReplayDurationSec.get())
                )
                sReplayDurationSec.set(duration)
                trimRingBufferNow()
                updateNotificationIfForeground()
                notifyUiState()
            }
            ACTION_STOP_ALL -> {
                controlExecutor.execute { handleStopAll() }
            }
            else -> {
                if (!sRecording.get() && !sReplayActive.get()) {
                    stopSelfResult(startId)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun buildNotification(): Notification {
        val openGame = PendingIntent.getActivity(
            this,
            0,
            Intent(this, GameActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )

        val recording = sRecording.get()
        val replay = sReplayActive.get()
        val duration = sReplayDurationSec.get()

        val title = when {
            recording && replay -> getString(R.string.recorder_notif_title_both)
            replay -> getString(R.string.recorder_notif_title_replay, duration)
            else -> getString(R.string.recorder_notif_title)
        }
        val text = when {
            recording && replay -> getString(R.string.recorder_notif_text_both, duration)
            replay -> getString(R.string.recorder_notif_text_replay)
            else -> getString(R.string.recorder_notif_text)
        }

        val builder = NotificationCompat.Builder(this, getString(R.string.notif_channel_id))
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.notif_icon)
            .setContentIntent(openGame)
            .setOngoing(true)
            .setNotificationSilent()

        if (recording) {
            val stopIntent = Intent(this, ScreenRecorderService::class.java).setAction(ACTION_STOP_RECORDING)
            val stopPending = PendingIntent.getService(
                this,
                NotificationUtils.PENDINGINTENT_CODE_STOP_RECORDER,
                stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                android.R.drawable.ic_media_pause,
                getString(R.string.menu_stop_recording),
                stopPending
            )
        }
        if (replay) {
            val saveIntent = Intent(this, ScreenRecorderService::class.java).setAction(ACTION_SAVE_REPLAY)
            val savePending = PendingIntent.getService(
                this,
                NotificationUtils.PENDINGINTENT_CODE_SAVE_REPLAY,
                saveIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                android.R.drawable.ic_menu_save,
                getString(R.string.replay_save_clip),
                savePending
            )

            val stopReplayIntent = Intent(this, ScreenRecorderService::class.java).setAction(ACTION_STOP_REPLAY)
            val stopReplayPending = PendingIntent.getService(
                this,
                NotificationUtils.PENDINGINTENT_CODE_STOP_REPLAY,
                stopReplayIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.replay_stop_action),
                stopReplayPending
            )
        }
        return builder.build()
    }

    private fun enterForeground(): Boolean {
        return try {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NotificationUtils.NOTIFICATION_ID_SCREEN_RECORDER,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NotificationUtils.NOTIFICATION_ID_SCREEN_RECORDER,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MANIFEST
                )
            } else {
                startForeground(NotificationUtils.NOTIFICATION_ID_SCREEN_RECORDER, notification)
            }
            isForeground = true
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to enter screen recorder foreground service", t)
            showToast(getString(R.string.recorder_error_start))
            false
        }
    }

    private fun updateNotificationIfForeground() {
        if (!isForeground) return
        mainHandler.post {
            if (!isForeground) return@post
            try {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.notify(NotificationUtils.NOTIFICATION_ID_SCREEN_RECORDER, buildNotification())
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to update recorder notification", t)
            }
        }
    }

    private fun computeCaptureDimensions(): Pair<Int, Int> {
        val gameView = sGameViewRef?.get()
        var w = gameView?.width ?: 0
        var h = gameView?.height ?: 0
        if (w <= 0 || h <= 0) {
            w = GameView.getCurrentViewWidth()
            h = GameView.getCurrentViewHeight()
        }
        if (w <= 0 || h <= 0) {
            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            w = metrics.widthPixels
            h = metrics.heightPixels
        }
        w = w.coerceAtLeast(320)
        h = h.coerceAtLeast(240)

        // Cap max side to 1920 so hardware AVC encoders reliably accept 60 FPS / 8 Mbps
        // while preserving the stretched GameView aspect ratio.
        val maxSide = maxOf(w, h)
        if (maxSide > 1920) {
            val scale = 1920.0 / maxSide.toDouble()
            w = (w * scale).toInt()
            h = (h * scale).toInt()
        }
        // Align to 16px macroblock boundaries for broad Mali/Adreno MediaCodec compatibility
        w = ((w / 16) * 16).coerceAtLeast(320)
        h = ((h / 16) * 16).coerceAtLeast(240)
        return Pair(w, h)
    }

    private fun createConfiguredEncoder(baseW: Int, baseH: Int): EncoderConfig {
        val maxSide = maxOf(baseW, baseH)
        val hdScale = if (maxSide > 1280) 1280.0 / maxSide.toDouble() else 1.0
        val hdW = (((baseW * hdScale).toInt() / 16) * 16).coerceAtLeast(320)
        val hdH = (((baseH * hdScale).toInt() / 16) * 16).coerceAtLeast(240)

        val profiles = arrayOf(
            intArrayOf(baseW, baseH, VIDEO_FPS, VIDEO_BITRATE),
            intArrayOf(baseW, baseH, 30, 4_000_000),
            intArrayOf(hdW, hdH, 30, 3_000_000)
        )
        var lastError: Throwable? = null
        for (p in profiles) {
            val w = p[0]
            val h = p[1]
            val fps = p[2]
            val bitrate = p[3]
            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            try {
                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                }
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                return EncoderConfig(encoder, w, h, fps, bitrate)
            } catch (t: Throwable) {
                Log.w(TAG, "AVC encoder rejected ${w}x${h}@${fps}fps (${bitrate}bps), trying fallback", t)
                lastError = t
                try { encoder.release() } catch (_: Throwable) {}
            }
        }
        throw lastError ?: IllegalStateException("No supported AVC encoder configuration found")
    }

    private fun createOutputTarget(fileName: String): OutputTarget {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/LibreLauncher")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore insert returned null")
            val pfd = contentResolver.openFileDescriptor(uri, "rw")
                ?: run {
                    try { contentResolver.delete(uri, null, null) } catch (_: Throwable) {}
                    throw IllegalStateException("Failed to open MediaStore file descriptor")
                }
            val localMuxer = try {
                MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            } catch (t: Throwable) {
                try { pfd.close() } catch (_: Throwable) {}
                try { contentResolver.delete(uri, null, null) } catch (_: Throwable) {}
                throw t
            }
            return OutputTarget(fileName, localMuxer, pfd, uri, null)
        } else {
            @Suppress("DEPRECATION")
            val moviesDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                "LibreLauncher"
            )
            if (!moviesDir.exists()) moviesDir.mkdirs()
            val outFile = File(moviesDir, fileName)
            val localMuxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            return OutputTarget(fileName, localMuxer, null, null, outFile)
        }
    }

    private fun finalizeOutputTarget(target: OutputTarget, started: Boolean, discardFile: Boolean) {
        try {
            if (started) {
                target.muxer.stop()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "MediaMuxer stop failed for ${target.fileName}", t)
        }
        try {
            target.muxer.release()
        } catch (_: Throwable) {}

        try {
            target.pfd?.close()
        } catch (_: Throwable) {}

        if (target.uri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                if (discardFile) {
                    contentResolver.delete(target.uri, null, null)
                } else {
                    val done = ContentValues().apply {
                        put(MediaStore.Video.Media.IS_PENDING, 0)
                    }
                    contentResolver.update(target.uri, done, null, null)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to finalize MediaStore entry for ${target.fileName}", t)
            }
        }

        if (target.legacyFile != null) {
            if (discardFile) {
                target.legacyFile.delete()
            } else {
                MediaScannerConnection.scanFile(
                    applicationContext,
                    arrayOf(target.legacyFile.absolutePath),
                    arrayOf("video/mp4"),
                    null
                )
            }
        }
    }

    private fun ensurePipelineStarted(): Boolean {
        if (pipelineRunning) return true

        val targetView = sGameViewRef?.get()?.gameSurfaceView
        if (targetView == null) {
            Log.e(TAG, "Cannot start capture: game surface view is not attached")
            showToast(getString(R.string.recorder_error_start))
            return false
        }
        if (targetView is SurfaceView && Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            Log.e(TAG, "SurfaceView PixelCopy requires Android 7.0+")
            showToast(getString(R.string.recorder_error_start))
            return false
        }

        try {
            val (baseW, baseH) = computeCaptureDimensions()
            val cfg = createConfiguredEncoder(baseW, baseH)
            val surface = cfg.encoder.createInputSurface()
            cfg.encoder.start()

            codec = cfg.encoder
            inputSurface = surface
            encWidth = cfg.width
            encHeight = cfg.height
            encFps = cfg.fps
            encoderOutputFormat = null
            useCanvasFallback = false

            val localGlThread = HandlerThread("LibreRecorderGL").apply { start() }
            val localGlHandler = Handler(localGlThread.looper)
            glThread = localGlThread
            glHandler = localGlHandler

            val eglInitLatch = CountDownLatch(1)
            localGlHandler.post {
                try {
                    eglInputSurface = EglInputSurface(surface, cfg.width, cfg.height)
                } catch (t: Throwable) {
                    Log.w(TAG, "EGL InputSurface init failed, falling back to Surface Canvas", t)
                    eglInputSurface = null
                    useCanvasFallback = true
                } finally {
                    eglInitLatch.countDown()
                }
            }
            eglInitLatch.await(2000L, TimeUnit.MILLISECONDS)

            freeBitmaps.clear()
            val bmpA = Bitmap.createBitmap(cfg.width, cfg.height, Bitmap.Config.ARGB_8888)
            val bmpB = Bitmap.createBitmap(cfg.width, cfg.height, Bitmap.Config.ARGB_8888)
            allocatedBitmaps = listOf(bmpA, bmpB)
            freeBitmaps.offer(bmpA)
            freeBitmaps.offer(bmpB)

            draining.set(true)
            drainThread = Thread({ drainEncoderLoop(cfg.encoder) }, "LibreRecorderDrain").apply {
                start()
            }

            val localCaptureThread = HandlerThread("LibreRecorderCapture").apply { start() }
            val localCaptureHandler = Handler(localCaptureThread.looper)
            captureThread = localCaptureThread
            captureHandler = localCaptureHandler

            captureActive.set(true)
            nextCaptureTickNs = System.nanoTime()
            localCaptureHandler.post { captureNextFrame() }

            pipelineRunning = true
            return true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start game-surface capture pipeline", t)
            showToast(getString(R.string.recorder_error_start))
            stopPipelineInternal(signalEos = false)
            return false
        }
    }

    private fun stopPipelineInternal(signalEos: Boolean) {
        captureActive.set(false)

        val localCapHandler = captureHandler
        val localCapThread = captureThread
        captureHandler = null
        captureThread = null
        localCapHandler?.removeCallbacksAndMessages(null)
        if (localCapThread != null) {
            try { localCapThread.quitSafely() } catch (_: Throwable) {}
            try { localCapThread.join(1200L) } catch (_: InterruptedException) {}
        }

        val localGlHandler = glHandler
        val localGlThread = glThread
        glHandler = null
        glThread = null
        if (localGlHandler != null && localGlThread != null) {
            val releaseLatch = CountDownLatch(1)
            localGlHandler.removeCallbacksAndMessages(null)
            localGlHandler.post {
                try { eglInputSurface?.release() } catch (_: Throwable) {}
                eglInputSurface = null
                releaseLatch.countDown()
            }
            try { releaseLatch.await(1500L, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {}
            try { localGlThread.quitSafely() } catch (_: Throwable) {}
            try { localGlThread.join(1000L) } catch (_: InterruptedException) {}
        } else {
            try { eglInputSurface?.release() } catch (_: Throwable) {}
            eglInputSurface = null
        }

        val localCodec = codec
        if (signalEos && localCodec != null && draining.get()) {
            draining.set(false)
            try {
                localCodec.signalEndOfInputStream()
            } catch (t: Throwable) {
                Log.w(TAG, "signalEndOfInputStream failed", t)
            }
        } else {
            draining.set(false)
        }

        val localDrain = drainThread
        drainThread = null
        if (localDrain != null && localDrain !== Thread.currentThread()) {
            try { localDrain.join(2500L) } catch (_: InterruptedException) {}
        }

        try { localCodec?.stop() } catch (_: Throwable) {}
        try { localCodec?.release() } catch (_: Throwable) {}
        codec = null

        try { inputSurface?.release() } catch (_: Throwable) {}
        inputSurface = null

        freeBitmaps.clear()
        for (bmp in allocatedBitmaps) {
            try {
                if (!bmp.isRecycled) bmp.recycle()
            } catch (_: Throwable) {}
        }
        allocatedBitmaps = emptyList()

        synchronized(ringLock) {
            encoderOutputFormat = null
        }
        pipelineRunning = false
    }

    private fun scheduleNextCapture() {
        if (!captureActive.get()) return
        val handler = captureHandler ?: return
        val framePeriodNs = 1_000_000_000L / encFps.coerceAtLeast(1).toLong()
        val nowNs = System.nanoTime()
        if (nextCaptureTickNs <= nowNs - framePeriodNs * 2L) {
            nextCaptureTickNs = nowNs + framePeriodNs
        } else {
            nextCaptureTickNs += framePeriodNs
        }
        val delayMs = ((nextCaptureTickNs - nowNs) / 1_000_000L).coerceAtLeast(1L)
        handler.postDelayed({ captureNextFrame() }, delayMs)
    }

    private fun captureNextFrame() {
        if (!captureActive.get()) return
        val handler = captureHandler ?: return
        val bmp = freeBitmaps.poll()
        if (bmp == null) {
            handler.postDelayed({ captureNextFrame() }, 4L)
            return
        }

        val targetView = sGameViewRef?.get()?.gameSurfaceView
        if (targetView == null || !targetView.isAttachedToWindow || targetView.width <= 0 || targetView.height <= 0) {
            freeBitmaps.offer(bmp)
            scheduleNextCapture()
            return
        }

        if (targetView is SurfaceView) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                freeBitmaps.offer(bmp)
                return
            }
            val surface = targetView.holder?.surface
            if (surface == null || !surface.isValid) {
                freeBitmaps.offer(bmp)
                scheduleNextCapture()
                return
            }
            try {
                PixelCopy.request(targetView, bmp, { copyResult ->
                    if (copyResult == PixelCopy.SUCCESS && captureActive.get()) {
                        dispatchFrameToEncoder(bmp, System.nanoTime())
                    } else {
                        freeBitmaps.offer(bmp)
                    }
                    scheduleNextCapture()
                }, handler)
            } catch (t: Throwable) {
                freeBitmaps.offer(bmp)
                scheduleNextCapture()
            }
        } else if (targetView is TextureView) {
            mainHandler.post {
                if (!captureActive.get()) {
                    freeBitmaps.offer(bmp)
                    return@post
                }
                val ok = try {
                    if (targetView.isAvailable && targetView.isAttachedToWindow &&
                        targetView.width > 0 && targetView.height > 0
                    ) {
                        targetView.getBitmap(bmp)
                        true
                    } else {
                        false
                    }
                } catch (_: Throwable) {
                    false
                }
                if (ok && captureActive.get()) {
                    dispatchFrameToEncoder(bmp, System.nanoTime())
                } else {
                    freeBitmaps.offer(bmp)
                }
                scheduleNextCapture()
            }
        } else {
            freeBitmaps.offer(bmp)
            scheduleNextCapture()
        }
    }

    private fun dispatchFrameToEncoder(bmp: Bitmap, framePtsNs: Long) {
        val localGlHandler = glHandler
        if (localGlHandler == null || !captureActive.get()) {
            freeBitmaps.offer(bmp)
            return
        }
        val posted = localGlHandler.post {
            try {
                if (!captureActive.get() || bmp.isRecycled) return@post
                val egl = eglInputSurface
                if (egl != null) {
                    egl.drawBitmap(bmp, framePtsNs)
                } else if (useCanvasFallback) {
                    drawBitmapCanvasFallback(bmp)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Frame upload to encoder surface failed", t)
            } finally {
                freeBitmaps.offer(bmp)
            }
        }
        if (!posted) {
            freeBitmaps.offer(bmp)
        }
    }

    private fun drawBitmapCanvasFallback(bmp: Bitmap) {
        val surf = inputSurface ?: return
        if (!surf.isValid) return
        val canvas = try {
            surf.lockHardwareCanvas()
        } catch (_: Throwable) {
            try { surf.lockCanvas(null) } catch (_: Throwable) { null }
        } ?: return
        try {
            val dst = Rect(0, 0, canvas.width, canvas.height)
            canvas.drawBitmap(bmp, null, dst, null)
        } finally {
            try { surf.unlockCanvasAndPost(canvas) } catch (_: Throwable) {}
        }
    }

    private fun drainEncoderLoop(encoder: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        val directInfo = MediaCodec.BufferInfo()
        var eosDeadlineMs = 0L
        var sawFirstEncodedPacket = false
        try {
            while (true) {
                if (!draining.get() && eosDeadlineMs == 0L) {
                    eosDeadlineMs = SystemClock.elapsedRealtime() + 2000L
                }
                val index = encoder.dequeueOutputBuffer(info, 10_000L)
                when {
                    index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!draining.get() && eosDeadlineMs > 0L && SystemClock.elapsedRealtime() >= eosDeadlineMs) {
                            break
                        }
                    }
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val fmt = encoder.outputFormat
                        synchronized(ringLock) {
                            encoderOutputFormat = fmt
                        }
                        synchronized(directLock) {
                            val target = directTarget
                            if (sRecording.get() && target != null && !directMuxerStarted) {
                                directTrackIndex = target.muxer.addTrack(fmt)
                                target.muxer.start()
                                directMuxerStarted = true
                            }
                        }
                    }
                    index >= 0 -> {
                        val outBuf = encoder.getOutputBuffer(index)
                        val isCodecConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        val isEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        if (outBuf != null && !isCodecConfig && info.size > 0) {
                            var cleanFlags = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME
                            if (!sawFirstEncodedPacket) {
                                sawFirstEncodedPacket = true
                                cleanFlags = cleanFlags or MediaCodec.BUFFER_FLAG_KEY_FRAME
                            }
                            val ptsUs = info.presentationTimeUs
                            val needReplay = sReplayActive.get()

                            var copiedBytes: ByteArray? = null
                            if (needReplay) {
                                copiedBytes = ByteArray(info.size)
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                outBuf.get(copiedBytes)
                                appendToRingBuffer(EncodedPacket(copiedBytes, ptsUs, cleanFlags))
                            }

                            synchronized(directLock) {
                                val target = directTarget
                                if (sRecording.get() && target != null) {
                                    if (!directMuxerStarted) {
                                        val fmt = encoderOutputFormat
                                        if (fmt != null) {
                                            directTrackIndex = target.muxer.addTrack(fmt)
                                            target.muxer.start()
                                            directMuxerStarted = true
                                        }
                                    }
                                    if (directMuxerStarted && directTrackIndex >= 0) {
                                        val isKey = (cleanFlags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                                        if (directWaitingForKeyFrame) {
                                            if (isKey) {
                                                directWaitingForKeyFrame = false
                                                directBasePtsUs = ptsUs
                                                directLastPtsUs = -1L
                                            }
                                        }
                                        if (!directWaitingForKeyFrame) {
                                            var relPts = (ptsUs - directBasePtsUs).coerceAtLeast(0L)
                                            if (relPts <= directLastPtsUs) {
                                                relPts = directLastPtsUs + 1L
                                            }
                                            directLastPtsUs = relPts
                                            if (copiedBytes != null) {
                                                directInfo.set(0, copiedBytes.size, relPts, cleanFlags)
                                                target.muxer.writeSampleData(
                                                    directTrackIndex,
                                                    ByteBuffer.wrap(copiedBytes),
                                                    directInfo
                                                )
                                            } else {
                                                outBuf.position(info.offset)
                                                outBuf.limit(info.offset + info.size)
                                                directInfo.set(info.offset, info.size, relPts, cleanFlags)
                                                target.muxer.writeSampleData(
                                                    directTrackIndex,
                                                    outBuf,
                                                    directInfo
                                                )
                                            }
                                            directWroteAnyFrame = true
                                        }
                                    }
                                }
                            }
                        }
                        encoder.releaseOutputBuffer(index, false)
                        if (isEos) {
                            break
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Encoder drain error", t)
            if (draining.get()) {
                controlExecutor.execute { handleStopAll() }
            }
        }
    }

    private fun appendToRingBuffer(packet: EncodedPacket) {
        synchronized(ringLock) {
            if (!sReplayActive.get()) return
            ringBuffer.addLast(packet)
            ringBufferBytes += packet.data.size
            trimRingBufferLocked(packet.presentationTimeUs)
        }
    }

    private fun trimRingBufferNow() {
        synchronized(ringLock) {
            if (ringBuffer.isNotEmpty()) {
                trimRingBufferLocked(ringBuffer.last().presentationTimeUs)
            }
        }
    }

    private fun trimRingBufferLocked(latestPtsUs: Long) {
        val durationSec = sReplayDurationSec.get().toLong()
        val windowUs = durationSec * 1_000_000L
        val cutoffUs = latestPtsUs - windowUs

        // Keep the newest keyframe at or before cutoffUs so the entire selected window is decodable.
        var trimBeforeIndex = -1
        var idx = 0
        for (pkt in ringBuffer) {
            if (pkt.presentationTimeUs > cutoffUs) break
            if (pkt.isKeyFrame) {
                trimBeforeIndex = idx
            }
            idx++
        }
        if (trimBeforeIndex > 0) {
            repeat(trimBeforeIndex) {
                val removed = ringBuffer.removeFirst()
                ringBufferBytes -= removed.data.size
            }
        }

        // Safety RAM ceiling (~2 MB/s headroom above 8 Mbps = 1 MB/s) dropping whole GOPs cleanly.
        val maxBytes = (durationSec * 2_000_000L).coerceAtLeast(32_000_000L)
        while (ringBufferBytes > maxBytes && ringBuffer.size > 1) {
            val first = ringBuffer.removeFirst()
            ringBufferBytes -= first.data.size
            while (ringBuffer.isNotEmpty() && !ringBuffer.first().isKeyFrame) {
                val dropped = ringBuffer.removeFirst()
                ringBufferBytes -= dropped.data.size
            }
        }
    }

    private fun clearRingBuffer() {
        synchronized(ringLock) {
            ringBuffer.clear()
            ringBufferBytes = 0L
        }
    }

    private fun requestSyncFrame() {
        val localCodec = codec ?: return
        try {
            val params = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            }
            localCodec.setParameters(params)
        } catch (_: Throwable) {}
    }

    private fun handleStartDirectRecording() {
        if (sRecording.get()) {
            updateNotificationIfForeground()
            return
        }
        val wasPipelineRunning = pipelineRunning
        val target = try {
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            createOutputTarget("clip_${timestamp}.mp4")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to create clip output muxer", t)
            showToast(getString(R.string.recorder_error_start))
            shutdownServiceIfIdle()
            return
        }

        synchronized(directLock) {
            directTarget = target
            directMuxerStarted = false
            directTrackIndex = -1
            directWaitingForKeyFrame = true
            directBasePtsUs = -1L
            directLastPtsUs = -1L
            directWroteAnyFrame = false
        }
        sRecording.set(true)

        if (!ensurePipelineStarted()) {
            val failedTarget: OutputTarget?
            synchronized(directLock) {
                failedTarget = directTarget
                directTarget = null
            }
            sRecording.set(false)
            if (failedTarget != null) {
                finalizeOutputTarget(failedTarget, started = false, discardFile = true)
            }
            notifyUiState()
            shutdownServiceIfIdle()
            return
        }

        if (wasPipelineRunning) {
            requestSyncFrame()
        }
        updateNotificationIfForeground()
        notifyUiState()
    }

    private fun handleStopDirectRecording() {
        if (!sRecording.get()) {
            shutdownServiceIfIdle()
            return
        }
        val replayStaysActive = sReplayActive.get()

        if (!replayStaysActive) {
            // Flush EOS through the encoder before finalizing the direct clip muxer.
            stopPipelineInternal(signalEos = true)
        }

        val finishedTarget: OutputTarget?
        val savedOk: Boolean
        val started: Boolean
        synchronized(directLock) {
            sRecording.set(false)
            finishedTarget = directTarget
            directTarget = null
            started = directMuxerStarted
            savedOk = directWroteAnyFrame && directMuxerStarted
            directMuxerStarted = false
            directTrackIndex = -1
            directWroteAnyFrame = false
        }

        if (finishedTarget != null) {
            finalizeOutputTarget(finishedTarget, started = started, discardFile = !savedOk)
            if (savedOk) {
                showToast(getString(R.string.recorder_saved, finishedTarget.fileName))
            }
        }

        notifyUiState()
        if (replayStaysActive) {
            updateNotificationIfForeground()
        } else {
            shutdownServiceIfIdle()
        }
    }

    private fun handleStartReplayBuffer() {
        if (sReplayActive.get()) {
            trimRingBufferNow()
            updateNotificationIfForeground()
            notifyUiState()
            return
        }
        clearRingBuffer()
        sReplayActive.set(true)
        if (!ensurePipelineStarted()) {
            sReplayActive.set(false)
            clearRingBuffer()
            notifyUiState()
            shutdownServiceIfIdle()
            return
        }
        requestSyncFrame()
        updateNotificationIfForeground()
        notifyUiState()
    }

    private fun handleStopReplayBuffer() {
        if (!sReplayActive.get()) {
            shutdownServiceIfIdle()
            return
        }
        sReplayActive.set(false)
        clearRingBuffer()
        if (!sRecording.get()) {
            stopPipelineInternal(signalEos = false)
            notifyUiState()
            shutdownServiceIfIdle()
        } else {
            updateNotificationIfForeground()
            notifyUiState()
        }
    }

    private fun handleSaveReplayClip() {
        if (!sReplayActive.get()) {
            showToast(getString(R.string.replay_not_enabled))
            return
        }
        if (!sSavingReplay.compareAndSet(false, true)) {
            return
        }
        notifyUiState()

        val snapshot: List<EncodedPacket>
        val format: MediaFormat?
        synchronized(ringLock) {
            format = encoderOutputFormat
            if (ringBuffer.isEmpty() || format == null) {
                snapshot = emptyList()
            } else {
                val latestPtsUs = ringBuffer.last().presentationTimeUs
                val windowUs = sReplayDurationSec.get().toLong() * 1_000_000L
                val cutoffUs = latestPtsUs - windowUs

                var startIdx = -1
                var firstKeyIdx = -1
                var idx = 0
                for (pkt in ringBuffer) {
                    if (pkt.isKeyFrame) {
                        if (firstKeyIdx == -1) firstKeyIdx = idx
                        if (pkt.presentationTimeUs <= cutoffUs) {
                            startIdx = idx
                        }
                    }
                    idx++
                }
                val chosenIdx = if (startIdx >= 0) startIdx else firstKeyIdx
                snapshot = if (chosenIdx >= 0) {
                    val out = ArrayList<EncodedPacket>(ringBuffer.size - chosenIdx)
                    var cur = 0
                    for (pkt in ringBuffer) {
                        if (cur >= chosenIdx) out.add(pkt)
                        cur++
                    }
                    out
                } else {
                    emptyList()
                }
            }
        }

        if (format == null || snapshot.isEmpty()) {
            sSavingReplay.set(false)
            notifyUiState()
            showToast(getString(R.string.replay_warming_up))
            return
        }

        replaySaveExecutor.execute {
            var target: OutputTarget? = null
            var muxerStarted = false
            var wroteAny = false
            try {
                val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val fileName = "replay_${timestamp}.mp4"
                val localTarget = createOutputTarget(fileName)
                target = localTarget

                val trackIndex = localTarget.muxer.addTrack(format)
                localTarget.muxer.start()
                muxerStarted = true

                val basePtsUs = snapshot[0].presentationTimeUs
                var lastPtsUs = -1L
                val bufInfo = MediaCodec.BufferInfo()
                for (pkt in snapshot) {
                    var relPtsUs = (pkt.presentationTimeUs - basePtsUs).coerceAtLeast(0L)
                    if (relPtsUs <= lastPtsUs) {
                        relPtsUs = lastPtsUs + 1L
                    }
                    lastPtsUs = relPtsUs
                    bufInfo.set(0, pkt.data.size, relPtsUs, pkt.flags)
                    localTarget.muxer.writeSampleData(trackIndex, ByteBuffer.wrap(pkt.data), bufInfo)
                    wroteAny = true
                }

                finalizeOutputTarget(localTarget, started = true, discardFile = !wroteAny)
                target = null
                if (wroteAny) {
                    showToast(getString(R.string.recorder_saved, fileName))
                } else {
                    showToast(getString(R.string.replay_save_error))
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to save replay clip", t)
                if (target != null) {
                    finalizeOutputTarget(target, started = muxerStarted, discardFile = true)
                }
                showToast(getString(R.string.replay_save_error))
            } finally {
                sSavingReplay.set(false)
                notifyUiState()
            }
        }
    }

    private fun handleStopAll() {
        val hadDirect = sRecording.get()
        sReplayActive.set(false)
        clearRingBuffer()

        if (pipelineRunning) {
            stopPipelineInternal(signalEos = hadDirect)
        }

        val finishedTarget: OutputTarget?
        val savedOk: Boolean
        val started: Boolean
        synchronized(directLock) {
            sRecording.set(false)
            finishedTarget = directTarget
            directTarget = null
            started = directMuxerStarted
            savedOk = directWroteAnyFrame && directMuxerStarted
            directMuxerStarted = false
            directTrackIndex = -1
            directWroteAnyFrame = false
        }
        if (finishedTarget != null) {
            finalizeOutputTarget(finishedTarget, started = started, discardFile = !savedOk)
        }

        notifyUiState()
        shutdownServiceIfIdle()
    }

    private fun shutdownServiceIfIdle() {
        if (sRecording.get() || sReplayActive.get()) return
        val stopId = lastStartId
        mainHandler.post {
            if (sRecording.get() || sReplayActive.get()) return@post
            isForeground = false
            try {
                ServiceCompat.stopForeground(this@ScreenRecorderService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            } catch (_: Throwable) {}
            if (stopId >= 0) {
                stopSelfResult(stopId)
            } else {
                stopSelf()
            }
        }
    }

    override fun onDestroy() {
        if (sActiveService?.get() === this) {
            sActiveService = null
        }
        if (sRecording.get() || sReplayActive.get() || pipelineRunning) {
            controlExecutor.execute { handleStopAll() }
        }
        controlExecutor.shutdown()
        replaySaveExecutor.shutdown()
        super.onDestroy()
    }

    private fun showToast(message: String) {
        mainHandler.post {
            Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        private const val TAG = "ScreenRecorderService"
        private const val VIDEO_FPS = 60
        private const val VIDEO_BITRATE = 8_000_000

        private const val PREF_REPLAY_DURATION_SEC = "replay_buffer_duration_sec"
        const val DEFAULT_REPLAY_DURATION_SEC = 30

        const val ACTION_START_RECORDING = "org.libre.launcher.action.START_RECORDING"
        const val ACTION_STOP_RECORDING = "org.libre.launcher.action.STOP_RECORDING"
        const val ACTION_START_REPLAY = "org.libre.launcher.action.START_REPLAY_BUFFER"
        const val ACTION_STOP_REPLAY = "org.libre.launcher.action.STOP_REPLAY_BUFFER"
        const val ACTION_SAVE_REPLAY = "org.libre.launcher.action.SAVE_REPLAY_CLIP"
        const val ACTION_UPDATE_REPLAY_DURATION = "org.libre.launcher.action.UPDATE_REPLAY_DURATION"
        const val ACTION_STOP_ALL = "org.libre.launcher.action.STOP_ALL_CAPTURE"

        const val EXTRA_REPLAY_DURATION_SEC = "replay_duration_sec"

        private val sRecording = AtomicBoolean(false)
        private val sReplayActive = AtomicBoolean(false)
        private val sSavingReplay = AtomicBoolean(false)
        private val sReplayDurationSec = AtomicInteger(DEFAULT_REPLAY_DURATION_SEC)

        @Volatile
        private var sActiveService: WeakReference<ScreenRecorderService>? = null
        @Volatile
        private var sGameViewRef: WeakReference<GameView>? = null
        @Volatile
        private var sStateListener: Runnable? = null

        @JvmStatic
        fun isRecording(): Boolean = sRecording.get()

        @JvmStatic
        fun isReplayBufferActive(): Boolean = sReplayActive.get()

        @JvmStatic
        fun isSavingReplay(): Boolean = sSavingReplay.get()

        @JvmStatic
        fun getReplayDurationSeconds(): Int = sReplayDurationSec.get()

        @JvmStatic
        fun loadSavedReplayDuration(context: Context): Int {
            val saved = try {
                PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
                    .getInt(PREF_REPLAY_DURATION_SEC, DEFAULT_REPLAY_DURATION_SEC)
            } catch (_: Throwable) {
                DEFAULT_REPLAY_DURATION_SEC
            }
            val normalized = normalizeDuration(saved)
            sReplayDurationSec.set(normalized)
            return normalized
        }

        @JvmStatic
        fun attachGameView(gameView: GameView?) {
            sGameViewRef = if (gameView != null) WeakReference(gameView) else null
        }

        @JvmStatic
        fun setStateListener(listener: Runnable?) {
            sStateListener = listener
        }

        private fun notifyUiState() {
            val listener = sStateListener ?: return
            Handler(Looper.getMainLooper()).post(listener)
        }

        private fun normalizeDuration(seconds: Int): Int {
            return when (seconds) {
                15, 30, 60 -> seconds
                else -> DEFAULT_REPLAY_DURATION_SEC
            }
        }

        @JvmStatic
        fun startRecording(context: Context) {
            if (sRecording.get()) return
            val intent = Intent(context, ScreenRecorderService::class.java)
                .setAction(ACTION_START_RECORDING)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to start recording service", t)
                Toast.makeText(context.applicationContext, R.string.recorder_error_start, Toast.LENGTH_SHORT).show()
            }
        }

        @JvmStatic
        fun stopRecording(context: Context) {
            if (!sRecording.get()) return
            val active = sActiveService?.get()
            if (active != null) {
                active.controlExecutor.execute { active.handleStopDirectRecording() }
                return
            }
            try {
                context.startService(
                    Intent(context, ScreenRecorderService::class.java).setAction(ACTION_STOP_RECORDING)
                )
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to send stopRecording intent", t)
            }
        }

        @JvmStatic
        fun setReplayBufferEnabled(context: Context, enabled: Boolean) {
            if (enabled) {
                if (sReplayActive.get()) return
                val intent = Intent(context, ScreenRecorderService::class.java)
                    .setAction(ACTION_START_REPLAY)
                    .putExtra(EXTRA_REPLAY_DURATION_SEC, sReplayDurationSec.get())
                try {
                    ContextCompat.startForegroundService(context, intent)
                } catch (t: Throwable) {
                    Log.e(TAG, "Failed to start replay buffer service", t)
                    Toast.makeText(context.applicationContext, R.string.recorder_error_start, Toast.LENGTH_SHORT).show()
                }
            } else {
                if (!sReplayActive.get()) return
                val active = sActiveService?.get()
                if (active != null) {
                    active.controlExecutor.execute { active.handleStopReplayBuffer() }
                    return
                }
                try {
                    context.startService(
                        Intent(context, ScreenRecorderService::class.java).setAction(ACTION_STOP_REPLAY)
                    )
                } catch (t: Throwable) {
                    Log.w(TAG, "Unable to send stopReplayBuffer intent", t)
                }
            }
        }

        @JvmStatic
        fun setReplayDurationSeconds(context: Context, seconds: Int) {
            val normalized = normalizeDuration(seconds)
            sReplayDurationSec.set(normalized)
            try {
                PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
                    .edit()
                    .putInt(PREF_REPLAY_DURATION_SEC, normalized)
                    .apply()
            } catch (_: Throwable) {}

            val active = sActiveService?.get()
            if (active != null) {
                active.trimRingBufferNow()
                active.updateNotificationIfForeground()
            }
            notifyUiState()
        }

        @JvmStatic
        fun saveReplayClip(context: Context) {
            val active = sActiveService?.get()
            if (active != null) {
                active.handleSaveReplayClip()
                return
            }
            if (!sReplayActive.get()) {
                Toast.makeText(context.applicationContext, R.string.replay_not_enabled, Toast.LENGTH_SHORT).show()
                return
            }
            try {
                context.startService(
                    Intent(context, ScreenRecorderService::class.java).setAction(ACTION_SAVE_REPLAY)
                )
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to send saveReplayClip intent", t)
            }
        }

        @JvmStatic
        fun stopAll(context: Context) {
            if (!sRecording.get() && !sReplayActive.get()) return
            val active = sActiveService?.get()
            if (active != null) {
                active.controlExecutor.execute { active.handleStopAll() }
                return
            }
            try {
                context.startService(
                    Intent(context, ScreenRecorderService::class.java).setAction(ACTION_STOP_ALL)
                )
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to send stopAll intent", t)
            }
        }
    }
}
