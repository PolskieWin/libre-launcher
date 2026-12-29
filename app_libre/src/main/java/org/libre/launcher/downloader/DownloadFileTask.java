package org.libre.launcher.downloader;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;

import org.libre.launcher.utils.FileUtils;
import org.libre.launcher.utils.HashUtils;

public class DownloadFileTask extends DownloaderTask implements BytesCopiedListener {
    private long mBytesDownloaded = 0;
    private final File mPartFile;
    DownloadFileTask(TaskMetadata mMetadata, Downloader mHostDownloader) {
        super(mMetadata, mHostDownloader);
        String name = partFileName();
        mPartFile = new File(Downloader.sPartFileDir, name);
    }

    @Override
    protected void performTask() throws IOException {
        tryDownload(0, true);
        movePartFile();
        mDownloader.submitFileForRecheck(mMetadata);
    }

    private void performRetry(int attempt, boolean rangeAllowed) throws IOException{
        if (attempt >= 5) {
            throw new IOException("Download failed after retries: " + mMetadata.url);
        }
        long backoffMs = Math.min(4000L, 250L * (1L << attempt));
        try {
            Thread.sleep(backoffMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Download interrupted");
        }
        mDownloader.addSize(-mBytesDownloaded); // It will get readded again on next tryDownload() if range is allowed
        tryDownload(attempt + 1, rangeAllowed);
    }

    private String partFileName() {
        String path = mMetadata.path.getPath();
        String longHashBase = new StringBuilder(55 + path.length())
                .append(mMetadata.sha1Hash)
                .append(Long.toHexString(mMetadata.size))
                .append(path)
                .toString();
        String longHash = HashUtils.longHash(longHashBase);
        return new StringBuilder(33)
                .append(longHash)
                .append(".part")
                .toString();
    }

    private void movePartFile() throws IOException {
        File original = mMetadata.path;
        FileUtils.ensureParentDirectory(original);
        if(original.exists() && !original.delete())
            throw new IOException("Failed to delete original file");
        if(!mPartFile.renameTo(original)) {
            org.apache.commons.io.FileUtils.copyFile(mPartFile, original);
            if (!mPartFile.delete()) {
                mPartFile.deleteOnExit();
            }
        }
    }

    private void tryDownload(int attempt, boolean rangeAllowed) throws IOException {
        try {
            if(!mPartFile.exists() || !rangeAllowed || mMetadata.size <= 0) {
                if (mPartFile.exists() && mMetadata.size <= 0 && !mPartFile.delete()) {
                    throw new IOException("Failed to remove stale partfile");
                }
                mBytesDownloaded = 0;
                mDownloader.downloadFile(mPartFile, mMetadata.url, this);
            } else {
                long alreadyDownloaded = mPartFile.length();
                if (alreadyDownloaded <= 0 || alreadyDownloaded > mMetadata.size) {
                    if (alreadyDownloaded > mMetadata.size && !mPartFile.delete()) {
                        throw new IOException("Failed to remove oversized partfile");
                    }
                    mBytesDownloaded = 0;
                    mDownloader.downloadFile(mPartFile, mMetadata.url, this);
                    return;
                }
                mBytesDownloaded = alreadyDownloaded;
                mDownloader.addSize(alreadyDownloaded);
                if(alreadyDownloaded == mMetadata.size) return;
                rangeAllowed = mDownloader.tryContinueDownload(mPartFile, mMetadata.size, mMetadata.url, this);
                if(!rangeAllowed) performRetry(attempt, false);
            }
        } catch (SocketTimeoutException e) {
            if (attempt >= 5) throw e;
            performRetry(attempt, rangeAllowed);
        } catch (InterruptedIOException e) {
            if (Thread.currentThread().isInterrupted() || attempt >= 5) throw e;
            performRetry(attempt, rangeAllowed);
        } catch (IOException e) {
            if(attempt >= 5) throw e;
            performRetry(attempt, rangeAllowed);
        }
    }

    @Override
    public void onBytesCopied(int nbytes) {
        mBytesDownloaded += nbytes;
        mDownloader.addSize(nbytes);
    }
}
