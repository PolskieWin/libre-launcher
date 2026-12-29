package org.libre.launcher.tasks;

/**
 * A simple class to calculate the average Internet speed using a simple moving average.
 */
public class SpeedCalculator {
    private long mLastMillis;
    private long mLastBytes;
    private int mIndex;
    private final double[] mPreviousInputs;
    private double mSum;
    private double mLastAverage = 0d;

    public SpeedCalculator() {
        this(64);
    }

    public SpeedCalculator(int averageDepth) {
        mPreviousInputs = new double[averageDepth];
    }

    public synchronized void reset() {
        for (int i = 0; i < mPreviousInputs.length; i++) {
            mPreviousInputs[i] = 0d;
        }
        mSum = 0d;
        mIndex = 0;
        mLastMillis = 0L;
        mLastBytes = 0L;
        mLastAverage = 0d;
    }

    private double addToAverage(double speed) {
        mSum -= mPreviousInputs[mIndex];
        mSum += speed;
        mPreviousInputs[mIndex] = speed;
        if(++mIndex == mPreviousInputs.length) mIndex = 0;
        double dLength = mPreviousInputs.length;
        double avg = (mSum + (dLength / 2d)) / dLength;
        if (!Double.isFinite(avg) || avg < 0d) avg = 0d;
        mLastAverage = avg;
        return avg;
    }

    /**
     * Update the current amount of bytes downloaded.
     * @param bytes the new amount of bytes downloaded
     * @return the current download speed in bytes per second
     */
    public synchronized double feed(long bytes) {
        long millis = System.currentTimeMillis();
        if (mLastMillis == 0L) {
            mLastMillis = millis;
            mLastBytes = bytes;
            return 0d;
        }
        long deltaMillis = millis - mLastMillis;
        if (deltaMillis <= 0L) {
            return mLastAverage;
        }
        long deltaBytes = bytes - mLastBytes;
        mLastBytes = bytes;
        mLastMillis = millis;
        if (deltaBytes < 0L) {
            deltaBytes = 0L;
        }
        double speed = (double)deltaBytes / ((double)deltaMillis / 1000d);
        return addToAverage(speed);
    }
}
