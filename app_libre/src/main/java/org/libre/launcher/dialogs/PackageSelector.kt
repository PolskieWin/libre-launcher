package org.libre.launcher.dialogs

import android.annotation.SuppressLint
import android.content.Context
import android.widget.Button
import androidx.activity.result.ActivityResultLauncher
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.libre.launcher.utils.AnimationManager

abstract class PackageSelector {
    @JvmField protected var mDialog: AlertDialog? = null
    @JvmField protected var mDialogView: RecyclerView? = null
    @JvmField protected var mAdapter: EditAdapter? = null

    open fun show() {
        refresh()
        mDialog?.show()
    }

    open fun close() {
        mDialog?.cancel()
    }

    open fun onDismiss(runnable: Runnable) {
        mDialog?.setOnDismissListener { runnable.run() }
    }

    open fun prepare(context: Context, launcher: ActivityResultLauncher<Any>?) {
        val recycler = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.VERTICAL, false)
        }
        val adapter = createAdapter(context, this)
        recycler.adapter = adapter
        mDialogView = recycler
        mAdapter = adapter
        AnimationManager.applyListAnimation(recycler)

        val alertDialog = MaterialAlertDialogBuilder(context)
            .setTitle(getTitleRes())
            .setView(recycler)
            .setPositiveButton(getPositiveButtonText()) { _, _ -> onPositive(context, launcher) }
            .setNeutralButton(getNeutralButtonText(), null)
            .create()

        // Custom button behavior without dismissing the dialog.
        alertDialog.setOnShowListener { dialog ->
            val button: Button = (dialog as AlertDialog).getButton(AlertDialog.BUTTON_NEUTRAL)
            button.setOnClickListener {
                val current = mAdapter ?: return@setOnClickListener
                val isEditing = !current.isEditing()
                current.setEditing(isEditing)
                button.setText(if (isEditing) getEditingButtonLabel() else getNeutralButtonText())
            }
        }
        mDialog = alertDialog
    }

    @SuppressLint("NotifyDataSetChanged")
    open fun refresh() {
        mDialogView?.adapter?.notifyDataSetChanged()
    }

    protected abstract fun getTitleRes(): Int
    protected abstract fun getPositiveButtonText(): Int
    protected abstract fun getNeutralButtonText(): Int
    protected abstract fun getEditingButtonLabel(): Int
    protected abstract fun createAdapter(context: Context, dialog: PackageSelector): PackageAdapter<*>
    protected abstract fun onPositive(context: Context, launcher: ActivityResultLauncher<Any>?)
}
