package git.artdeell.mojo.services

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.DisplayMetrics
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import git.artdeell.mojo.R
import git.artdeell.mojo.Tools
import git.artdeell.mojo.game.GameActivity
import git.artdeell.mojo.utils.NotificationUtils
import java.io.File
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hardware-accelerated zero-watermark screen recorder using MediaProjection + MediaCodec (AVC)
 * at 60 FPS / 8 Mbps, saving MP4 clips directly to Movies/LibreLauncher via MediaStore.
 */
class ScreenRecorderService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var muxer: MediaMuxer? = null
    private var outputPfd: ParcelFileDescriptor? = null
    private var outputUri: Uri? = null
    private var legacyOutputFile: File? = null
    private var clipFileName: String = ""

    private val draining = AtomicBoolean(false)
    private val stopping = AtomicBoolean(false)
    private var drainThread: Thread? = null
    @Volatile
    private var muxerStarted = false
    @Volatile
    private var videoTrackIndex = -1
    @Volatile
    private var wroteAnyFrame = false

    private val mainHandler = Handler(Looper.getMainLooper())

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopRecordingAndShutdown()
        }
    }

    override fun onCreate() {
        super.onCreate()
        sActiveService = WeakReference(this)
        Tools.buildNotificationChannel(applicationContext)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (ACTION_STOP == action) {
            stopRecordingAndShutdown()
            return START_NOT_STICKY
        }
        if (ACTION_START == action) {
            if (!enterForeground()) {
                stopSelf()
                return START_NOT_STICKY
            }
            if (sRecording.get()) {
                return START_NOT_STICKY
            }
            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
            @Suppress("DEPRECATION")
            val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
            } else {
                intent.getParcelableExtra(EXTRA_RESULT_DATA)
            }
            if (resultData == null) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            stopping.set(false)
            startCapture(resultCode, resultData)
        }
        return START_NOT_STICKY
    }

    private fun enterForeground(): Boolean {
        return try {
            val stopIntent = Intent(this, ScreenRecorderService::class.java).setAction(ACTION_STOP)
            val stopPending = PendingIntent.getService(
                this,
                NotificationUtils.PENDINGINTENT_CODE_STOP_RECORDER,
                stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val openGame = PendingIntent.getActivity(
                this,
                0,
                Intent(this, GameActivity::class.java)
                    .setFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE
            )
            val notification: Notification = NotificationCompat.Builder(this, getString(R.string.notif_channel_id))
                .setContentTitle(getString(R.string.recorder_notif_title))
                .setContentText(getString(R.string.recorder_notif_text))
                .setSmallIcon(R.drawable.notif_icon)
                .setContentIntent(openGame)
                .addAction(android.R.drawable.ic_media_pause, getString(R.string.menu_stop_recording), stopPending)
                .setOngoing(true)
                .setNotificationSilent()
                .build()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NotificationUtils.NOTIFICATION_ID_SCREEN_RECORDER,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                startForeground(NotificationUtils.NOTIFICATION_ID_SCREEN_RECORDER, notification)
            }
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to enter mediaProjection foreground service", t)
            showToast(getString(R.string.recorder_error_start))
            false
        }
    }

    private fun computeCaptureDimensions(): Triple<Int, Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        var w = metrics.widthPixels.coerceAtLeast(320)
        var h = metrics.heightPixels.coerceAtLeast(240)
        val dpi = metrics.densityDpi.coerceAtLeast(DisplayMetrics.DENSITY_MEDIUM)

        // Cap max side to 1920 so hardware AVC encoders reliably accept 60 FPS / 8 Mbps
        val maxSide = maxOf(w, h)
        if (maxSide > 1920) {
            val scale = 1920.0 / maxSide.toDouble()
            w = (w * scale).toInt()
            h = (h * scale).toInt()
        }
        // Align to 16px macroblock boundaries for broad Mali/Adreno MediaCodec compatibility
        w = ((w / 16) * 16).coerceAtLeast(320)
        h = ((h / 16) * 16).coerceAtLeast(240)
        return Triple(w, h, dpi)
    }

    private fun startCapture(resultCode: Int, resultData: Intent) {
        try {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = mgr.getMediaProjection(resultCode, resultData)
            if (projection == null) {
                Log.e(TAG, "getMediaProjection returned null")
                showToast(getString(R.string.recorder_error_start))
                stopSelf()
                return
            }
            mediaProjection = projection
            projection.registerCallback(projectionCallback, mainHandler)

            val (baseW, baseH, dpi) = computeCaptureDimensions()
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            clipFileName = "clip_${timestamp}.mp4"

            val localMuxer = createOutputMuxer(clipFileName)
            muxer = localMuxer

            val (encoder, width, height) = createConfiguredEncoder(baseW, baseH)
            val surface = encoder.createInputSurface()
            encoder.start()
            codec = encoder
            inputSurface = surface

            virtualDisplay = projection.createVirtualDisplay(
                "LibreLauncherRecorder",
                width,
                height,
                dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surface,
                null,
                mainHandler
            )

            muxerStarted = false
            videoTrackIndex = -1
            wroteAnyFrame = false
            draining.set(true)
            setRecordingState(true)

            drainThread = Thread({ drainEncoderLoop(encoder, localMuxer) }, "LibreRecorderDrain").apply {
                start()
            }
            showToast(getString(R.string.recorder_started))
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start screen recording", t)
            showToast(getString(R.string.recorder_error_start))
            cleanupResources(discardFile = true)
            setRecordingState(false)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun createConfiguredEncoder(baseW: Int, baseH: Int): Triple<MediaCodec, Int, Int> {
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
                return Triple(encoder, w, h)
            } catch (t: Throwable) {
                Log.w(TAG, "AVC encoder rejected ${w}x${h}@${fps}fps (${bitrate}bps), trying fallback", t)
                lastError = t
                try { encoder.release() } catch (_: Throwable) {}
            }
        }
        throw lastError ?: IllegalStateException("No supported AVC encoder configuration found")
    }

    private fun createOutputMuxer(fileName: String): MediaMuxer {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/LibreLauncher")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore insert returned null")
            outputUri = uri
            val pfd = contentResolver.openFileDescriptor(uri, "rw")
                ?: throw IllegalStateException("Failed to open MediaStore file descriptor")
            outputPfd = pfd
            return MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        } else {
            @Suppress("DEPRECATION")
            val moviesDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                "LibreLauncher"
            )
            if (!moviesDir.exists()) moviesDir.mkdirs()
            val outFile = File(moviesDir, fileName)
            legacyOutputFile = outFile
            return MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        }
    }

    private fun drainEncoderLoop(encoder: MediaCodec, localMuxer: MediaMuxer) {
        val info = MediaCodec.BufferInfo()
        var eosSignaled = false
        var eosDeadlineMs = 0L
        try {
            while (true) {
                if (!draining.get() && !eosSignaled) {
                    eosSignaled = true
                    eosDeadlineMs = SystemClock.elapsedRealtime() + 2000L
                    try {
                        encoder.signalEndOfInputStream()
                    } catch (t: Throwable) {
                        Log.w(TAG, "signalEndOfInputStream failed", t)
                        break
                    }
                }
                val index = encoder.dequeueOutputBuffer(info, 10_000L)
                when {
                    index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (eosSignaled && SystemClock.elapsedRealtime() >= eosDeadlineMs) break
                    }
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            videoTrackIndex = localMuxer.addTrack(encoder.outputFormat)
                            localMuxer.start()
                            muxerStarted = true
                        }
                    }
                    index >= 0 -> {
                        val outBuf = encoder.getOutputBuffer(index)
                        if (outBuf != null) {
                            if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                info.size = 0
                            }
                            if (info.size > 0 && muxerStarted && videoTrackIndex >= 0) {
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                localMuxer.writeSampleData(videoTrackIndex, outBuf, info)
                                wroteAnyFrame = true
                            }
                        }
                        encoder.releaseOutputBuffer(index, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            break
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Encoder drain error", t)
        } finally {
            if (draining.get()) {
                mainHandler.post { stopRecordingAndShutdown() }
            }
        }
    }

    private fun stopRecordingAndShutdown() {
        if (!stopping.compareAndSet(false, true)) {
            return
        }
        val wasActive = draining.getAndSet(false) || sRecording.get()
        if (!wasActive) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        val thread = drainThread
        drainThread = null
        val savedFileName = clipFileName
        Thread({
            if (thread != null && thread !== Thread.currentThread()) {
                try {
                    thread.join(2500L)
                } catch (_: InterruptedException) {
                }
            }
            val savedOk = wroteAnyFrame && muxerStarted
            cleanupResources(discardFile = !savedOk)
            setRecordingState(false)
            mainHandler.post {
                if (savedOk) {
                    Toast.makeText(
                        applicationContext,
                        getString(R.string.recorder_saved, savedFileName),
                        Toast.LENGTH_SHORT
                    ).show()
                }
                ServiceCompat.stopForeground(this@ScreenRecorderService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }, "LibreRecorderStop").start()
    }

    private fun cleanupResources(discardFile: Boolean) {
        try {
            virtualDisplay?.release()
        } catch (_: Throwable) {}
        virtualDisplay = null

        try {
            codec?.stop()
        } catch (_: Throwable) {}
        try {
            codec?.release()
        } catch (_: Throwable) {}
        codec = null

        try {
            inputSurface?.release()
        } catch (_: Throwable) {}
        inputSurface = null

        try {
            if (muxerStarted) {
                muxer?.stop()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "MediaMuxer stop failed", t)
        }
        try {
            muxer?.release()
        } catch (_: Throwable) {}
        muxer = null
        muxerStarted = false

        try {
            outputPfd?.close()
        } catch (_: Throwable) {}
        outputPfd = null

        try {
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
        } catch (_: Throwable) {}
        mediaProjection = null

        val uri = outputUri
        outputUri = null
        if (uri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                if (discardFile) {
                    contentResolver.delete(uri, null, null)
                } else {
                    val done = ContentValues().apply {
                        put(MediaStore.Video.Media.IS_PENDING, 0)
                    }
                    contentResolver.update(uri, done, null, null)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to finalize MediaStore entry", t)
            }
        }

        val legacy = legacyOutputFile
        legacyOutputFile = null
        if (legacy != null) {
            if (discardFile) {
                legacy.delete()
            } else {
                MediaScannerConnection.scanFile(
                    applicationContext,
                    arrayOf(legacy.absolutePath),
                    arrayOf("video/mp4"),
                    null
                )
            }
        }
    }

    override fun onDestroy() {
        if (sActiveService?.get() === this) {
            sActiveService = null
        }
        if (sRecording.get() || draining.get()) {
            stopRecordingAndShutdown()
        }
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

        const val ACTION_START = "org.libre.launcher.action.START_RECORDING"
        const val ACTION_STOP = "org.libre.launcher.action.STOP_RECORDING"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        private val sRecording = AtomicBoolean(false)
        @Volatile
        private var sActiveService: WeakReference<ScreenRecorderService>? = null
        @Volatile
        private var sStateListener: ((Boolean) -> Unit)? = null

        @JvmStatic
        fun isRecording(): Boolean = sRecording.get()

        @JvmStatic
        fun setStateListener(listener: ((Boolean) -> Unit)?) {
            sStateListener = listener
        }

        private fun setRecordingState(active: Boolean) {
            sRecording.set(active)
            val listener = sStateListener ?: return
            Handler(Looper.getMainLooper()).post { listener.invoke(active) }
        }

        @JvmStatic
        fun stopRecording(context: Context) {
            if (!sRecording.get()) return
            val active = sActiveService?.get()
            if (active != null) {
                active.stopRecordingAndShutdown()
                return
            }
            try {
                val stopIntent = Intent(context, ScreenRecorderService::class.java).setAction(ACTION_STOP)
                context.startService(stopIntent)
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to send stopRecording intent in background", t)
            }
        }
    }
}
