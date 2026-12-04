package com.logininc.ereader.util;

import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.IntentCompat;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Resolves, validates, and imports external {@code ACTION_VIEW} / {@code ACTION_SEND} files
 * (EPUB, PDF, M4B/audio), copying non-persistable provider streams into app-private storage.
 */
public final class ExternalFileImportHelper {

    public static final String MANAGED_MEDIA_DIR = "imported_media";

    private static final String TAG = "ExternalFileImport";
    private static final String[] KNOWN_EXTENSIONS = {
            ".epub", ".pdf", ".m4b", ".m4a", ".mp3", ".aac", ".ogg", ".opus", ".flac"
    };
    private static final int COPY_BUFFER_BYTES = 64 * 1024;
    private static final int MAX_SANITIZED_NAME_LEN = 96;

    private ExternalFileImportHelper() {
    }

    public static boolean isSupportedExternalFile(
            @Nullable String displayName,
            @Nullable String mimeType
    ) {
        return FileScanner.isEbookFile(displayName)
                || FileScanner.isAudioFile(displayName)
                || FileScanner.isEbookMime(mimeType)
                || M4BParser.isM4bOrAudioMime(mimeType);
    }

    @NonNull
    public static String inferExtension(
            @Nullable String displayName,
            @Nullable String mimeType
    ) {
        if (displayName != null) {
            String lower = displayName.trim().toLowerCase(Locale.ROOT);
            for (String ext : KNOWN_EXTENSIONS) {
                if (lower.endsWith(ext)) {
                    return ext;
                }
            }
        }
        if (mimeType != null) {
            String lowerMime = mimeType.trim().toLowerCase(Locale.ROOT);
            switch (lowerMime) {
                case "application/epub+zip":
                case "application/epub":
                    return ".epub";
                case "application/pdf":
                    return ".pdf";
                case "audio/x-m4b":
                case "audio/m4b":
                case "application/x-m4b":
                case "audio/mp4":
                case "audio/mp4a-latm":
                case "application/mp4":
                    return ".m4b";
                case "audio/mpeg":
                    return ".mp3";
                case "audio/ogg":
                case "audio/opus":
                    return ".ogg";
                case "audio/flac":
                    return ".flac";
                case "audio/aac":
                    return ".aac";
                default:
                    break;
            }
        }
        return "";
    }

    @NonNull
    public static String sniffExtensionFromHeader(@Nullable byte[] header, int length) {
        if (header == null || length <= 0) {
            return "";
        }
        if (length >= 5
                && header[0] == '%'
                && header[1] == 'P'
                && header[2] == 'D'
                && header[3] == 'F'
                && header[4] == '-') {
            return ".pdf";
        }
        if (length >= 4
                && header[0] == 0x50
                && header[1] == 0x4B
                && header[2] == 0x03
                && header[3] == 0x04) {
            return ".epub";
        }
        if (length >= 8
                && header[4] == 'f'
                && header[5] == 't'
                && header[6] == 'y'
                && header[7] == 'p') {
            return ".m4b";
        }
        return "";
    }

    @NonNull
    public static String sanitizeFileName(
            @Nullable String rawName,
            @NonNull String fallbackExtension
    ) {
        String name = rawName != null ? rawName.trim() : "";
        int lastSlash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (lastSlash >= 0 && lastSlash + 1 < name.length()) {
            name = name.substring(lastSlash + 1);
        } else if (lastSlash >= 0) {
            name = "";
        }

        name = name.replaceAll("[^a-zA-Z0-9._ -]", "_").trim();
        while (!name.isEmpty() && (name.charAt(0) == '.' || name.charAt(0) == ' ')) {
            name = name.substring(1).trim();
        }
        if (name.isEmpty()) {
            name = "document";
        }

        String normExt = fallbackExtension.trim().toLowerCase(Locale.ROOT);
        if (!normExt.isEmpty() && !normExt.startsWith(".")) {
            normExt = "." + normExt;
        }
        if (!normExt.isEmpty() && !name.toLowerCase(Locale.ROOT).endsWith(normExt)) {
            name = name + normExt;
        }

        if (name.length() > MAX_SANITIZED_NAME_LEN) {
            int dot = name.lastIndexOf('.');
            if (dot > 0 && dot < name.length() - 1) {
                String ext = name.substring(dot);
                int maxBase = Math.max(8, MAX_SANITIZED_NAME_LEN - ext.length());
                name = name.substring(0, Math.min(dot, maxBase)) + ext;
            } else {
                name = name.substring(0, MAX_SANITIZED_NAME_LEN);
            }
        }
        return name;
    }

    @NonNull
    public static String buildManagedFileName(
            @NonNull String sanitizedName,
            long sizeBytes,
            @NonNull String sourceUriString
    ) {
        String hashKey = sizeBytes > 0L
                ? sanitizedName.toLowerCase(Locale.ROOT) + "|" + sizeBytes
                : sourceUriString;
        long fnv = fnv1a64(hashKey);
        return String.format(Locale.ROOT, "%016x_%s", fnv, sanitizedName);
    }

    private static long fnv1a64(@NonNull String input) {
        byte[] bytes = input.getBytes(StandardCharsets.UTF_8);
        long hash = 0xcbf29ce484222325L;
        for (byte b : bytes) {
            hash ^= (b & 0xffL);
            hash *= 0x100000001b3L;
        }
        return hash;
    }

    @Nullable
    public static Uri extractIncomingUri(@Nullable Intent intent) {
        if (intent == null) {
            return null;
        }
        String action = intent.getAction();
        if (Intent.ACTION_SEND.equals(action)) {
            Uri streamUri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri.class);
            if (streamUri != null) {
                return streamUri;
            }
        }
        Uri data = intent.getData();
        if (data != null) {
            return data;
        }
        ClipData clip = intent.getClipData();
        if (clip != null && clip.getItemCount() > 0) {
            return clip.getItemAt(0).getUri();
        }
        return null;
    }

    public static long queryFileSize(@NonNull Context context, @NonNull Uri uri) {
        if ("file".equals(uri.getScheme()) && uri.getPath() != null) {
            File f = new File(uri.getPath());
            if (f.isFile()) {
                return f.length();
            }
        }
        try (Cursor cursor = context.getContentResolver().query(
                uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (idx >= 0 && !cursor.isNull(idx)) {
                    long size = cursor.getLong(idx);
                    if (size > 0L) {
                        return size;
                    }
                }
            }
        } catch (RuntimeException ignored) {
        }
        return -1L;
    }

    @NonNull
    public static String sniffExtensionFromUri(@NonNull Context context, @NonNull Uri uri) {
        try (InputStream is = context.getContentResolver().openInputStream(uri)) {
            if (is == null) {
                return "";
            }
            byte[] header = new byte[16];
            int totalRead = 0;
            while (totalRead < header.length) {
                int read = is.read(header, totalRead, header.length - totalRead);
                if (read < 0) {
                    break;
                }
                totalRead += read;
            }
            return sniffExtensionFromHeader(header, totalRead);
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Failed to sniff header for " + uri, e);
            return "";
        }
    }

    @Nullable
    public static Uri copyToManagedStorage(
            @NonNull Context context,
            @NonNull Uri sourceUri,
            @NonNull String displayName,
            long sizeBytes,
            @NonNull String extension
    ) {
        File dir = new File(context.getFilesDir(), MANAGED_MEDIA_DIR);
        if (!dir.exists() && !dir.mkdirs()) {
            return null;
        }
        String sanitized = sanitizeFileName(displayName, extension);
        File destFile = new File(dir, buildManagedFileName(sanitized, sizeBytes, sourceUri.toString()));
        if (destFile.exists() && destFile.length() > 0L && (sizeBytes <= 0L || destFile.length() == sizeBytes)) {
            return Uri.fromFile(destFile);
        }

        File tmpFile = new File(dir, destFile.getName() + ".tmp");
        ContentResolver resolver = context.getContentResolver();
        try (InputStream is = resolver.openInputStream(sourceUri)) {
            if (is == null) {
                return null;
            }
            try (FileOutputStream fos = new FileOutputStream(tmpFile)) {
                byte[] buffer = new byte[COPY_BUFFER_BYTES];
                int read;
                while ((read = is.read(buffer)) != -1) {
                    fos.write(buffer, 0, read);
                }
                fos.flush();
            }
            if (destFile.exists() && !destFile.delete()) {
                return null;
            }
            if (!tmpFile.renameTo(destFile)) {
                return null;
            }
            return Uri.fromFile(destFile);
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Failed to copy external stream to managed storage: " + sourceUri, e);
            return null;
        } finally {
            if (tmpFile.exists()) {
                // Cleanup partial temporary file on error
                tmpFile.delete();
            }
        }
    }

    public static void deleteManagedCopyIfApplicable(
            @NonNull Context context,
            @Nullable Uri contentUri
    ) {
        if (contentUri == null || !"file".equals(contentUri.getScheme())) {
            return;
        }
        String path = contentUri.getPath();
        if (path == null || path.trim().isEmpty()) {
            return;
        }
        try {
            File target = new File(path);
            File managedDir = new File(context.getFilesDir(), MANAGED_MEDIA_DIR);
            String targetCanonical = target.getCanonicalPath();
            String dirCanonical = managedDir.getCanonicalPath();
            if (targetCanonical.startsWith(dirCanonical + File.separator) && target.exists()) {
                target.delete();
            }
        } catch (IOException | SecurityException ignored) {
        }
    }
}
