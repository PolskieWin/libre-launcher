package org.libre.launcher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.libre.launcher.utils.NotificationUtils
import org.libre.launcher.utils.lifecycle.ContextExecutorTask
import java.io.Serializable

class ShowErrorActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val currentIntent = intent
        if (currentIntent == null) {
            finish()
            return
        }
        @Suppress("DEPRECATION")
        val remoteErrorTask = currentIntent.getSerializableExtra(ERROR_ACTIVITY_REMOTE_TASK) as? RemoteErrorTask
        if (remoteErrorTask == null) {
            finish()
            return
        }
        remoteErrorTask.executeWithActivity(this)
    }

    class RemoteErrorTask(
        private val mThrowable: Throwable,
        private val mRolledMsg: String?,
    ) : ContextExecutorTask, Serializable {

        override fun executeWithActivity(activity: Activity) {
            if (mThrowable is ContextExecutorTask) {
                (mThrowable as ContextExecutorTask).executeWithActivity(activity)
            } else {
                Tools.showError(activity, mRolledMsg, mThrowable, activity is ShowErrorActivity)
            }
        }

        override fun executeWithApplication(context: Context) {
            val showErrorIntent = Intent(context, ShowErrorActivity::class.java).apply {
                putExtra(ERROR_ACTIVITY_REMOTE_TASK, this@RemoteErrorTask)
            }
            NotificationUtils.sendBasicNotification(
                context,
                R.string.notif_error_occured,
                R.string.notif_error_occured_desc,
                showErrorIntent,
                NotificationUtils.PENDINGINTENT_CODE_SHOW_ERROR,
                NotificationUtils.NOTIFICATION_ID_SHOW_ERROR,
            )
        }
    }

    companion object {
        private const val ERROR_ACTIVITY_REMOTE_TASK = "remoteTask"

        /**
         * Install remote dialog handling onto a dialog presented through ShowErrorActivity.
         */
        @JvmStatic
        fun installRemoteDialogHandling(callerActivity: Activity, builder: AlertDialog.Builder) {
            if (callerActivity is ShowErrorActivity) {
                builder.setOnDismissListener { callerActivity.finish() }
            }
        }
    }
}
