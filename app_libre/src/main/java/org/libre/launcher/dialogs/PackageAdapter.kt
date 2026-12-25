package org.libre.launcher.dialogs

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import org.libre.launcher.R

abstract class PackageAdapter<T : RecyclerView.ViewHolder>(
    @JvmField protected val dialog: PackageSelector,
) : RecyclerView.Adapter<T>(), EditAdapter {

    private var mIsDeleting = false

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): T {
        val recyclableView = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_package_selector, parent, false)
        return abstractHolder(recyclableView)
    }

    abstract override fun onBindViewHolder(holder: T, position: Int)
    protected abstract fun abstractHolder(recyclableView: View): T

    @SuppressLint("NotifyDataSetChanged")
    override fun setEditing(editing: Boolean) {
        mIsDeleting = editing
        notifyDataSetChanged()
    }

    override fun isEditing(): Boolean = mIsDeleting

    abstract class AbstractHolder<T>(itemView: View) : RecyclerView.ViewHolder(itemView) {
        @JvmField protected val mNameTextView: TextView = itemView.findViewById(R.id.selector_view_name)
        @JvmField protected val mExtraNameTextView: TextView = itemView.findViewById(R.id.selector_view_ext_name)
        @JvmField protected val mSetDefaultButton: Button = itemView.findViewById(R.id.selector_view_setdefaultbtn)
        @JvmField protected val mDeleteButton: ImageButton = itemView.findViewById(R.id.selector_view_removebtn)
        @JvmField protected val mDefaultColors: ColorStateList = mExtraNameTextView.textColors
        @JvmField protected val mContext: Context = itemView.context

        abstract fun bind(entry: T?, pos: Int)
    }
}
