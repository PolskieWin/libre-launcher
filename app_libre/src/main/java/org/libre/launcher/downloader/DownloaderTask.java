package org.libre.launcher.downloader;

import android.util.Log;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;

public abstract class DownloaderTask implements Runnable {
    protected final TaskMetadata mMetadata;
    protected final Downloader mDownloader;

    protected DownloaderTask(TaskMetadata mMetadata, Downloader mHostDownloader) {
        this.mMetadata = mMetadata;
        this.mDownloader = mHostDownloader;
    }

    @Override
    public final void run() {
        try {
            performTask();
        } catch (SocketTimeoutException e) {
            mDownloader.taskException(e);
        } catch (InterruptedIOException e) {
            if (!Thread.currentThread().isInterrupted()) {
                mDownloader.taskException(e);
            }
        } catch (IOException e) {
            mDownloader.taskException(e);
        } catch (Throwable t) {
            if (t instanceof ThreadDeath) throw (ThreadDeath) t;
            Log.e("DownloaderTask", "Unexpected error in downloader task: " + mMetadata, t);
            mDownloader.taskException(new IOException("Download task failed: " + t.getMessage(), t));
        }
    }

    protected abstract void performTask() throws IOException;
}
