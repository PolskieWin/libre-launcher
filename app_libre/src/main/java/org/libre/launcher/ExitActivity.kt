package org.libre.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.annotation.Keep
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.system.exitProcess

@Keep
class ExitActivity : AppCompatActivity() {

    @SuppressLint("StringFormatInvalid")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val extras = intent.extras
        val code = extras?.getInt("code", -1) ?: -1
        val isSignal = extras?.getBoolean("isSignal", false) ?: false

        val message = if (isSignal) {
            getString(R.string.mcn_abort_title)
        } else {
            getString(R.string.mcn_exit_title, code)
        }

        // Defer finishing while the share dialog is visible.
        var sharing = false
        MaterialAlertDialogBuilder(this)
            .setMessage(message)
            .setPositiveButton(R.string.main_share_logs) { _, _ ->
                sharing = true
                Tools.shareLog(this) { finish() }
            }
            .setOnDismissListener {
                if (!sharing) finish()
            }
            .show()
    }

    companion object {
        @Suppress("unused") // called by native jre_launcher/abort_wait.c
        @JvmStatic
        fun showExitMessage(ctx: Context?, code: Int, isSignal: Boolean) {
            if (!isSignal && code == 0) {
                if (ctx != null) Tools.restartLauncherActivity(ctx)
                exitProcess(0)
            }

            val lock = Object()
            Tools.runOnUiThread {
                val i = Intent(ctx, ExitActivity::class.java).apply {
                    putExtra("code", code)
                    putExtra("isSignal", isSignal)
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx?.startActivity(i)
                synchronized(lock) {
                    lock.notify()
                }
            }
            synchronized(lock) {
                try {
                    lock.wait()
                } catch (e: InterruptedException) {
                    Log.e("ExitActivity", "Waiting on lock failed: $e")
                }
            }
            exitProcess(0)
        }
    }
}
