package org.libre.launcher.services

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Rect
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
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
import android.os.Process
import android.os.StatFs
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
import org.libre.launcher.R
import org.libre.launcher.Tools
import org.libre.launcher.game.GameActivity
import org.libre.launcher.game.GameView
import org.libre.launcher.utils.NotificationUtils
import org.libre.launcher.NativeAudioTee
import org.libre.launcher.RustReplayBuffer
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
 * Pure game-surface hardware video recorder with in-process OpenSL ES / AAudio internal game
 * audio tee (ZERO screenshare/MediaProjection prompt, ZERO microphone), configurable resolution,
 * FPS, and bitrate, auto-stop on low storage, and an off-heap Rust Replay Buffer ring buffer
 * (with JVM fallback for builds without liblibre_replay.so).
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

    private class CaptureBitmap(val bitmap: Bitmap, val epoch: Int)

    private class EncodedPacket(
        val trackType: Int,
        val data: ByteArray,
        val presentationTimeUs: Long,
        val flags: Int
    ) {
        val isKeyFrame: Boolean
            get() = trackType == RustReplayBuffer.TRACK_VIDEO &&
                (flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
    }

    /**
     * Dedicated EGL14 + GLES20 renderer bound to MediaCodec's InputSurface.
     * Always fills the full encoder viewport (0, 0, width, height) with full-screen UVs so live
     * Stretch Resolution changes bake cleanly into the MP4 without restarting MediaCodec/MediaMuxer.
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
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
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
    private var foregroundIncludesProjection: Boolean = false

    // Shared video + internal audio capture pipeline state (mutated on controlExecutor)
    private var pipelineRunning: Boolean = false
    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var eglInputSurface: EglInputSurface? = null
    private var useCanvasFallback: Boolean = false
    private var encWidth: Int = 0
    private var encHeight: Int = 0
    private var encFps: Int = DEFAULT_VIDEO_FPS
    private var encBitrateBps: Int = DEFAULT_VIDEO_BITRATE_MBPS * 1_000_000

    // Internal audio capture state: OpenSL ES / AAudio tee (default) or Android AudioPlaybackCapture (opt-in)
    private var mediaProjection: MediaProjection? = null
    private var mediaProjectionCallback: MediaProjection.Callback? = null
    private var audioRecord: AudioRecord? = null
    private var audioCodec: MediaCodec? = null
    private var audioInThread: Thread? = null
    private var audioOutThread: Thread? = null
    private val audioRunning = AtomicBoolean(false)
    @Volatile
    private var audioPipelineActive: Boolean = false
    private var audioSampleRate: Int = AUDIO_DEFAULT_SAMPLE_RATE
    private var audioChannels: Int = AUDIO_DEFAULT_CHANNELS

    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null
    private var drainThread: Thread? = null

    private val captureActive = AtomicBoolean(false)
    private val draining = AtomicBoolean(false)
    private val lowStorageTriggered = AtomicBoolean(false)
    private val bitmapEpoch = AtomicInteger(0)
    private var currentCapWidth: Int = 0
    private var currentCapHeight: Int = 0
    private val freeBitmaps = ArrayBlockingQueue<CaptureBitmap>(2)
    private var nextCaptureTickNs: Long = 0L

    // Direct clip recording state (guarded by directLock)
    private val directLock = Any()
    private var directTarget: OutputTarget? = null
    private var directMuxerStarted: Boolean = false
    private var directAudioExpected: Boolean = false
    private var directStartWaitMs: Long = 0L
    private var directVideoTrackIndex: Int = -1
    private var directAudioTrackIndex: Int = -1
    private var directWaitingForKeyFrame: Boolean = true
    private var directBasePtsUs: Long = -1L
    private var directLastVideoPtsUs: Long = -1L
    private var directLastAudioPtsUs: Long = -1L
    private var directWroteAnyFrame: Boolean = false

    // Replay ring buffer state (Rust off-heap ring primary, JVM fallback if .so absent)
    private val ringLock = Any()
    @Volatile
    private var encoderOutputFormat: MediaFormat? = null
    @Volatile
    private var audioOutputFormat: MediaFormat? = null
    private var usingRustRing: Boolean = false
    private val fallbackVideoRing = ArrayDeque<EncodedPacket>()
    private val fallbackAudioRing = ArrayDeque<EncodedPacket>()
    private var fallbackVideoBytes: Long = 0L
    private var fallbackAudioBytes: Long = 0L

    override fun onCreate() {
        super.onCreate()
        sActiveService = WeakReference(this)
        Tools.buildNotificationChannel(applicationContext)
        loadSettings(applicationContext)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        loadSettings(applicationContext)
        val projResultCode = intent?.getIntExtra(EXTRA_PROJECTION_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val projData: Intent? = if (intent != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_PROJECTION_DATA)
        }
        val hasProjectionToken = (sAudioSource == AUDIO_SOURCE_ANDROID) &&
            projResultCode == Activity.RESULT_OK && projData != null

        when (intent?.action) {
            ACTION_START_RECORDING -> {
                if (!enterForeground(withProjection = hasProjectionToken)) {
                    stopSelfResult(startId)
                    return START_NOT_STICKY
                }
                controlExecutor.execute { handleStartDirectRecording(projResultCode, projData) }
            }
            ACTION_STOP_RECORDING -> {
                controlExecutor.execute { handleStopDirectRecording(lowStorageReason = false) }
            }
            ACTION_START_REPLAY -> {
                if (!enterForeground(withProjection = hasProjectionToken)) {
                    stopSelfResult(startId)
                    return START_NOT_STICKY
                }
                val duration = normalizeDuration(
                    intent.getIntExtra(EXTRA_REPLAY_DURATION_SEC, sReplayDurationSec.get())
                )
                sReplayDurationSec.set(duration)
                controlExecutor.execute { handleStartReplayBuffer(projResultCode, projData) }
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
                shutdownServiceIfIdle()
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

    private fun enterForeground(withProjection: Boolean): Boolean {
        val wantProjection = withProjection && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        if (isForeground && (foregroundIncludesProjection || !wantProjection)) {
            return true
        }
        return try {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val fgsType = if (wantProjection) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                }
                startForeground(
                    NotificationUtils.NOTIFICATION_ID_SCREEN_RECORDER,
                    notification,
                    fgsType
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val fgsType = if (wantProjection) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                } else {
                    0
                }
                startForeground(
                    NotificationUtils.NOTIFICATION_ID_SCREEN_RECORDER,
                    notification,
                    fgsType
                )
            } else {
                startForeground(NotificationUtils.NOTIFICATION_ID_SCREEN_RECORDER, notification)
            }
            isForeground = true
            foregroundIncludesProjection = wantProjection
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

    private fun getAvailableStorageBytes(): Long {
        return try {
            val dir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Environment.getExternalStorageDirectory()
            } else {
                @Suppress("DEPRECATION")
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
            }
            if (dir != null && dir.exists()) {
                StatFs(dir.absolutePath).availableBytes
            } else {
                filesDir.usableSpace
            }
        } catch (_: Throwable) {
            try { filesDir.usableSpace } catch (_: Throwable) { Long.MAX_VALUE }
        }
    }

    private fun computeCaptureDimensions(): Pair<Int, Int> {
        val preset = sResPreset
        if (preset == RES_PRESET_CUSTOM) {
            val cw = ((sCustomWidth.get().coerceIn(320, 2560) / 16) * 16).coerceAtLeast(320)
            val ch = ((sCustomHeight.get().coerceIn(240, 1440) / 16) * 16).coerceAtLeast(240)
            return Pair(cw, ch)
        }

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

        val maxDim = when (preset) {
            RES_PRESET_480P -> 854
            RES_PRESET_720P -> 1280
            RES_PRESET_1080P -> 1920
            else -> 1920
        }
        val maxSide = maxOf(w, h)
        if (maxSide > maxDim) {
            val scale = maxDim.toDouble() / maxSide.toDouble()
            w = (w * scale).toInt()
            h = (h * scale).toInt()
        }
        w = ((w / 16) * 16).coerceAtLeast(320)
        h = ((h / 16) * 16).coerceAtLeast(240)
        return Pair(w, h)
    }

    private fun reallocateCaptureBitmapsLocked(capW: Int, capH: Int) {
        val newEpoch = bitmapEpoch.incrementAndGet()
        while (true) {
            val old = freeBitmaps.poll() ?: break
            try {
                if (!old.bitmap.isRecycled) old.bitmap.recycle()
            } catch (_: Throwable) {}
        }
        val bmpA = Bitmap.createBitmap(capW, capH, Bitmap.Config.ARGB_8888)
        val bmpB = Bitmap.createBitmap(capW, capH, Bitmap.Config.ARGB_8888)
        freeBitmaps.offer(CaptureBitmap(bmpA, newEpoch))
        freeBitmaps.offer(CaptureBitmap(bmpB, newEpoch))
        currentCapWidth = capW
        currentCapHeight = capH
    }

    private fun returnOrRecycleBitmap(slot: CaptureBitmap) {
        if (slot.epoch == bitmapEpoch.get() && captureActive.get() && !slot.bitmap.isRecycled) {
            if (!freeBitmaps.offer(slot)) {
                try { slot.bitmap.recycle() } catch (_: Throwable) {}
            }
        } else {
            try {
                if (!slot.bitmap.isRecycled) slot.bitmap.recycle()
            } catch (_: Throwable) {}
        }
    }

    private fun createConfiguredEncoder(baseW: Int, baseH: Int): EncoderConfig {
        val targetFps = sFps.get().coerceIn(15, 120)
        val targetBitrate = sBitrateMbps.get().coerceIn(1, 50) * 1_000_000

        val maxSide = maxOf(baseW, baseH)
        val hdScale = if (maxSide > 1280) 1280.0 / maxSide.toDouble() else 1.0
        val hdW = (((baseW * hdScale).toInt() / 16) * 16).coerceAtLeast(320)
        val hdH = (((baseH * hdScale).toInt() / 16) * 16).coerceAtLeast(240)

        val candidates = ArrayList<IntArray>(4)
        candidates.add(intArrayOf(baseW, baseH, targetFps, targetBitrate))
        if (targetFps > 60) {
            candidates.add(intArrayOf(baseW, baseH, 60, targetBitrate))
        }
        candidates.add(intArrayOf(baseW, baseH, 30, targetBitrate))
        candidates.add(intArrayOf(hdW, hdH, 30, targetBitrate.coerceAtMost(8_000_000)))

        var lastError: Throwable? = null
        for (p in candidates) {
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
            if (started) target.muxer.stop()
        } catch (t: Throwable) {
            Log.w(TAG, "MediaMuxer stop failed for ${target.fileName}", t)
        }
        try { target.muxer.release() } catch (_: Throwable) {}
        try { target.pfd?.close() } catch (_: Throwable) {}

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

    private fun startInternalAudioPipeline(projResultCode: Int, projData: Intent?): Boolean {
        return if (sAudioSource == AUDIO_SOURCE_ANDROID) {
            startAndroidPlaybackCaptureAudio(projResultCode, projData)
        } else {
            startOpenSlAudioTee()
        }
    }

    private fun startAndroidPlaybackCaptureAudio(projResultCode: Int, projData: Intent?): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        if (projResultCode != Activity.RESULT_OK || projData == null) return false
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }

        var localProjection: MediaProjection? = null
        var localRecord: AudioRecord? = null
        var localAudioCodec: MediaCodec? = null
        return try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            localProjection = mpm.getMediaProjection(projResultCode, projData)
                ?: return false
            val projectionCallback = object : MediaProjection.Callback() {
                override fun onStop() {
                    if (audioRunning.get() || audioPipelineActive) {
                        Log.w(TAG, "MediaProjection stopped by system, tearing down audio capture")
                        controlExecutor.execute { stopInternalAudioPipeline() }
                    }
                }
            }
            localProjection.registerCallback(projectionCallback, mainHandler)

            val captureConfig = AudioPlaybackCaptureConfiguration.Builder(localProjection)
                .addMatchingUid(Process.myUid())
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()

            val audioFormat = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(AUDIO_DEFAULT_SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()

            val minBuf = AudioRecord.getMinBufferSize(
                AUDIO_DEFAULT_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(AUDIO_CHUNK_BYTES * 2)

            localRecord = AudioRecord.Builder()
                .setAudioFormat(audioFormat)
                .setBufferSizeInBytes(minBuf * 2)
                .setAudioPlaybackCaptureConfig(captureConfig)
                .build()

            if (localRecord.state != AudioRecord.STATE_INITIALIZED) {
                throw IllegalStateException("AudioRecord playback capture failed to initialize")
            }

            audioSampleRate = AUDIO_DEFAULT_SAMPLE_RATE
            audioChannels = AUDIO_DEFAULT_CHANNELS

            val aacFormat = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                AUDIO_DEFAULT_SAMPLE_RATE,
                AUDIO_DEFAULT_CHANNELS
            ).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, AUDIO_CHUNK_BYTES * 2)
            }
            localAudioCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            localAudioCodec.configure(aacFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            localAudioCodec.start()
            localRecord.startRecording()

            mediaProjection = localProjection
            mediaProjectionCallback = projectionCallback
            audioRecord = localRecord
            audioCodec = localAudioCodec
            audioOutputFormat = null
            audioPipelineActive = true
            audioRunning.set(true)

            audioOutThread = Thread({ drainAudioEncoderLoop(localAudioCodec) }, "LibreRecorderAudioOut").apply {
                start()
            }
            audioInThread = Thread({ feedAndroidAudioEncoderLoop(localRecord, localAudioCodec) }, "LibreRecorderAudioIn").apply {
                start()
            }
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Android built-in audio capture unavailable, continuing video-only", t)
            audioRunning.set(false)
            audioPipelineActive = false
            try { localRecord?.stop() } catch (_: Throwable) {}
            try { localRecord?.release() } catch (_: Throwable) {}
            try { localAudioCodec?.stop() } catch (_: Throwable) {}
            try { localAudioCodec?.release() } catch (_: Throwable) {}
            try { localProjection?.stop() } catch (_: Throwable) {}
            audioRecord = null
            audioCodec = null
            mediaProjection = null
            audioOutputFormat = null
            false
        }
    }

    private fun startOpenSlAudioTee(): Boolean {
        if (!NativeAudioTee.isAvailable()) {
            Log.w(TAG, "NativeAudioTee unavailable, recording video-only")
            return false
        }
        var localAudioCodec: MediaCodec? = null
        return try {
            NativeAudioTee.nativeInstallHook()
            NativeAudioTee.nativeSetCaptureEnabled(true)

            val rate = NativeAudioTee.nativeGetSampleRate().takeIf { it in 8000..96000 }
                ?: AUDIO_DEFAULT_SAMPLE_RATE
            val ch = NativeAudioTee.nativeGetChannelCount().takeIf { it in 1..2 }
                ?: AUDIO_DEFAULT_CHANNELS
            audioSampleRate = rate
            audioChannels = ch

            val aacFormat = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                rate,
                ch
            ).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, AUDIO_CHUNK_BYTES * 2)
            }
            localAudioCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            localAudioCodec.configure(aacFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            localAudioCodec.start()

            audioCodec = localAudioCodec
            audioOutputFormat = null
            audioPipelineActive = true
            audioRunning.set(true)

            audioOutThread = Thread({ drainAudioEncoderLoop(localAudioCodec) }, "LibreRecorderAudioOut").apply {
                start()
            }
            audioInThread = Thread({ feedOpenSlAudioEncoderLoop(localAudioCodec, rate, ch) }, "LibreRecorderAudioIn").apply {
                start()
            }
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Native OpenSL/AAudio tee unavailable, continuing video-only", t)
            audioRunning.set(false)
            audioPipelineActive = false
            try { NativeAudioTee.nativeSetCaptureEnabled(false) } catch (_: Throwable) {}
            try { localAudioCodec?.stop() } catch (_: Throwable) {}
            try { localAudioCodec?.release() } catch (_: Throwable) {}
            audioCodec = null
            audioOutputFormat = null
            false
        }
    }

    private fun stopInternalAudioPipeline() {
        audioRunning.set(false)
        audioPipelineActive = false
        try {
            if (NativeAudioTee.isAvailable()) {
                NativeAudioTee.nativeSetCaptureEnabled(false)
            }
        } catch (_: Throwable) {}
        try { audioRecord?.stop() } catch (_: Throwable) {}

        val inThread = audioInThread
        audioInThread = null
        if (inThread != null && inThread !== Thread.currentThread()) {
            try { inThread.join(1200L) } catch (_: InterruptedException) {}
        }

        val outThread = audioOutThread
        audioOutThread = null
        if (outThread != null && outThread !== Thread.currentThread()) {
            try { outThread.join(1500L) } catch (_: InterruptedException) {}
        }

        try { audioRecord?.release() } catch (_: Throwable) {}
        audioRecord = null

        try { audioCodec?.stop() } catch (_: Throwable) {}
        try { audioCodec?.release() } catch (_: Throwable) {}
        audioCodec = null

        val oldCallback = mediaProjectionCallback
        mediaProjectionCallback = null
        val oldProj = mediaProjection
        mediaProjection = null
        if (oldProj != null) {
            if (oldCallback != null) {
                try { oldProj.unregisterCallback(oldCallback) } catch (_: Throwable) {}
            }
            try { oldProj.stop() } catch (_: Throwable) {}
        }

        synchronized(ringLock) {
            audioOutputFormat = null
        }
    }

    private fun feedAndroidAudioEncoderLoop(record: AudioRecord, encoder: MediaCodec) {
        val pcmBuf = ByteArray(AUDIO_CHUNK_BYTES)
        var nextPtsUs = System.nanoTime() / 1000L
        val bytesPerFrame = AUDIO_DEFAULT_CHANNELS * 2
        try {
            while (audioRunning.get()) {
                val read = record.read(pcmBuf, 0, pcmBuf.size)
                if (read <= 0) {
                    if (read < 0) Thread.sleep(5)
                    continue
                }
                val nowUs = System.nanoTime() / 1000L
                if (kotlin.math.abs(nowUs - nextPtsUs) > 100_000L) {
                    nextPtsUs = nowUs
                }
                val inIdx = encoder.dequeueInputBuffer(10_000L)
                if (inIdx >= 0) {
                    val inBuf = encoder.getInputBuffer(inIdx)
                    if (inBuf != null) {
                        inBuf.clear()
                        val toCopy = (read.coerceAtMost(inBuf.remaining()) / bytesPerFrame) * bytesPerFrame
                        if (toCopy > 0) {
                            inBuf.put(pcmBuf, 0, toCopy)
                            encoder.queueInputBuffer(inIdx, 0, toCopy, nextPtsUs, 0)
                            val frames = toCopy / bytesPerFrame
                            nextPtsUs += (frames * 1_000_000L) / AUDIO_DEFAULT_SAMPLE_RATE
                        } else {
                            encoder.queueInputBuffer(inIdx, 0, 0, nextPtsUs, 0)
                        }
                    } else {
                        encoder.queueInputBuffer(inIdx, 0, 0, nextPtsUs, 0)
                    }
                }
            }
            val eosDeadlineMs = SystemClock.elapsedRealtime() + 100L
            while (SystemClock.elapsedRealtime() < eosDeadlineMs) {
                val eosIdx = encoder.dequeueInputBuffer(10_000L)
                if (eosIdx >= 0) {
                    encoder.queueInputBuffer(
                        eosIdx,
                        0,
                        0,
                        nextPtsUs,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM
                    )
                    break
                }
            }
        } catch (t: Throwable) {
            if (audioRunning.get()) {
                Log.w(TAG, "Android audio capture loop terminated", t)
            }
        }
    }

    private fun feedOpenSlAudioEncoderLoop(encoder: MediaCodec, sampleRate: Int, channels: Int) {
        val pcmBuf = ByteArray(AUDIO_CHUNK_BYTES)
        val bytesPerFrame = channels * 2 // PCM-16
        val silenceChunkBytes = ((sampleRate * bytesPerFrame) / 50).coerceIn(bytesPerFrame, pcmBuf.size)
        val alignedSilence = (silenceChunkBytes / bytesPerFrame) * bytesPerFrame
        var nextPtsUs = System.nanoTime() / 1000L

        try {
            while (audioRunning.get()) {
                var read = NativeAudioTee.nativeReadPcm(pcmBuf, pcmBuf.size, 20)
                if (read <= 0) {
                    if (!audioRunning.get()) break
                    // Feed silence when OpenAL hasn't pushed audio yet so A/V PTS stays continuous.
                    java.util.Arrays.fill(pcmBuf, 0, alignedSilence, 0.toByte())
                    read = alignedSilence
                } else {
                    read = (read / bytesPerFrame) * bytesPerFrame
                    if (read <= 0) continue
                }

                val nowUs = System.nanoTime() / 1000L
                if (kotlin.math.abs(nowUs - nextPtsUs) > 100_000L) {
                    nextPtsUs = nowUs
                }
                val inIdx = encoder.dequeueInputBuffer(10_000L)
                if (inIdx >= 0) {
                    val inBuf = encoder.getInputBuffer(inIdx)
                    if (inBuf != null) {
                        inBuf.clear()
                        val toCopy = (read.coerceAtMost(inBuf.remaining()) / bytesPerFrame) * bytesPerFrame
                        if (toCopy > 0) {
                            inBuf.put(pcmBuf, 0, toCopy)
                            encoder.queueInputBuffer(inIdx, 0, toCopy, nextPtsUs, 0)
                            val frames = toCopy / bytesPerFrame
                            nextPtsUs += (frames * 1_000_000L) / sampleRate
                        } else {
                            encoder.queueInputBuffer(inIdx, 0, 0, nextPtsUs, 0)
                        }
                    } else {
                        encoder.queueInputBuffer(inIdx, 0, 0, nextPtsUs, 0)
                    }
                }
            }

            val eosDeadlineMs = SystemClock.elapsedRealtime() + 100L
            while (SystemClock.elapsedRealtime() < eosDeadlineMs) {
                val eosIdx = encoder.dequeueInputBuffer(10_000L)
                if (eosIdx >= 0) {
                    encoder.queueInputBuffer(
                        eosIdx,
                        0,
                        0,
                        nextPtsUs,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM
                    )
                    break
                }
            }
        } catch (t: Throwable) {
            if (audioRunning.get()) {
                Log.w(TAG, "Audio capture loop terminated", t)
            }
        }
    }

    private fun drainAudioEncoderLoop(encoder: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        val directInfo = MediaCodec.BufferInfo()
        var eosDeadlineMs = 0L
        try {
            while (true) {
                if (!audioRunning.get() && eosDeadlineMs == 0L) {
                    eosDeadlineMs = SystemClock.elapsedRealtime() + 1000L
                }
                val index = encoder.dequeueOutputBuffer(info, 10_000L)
                when {
                    index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!audioRunning.get() && eosDeadlineMs > 0L && SystemClock.elapsedRealtime() >= eosDeadlineMs) {
                            break
                        }
                    }
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val fmt = encoder.outputFormat
                        synchronized(ringLock) {
                            audioOutputFormat = fmt
                        }
                        synchronized(directLock) {
                            tryStartDirectMuxerLocked()
                        }
                    }
                    index >= 0 -> {
                        val outBuf = encoder.getOutputBuffer(index)
                        val isCodecConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        val isEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        if (outBuf != null && !isCodecConfig && info.size > 0) {
                            val ptsUs = info.presentationTimeUs
                            if (sReplayActive.get()) {
                                pushPacketToRing(
                                    RustReplayBuffer.TRACK_AUDIO,
                                    outBuf,
                                    info.offset,
                                    info.size,
                                    ptsUs,
                                    0
                                )
                            }
                            synchronized(directLock) {
                                val target = directTarget
                                if (sRecording.get() && target != null) {
                                    tryStartDirectMuxerLocked()
                                    if (directMuxerStarted && directAudioTrackIndex >= 0 && !directWaitingForKeyFrame) {
                                        if (ptsUs >= directBasePtsUs) {
                                            var relPts = ptsUs - directBasePtsUs
                                            if (relPts <= directLastAudioPtsUs) {
                                                relPts = directLastAudioPtsUs + 1L
                                            }
                                            directLastAudioPtsUs = relPts
                                            outBuf.position(info.offset)
                                            outBuf.limit(info.offset + info.size)
                                            directInfo.set(info.offset, info.size, relPts, 0)
                                            target.muxer.writeSampleData(directAudioTrackIndex, outBuf, directInfo)
                                        }
                                    }
                                }
                            }
                        }
                        encoder.releaseOutputBuffer(index, false)
                        if (isEos) break
                    }
                }
            }
        } catch (t: Throwable) {
            if (audioRunning.get()) {
                Log.w(TAG, "Audio encoder drain error", t)
            }
        }
    }

    private fun tryStartDirectMuxerLocked() {
        val target = directTarget ?: return
        if (directMuxerStarted || !sRecording.get()) return
        val vFmt = encoderOutputFormat ?: return
        val aFmt = audioOutputFormat
        val waitedEnough = directStartWaitMs > 0L && (SystemClock.elapsedRealtime() - directStartWaitMs) >= 3000L
        if (directAudioExpected && audioPipelineActive && aFmt == null && !waitedEnough) {
            return
        }
        if (directAudioExpected && aFmt == null) {
            Log.w(TAG, "Audio encoder format unavailable, starting video-only MP4")
        }
        directVideoTrackIndex = target.muxer.addTrack(vFmt)
        directAudioTrackIndex = if (aFmt != null) target.muxer.addTrack(aFmt) else -1
        target.muxer.start()
        directMuxerStarted = true
    }

    private fun ensurePipelineStarted(projResultCode: Int, projData: Intent?): Boolean {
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
            encBitrateBps = cfg.bitrate
            synchronized(ringLock) {
                encoderOutputFormat = null
                audioOutputFormat = null
            }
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

            reallocateCaptureBitmapsLocked(encWidth.coerceAtLeast(320), encHeight.coerceAtLeast(240))

            val audioStarted = startInternalAudioPipeline(projResultCode, projData)
            synchronized(directLock) {
                directAudioExpected = audioStarted
            }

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
            sPipelineRunning.set(true)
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
        sPipelineRunning.set(false)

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
            val flushLatch = CountDownLatch(1)
            localGlHandler.post { flushLatch.countDown() }
            try { flushLatch.await(1000L, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {}
        }

        stopInternalAudioPipeline()

        // Signal video EOS while the EGL InputSurface is still alive (required by some vendor HALs).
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

        try { localCodec?.stop() } catch (_: Throwable) {}
        try { localCodec?.release() } catch (_: Throwable) {}
        codec = null

        try { inputSurface?.release() } catch (_: Throwable) {}
        inputSurface = null

        bitmapEpoch.incrementAndGet()
        while (true) {
            val slot = freeBitmaps.poll() ?: break
            try {
                if (!slot.bitmap.isRecycled) slot.bitmap.recycle()
            } catch (_: Throwable) {}
        }
        currentCapWidth = 0
        currentCapHeight = 0

        synchronized(ringLock) {
            encoderOutputFormat = null
            audioOutputFormat = null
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

        val slot = freeBitmaps.poll()
        if (slot == null) {
            handler.postDelayed({ captureNextFrame() }, 4L)
            return
        }

        val targetView = sGameViewRef?.get()?.gameSurfaceView
        if (targetView == null || !targetView.isAttachedToWindow || targetView.width <= 0 || targetView.height <= 0) {
            returnOrRecycleBitmap(slot)
            scheduleNextCapture()
            return
        }

        if (targetView is SurfaceView) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                returnOrRecycleBitmap(slot)
                return
            }
            val surface = targetView.holder?.surface
            if (surface == null || !surface.isValid) {
                returnOrRecycleBitmap(slot)
                scheduleNextCapture()
                return
            }
            try {
                PixelCopy.request(targetView, slot.bitmap, { copyResult ->
                    if (copyResult == PixelCopy.SUCCESS && captureActive.get()) {
                        dispatchFrameToEncoder(slot, System.nanoTime())
                    } else {
                        returnOrRecycleBitmap(slot)
                    }
                    scheduleNextCapture()
                }, handler)
            } catch (_: Throwable) {
                returnOrRecycleBitmap(slot)
                scheduleNextCapture()
            }
        } else if (targetView is TextureView) {
            mainHandler.post {
                if (!captureActive.get() || slot.epoch != bitmapEpoch.get() || slot.bitmap.isRecycled) {
                    returnOrRecycleBitmap(slot)
                    scheduleNextCapture()
                    return@post
                }
                val ok = try {
                    if (targetView.isAvailable && targetView.isAttachedToWindow &&
                        targetView.width > 0 && targetView.height > 0
                    ) {
                        targetView.getBitmap(slot.bitmap)
                        true
                    } else {
                        false
                    }
                } catch (_: Throwable) {
                    false
                }
                if (ok && captureActive.get()) {
                    dispatchFrameToEncoder(slot, System.nanoTime())
                } else {
                    returnOrRecycleBitmap(slot)
                }
                scheduleNextCapture()
            }
        } else {
            returnOrRecycleBitmap(slot)
            scheduleNextCapture()
        }
    }

    private fun dispatchFrameToEncoder(slot: CaptureBitmap, framePtsNs: Long) {
        val localGlHandler = glHandler
        if (localGlHandler == null || !captureActive.get()) {
            returnOrRecycleBitmap(slot)
            return
        }
        val posted = localGlHandler.post {
            try {
                if (!captureActive.get() || slot.bitmap.isRecycled) return@post
                val egl = eglInputSurface
                if (egl != null) {
                    egl.drawBitmap(slot.bitmap, framePtsNs)
                } else if (useCanvasFallback) {
                    drawBitmapCanvasFallback(slot.bitmap)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Frame upload to encoder surface failed", t)
            } finally {
                returnOrRecycleBitmap(slot)
            }
        }
        if (!posted) {
            returnOrRecycleBitmap(slot)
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
        var lastStorageCheckMs = SystemClock.elapsedRealtime()
        try {
            while (true) {
                val nowMs = SystemClock.elapsedRealtime()
                if (sRecording.get() && nowMs - lastStorageCheckMs >= STORAGE_CHECK_INTERVAL_MS) {
                    lastStorageCheckMs = nowMs
                    if (getAvailableStorageBytes() < LOW_STORAGE_STOP_BYTES &&
                        lowStorageTriggered.compareAndSet(false, true)
                    ) {
                        Log.w(TAG, "Low storage detected during recording, auto-stopping cleanly")
                        controlExecutor.execute { handleStopDirectRecording(lowStorageReason = true) }
                    }
                }

                if (!draining.get() && eosDeadlineMs == 0L) {
                    eosDeadlineMs = nowMs + 2000L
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
                            tryStartDirectMuxerLocked()
                        }
                    }
                    index >= 0 -> {
                        val outBuf = encoder.getOutputBuffer(index)
                        val isCodecConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        val isEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        if (outBuf != null && !isCodecConfig && info.size > 0) {
                            val cleanFlags = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME
                            val ptsUs = info.presentationTimeUs
                            if (sReplayActive.get()) {
                                pushPacketToRing(
                                    RustReplayBuffer.TRACK_VIDEO,
                                    outBuf,
                                    info.offset,
                                    info.size,
                                    ptsUs,
                                    cleanFlags
                                )
                            }

                            synchronized(directLock) {
                                val target = directTarget
                                if (sRecording.get() && target != null) {
                                    tryStartDirectMuxerLocked()
                                    if (directMuxerStarted && directVideoTrackIndex >= 0) {
                                        val isKey = (cleanFlags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                                        if (directWaitingForKeyFrame && isKey) {
                                            directWaitingForKeyFrame = false
                                            directBasePtsUs = ptsUs
                                            directLastVideoPtsUs = -1L
                                            directLastAudioPtsUs = -1L
                                        }
                                        if (!directWaitingForKeyFrame) {
                                            var relPts = (ptsUs - directBasePtsUs).coerceAtLeast(0L)
                                            if (relPts <= directLastVideoPtsUs) {
                                                relPts = directLastVideoPtsUs + 1L
                                            }
                                            directLastVideoPtsUs = relPts
                                            outBuf.position(info.offset)
                                            outBuf.limit(info.offset + info.size)
                                            directInfo.set(info.offset, info.size, relPts, cleanFlags)
                                            target.muxer.writeSampleData(
                                                directVideoTrackIndex,
                                                outBuf,
                                                directInfo
                                            )
                                            directWroteAnyFrame = true
                                        }
                                    }
                                }
                            }
                        }
                        encoder.releaseOutputBuffer(index, false)
                        if (isEos) break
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

    private fun computeRingMaxBytes(durationSec: Int, bitrateBps: Int = effectiveRingBitrateBps()): Long {
        val estimatedBytes = ((bitrateBps.toLong() / 8L) * durationSec.toLong() * 14L) / 10L
        return estimatedBytes.coerceIn(16_000_000L, 160_000_000L)
    }

    private fun effectiveRingBitrateBps(): Int {
        return if (pipelineRunning && encBitrateBps > 0) {
            encBitrateBps
        } else {
            sBitrateMbps.get().coerceIn(1, 50) * 1_000_000
        }
    }

    private fun initRingBuffer(durationSec: Int) {
        val maxBytes = computeRingMaxBytes(durationSec)
        synchronized(ringLock) {
            fallbackVideoRing.clear()
            fallbackAudioRing.clear()
            fallbackVideoBytes = 0L
            fallbackAudioBytes = 0L
            usingRustRing = RustReplayBuffer.isAvailable() && RustReplayBuffer.init(durationSec, maxBytes)
        }
    }

    private fun pushPacketToRing(
        trackType: Int,
        src: ByteBuffer,
        offset: Int,
        size: Int,
        ptsUs: Long,
        flags: Int
    ) {
        if (!sReplayActive.get() || size <= 0) return
        val rustMode: Boolean
        synchronized(ringLock) {
            rustMode = usingRustRing
        }
        if (rustMode) {
            val pushed = if (src.isDirect) {
                RustReplayBuffer.pushDirectBuffer(trackType, src, offset, size, ptsUs, flags)
            } else {
                val copy = ByteArray(size)
                src.position(offset)
                src.limit(offset + size)
                src.get(copy)
                RustReplayBuffer.pushPacket(trackType, copy, 0, size, ptsUs, flags)
            }
            if (!pushed) {
                Log.w(TAG, "RustReplayBuffer dropped packet (track=$trackType, size=$size)")
            }
            return
        }

        val copy = ByteArray(size)
        src.position(offset)
        src.limit(offset + size)
        src.get(copy)
        val pkt = EncodedPacket(trackType, copy, ptsUs, flags)
        synchronized(ringLock) {
            if (!sReplayActive.get()) return
            if (trackType == RustReplayBuffer.TRACK_VIDEO) {
                fallbackVideoRing.addLast(pkt)
                fallbackVideoBytes += copy.size
                trimFallbackRingLocked(ptsUs)
            } else {
                fallbackAudioRing.addLast(pkt)
                fallbackAudioBytes += copy.size
                trimFallbackAudioLocked()
            }
        }
    }

    private fun trimRingBufferNow() {
        val durationSec = sReplayDurationSec.get()
        synchronized(ringLock) {
            if (usingRustRing) {
                RustReplayBuffer.setDuration(durationSec)
                return
            }
            if (fallbackVideoRing.isNotEmpty()) {
                trimFallbackRingLocked(fallbackVideoRing.last().presentationTimeUs)
            }
        }
    }

    private fun trimFallbackRingLocked(latestPtsUs: Long) {
        val durationSec = sReplayDurationSec.get().toLong()
        val windowUs = durationSec * 1_000_000L
        val cutoffUs = latestPtsUs - windowUs

        var trimBeforeIndex = -1
        var idx = 0
        for (pkt in fallbackVideoRing) {
            if (pkt.presentationTimeUs > cutoffUs) break
            if (pkt.isKeyFrame) trimBeforeIndex = idx
            idx++
        }
        if (trimBeforeIndex > 0) {
            repeat(trimBeforeIndex) {
                val removed = fallbackVideoRing.removeFirst()
                fallbackVideoBytes -= removed.data.size
            }
        }

        val maxVideoBytes = computeRingMaxBytes(sReplayDurationSec.get())
        while (fallbackVideoBytes > maxVideoBytes && fallbackVideoRing.size > 1) {
            val first = fallbackVideoRing.removeFirst()
            fallbackVideoBytes -= first.data.size
            while (fallbackVideoRing.isNotEmpty() && !fallbackVideoRing.first().isKeyFrame) {
                val dropped = fallbackVideoRing.removeFirst()
                fallbackVideoBytes -= dropped.data.size
            }
        }
        trimFallbackAudioLocked()
    }

    private fun trimFallbackAudioLocked() {
        val minPtsUs = fallbackVideoRing.firstOrNull()?.presentationTimeUs ?: return
        while (fallbackAudioRing.isNotEmpty() && fallbackAudioRing.first().presentationTimeUs < minPtsUs) {
            val dropped = fallbackAudioRing.removeFirst()
            fallbackAudioBytes -= dropped.data.size
        }
        val maxAudioBytes = 4_000_000L
        while (fallbackAudioBytes > maxAudioBytes && fallbackAudioRing.isNotEmpty()) {
            val dropped = fallbackAudioRing.removeFirst()
            fallbackAudioBytes -= dropped.data.size
        }
    }

    private fun clearRingBuffer(releaseRust: Boolean) {
        synchronized(ringLock) {
            fallbackVideoRing.clear()
            fallbackAudioRing.clear()
            fallbackVideoBytes = 0L
            fallbackAudioBytes = 0L
            if (usingRustRing) {
                if (releaseRust) {
                    RustReplayBuffer.release()
                    usingRustRing = false
                } else {
                    RustReplayBuffer.clear()
                }
            }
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

    private fun handleStartDirectRecording(projResultCode: Int, projData: Intent?) {
        if (sRecording.get()) {
            updateNotificationIfForeground()
            return
        }
        if (getAvailableStorageBytes() < LOW_STORAGE_STOP_BYTES) {
            showToast(getString(R.string.recorder_low_storage_start))
            notifyUiState()
            shutdownServiceIfIdle()
            return
        }
        lowStorageTriggered.set(false)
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
            directAudioExpected = audioPipelineActive ||
                (sAudioSource == AUDIO_SOURCE_ANDROID &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    projResultCode == Activity.RESULT_OK &&
                    projData != null) ||
                (sAudioSource == AUDIO_SOURCE_OPENSL && NativeAudioTee.isAvailable())
            directStartWaitMs = SystemClock.elapsedRealtime()
            directVideoTrackIndex = -1
            directAudioTrackIndex = -1
            directWaitingForKeyFrame = true
            directBasePtsUs = -1L
            directLastVideoPtsUs = -1L
            directLastAudioPtsUs = -1L
            directWroteAnyFrame = false
        }
        sRecording.set(true)

        if (!ensurePipelineStarted(projResultCode, projData)) {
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
            synchronized(directLock) {
                directAudioExpected = audioPipelineActive
                tryStartDirectMuxerLocked()
            }
        }
        requestSyncFrame()
        updateNotificationIfForeground()
        notifyUiState()
    }

    private fun handleStopDirectRecording(lowStorageReason: Boolean) {
        if (!sRecording.get()) {
            shutdownServiceIfIdle()
            return
        }
        val replayStaysActive = sReplayActive.get()

        if (!replayStaysActive) {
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
            directAudioExpected = false
            directVideoTrackIndex = -1
            directAudioTrackIndex = -1
            directWroteAnyFrame = false
        }
        lowStorageTriggered.set(false)

        if (finishedTarget != null) {
            finalizeOutputTarget(finishedTarget, started = started, discardFile = !savedOk)
            if (lowStorageReason && savedOk) {
                showToast(getString(R.string.recorder_low_storage_stopped))
            } else if (lowStorageReason) {
                showToast(getString(R.string.recorder_low_storage_start))
            } else if (savedOk) {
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

    private fun handleStartReplayBuffer(projResultCode: Int, projData: Intent?) {
        if (sReplayActive.get()) {
            trimRingBufferNow()
            updateNotificationIfForeground()
            notifyUiState()
            return
        }
        initRingBuffer(sReplayDurationSec.get())
        sReplayActive.set(true)
        if (!ensurePipelineStarted(projResultCode, projData)) {
            sReplayActive.set(false)
            clearRingBuffer(releaseRust = true)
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
        clearRingBuffer(releaseRust = true)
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
        if (getAvailableStorageBytes() < LOW_STORAGE_REPLAY_SAVE_BYTES) {
            showToast(getString(R.string.replay_low_storage))
            return
        }
        if (!sSavingReplay.compareAndSet(false, true)) {
            return
        }
        notifyUiState()

        replaySaveExecutor.execute {
            val vFormat: MediaFormat?
            val aFormat: MediaFormat?
            val rustBlob: ByteArray?
            val fallbackSnapshot: List<EncodedPacket>?

            synchronized(ringLock) {
                vFormat = encoderOutputFormat
                aFormat = audioOutputFormat
                if (vFormat == null) {
                    rustBlob = null
                    fallbackSnapshot = null
                } else if (usingRustRing) {
                    rustBlob = RustReplayBuffer.drainClip()
                    fallbackSnapshot = null
                } else {
                    rustBlob = null
                    fallbackSnapshot = snapshotFallbackRingLocked()
                }
            }

            val hasData = (rustBlob != null && rustBlob.size > 4) ||
                (fallbackSnapshot != null && fallbackSnapshot.isNotEmpty())
            if (vFormat == null || !hasData) {
                sSavingReplay.set(false)
                notifyUiState()
                showToast(getString(R.string.replay_warming_up))
                return@execute
            }

            var target: OutputTarget? = null
            var muxerStarted = false
            var wroteAny = false
            try {
                val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val fileName = "replay_${timestamp}.mp4"
                val localTarget = createOutputTarget(fileName)
                target = localTarget

                val videoTrack = localTarget.muxer.addTrack(vFormat)
                val audioTrack = if (aFormat != null) localTarget.muxer.addTrack(aFormat) else -1
                localTarget.muxer.start()
                muxerStarted = true

                var basePtsUs = -1L
                var lastVideoPtsUs = -1L
                var lastAudioPtsUs = -1L
                val bufInfo = MediaCodec.BufferInfo()

                if (rustBlob != null) {
                    val blobBuf = ByteBuffer.wrap(rustBlob)
                    val packets = RustReplayBuffer.decodeDrainedBlob(rustBlob)
                    for (pkt in packets) {
                        val isVideo = pkt.trackType == RustReplayBuffer.TRACK_VIDEO
                        if (basePtsUs < 0L) {
                            if (!isVideo) continue
                            basePtsUs = pkt.presentationTimeUs
                        }
                        if (isVideo) {
                            var relPts = (pkt.presentationTimeUs - basePtsUs).coerceAtLeast(0L)
                            if (relPts <= lastVideoPtsUs) relPts = lastVideoPtsUs + 1L
                            lastVideoPtsUs = relPts
                            bufInfo.set(pkt.offset, pkt.size, relPts, pkt.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME)
                            localTarget.muxer.writeSampleData(videoTrack, blobBuf, bufInfo)
                            wroteAny = true
                        } else if (audioTrack >= 0) {
                            if (pkt.presentationTimeUs < basePtsUs) continue
                            var relPts = pkt.presentationTimeUs - basePtsUs
                            if (relPts <= lastAudioPtsUs) relPts = lastAudioPtsUs + 1L
                            lastAudioPtsUs = relPts
                            bufInfo.set(pkt.offset, pkt.size, relPts, 0)
                            localTarget.muxer.writeSampleData(audioTrack, blobBuf, bufInfo)
                        }
                    }
                } else if (fallbackSnapshot != null) {
                    for (pkt in fallbackSnapshot) {
                        val isVideo = pkt.trackType == RustReplayBuffer.TRACK_VIDEO
                        if (basePtsUs < 0L) {
                            if (!isVideo) continue
                            basePtsUs = pkt.presentationTimeUs
                        }
                        if (isVideo) {
                            var relPts = (pkt.presentationTimeUs - basePtsUs).coerceAtLeast(0L)
                            if (relPts <= lastVideoPtsUs) relPts = lastVideoPtsUs + 1L
                            lastVideoPtsUs = relPts
                            bufInfo.set(0, pkt.data.size, relPts, pkt.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME)
                            localTarget.muxer.writeSampleData(videoTrack, ByteBuffer.wrap(pkt.data), bufInfo)
                            wroteAny = true
                        } else if (audioTrack >= 0) {
                            if (pkt.presentationTimeUs < basePtsUs) continue
                            var relPts = pkt.presentationTimeUs - basePtsUs
                            if (relPts <= lastAudioPtsUs) relPts = lastAudioPtsUs + 1L
                            lastAudioPtsUs = relPts
                            bufInfo.set(0, pkt.data.size, relPts, 0)
                            localTarget.muxer.writeSampleData(audioTrack, ByteBuffer.wrap(pkt.data), bufInfo)
                        }
                    }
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

    private fun snapshotFallbackRingLocked(): List<EncodedPacket> {
        if (fallbackVideoRing.isEmpty()) return emptyList()
        val latestPtsUs = fallbackVideoRing.last().presentationTimeUs
        val windowUs = sReplayDurationSec.get().toLong() * 1_000_000L
        val cutoffUs = latestPtsUs - windowUs

        var startIdx = -1
        var firstKeyIdx = -1
        var idx = 0
        for (pkt in fallbackVideoRing) {
            if (pkt.isKeyFrame) {
                if (firstKeyIdx == -1) firstKeyIdx = idx
                if (pkt.presentationTimeUs <= cutoffUs) startIdx = idx
            }
            idx++
        }
        val chosenIdx = if (startIdx >= 0) startIdx else firstKeyIdx
        if (chosenIdx < 0) return emptyList()

        val startPtsUs = fallbackVideoRing.elementAt(chosenIdx).presentationTimeUs
        val out = ArrayList<EncodedPacket>(fallbackVideoRing.size - chosenIdx + fallbackAudioRing.size)
        var cur = 0
        for (pkt in fallbackVideoRing) {
            if (cur >= chosenIdx) out.add(pkt)
            cur++
        }
        for (pkt in fallbackAudioRing) {
            if (pkt.presentationTimeUs >= startPtsUs && pkt.presentationTimeUs <= latestPtsUs + 250_000L) {
                out.add(pkt)
            }
        }
        out.sortWith(compareBy<EncodedPacket> { it.presentationTimeUs }.thenBy { it.trackType })
        return out
    }

    private fun handleStopAll() {
        val hadDirect = sRecording.get()
        sReplayActive.set(false)
        clearRingBuffer(releaseRust = true)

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
            directAudioExpected = false
            directVideoTrackIndex = -1
            directAudioTrackIndex = -1
            directWroteAnyFrame = false
        }
        lowStorageTriggered.set(false)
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
            foregroundIncludesProjection = false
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
        try { controlExecutor.awaitTermination(3000L, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {}
        try { replaySaveExecutor.awaitTermination(3000L, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {}
        super.onDestroy()
    }

    private fun showToast(message: String) {
        mainHandler.post {
            Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        private const val TAG = "ScreenRecorderService"
        private const val DEFAULT_VIDEO_FPS = 60
        private const val DEFAULT_VIDEO_BITRATE_MBPS = 8
        private const val AUDIO_DEFAULT_SAMPLE_RATE = 48_000
        private const val AUDIO_DEFAULT_CHANNELS = 2
        private const val AUDIO_BITRATE = 160_000
        private const val AUDIO_CHUNK_BYTES = 4096

        private const val STORAGE_CHECK_INTERVAL_MS = 2000L
        private const val LOW_STORAGE_STOP_BYTES = 250L * 1024L * 1024L
        private const val LOW_STORAGE_REPLAY_SAVE_BYTES = 150L * 1024L * 1024L

        private const val PREF_REPLAY_DURATION_SEC = "replay_buffer_duration_sec"
        private const val PREF_RES_PRESET = "recorder_res_preset"
        private const val PREF_CUSTOM_WIDTH = "recorder_custom_width"
        private const val PREF_CUSTOM_HEIGHT = "recorder_custom_height"
        private const val PREF_FPS = "recorder_fps"
        private const val PREF_BITRATE_MBPS = "recorder_bitrate_mbps"
        private const val PREF_AUDIO_SOURCE = "recorder_audio_source"

        const val RES_PRESET_AUTO = "auto"
        const val RES_PRESET_1080P = "1080p"
        const val RES_PRESET_720P = "720p"
        const val RES_PRESET_480P = "480p"
        const val RES_PRESET_CUSTOM = "custom"

        const val AUDIO_SOURCE_OPENSL = "opensl"
        const val AUDIO_SOURCE_ANDROID = "android"

        const val DEFAULT_REPLAY_DURATION_SEC = 30

        const val ACTION_START_RECORDING = "org.libre.launcher.action.START_RECORDING"
        const val ACTION_STOP_RECORDING = "org.libre.launcher.action.STOP_RECORDING"
        const val ACTION_START_REPLAY = "org.libre.launcher.action.START_REPLAY_BUFFER"
        const val ACTION_STOP_REPLAY = "org.libre.launcher.action.STOP_REPLAY_BUFFER"
        const val ACTION_SAVE_REPLAY = "org.libre.launcher.action.SAVE_REPLAY_CLIP"
        const val ACTION_UPDATE_REPLAY_DURATION = "org.libre.launcher.action.UPDATE_REPLAY_DURATION"
        const val ACTION_STOP_ALL = "org.libre.launcher.action.STOP_ALL_CAPTURE"

        const val EXTRA_REPLAY_DURATION_SEC = "replay_duration_sec"
        const val EXTRA_PROJECTION_RESULT_CODE = "projection_result_code"
        const val EXTRA_PROJECTION_DATA = "projection_data"

        private val sRecording = AtomicBoolean(false)
        private val sReplayActive = AtomicBoolean(false)
        private val sSavingReplay = AtomicBoolean(false)
        private val sPipelineRunning = AtomicBoolean(false)
        private val sReplayDurationSec = AtomicInteger(DEFAULT_REPLAY_DURATION_SEC)

        @Volatile
        private var sResPreset: String = RES_PRESET_AUTO
        private val sCustomWidth = AtomicInteger(1280)
        private val sCustomHeight = AtomicInteger(720)
        private val sFps = AtomicInteger(DEFAULT_VIDEO_FPS)
        private val sBitrateMbps = AtomicInteger(DEFAULT_VIDEO_BITRATE_MBPS)
        @Volatile
        private var sAudioSource: String = AUDIO_SOURCE_OPENSL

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
        fun isPipelineRunning(): Boolean = sPipelineRunning.get()

        @JvmStatic
        fun getReplayDurationSeconds(): Int = sReplayDurationSec.get()

        @JvmStatic
        fun getResolutionPreset(): String = sResPreset

        @JvmStatic
        fun getCustomWidth(): Int = sCustomWidth.get()

        @JvmStatic
        fun getCustomHeight(): Int = sCustomHeight.get()

        @JvmStatic
        fun getFps(): Int = sFps.get()

        @JvmStatic
        fun getBitrateMbps(): Int = sBitrateMbps.get()

        @JvmStatic
        fun getAudioSource(): String = sAudioSource

        @JvmStatic
        fun isAndroidAudioMode(): Boolean = sAudioSource == AUDIO_SOURCE_ANDROID

        @JvmStatic
        fun estimateReplayRamMb(durationSec: Int, bitrateMbps: Int): Int {
            val bps = bitrateMbps.coerceIn(1, 50).toLong() * 1_000_000L
            val estimatedBytes = ((bps / 8L) * durationSec.coerceAtLeast(1).toLong() * 14L) / 10L
            val clampedBytes = estimatedBytes.coerceIn(16_000_000L, 160_000_000L)
            return ((clampedBytes + 512_000L) / 1_000_000L).toInt().coerceAtLeast(1)
        }

        @JvmStatic
        fun loadSavedReplayDuration(context: Context): Int {
            loadSettings(context)
            return sReplayDurationSec.get()
        }

        @JvmStatic
        fun loadSettings(context: Context) {
            try {
                val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
                sReplayDurationSec.set(normalizeDuration(prefs.getInt(PREF_REPLAY_DURATION_SEC, DEFAULT_REPLAY_DURATION_SEC)))
                val rawPreset = prefs.getString(PREF_RES_PRESET, RES_PRESET_AUTO) ?: RES_PRESET_AUTO
                sResPreset = when (rawPreset) {
                    RES_PRESET_AUTO, RES_PRESET_1080P, RES_PRESET_720P, RES_PRESET_480P, RES_PRESET_CUSTOM -> rawPreset
                    else -> RES_PRESET_AUTO
                }
                sCustomWidth.set(prefs.getInt(PREF_CUSTOM_WIDTH, 1280).coerceIn(320, 2560))
                sCustomHeight.set(prefs.getInt(PREF_CUSTOM_HEIGHT, 720).coerceIn(240, 1440))
                sFps.set(prefs.getInt(PREF_FPS, DEFAULT_VIDEO_FPS).coerceIn(15, 120))
                sBitrateMbps.set(prefs.getInt(PREF_BITRATE_MBPS, DEFAULT_VIDEO_BITRATE_MBPS).coerceIn(1, 50))
                val rawAudio = prefs.getString(PREF_AUDIO_SOURCE, AUDIO_SOURCE_OPENSL) ?: AUDIO_SOURCE_OPENSL
                sAudioSource = if (rawAudio == AUDIO_SOURCE_ANDROID) AUDIO_SOURCE_ANDROID else AUDIO_SOURCE_OPENSL
            } catch (_: Throwable) {}
        }

        @JvmStatic
        fun setAudioSource(context: Context, source: String) {
            val norm = if (source == AUDIO_SOURCE_ANDROID) AUDIO_SOURCE_ANDROID else AUDIO_SOURCE_OPENSL
            sAudioSource = norm
            try {
                PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
                    .edit()
                    .putString(PREF_AUDIO_SOURCE, norm)
                    .apply()
            } catch (_: Throwable) {}
            notifyUiState()
        }

        @JvmStatic
        fun setResolutionPreset(context: Context, preset: String, customW: Int = sCustomWidth.get(), customH: Int = sCustomHeight.get()) {
            val norm = when (preset) {
                RES_PRESET_AUTO, RES_PRESET_1080P, RES_PRESET_720P, RES_PRESET_480P, RES_PRESET_CUSTOM -> preset
                else -> RES_PRESET_AUTO
            }
            val cw = customW.coerceIn(320, 2560)
            val ch = customH.coerceIn(240, 1440)
            sResPreset = norm
            sCustomWidth.set(cw)
            sCustomHeight.set(ch)
            try {
                PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
                    .edit()
                    .putString(PREF_RES_PRESET, norm)
                    .putInt(PREF_CUSTOM_WIDTH, cw)
                    .putInt(PREF_CUSTOM_HEIGHT, ch)
                    .apply()
            } catch (_: Throwable) {}
            notifyUiState()
        }

        @JvmStatic
        fun setFps(context: Context, fps: Int) {
            val clamped = fps.coerceIn(15, 120)
            sFps.set(clamped)
            try {
                PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
                    .edit()
                    .putInt(PREF_FPS, clamped)
                    .apply()
            } catch (_: Throwable) {}
            notifyUiState()
        }

        @JvmStatic
        fun setBitrateMbps(context: Context, mbps: Int) {
            val clamped = mbps.coerceIn(1, 50)
            sBitrateMbps.set(clamped)
            try {
                PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
                    .edit()
                    .putInt(PREF_BITRATE_MBPS, clamped)
                    .apply()
            } catch (_: Throwable) {}
            notifyUiState()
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
            startRecordingWithAudio(context, Activity.RESULT_CANCELED, null)
        }

        @JvmStatic
        fun startRecordingWithAudio(context: Context, projResultCode: Int, projData: Intent?) {
            if (sRecording.get()) return
            val intent = Intent(context, ScreenRecorderService::class.java)
                .setAction(ACTION_START_RECORDING)
            if (projResultCode == Activity.RESULT_OK && projData != null) {
                intent.putExtra(EXTRA_PROJECTION_RESULT_CODE, projResultCode)
                intent.putExtra(EXTRA_PROJECTION_DATA, projData)
            }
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
                active.controlExecutor.execute { active.handleStopDirectRecording(lowStorageReason = false) }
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
            setReplayBufferEnabledWithAudio(context, enabled, Activity.RESULT_CANCELED, null)
        }

        @JvmStatic
        fun setReplayBufferEnabledWithAudio(context: Context, enabled: Boolean, projResultCode: Int, projData: Intent?) {
            if (enabled) {
                if (sReplayActive.get()) return
                val intent = Intent(context, ScreenRecorderService::class.java)
                    .setAction(ACTION_START_REPLAY)
                    .putExtra(EXTRA_REPLAY_DURATION_SEC, sReplayDurationSec.get())
                if (projResultCode == Activity.RESULT_OK && projData != null) {
                    intent.putExtra(EXTRA_PROJECTION_RESULT_CODE, projResultCode)
                    intent.putExtra(EXTRA_PROJECTION_DATA, projData)
                }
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
