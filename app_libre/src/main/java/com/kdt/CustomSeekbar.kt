package com.kdt

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.widget.SeekBar
import org.libre.launcher.R
import org.libre.launcher.utils.M3ExpressiveSlider

/**
 * SeekBar with support for minimum values and step increments.
 */
@SuppressLint("AppCompatCustomView")
class CustomSeekbar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.seekBarStyle
) : SeekBar(context, attrs, defStyleAttr) {

    private var mMin: Int = 0
    private var mIncrement: Int = 1
    private var mListener: OnSeekBarChangeListener? = null

    private val mInternalListener = object : OnSeekBarChangeListener {
        private var internalChanges = false
        private var previousProgress = 0

        override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
            if (internalChanges) return
            internalChanges = true

            val snapped = applyIncrement(progress + mMin)
            if (snapped != previousProgress) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                val listener = mListener
                if (listener != null) {
                    previousProgress = snapped
                    listener.onProgressChanged(seekBar, snapped, fromUser)
                }
            }

            setProgress(snapped)
            internalChanges = false
        }

        override fun onStartTrackingTouch(seekBar: SeekBar) {
            if (internalChanges) return
            mListener?.onStartTrackingTouch(seekBar)
        }

        override fun onStopTrackingTouch(seekBar: SeekBar) {
            if (internalChanges) return
            internalChanges = true
            setProgress(seekBar.progress)
            mListener?.onStopTrackingTouch(seekBar)
            internalChanges = false
        }
    }

    init {
        setup(attrs)
    }

    fun setIncrement(increment: Int) {
        mIncrement = increment
    }

    fun setRange(min: Int, max: Int) {
        mMin = min
        setMax(max - min)
    }

    @Synchronized
    override fun setProgress(progress: Int) {
        super.setProgress(applyIncrement(progress - mMin))
    }

    override fun setProgress(progress: Int, animate: Boolean) {
        super.setProgress(applyIncrement(progress - mMin), animate)
    }

    @Synchronized
    override fun getProgress(): Int {
        return applyIncrement(super.getProgress() + mMin)
    }

    @Synchronized
    override fun setMin(min: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            super.setMin(0)
        }
        mMin = min
    }

    override fun setOnSeekBarChangeListener(l: OnSeekBarChangeListener?) {
        mListener = l
    }

    fun setup(attrs: AttributeSet?) {
        M3ExpressiveSlider.apply(this)

        val attributes = context.obtainStyledAttributes(attrs, R.styleable.CustomSeekbar)
        try {
            setIncrement(attributes.getInt(R.styleable.CustomSeekbar_seekBarIncrement, 1))
            val min = attributes.getInt(R.styleable.CustomSeekbar_android_min, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                super.setMin(0)
            }
            setRange(min, super.getMax())
        } finally {
            attributes.recycle()
        }

        // Force thumb refresh when initial raw progress is 0
        if (super.getProgress() == 0) {
            super.setProgress(1)
            post {
                super.setProgress((super.getProgress() - 1).coerceAtLeast(0))
                post { super.setOnSeekBarChangeListener(mInternalListener) }
            }
        } else {
            super.setOnSeekBarChangeListener(mInternalListener)
        }
    }

    private fun applyIncrement(progress: Int): Int {
        if (mIncrement < 1) return progress
        return (progress / mIncrement) * mIncrement
    }
}
