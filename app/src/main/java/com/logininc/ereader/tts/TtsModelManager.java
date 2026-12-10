package com.logininc.ereader.tts;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Manages on-demand downloading, safe {@code .tar.bz2} extraction (with zip-slip protection),
 * atomic installation, status inspection, and removal of the Kokoro neural TTS model.
 */
public final class TtsModelManager {

    private static final String TAG = "TtsModelManager";
    private static final String TTS_ROOT_DIR = "tts";
    private static final String MODEL_DIR_NAME = "kokoro";
    private static final String STAGING_DIR_NAME = "kokoro_staging";
    private static final String ARCHIVE_PART_NAME = "kokoro.tar.bz2.part";
    private static final String READY_MARKER_NAME = ".ready";

    public static final String FILE_MODEL_ONNX = "model.int8.onnx";
    public static final String FILE_VOICES_BIN = "voices.bin";
    public static final String FILE_TOKENS_TXT = "tokens.txt";
    public static final String DIR_ESPEAK_DATA = "espeak-ng-data";

    private static final long PROGRESS_CALLBACK_INTERVAL_MS = 100L;

    public enum Phase {
        DOWNLOADING,
        EXTRACTING,
        COMPLETED,
        CANCELLED,
        ERROR
    }

    public interface DownloadListener {
        void onProgress(long processedBytes, long totalBytes, @NonNull Phase phase);

        void onCompleted(@NonNull File modelDir);

        void onCancelled();

        void onError(@NonNull String message);
    }

    private static final ExecutorService DOWNLOAD_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tts-model-download");
        t.setDaemon(true);
        return t;
    });

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean DOWNLOADING = new AtomicBoolean(false);
    private static final AtomicBoolean CANCEL_REQUESTED = new AtomicBoolean(false);
    private static final AtomicReference<Call> ACTIVE_CALL = new AtomicReference<>();

    private static volatile OkHttpClient httpClient;

    private TtsModelManager() {
    }

    @NonNull
    private static OkHttpClient getHttpClient() {
        OkHttpClient client = httpClient;
        if (client == null) {
            synchronized (TtsModelManager.class) {
                client = httpClient;
                if (client == null) {
                    client = new OkHttpClient.Builder()
                            .connectTimeout(30, TimeUnit.SECONDS)
                            .readTimeout(60, TimeUnit.SECONDS)
                            .followRedirects(true)
                            .followSslRedirects(true)
                            .build();
                    httpClient = client;
                }
            }
        }
        return client;
    }

    @NonNull
    public static File getModelDir(@NonNull Context context) {
        return new File(new File(context.getApplicationContext().getFilesDir(), TTS_ROOT_DIR), MODEL_DIR_NAME);
    }

    @NonNull
    private static File getTtsRootDir(@NonNull Context context) {
        return new File(context.getApplicationContext().getFilesDir(), TTS_ROOT_DIR);
    }

    public static boolean isModelReady(@NonNull Context context) {
        return isModelDirValid(getModelDir(context));
    }

    static boolean isModelDirValid(@NonNull File modelDir) {
        if (!modelDir.isDirectory()) {
            return false;
        }
        File ready = new File(modelDir, READY_MARKER_NAME);
        File model = new File(modelDir, FILE_MODEL_ONNX);
        File voices = new File(modelDir, FILE_VOICES_BIN);
        File tokens = new File(modelDir, FILE_TOKENS_TXT);
        File espeak = new File(modelDir, DIR_ESPEAK_DATA);
        return ready.isFile()
                && model.isFile() && model.length() > 1024L
                && voices.isFile() && voices.length() > 1024L
                && tokens.isFile() && tokens.length() > 16L
                && espeak.isDirectory() && hasFiles(espeak);
    }

    private static boolean hasFiles(@NonNull File dir) {
        String[] children = dir.list();
        return children != null && children.length > 0;
    }

    public static long getModelSizeBytes(@NonNull Context context) {
        File dir = getModelDir(context);
        if (!dir.exists()) {
            return 0L;
        }
        return computeDirectorySize(dir);
    }

    public static boolean isDownloading() {
        return DOWNLOADING.get();
    }

    public static void cancelDownload() {
        CANCEL_REQUESTED.set(true);
        Call call = ACTIVE_CALL.getAndSet(null);
        if (call != null) {
            call.cancel();
        }
    }

    public static boolean deleteModel(@NonNull Context context) {
        cancelDownload();
        File root = getTtsRootDir(context);
        File modelDir = new File(root, MODEL_DIR_NAME);
        File stagingDir = new File(root, STAGING_DIR_NAME);
        File partFile = new File(root, ARCHIVE_PART_NAME);
        boolean ok = deleteRecursive(modelDir);
        deleteRecursive(stagingDir);
        //noinspection ResultOfMethodCallIgnored
        partFile.delete();
        return ok;
    }

    /**
     * Downloads and extracts the Kokoro multi-lang int8 model asynchronously.
     * All {@link DownloadListener} callbacks are delivered on the main thread.
     */
    public static void downloadModel(@NonNull Context context, @NonNull DownloadListener listener) {
        final Context appContext = context.getApplicationContext();
        if (isModelReady(appContext)) {
            MAIN_HANDLER.post(() -> listener.onCompleted(getModelDir(appContext)));
            return;
        }
        if (!DOWNLOADING.compareAndSet(false, true)) {
            MAIN_HANDLER.post(() -> listener.onError("Download already in progress"));
            return;
        }
        CANCEL_REQUESTED.set(false);

        DOWNLOAD_EXECUTOR.execute(() -> {
            File rootDir = getTtsRootDir(appContext);
            File partFile = new File(rootDir, ARCHIVE_PART_NAME);
            File stagingDir = new File(rootDir, STAGING_DIR_NAME);
            File targetDir = new File(rootDir, MODEL_DIR_NAME);
            try {
                if (!rootDir.exists() && !rootDir.mkdirs()) {
                    throw new IOException("Cannot create TTS storage directory");
                }
                deleteRecursive(stagingDir);
                //noinspection ResultOfMethodCallIgnored
                partFile.delete();

                downloadArchive(TtsVoiceCatalog.MODEL_DOWNLOAD_URL, partFile, listener);
                if (CANCEL_REQUESTED.get()) {
                    cleanupTemp(partFile, stagingDir);
                    MAIN_HANDLER.post(listener::onCancelled);
                    return;
                }

                extractTarBz2Safely(partFile, stagingDir, listener);
                if (CANCEL_REQUESTED.get()) {
                    cleanupTemp(partFile, stagingDir);
                    MAIN_HANDLER.post(listener::onCancelled);
                    return;
                }

                File readyMarker = new File(stagingDir, READY_MARKER_NAME);
                try (FileOutputStream markerOut = new FileOutputStream(readyMarker)) {
                    markerOut.write(TtsVoiceCatalog.MODEL_VERSION.getBytes(StandardCharsets.UTF_8));
                }

                if (!isModelDirValid(stagingDir)) {
                    throw new IOException("Extracted model archive is missing required files");
                }

                if (targetDir.exists()) {
                    deleteRecursive(targetDir);
                }
                if (!stagingDir.renameTo(targetDir)) {
                    throw new IOException("Failed to finalize model installation");
                }
                //noinspection ResultOfMethodCallIgnored
                partFile.delete();

                MAIN_HANDLER.post(() -> {
                    listener.onProgress(TtsVoiceCatalog.MODEL_APPROX_SIZE_BYTES,
                            TtsVoiceCatalog.MODEL_APPROX_SIZE_BYTES, Phase.COMPLETED);
                    listener.onCompleted(targetDir);
                });
            } catch (CancelledException cancelled) {
                cleanupTemp(partFile, stagingDir);
                MAIN_HANDLER.post(listener::onCancelled);
            } catch (Exception e) {
                Log.e(TAG, "Failed to download/install Kokoro TTS model", e);
                cleanupTemp(partFile, stagingDir);
                String msg = e.getMessage() != null && !e.getMessage().isEmpty()
                        ? e.getMessage()
                        : "Model download failed";
                MAIN_HANDLER.post(() -> listener.onError(msg));
            } finally {
                ACTIVE_CALL.set(null);
                DOWNLOADING.set(false);
            }
        });
    }

    private static void downloadArchive(
            @NonNull String url,
            @NonNull File outputFile,
            @NonNull DownloadListener listener
    ) throws IOException {
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", "EReader-Android")
                .build();
        Call call = getHttpClient().newCall(request);
        ACTIVE_CALL.set(call);

        try (Response response = call.execute()) {
            if (!response.isSuccessful()) {
                throw new IOException("HTTP " + response.code() + " downloading model");
            }
            ResponseBody body = response.body();
            if (body == null) {
                throw new IOException("Empty response body");
            }
            long totalBytes = body.contentLength() > 0
                    ? body.contentLength()
                    : TtsVoiceCatalog.MODEL_APPROX_SIZE_BYTES;

            long downloaded = 0L;
            long lastNotifyTime = 0L;
            MAIN_HANDLER.post(() -> listener.onProgress(0L, totalBytes, Phase.DOWNLOADING));

            byte[] buffer = new byte[32 * 1024];
            try (InputStream in = body.byteStream();
                 FileOutputStream out = new FileOutputStream(outputFile)) {
                int read;
                while ((read = in.read(buffer)) != -1) {
                    if (CANCEL_REQUESTED.get()) {
                        throw new CancelledException();
                    }
                    out.write(buffer, 0, read);
                    downloaded += read;
                    long now = System.currentTimeMillis();
                    if (now - lastNotifyTime >= PROGRESS_CALLBACK_INTERVAL_MS) {
                        lastNotifyTime = now;
                        final long snap = downloaded;
                        MAIN_HANDLER.post(() -> listener.onProgress(snap, totalBytes, Phase.DOWNLOADING));
                    }
                }
                out.flush();
            }
            final long finalDownloaded = downloaded;
            MAIN_HANDLER.post(() -> listener.onProgress(finalDownloaded, totalBytes, Phase.DOWNLOADING));
        } catch (IOException e) {
            if (CANCEL_REQUESTED.get()) {
                throw new CancelledException();
            }
            throw e;
        }
    }

    static void extractTarBz2Safely(
            @NonNull File archiveFile,
            @NonNull File destDir,
            @Nullable DownloadListener listener
    ) throws IOException {
        if (!destDir.exists() && !destDir.mkdirs()) {
            throw new IOException("Cannot create staging directory");
        }
        String canonicalDestPrefix = destDir.getCanonicalPath() + File.separator;
        long totalCompressed = Math.max(1L, archiveFile.length());
        long lastNotifyTime = 0L;

        if (listener != null) {
            MAIN_HANDLER.post(() -> listener.onProgress(0L, totalCompressed, Phase.EXTRACTING));
        }

        byte[] buffer = new byte[32 * 1024];
        try (CountingFileInputStream countingIn = new CountingFileInputStream(archiveFile);
             BufferedInputStream bufferedIn = new BufferedInputStream(countingIn, 64 * 1024);
             BZip2CompressorInputStream bzIn = new BZip2CompressorInputStream(bufferedIn, true);
             TarArchiveInputStream tarIn = new TarArchiveInputStream(bzIn)) {

            TarArchiveEntry entry;
            while ((entry = tarIn.getNextEntry()) != null) {
                if (CANCEL_REQUESTED.get()) {
                    throw new CancelledException();
                }
                // Skip symlinks / hardlinks / special device entries for security
                if (entry.isSymbolicLink() || entry.isLink()) {
                    continue;
                }
                String relativeName = stripTopLevelDir(entry.getName());
                if (relativeName.isEmpty()) {
                    continue;
                }
                File outFile = new File(destDir, relativeName);
                String canonicalOut = outFile.getCanonicalPath();
                if (!canonicalOut.startsWith(canonicalDestPrefix)) {
                    throw new IOException("Blocked path traversal entry in archive: " + entry.getName());
                }

                if (entry.isDirectory()) {
                    if (!outFile.exists() && !outFile.mkdirs()) {
                        throw new IOException("Failed to create directory: " + relativeName);
                    }
                } else if (entry.isFile()) {
                    File parent = outFile.getParentFile();
                    if (parent != null && !parent.exists() && !parent.mkdirs()) {
                        throw new IOException("Failed to create parent directory: " + parent.getName());
                    }
                    try (FileOutputStream out = new FileOutputStream(outFile)) {
                        int read;
                        while ((read = tarIn.read(buffer)) != -1) {
                            if (CANCEL_REQUESTED.get()) {
                                throw new CancelledException();
                            }
                            out.write(buffer, 0, read);
                        }
                    }
                }

                if (listener != null) {
                    long now = System.currentTimeMillis();
                    if (now - lastNotifyTime >= PROGRESS_CALLBACK_INTERVAL_MS) {
                        lastNotifyTime = now;
                        final long processed = Math.min(totalCompressed, countingIn.getBytesRead());
                        MAIN_HANDLER.post(() -> listener.onProgress(processed, totalCompressed, Phase.EXTRACTING));
                    }
                }
            }
        }
    }

    @NonNull
    static String stripTopLevelDir(@Nullable String rawEntryName) {
        if (rawEntryName == null) {
            return "";
        }
        String normalized = rawEntryName.replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        int slash = normalized.indexOf('/');
        if (slash < 0) {
            return "";
        }
        String remainder = normalized.substring(slash + 1);
        while (remainder.endsWith("/")) {
            remainder = remainder.substring(0, remainder.length() - 1);
        }
        return remainder;
    }

    private static void cleanupTemp(@NonNull File partFile, @NonNull File stagingDir) {
        //noinspection ResultOfMethodCallIgnored
        partFile.delete();
        deleteRecursive(stagingDir);
    }

    private static long computeDirectorySize(@NonNull File file) {
        if (file.isFile()) {
            return file.length();
        }
        File[] children = file.listFiles();
        if (children == null) {
            return 0L;
        }
        long sum = 0L;
        for (File child : children) {
            sum += computeDirectorySize(child);
        }
        return sum;
    }

    private static boolean deleteRecursive(@NonNull File file) {
        if (!file.exists()) {
            return true;
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursive(child);
                }
            }
        }
        return file.delete();
    }

    private static final class CancelledException extends IOException {
    }

    private static final class CountingFileInputStream extends FileInputStream {
        private long bytesRead = 0L;

        CountingFileInputStream(@NonNull File file) throws IOException {
            super(file);
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) {
                bytesRead++;
            }
            return b;
        }

        @Override
        public int read(@NonNull byte[] b, int off, int len) throws IOException {
            int count = super.read(b, off, len);
            if (count > 0) {
                bytesRead += count;
            }
            return count;
        }

        long getBytesRead() {
            return bytesRead;
        }
    }
}
