package com.logininc.ereader.util;

import android.Manifest;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;

import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.List;

/**
 * Centralizes runtime storage/media/notification permission checks and SAF persistable URI grants.
 */
public final class PermissionHelper {

    public static final int REQUEST_CODE_MEDIA_PERMISSIONS = 1001;

    private PermissionHelper() {
    }

    @NonNull
    public static String[] getRequiredPermissions() {
        List<String> permissions = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.READ_MEDIA_AUDIO);
            permissions.add(Manifest.permission.POST_NOTIFICATIONS);
        } else {
            permissions.add(Manifest.permission.READ_EXTERNAL_STORAGE);
        }
        return permissions.toArray(new String[0]);
    }

    public static boolean hasStorageOrAudioPermission(@NonNull Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_AUDIO)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean hasAllRequiredPermissions(@NonNull Context context) {
        for (String perm : getRequiredPermissions()) {
            if (ContextCompat.checkSelfPermission(context, perm) != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        return true;
    }

    public static void requestMissingPermissions(@NonNull Activity activity) {
        List<String> missing = new ArrayList<>();
        for (String perm : getRequiredPermissions()) {
            if (ContextCompat.checkSelfPermission(activity, perm) != PackageManager.PERMISSION_GRANTED) {
                missing.add(perm);
            }
        }
        if (!missing.isEmpty()) {
            ActivityCompat.requestPermissions(
                    activity,
                    missing.toArray(new String[0]),
                    REQUEST_CODE_MEDIA_PERMISSIONS
            );
        }
    }

    public static boolean tryTakePersistableReadPermission(@NonNull Context context, @NonNull Uri uri) {
        if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
            return false;
        }
        try {
            ContentResolver resolver = context.getContentResolver();
            int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION;
            resolver.takePersistableUriPermission(uri, flags);
            return true;
        } catch (RuntimeException ignored) {
            // Some document providers only grant temporary read permission or throw SecurityException/UnsupportedOperationException.
            return false;
        }
    }

    public static void takePersistableReadPermission(@NonNull Context context, @NonNull Uri uri) {
        tryTakePersistableReadPermission(context, uri);
    }

    @Nullable
    public static String safeGetMimeType(@NonNull Context context, @NonNull Uri uri) {
        try {
            return context.getContentResolver().getType(uri);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /**
     * SAF {@link ActivityResultContracts.OpenDocument} contract explicitly requesting read and persistable URI grants.
     */
    public static class PersistableOpenDocument extends ActivityResultContracts.OpenDocument {
        @NonNull
        @Override
        public Intent createIntent(@NonNull Context context, @NonNull String[] input) {
            Intent intent = super.createIntent(context, input);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            return intent;
        }
    }
}
