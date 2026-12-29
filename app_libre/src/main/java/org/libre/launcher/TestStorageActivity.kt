package org.libre.launcher

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.libre.launcher.prefs.LauncherPreferences
import org.libre.launcher.tasks.AsyncAssetManager

class TestStorageActivity : Activity() {
    private var mPermissionRequestDialog: AlertDialog? = null
    private var mPermsRequired = false
    private var mPermsDialogShown = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mPermsDialogShown = false
        if (Build.VERSION.SDK_INT in 23..28 && !isStorageAllowed(this)) {
            mPermsRequired = true
        } else {
            exit()
        }
    }

    override fun onResume() {
        super.onResume()
        if (!mPermsRequired) return
        if (!mPermsDialogShown) requestStoragePermission()
        else showRerequestDialog()
    }

    override fun onPause() {
        super.onPause()
        mPermissionRequestDialog?.dismiss()
    }

    private fun showRerequestDialog() {
        mPermissionRequestDialog?.dismiss()
        mPermissionRequestDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.global_error)
            .setMessage(R.string.toast_permission_denied)
            .setPositiveButton(android.R.string.ok) { _, _ -> requestStoragePermission() }
            .show()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_STORAGE_REQUEST_CODE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                mPermsRequired = false
                exit()
            } else {
                mPermsDialogShown = true
                showRerequestDialog()
            }
        }
    }

    private fun requestStoragePermission() {
        ActivityCompat.requestPermissions(
            this,
            arrayOf(
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
                Manifest.permission.READ_EXTERNAL_STORAGE,
            ),
            REQUEST_STORAGE_REQUEST_CODE,
        )
    }

    private fun exit() {
        if (!Tools.checkStorageRoot(this)) {
            startActivity(Intent(this, MissingStorageActivity::class.java))
            finish()
            return
        }
        LauncherPreferences.loadPreferences(this)
        AsyncAssetManager.unpackComponents(this)
        AsyncAssetManager.unpackSingleFiles(this)

        val targetIntent = Intent(this, LauncherActivity::class.java)
        val source = intent
        if (source != null) {
            source.action?.let { targetIntent.action = it }
            source.extras?.let { targetIntent.putExtras(it) }
        }
        startActivity(targetIntent)
        finish()
    }

    companion object {
        private const val REQUEST_STORAGE_REQUEST_CODE = 1

        @JvmStatic
        fun isStorageAllowed(context: Context): Boolean {
            val result1 = ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            val result2 = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE)
            return result1 == PackageManager.PERMISSION_GRANTED &&
                result2 == PackageManager.PERMISSION_GRANTED
        }
    }
}
