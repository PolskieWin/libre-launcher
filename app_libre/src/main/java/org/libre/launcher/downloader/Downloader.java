package org.libre.launcher.downloader;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.kdt.mcgui.ProgressLayout;

import android.util.Log;

import org.libre.launcher.Tools;
import org.libre.launcher.prefs.LauncherPreferences;
import org.libre.launcher.tasks.SpeedCalculator;
import org.libre.launcher.utils.DownloadUtils;
import org.libre.launcher.utils.HashUtils;
import org.libre.launcher.RustDownloader;
import org.libre.launcher.RustVerifier;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.libre.launcher.R;
import org.libre.launcher.utils.FileUtils;

public class Downloader {
    private static final double ONE_MEGABYTE = (1024d * 1024d);
    private static final ThreadLocal<byte[]> sThreadLocalBuffer = new ThreadLocal<>();
    public static File getPartFileDir() {
        return new File(Tools.DIR_GAME_HOME != null ? Tools.DIR_GAME_HOME : "", "partfiles");
    }
    protected static File sPartFileDir = getPartFileDir();
    private final String mProgressKey;
    private final AtomicReference<IOException> mThreadException = new AtomicReference<>();
    private final AtomicInteger mDownloadedFileCounter = new AtomicInteger();
    private final AtomicLong mDownloadedSizeCounter = new AtomicLong();
    private final AtomicLong mInternetUsageCounter = new AtomicLong();
    private final AtomicBoolean mUseSizeProgress = new AtomicBoolean(true);
    private final SpeedCalculator mSpeedCalculator = new SpeedCalculator();
    private ExecutorService mDownloadService;
    private ExecutorService mVerifyService;

    public Downloader(String mProgressKey) {
        this.mProgressKey = mProgressKey;
    }

    protected void runDownloads(ArrayList<? extends TaskMetadata> downloads) throws IOException, InterruptedException {
        sPartFileDir = getPartFileDir();
        FileUtils.ensureDirectory(sPartFileDir);
        insertMetadata(downloads);
        try {
            performDownloads(downloads);
        } catch (IOException | InterruptedException e) {
            if (mDownloadService != null) mDownloadService.shutdownNow();
            if (mVerifyService != null) mVerifyService.shutdownNow();
            throw e;
        }
    }

    private void performDownloads(ArrayList<? extends TaskMetadata> metadata) throws IOException, InterruptedException {
        if (metadata.isEmpty()) return;
        if (RustDownloader.tryAcquireBatch()) {
            ArrayList<TaskMetadata> fallback = performDownloadsRust(metadata);
            if (fallback == null || fallback.isEmpty()) return;
            performDownloadsJava(fallback);
            return;
        }
        performDownloadsJava(metadata);
    }

    private ArrayList<TaskMetadata> performDownloadsRust(ArrayList<? extends TaskMetadata> metadata) throws InterruptedException {
        long totalSize = 0;
        long preVerifiedSize = 0;
        int preVerifiedCount = 0;
        int totalCount = metadata.size();
        boolean verifyFiles = LauncherPreferences.PREF_VERIFY_FILES;
        boolean rapidStart = LauncherPreferences.PREF_RAPID_START;

        JsonArray manifest = new JsonArray();
        HashSet<String> queuedDests = new HashSet<>();
        ArrayList<TaskMetadata> rustItems = new ArrayList<>();
        ArrayList<TaskMetadata> remaining = new ArrayList<>();

        // Batch-verify all existing hashed files in parallel via Rust (rayon + sha1/sha2).
        boolean[] preVerified = new boolean[metadata.size()];
        boolean rustPreVerifyOk = false;
        if (verifyFiles && !rapidStart && RustVerifier.isAvailable()) {
            ArrayList<Integer> candIndices = new ArrayList<>();
            ArrayList<String> candPaths = new ArrayList<>();
            ArrayList<String> candHashes = new ArrayList<>();
            ArrayList<String> candAlgos = new ArrayList<>();
            for (int i = 0; i < metadata.size(); i++) {
                TaskMetadata item = metadata.get(i);
                File local = item.path;
                if (local == null || !local.exists()) continue;
                if (item.size != -1 && local.length() != item.size) continue;
                String sha512 = item.sha512Hash;
                String sha1 = item.sha1Hash;
                if (sha512 != null && !sha512.isEmpty()) {
                    candIndices.add(i);
                    candPaths.add(local.getAbsolutePath());
                    candHashes.add(sha512);
                    candAlgos.add("sha512");
                } else if (sha1 != null && !sha1.isEmpty()) {
                    candIndices.add(i);
                    candPaths.add(local.getAbsolutePath());
                    candHashes.add(sha1);
                    candAlgos.add("sha1");
                }
            }
            if (!candPaths.isEmpty()) {
                int[] failed = RustVerifier.verifyBatch(
                        candPaths.toArray(new String[0]),
                        candHashes.toArray(new String[0]),
                        candAlgos.toArray(new String[0])
                );
                if (failed != null) {
                    rustPreVerifyOk = true;
                    boolean[] candFailed = new boolean[candPaths.size()];
                    for (int idx : failed) {
                        if (idx >= 0 && idx < candFailed.length) candFailed[idx] = true;
                    }
                    for (int j = 0; j < candIndices.size(); j++) {
                        if (!candFailed[j]) {
                            preVerified[candIndices.get(j)] = true;
                        }
                    }
                }
            }
        }

        try {
            for (int i = 0; i < metadata.size(); i++) {
                TaskMetadata item = metadata.get(i);
                if (item.size > 0) totalSize += item.size;
                if (preVerified[i]) {
                    preVerifiedCount++;
                    if (item.size > 0) preVerifiedSize += item.size;
                    continue;
                }
                File local = item.path;
                boolean exists = local != null && local.exists();
                if (exists) {
                    if (!verifyFiles || (rapidStart && item.size != -1 && local.length() == item.size)) {
                        preVerifiedCount++;
                        if (item.size > 0) preVerifiedSize += item.size;
                        continue;
                    }
                    boolean hasSha1 = item.sha1Hash != null && !item.sha1Hash.isEmpty();
                    boolean hasSha512 = item.sha512Hash != null && !item.sha512Hash.isEmpty();
                    if (!hasSha1 && hasSha512 && !rustPreVerifyOk) {
                        try {
                            if (HashUtils.compareSHA512(local, item.sha512Hash)) {
                                preVerifiedCount++;
                                if (item.size > 0) preVerifiedSize += item.size;
                                continue;
                            }
                        } catch (IOException ignored) {}
                    } else if (!hasSha1 && !hasSha512 && item.size != -1 && local.length() == item.size) {
                        preVerifiedCount++;
                        preVerifiedSize += item.size;
                        continue;
                    }
                }
                if (item.url == null || item.path == null) {
                    remaining.add(item);
                    continue;
                }
                String destPath = item.path.getAbsolutePath();
                if (queuedDests.add(destPath)) {
                    JsonObject obj = new JsonObject();
                    obj.addProperty("url", RustDownloader.normalizeUrl(item.url.toString()));
                    obj.addProperty("dest", destPath);
                    if (verifyFiles && item.sha1Hash != null && !item.sha1Hash.isEmpty()) {
                        obj.addProperty("sha1", item.sha1Hash);
                    }
                    manifest.add(obj);
                }
                rustItems.add(item);
            }

            if (rustItems.isEmpty()) {
                return remaining;
            }

            final double totalMegabytes = totalSize / ONE_MEGABYTE;
            final boolean sizeCounter = mUseSizeProgress.get() && totalMegabytes > 0;
            final long baseSize = preVerifiedSize;
            final int baseCount = preVerifiedCount;
            final AtomicBoolean running = new AtomicBoolean(true);
            final Thread ownerThread = Thread.currentThread();
            final long batchStartMs = System.currentTimeMillis() - 1000L;

            mInternetUsageCounter.set(0);
            mSpeedCalculator.reset();
            RustDownloader.resetProgress();

            Thread progressThread = new Thread(() -> {
                while (running.get()) {
                    if (ownerThread.isInterrupted()) {
                        RustDownloader.cancelBatch();
                        break;
                    }
                    long rustBytes = RustDownloader.getProgressBytes();
                    int rustDone = RustDownloader.getCompletedFiles();
                    mInternetUsageCounter.set(rustBytes);
                    mDownloadedSizeCounter.set(baseSize + rustBytes);
                    mDownloadedFileCounter.set(baseCount + rustDone);
                    if (sizeCounter) reportSizeProgress(totalMegabytes);
                    else reportCountProgress(R.string.newerdl_downloading_files_count, totalCount);
                    try {
                        Thread.sleep(50);
                    } catch (InterruptedException ignored) {
                        break;
                    }
                }
            }, "rust-dl-progress");
            progressThread.setDaemon(true);
            progressThread.start();

            int failedCount;
            try {
                failedCount = RustDownloader.downloadBatch(manifest.toString(), 12);
            } finally {
                running.set(false);
                progressThread.interrupt();
                try {
                    progressThread.join(250);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }

            if (Thread.interrupted() || failedCount == -5) {
                RustDownloader.cancelBatch();
                throw new InterruptedException("Download cancelled");
            }

            if (failedCount != 0) {
                Log.w("Downloader", "RustDownloader returned " + failedCount + ", falling back to Java for unfinished items");
            }

            boolean[] postNeedsFallback = new boolean[rustItems.size()];
            ArrayList<Integer> postVerifyIdx = new ArrayList<>();
            ArrayList<String> postPaths = new ArrayList<>();
            ArrayList<String> postHashes = new ArrayList<>();
            ArrayList<String> postAlgos = new ArrayList<>();

            for (int i = 0; i < rustItems.size(); i++) {
                TaskMetadata item = rustItems.get(i);
                boolean needsFallback = !item.path.exists();
                if (!needsFallback && item.size != -1 && item.path.length() != item.size) {
                    needsFallback = true;
                }
                if (!needsFallback && verifyFiles && item.sha512Hash != null && !item.sha512Hash.isEmpty()) {
                    postVerifyIdx.add(i);
                    postPaths.add(item.path.getAbsolutePath());
                    postHashes.add(item.sha512Hash);
                    postAlgos.add("sha512");
                } else if (!needsFallback && failedCount != 0 && verifyFiles && item.sha1Hash != null && !item.sha1Hash.isEmpty()) {
                    postVerifyIdx.add(i);
                    postPaths.add(item.path.getAbsolutePath());
                    postHashes.add(item.sha1Hash);
                    postAlgos.add("sha1");
                } else if (!needsFallback && failedCount != 0
                        && (item.sha1Hash == null || item.sha1Hash.isEmpty())
                        && (item.sha512Hash == null || item.sha512Hash.isEmpty())
                        && item.size == -1
                        && item.path.lastModified() < batchStartMs) {
                    needsFallback = true;
                }
                postNeedsFallback[i] = needsFallback;
            }

            if (!postPaths.isEmpty()) {
                int[] failedPost = RustVerifier.isAvailable()
                        ? RustVerifier.verifyBatch(
                                postPaths.toArray(new String[0]),
                                postHashes.toArray(new String[0]),
                                postAlgos.toArray(new String[0]))
                        : null;
                if (failedPost != null) {
                    for (int fIdx : failedPost) {
                        if (fIdx >= 0 && fIdx < postVerifyIdx.size()) {
                            postNeedsFallback[postVerifyIdx.get(fIdx)] = true;
                        }
                    }
                } else {
                    for (int j = 0; j < postVerifyIdx.size(); j++) {
                        int itemIdx = postVerifyIdx.get(j);
                        TaskMetadata item = rustItems.get(itemIdx);
                        try {
                            boolean ok = "sha512".equals(postAlgos.get(j))
                                    ? HashUtils.compareSHA512(item.path, postHashes.get(j))
                                    : HashUtils.compareSHA1(item.path, postHashes.get(j));
                            if (!ok) postNeedsFallback[itemIdx] = true;
                        } catch (IOException e) {
                            postNeedsFallback[itemIdx] = true;
                        }
                    }
                }
            }

            for (int i = 0; i < rustItems.size(); i++) {
                if (postNeedsFallback[i]) remaining.add(rustItems.get(i));
            }
            return remaining;
        } finally {
            RustDownloader.releaseBatch();
        }
    }

    private void performDownloadsJava(ArrayList<? extends TaskMetadata> metadata) throws IOException, InterruptedException {
        mThreadException.set(null);
        mDownloadedFileCounter.set(0);
        mDownloadedSizeCounter.set(0);
        mInternetUsageCounter.set(0);
        mSpeedCalculator.reset();
        mDownloadService = Executors.newFixedThreadPool(6);
        int verifyThreads = Math.max(2, Runtime.getRuntime().availableProcessors());
        mVerifyService = Executors.newFixedThreadPool(verifyThreads, r -> {
            Thread thread = new Thread(r);
            thread.setPriority(10);
            thread.setName("verify thread");
            return thread;
        });
        long totalSize = 0;
        int totalCount = metadata.size();
        boolean sizeCounter = mUseSizeProgress.get();
        boolean verifyFiles = LauncherPreferences.PREF_VERIFY_FILES;
        boolean rapidStart = LauncherPreferences.PREF_RAPID_START;
        boolean[] verifiedInRust = new boolean[totalCount];
        if (verifyFiles && !rapidStart && RustVerifier.isAvailable()) {
            ArrayList<Integer> candIndices = new ArrayList<>();
            ArrayList<String> candPaths = new ArrayList<>();
            ArrayList<String> candHashes = new ArrayList<>();
            ArrayList<String> candAlgos = new ArrayList<>();
            for (int i = 0; i < totalCount; i++) {
                TaskMetadata element = metadata.get(i);
                if (element.path == null || !element.path.exists()) continue;
                if (element.size != -1 && element.path.length() != element.size) continue;
                if (element.sha512Hash != null && !element.sha512Hash.isEmpty()) {
                    candIndices.add(i);
                    candPaths.add(element.path.getAbsolutePath());
                    candHashes.add(element.sha512Hash);
                    candAlgos.add("sha512");
                } else if (element.sha1Hash != null && !element.sha1Hash.isEmpty()) {
                    candIndices.add(i);
                    candPaths.add(element.path.getAbsolutePath());
                    candHashes.add(element.sha1Hash);
                    candAlgos.add("sha1");
                }
            }
            if (!candPaths.isEmpty()) {
                int[] failed = RustVerifier.verifyBatch(
                        candPaths.toArray(new String[0]),
                        candHashes.toArray(new String[0]),
                        candAlgos.toArray(new String[0])
                );
                if (failed != null) {
                    boolean[] candFailed = new boolean[candPaths.size()];
                    for (int idx : failed) {
                        if (idx >= 0 && idx < candFailed.length) candFailed[idx] = true;
                    }
                    for (int j = 0; j < candIndices.size(); j++) {
                        if (!candFailed[j]) verifiedInRust[candIndices.get(j)] = true;
                    }
                }
            }
        }
        for (int i = 0; i < totalCount; i++) {
            TaskMetadata element = metadata.get(i);
            if (element.size > 0) totalSize += element.size;
            if (verifiedInRust[i]) {
                if (element.size > 0) addSize(element.size);
                fileComplete();
            } else {
                mVerifyService.submit(new CheckFileOnDiskTask(element, this));
            }
        }
        double totalMegabytes = totalSize / ONE_MEGABYTE;
        while(mDownloadedFileCounter.get() < totalCount) {
            IOException exception = mThreadException.get();
            if(exception != null) throw exception;
            if(sizeCounter) reportSizeProgress(totalMegabytes);
            else reportCountProgress(R.string.newerdl_downloading_files_count, totalCount);
            Thread.sleep(33);
        }
        mDownloadService.shutdown();
        mVerifyService.shutdown();
        if(!mDownloadService.awaitTermination(100, TimeUnit.MILLISECONDS) ||
                !mVerifyService.awaitTermination(100, TimeUnit.MILLISECONDS)) {
            throw new RuntimeException("BUG! The file counter is wrong. Maybe. Send this to artDev.");
        }
    }

    private void insertMetadata(ArrayList<? extends TaskMetadata> metadata) throws IOException, InterruptedException {
        mThreadException.set(null);
        mDownloadedFileCounter.set(0);
        ArrayList<TaskMetadata> reducedList = new ArrayList<>();
        for(TaskMetadata element : metadata) {
            if(!CompleteMetadataTask.shouldCompleteMetadata(element)) continue;
            reducedList.add(element);
        }
        if(reducedList.isEmpty()) return;
        try (ExecutorService executorService = Executors.newFixedThreadPool(4)) {
            for(TaskMetadata element : reducedList) executorService.submit(new CompleteMetadataTask(element, this));
            executorService.shutdown();
            while (!executorService.awaitTermination(33, TimeUnit.MILLISECONDS)) {
                IOException exception = mThreadException.get();
                if(exception != null) throw exception;
                reportCountProgress(R.string.newerdl_inserting_metadata_count, reducedList.size());
            }
        }
    }

    private double getSpeed() {
        return mSpeedCalculator.feed(mInternetUsageCounter.get()) / ONE_MEGABYTE;
    }

    private void reportCountProgress(int resource, int total) {
        int downloadedCount = mDownloadedFileCounter.get();
        int progress = total > 0 ? Math.max(0, Math.min(100, (int) ((downloadedCount / (float) total) * 100f))) : 0;
        ProgressLayout.setProgress(mProgressKey, progress, resource,
                downloadedCount, total, getSpeed()
        );
    }

    private void reportSizeProgress(double totalMegabytes) {
        double downloadedMegabytes = mDownloadedSizeCounter.get() / ONE_MEGABYTE;
        int progress = totalMegabytes > 0d ? Math.max(0, Math.min(100, (int) (downloadedMegabytes / totalMegabytes * 100d))) : 0;
        ProgressLayout.setProgress(mProgressKey, progress, R.string.newerdl_downloading_files_size,
                downloadedMegabytes, totalMegabytes, getSpeed()
        );
    }

    protected void taskException(IOException e) {
        mThreadException.compareAndSet(null, e);
    }

    protected void disableSizeCounter() {
        mUseSizeProgress.lazySet(false);
    }

    protected void submitFileForDownload(TaskMetadata taskMetadata) {
        mDownloadService.submit(new DownloadFileTask(taskMetadata, this));
    }

    protected void submitFileForRecheck(TaskMetadata taskMetadata) {
        mVerifyService.submit(new CheckFileOnDiskTask(taskMetadata, this, true));
    }

    protected void fileComplete() {
        mDownloadedFileCounter.getAndIncrement();
    }

    protected void addSize(long bytes) {
        mDownloadedSizeCounter.getAndAdd(bytes);
    }

    private void copy(InputStream inputStream, OutputStream outputStream, BytesCopiedListener listener) throws IOException {
        byte[] buffer = getBuffer();
        int readLen;
        while((readLen = inputStream.read(buffer)) != -1) {
            outputStream.write(buffer, 0, readLen);
            if(listener != null) listener.onBytesCopied(readLen);
            mInternetUsageCounter.getAndAdd(readLen);
        }
    }

    private static HttpURLConnection openConnection(URL url) throws IOException {
        String raw = url.toString();
        String normalized = RustDownloader.normalizeUrl(raw);
        URL targetUrl = normalized.equals(raw) ? url : new URL(normalized);
        HttpURLConnection connection = (HttpURLConnection) targetUrl.openConnection();
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(15000);
        connection.setInstanceFollowRedirects(true);
        connection.setRequestProperty("User-Agent", DownloadUtils.USER_AGENT);
        connection.setDoInput(true);
        connection.setDoOutput(false);
        return connection;
    }

    protected void downloadToStream(HttpURLConnection connection, OutputStream outputStream, BytesCopiedListener listener) throws IOException {
        InputStream inputStream = connection.getInputStream();
        copy(inputStream, outputStream, listener);
    }

    protected String downloadString(URL url) throws IOException {
        HttpURLConnection connection = openConnection(url);
        int length = connection.getContentLength();
        if(length < 0) length = 32;
        try(ByteArrayOutputStream outputStream = new ByteArrayOutputStream(length)) {
            downloadToStream(connection, outputStream, null);
            return new String(outputStream.toByteArray(), StandardCharsets.UTF_8);
        }finally {
            connection.disconnect();
        }
    }

    protected void downloadFile(File file, URL url, BytesCopiedListener listener) throws IOException {
        HttpURLConnection connection = openConnection(url);
        if(Thread.interrupted()) throw new InterruptedIOException();
        try(FileOutputStream outputStream = new FileOutputStream(file)) {
            downloadToStream(connection, outputStream, listener);
        }finally {
            connection.disconnect();
        }
    }

    protected boolean tryContinueDownload(File file, long wantedLength, URL url, BytesCopiedListener listener) throws IOException {
        HttpURLConnection connection = openConnection(url);
        String range = String.format(Locale.ENGLISH,"bytes=%d-%d", file.length(), wantedLength-1);
        connection.setRequestProperty("Range", range);
        try {
            connection.connect();
            int responseCode = connection.getResponseCode();
            if(responseCode != 206) {
                return false;
            }
            if(Thread.interrupted()) throw new InterruptedIOException();
            try(FileOutputStream outputStream = new FileOutputStream(file, true)) {
                downloadToStream(connection, outputStream, listener);
                return true;
            }
        }finally {
            connection.disconnect();
        }
    }

    protected long getFileContentLength(URL url) throws IOException {
        HttpURLConnection connection = openConnection(url);

        connection.setConnectTimeout(2000);
        connection.setReadTimeout(2000);

        connection.setRequestMethod("HEAD");
        connection.connect();
        int response = connection.getResponseCode();
        if(response >= 400) {
            return -1;
        }else {
            return connection.getContentLength();
        }
    }

    public static byte[] getBuffer() {
        byte[] buffer = sThreadLocalBuffer.get();
        if(buffer == null) {
            buffer = new byte[8192];
            sThreadLocalBuffer.set(buffer);
        }
        return buffer;
    }

    public static double calculateCacheSizeMegabytes() {
        sPartFileDir = getPartFileDir();
        File[] files = Downloader.sPartFileDir.listFiles();
        if(files == null || files.length == 0) return 0;
        long usedSpace = 0;
        for(File f : files) {
            if(Thread.interrupted()) return -1;
            long fileLen = f.length();
            if(fileLen != -1) usedSpace += fileLen;
        }
        return usedSpace / ONE_MEGABYTE;
    }

    public static void clearCache() throws IOException {
        sPartFileDir = getPartFileDir();
        File[] files = Downloader.sPartFileDir.listFiles();
        if(files == null) return;
        for(File f : files) {
            if(f.isDirectory()) return;
            if(!f.delete()) throw new IOException("Failed to remove "+f.getName());
        }
    }
}
