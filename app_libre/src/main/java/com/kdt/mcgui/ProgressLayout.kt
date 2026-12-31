package com.kdt.mcgui

import android.content.Context
import android.util.AttributeSet
import android.util.Log
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.constraintlayout.widget.ConstraintLayout
import org.libre.launcher.R
import org.libre.launcher.progresskeeper.ProgressKeeper
import org.libre.launcher.progresskeeper.ProgressListener
import org.libre.launcher.progresskeeper.TaskCountListener
import org.libre.launcher.utils.ThemeColors

/**
 * Displays active background task progress bars registered through [ProgressKeeper].
 */
class ProgressLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
    defStyleRes: Int = 0
) : ConstraintLayout(context, attrs, defStyleAttr, defStyleRes), View.OnClickListener, TaskCountListener {

    private val mMap = ArrayList<LayoutProgressListener>()
    private val mLinearLayout: LinearLayout
    private val mTaskNumberDisplayer: TextView
    private val mFlipArrow: ImageView

    init {
        inflate(context, R.layout.view_progress, this)
        mLinearLayout = findViewById(R.id.progress_linear_layout)
        mTaskNumberDisplayer = findViewById(R.id.progress_textview)
        mFlipArrow = findViewById(R.id.progress_flip_arrow)
        setBackgroundColor(ThemeColors.surfaceContainerHigh(context))
        setOnClickListener(this)
    }

    fun observe(progressKey: String) {
        mMap.add(LayoutProgressListener(progressKey))
    }

    fun cleanUpObservers() {
        for (progressListener in mMap) {
            ProgressKeeper.removeListener(progressListener.progressKey, progressListener)
        }
    }

    fun hasProcesses(): Boolean = ProgressKeeper.getTaskCount() > 0

    override fun onClick(v: View) {
        val show = mLinearLayout.visibility == GONE
        mLinearLayout.visibility = if (show) VISIBLE else GONE
        mFlipArrow.rotation = if (show) 180f else 0f
    }

    override fun onUpdateTaskCount(tc: Int): Boolean {
        post {
            if (tc > 0) {
                mTaskNumberDisplayer.text = context.getString(R.string.progresslayout_tasks_in_progress, tc)
                visibility = VISIBLE
            } else {
                visibility = GONE
            }
        }
        return false
    }

    private inner class LayoutProgressListener(val progressKey: String) : ProgressListener {
        val textView: TextProgressBar = TextProgressBar(context).apply {
            setTextPadding(context.resources.getDimensionPixelOffset(R.dimen._6sdp))
        }
        val params: LinearLayout.LayoutParams = LinearLayout.LayoutParams(
            LayoutParams.MATCH_PARENT,
            resources.getDimensionPixelOffset(R.dimen._20sdp)
        ).apply {
            bottomMargin = resources.getDimensionPixelOffset(R.dimen._6sdp)
        }
        var isAttached = false

        init {
            ProgressKeeper.addListener(progressKey, this)
        }

        override fun onProgressStarted() {
            post {
                Log.i("ProgressLayout", "onProgressStarted")
                if (!isAttached) {
                    mLinearLayout.addView(textView, params)
                    isAttached = true
                }
            }
        }

        override fun onProgressUpdated(progress: Int, resid: Int, vararg va: Any?) {
            post {
                textView.progress = progress
                when {
                    resid != -1 -> textView.setText(context.getString(resid, *va))
                    va.isNotEmpty() && va[0] != null -> textView.setText(va[0].toString())
                    else -> textView.setText("")
                }
            }
        }

        override fun onProgressEnded() {
            post {
                mLinearLayout.removeView(textView)
                isAttached = false
            }
        }
    }

    companion object {
        const val UNPACK_RUNTIME = "unpack_runtime"
        const val DOWNLOAD_GAME = "download_minecraft"
        const val DOWNLOAD_VERSION_LIST = "download_verlist"
        const val AUTHENTICATE = "authenticate"
        const val INSTALL_MODPACK = "install_modpack"
        const val EXTRACT_COMPONENTS = "extract_components"
        const val EXTRACT_SINGLE_FILES = "extract_single_files"
        const val INSTANCE_INSTALL = "instance_install"
        const val DATA_MIGRATION = "data_migration"
        const val DRIVER_INSTALL = "driver_install"

        @JvmStatic
        fun setProgress(progressKey: String, progress: Int) {
            ProgressKeeper.submitProgress(progressKey, progress, -1, null as Any?)
        }

        @JvmStatic
        fun setProgress(progressKey: String, progress: Int, @StringRes resource: Int, vararg message: Any?) {
            ProgressKeeper.submitProgress(progressKey, progress, resource, *message)
        }

        @JvmStatic
        fun setProgress(progressKey: String, progress: Int, message: String?) {
            setProgress(progressKey, progress, -1, message)
        }

        @JvmStatic
        fun clearProgress(progressKey: String) {
            setProgress(progressKey, -1, -1)
        }

        @JvmStatic
        fun ensureNoOngoingTasks(context: Context): Boolean {
            if (ProgressKeeper.hasOngoingTasks()) {
                Toast.makeText(context, R.string.tasks_ongoing, Toast.LENGTH_LONG).show()
                return false
            }
            return true
        }

        @JvmStatic
        fun ensureNoOngoingTasks(context: Context, key: String): Boolean {
            if (ProgressKeeper.hasProgressKey(key)) {
                Toast.makeText(context, R.string.tasks_ongoing, Toast.LENGTH_LONG).show()
                return false
            }
            return true
        }
    }
}
