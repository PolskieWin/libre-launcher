package org.libre.launcher.prefs

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.SeekBar
import android.widget.TextView
import androidx.preference.PreferenceViewHolder
import androidx.preference.SeekBarPreference
import org.libre.launcher.R
import org.libre.launcher.utils.M3ExpressiveSlider
import org.libre.launcher.utils.ThemeColors

class CustomSeekBarPreference @SuppressLint("PrivateResource") @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = R.attr.seekBarPreferenceStyle,
    defStyleRes: Int = 0
) : SeekBarPreference(context, attrs, defStyleAttr, defStyleRes) {

    fun interface OnRowClickListener {
        fun onRowClick(preference: CustomSeekBarPreference)
    }

    private var mSuffix: String = ""
    private var mMin: Int = 0
    private var mTextView: TextView? = null
    private val mIncrement: Int
    private var mRowClickListener: OnRowClickListener? = null

    init {
        val a = context.obtainStyledAttributes(
            attrs, R.styleable.SeekBarPreference, defStyleAttr, defStyleRes
        )
        try {
            mMin = a.getInt(R.styleable.SeekBarPreference_min, 0)
            mIncrement = a.getInt(R.styleable.SeekBarPreference_seekBarIncrement, 0)
        } finally {
            a.recycle()
        }
    }

    override fun setMin(min: Int) {
        super.setMin(min)
        if (min != mMin) mMin = min
    }

    private fun snapToIncrement(rawProgress: Int): Int {
        val step = seekBarIncrement
        if (step <= 0) return rawProgress
        return ((rawProgress + mMin) / step) * step - mMin
    }

    override fun onBindViewHolder(view: PreferenceViewHolder) {
        super.onBindViewHolder(view)
        val titleTextView = view.findViewById(android.R.id.title) as? TextView
        titleTextView?.setTextColor(ThemeColors.onSurface(titleTextView.context))

        view.itemView.isClickable = mRowClickListener != null
        view.itemView.setOnClickListener(
            mRowClickListener?.let { listener -> View.OnClickListener { listener.onRowClick(this) } }
        )

        val valueView = view.findViewById(R.id.seekbar_value) as? TextView
        mTextView = valueView
        valueView?.textAlignment = View.TEXT_ALIGNMENT_TEXT_START

        val seekBar = view.findViewById(R.id.seekbar) as? SeekBar
        if (seekBar != null) {
            M3ExpressiveSlider.apply(seekBar)
            seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        seekBar.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    val snapped = snapToIncrement(progress)
                    mTextView?.text = (snapped + mMin).toString()
                    updateTextViewWithSuffix()
                }

                override fun onStartTrackingTouch(seekBar: SeekBar) {}

                override fun onStopTrackingTouch(seekBar: SeekBar) {
                    val snapped = snapToIncrement(seekBar.progress)
                    value = snapped + mMin
                    updateTextViewWithSuffix()
                }
            })
        }

        updateTextViewWithSuffix()
    }

    fun setOnRowClickListener(listener: OnRowClickListener?) {
        mRowClickListener = listener
        notifyChanged()
    }

    fun getMinValue(): Int = mMin

    fun setSuffix(suffix: String) {
        mSuffix = suffix
    }

    fun setRange(min: Int, max: Int) {
        setMin(min)
        setMaxKeepIncrement(max)
    }

    fun setMaxKeepIncrement(max: Int) {
        super.setMax(max)
        seekBarIncrement = mIncrement
    }

    private fun updateTextViewWithSuffix() {
        val tv = mTextView ?: return
        val text = tv.text?.toString() ?: ""
        if (!text.endsWith(mSuffix)) {
            tv.text = "$text$mSuffix"
        }
    }
}
