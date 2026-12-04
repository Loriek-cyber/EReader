package com.logininc.ereader.screen;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.logininc.ereader.R;
import com.logininc.ereader.model.Title;
import com.logininc.ereader.persistence.TitleDao;
import com.logininc.ereader.util.ExternalFileImportHelper;
import com.logininc.ereader.util.FileScanner;
import com.logininc.ereader.util.NavigationFlowHelper;
import com.logininc.ereader.util.PermissionHelper;
import com.logininc.ereader.util.ThemeHelper;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Trampoline activity handling external {@code ACTION_VIEW} and {@code ACTION_SEND} intents
 * for eBooks (.epub, .pdf) and audiobooks (.m4b and supported audio formats).
 */
public class ExternalFileOpenActivity extends AppCompatActivity {

    private static final String TAG = "ExternalFileOpen";

    private TextView tvFileName;
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final AtomicInteger requestGeneration = new AtomicInteger(0);

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        ThemeHelper.applySavedLocale(this);
        ThemeHelper.applyTheme(this, false);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_external_file_open);

        tvFileName = findViewById(R.id.tvExternalOpenFileName);
        handleIncomingIntent(getIntent());
    }

    @Override
    protected void onNewIntent(@NonNull Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    @Override
    protected void onDestroy() {
        ioExecutor.shutdown();
        super.onDestroy();
    }

    private void handleIncomingIntent(@Nullable Intent intent) {
        Uri sourceUri = ExternalFileImportHelper.extractIncomingUri(intent);
        if (sourceUri == null) {
            finish();
            return;
        }
        String initialName = FileScanner.queryDisplayName(this, sourceUri);
        if (tvFileName != null) {
            tvFileName.setText(initialName);
        }

        final String intentMime = intent != null ? intent.getType() : null;
        final int generation = requestGeneration.incrementAndGet();

        ioExecutor.execute(() -> importAndOpen(sourceUri, intentMime, generation));
    }

    private void importAndOpen(
            @NonNull Uri sourceUri,
            @Nullable String intentMime,
            int generation
    ) {
        Context appCtx = getApplicationContext();
        try {
            Title existing = new TitleDao(appCtx).findByContentUri(sourceUri);
            if (existing != null) {
                openResolvedTitleOnUi(existing, generation);
                return;
            }

            String displayName = FileScanner.queryDisplayName(appCtx, sourceUri);
            long sizeBytes = ExternalFileImportHelper.queryFileSize(appCtx, sourceUri);
            String providerMime = PermissionHelper.safeGetMimeType(appCtx, sourceUri);
            String resolvedMime = isConcreteMime(providerMime) ? providerMime : intentMime;

            String sniffedExt = "";
            if (!ExternalFileImportHelper.isSupportedExternalFile(displayName, resolvedMime)) {
                sniffedExt = ExternalFileImportHelper.sniffExtensionFromUri(appCtx, sourceUri);
                if (sniffedExt.isEmpty()) {
                    failAndFinishOnUi(R.string.external_open_unsupported, generation);
                    return;
                }
            }

            String ext = ExternalFileImportHelper.inferExtension(displayName, resolvedMime);
            if (ext.isEmpty()) {
                ext = sniffedExt;
            }
            String effectiveDisplayName = displayName;
            if (!ext.isEmpty() && !displayName.toLowerCase(Locale.ROOT).endsWith(ext)) {
                effectiveDisplayName = ExternalFileImportHelper.sanitizeFileName(displayName, ext);
            }

            boolean persisted = PermissionHelper.tryTakePersistableReadPermission(appCtx, sourceUri);
            Uri targetUri = sourceUri;
            if (!persisted) {
                Uri copied = ExternalFileImportHelper.copyToManagedStorage(
                        appCtx,
                        sourceUri,
                        effectiveDisplayName,
                        sizeBytes,
                        ext
                );
                if (copied == null) {
                    failAndFinishOnUi(R.string.external_open_error, generation);
                    return;
                }
                targetUri = copied;
            }

            Title imported = FileScanner.importSingleUri(appCtx, targetUri, effectiveDisplayName, resolvedMime);
            if (imported == null) {
                failAndFinishOnUi(R.string.external_open_error, generation);
                return;
            }
            openResolvedTitleOnUi(imported, generation);
        } catch (Throwable t) {
            Log.e(TAG, "Failed to open external URI: " + sourceUri, t);
            failAndFinishOnUi(R.string.external_open_error, generation);
        }
    }

    private void openResolvedTitleOnUi(@NonNull Title title, int generation) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed() || generation != requestGeneration.get()) {
                return;
            }
            NavigationFlowHelper.openTitleWithParentBackStack(this, title);
            finish();
        });
    }

    private void failAndFinishOnUi(int messageRes, int generation) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed() || generation != requestGeneration.get()) {
                return;
            }
            Toast.makeText(this, messageRes, Toast.LENGTH_LONG).show();
            finish();
        });
    }

    private static boolean isConcreteMime(@Nullable String mime) {
        if (mime == null) {
            return false;
        }
        String trimmed = mime.trim();
        return !trimmed.isEmpty() && !"application/octet-stream".equalsIgnoreCase(trimmed);
    }
}
