package com.logininc.ereader.screen;

import android.app.TimePickerDialog;
import android.net.Uri;
import android.os.Bundle;
import android.text.format.Formatter;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.content.ContextCompat;
import androidx.core.os.LocaleListCompat;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.logininc.ereader.R;
import com.logininc.ereader.persistence.SettingsDao;
import com.logininc.ereader.persistence.TitleDao;
import com.logininc.ereader.service.PlaybackSessionManager;
import com.logininc.ereader.tts.TtsModelManager;
import com.logininc.ereader.tts.TtsPlaybackManager;
import com.logininc.ereader.tts.TtsVoiceCatalog;
import com.logininc.ereader.util.FileScanner;
import com.logininc.ereader.util.PermissionHelper;
import com.logininc.ereader.util.ThemeHelper;
import com.logininc.ereader.util.UiSessionHelper;

import java.io.File;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ProfileSettingsActivity extends AppCompatActivity {

    private static final float[] SPEED_OPTIONS = {0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
    private static final float[] TTS_SPEED_OPTIONS = {0.75f, 0.85f, 1.0f, 1.15f, 1.25f, 1.5f, 1.75f, 2.0f};
    private static final int[] RESUME_REWIND_OPTIONS_SEC = {0, 5, 10, 15, 30};
    private static final String[] THEME_CODES = {
            SettingsDao.THEME_DARK,
            SettingsDao.THEME_LIGHT,
            SettingsDao.THEME_SEPIA
    };
    private static final String[] ACCENT_CODES = {
            SettingsDao.ACCENT_PURPLE,
            SettingsDao.ACCENT_BLUE,
            SettingsDao.ACCENT_EMERALD,
            SettingsDao.ACCENT_AMBER,
            SettingsDao.ACCENT_CORAL,
            SettingsDao.ACCENT_TEAL
    };
    private static final String[] LANGUAGE_TAGS = {"", "it", "en"};

    private SettingsDao settingsDao;
    private TitleDao titleDao;
    private String appliedThemeMode;
    private String appliedLanguageTag;
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    private TextView tvProfileInitials;
    private TextView tvProfileName;
    private TextView tvEbookFolderPath;
    private TextView tvEbookFolderStats;
    private TextView tvAudioFolderPath;
    private TextView tvAudioFolderStats;
    private MaterialButton btnScanFolders;

    private MaterialSwitch switchSleepTimer;
    private TextView btnSleepWindow;
    private MaterialButton btnInterval15;
    private MaterialButton btnInterval30;
    private MaterialButton btnInterval45;
    private MaterialButton btnInterval60;

    private TextView tvCurrentTheme;
    private TextView tvCurrentAccent;
    private LinearLayout layoutAccentSwatches;
    private TextView tvCurrentLanguage;
    private TextView btnDefaultSpeed;
    private TextView btnAudioResumeRewind;
    private MaterialSwitch switchAudioAutoAdvance;
    private TextView btnAudioMetadataSource;
    private TextView btnBluetoothSkipMode;
    private MaterialSwitch switchBluetoothAutoResume;
    private MaterialSwitch switchAutoBookmark;

    private TextView tvTtsModelStatus;
    private MaterialButton btnTtsModelAction;
    private View rowTtsNarratorVoice;
    private TextView tvTtsNarratorVoice;
    private MaterialSwitch switchTtsDialogue;
    private View rowTtsDialogueVoice;
    private TextView tvTtsDialogueVoice;
    private View rowTtsSpeed;
    private TextView tvTtsSpeed;
    @Nullable
    private AlertDialog ttsDownloadDialog;

    private PlaybackSessionManager.SessionListener miniPlayerListener;

    private final ActivityResultLauncher<Uri> pickEbookFolderLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), uri -> {
                if (uri != null) {
                    onFolderPicked(uri, false);
                }
            });

    private final ActivityResultLauncher<Uri> pickAudioFolderLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), uri -> {
                if (uri != null) {
                    onFolderPicked(uri, true);
                }
            });

    private final CompoundButton.OnCheckedChangeListener sleepSwitchListener =
            (buttonView, isChecked) -> settingsDao.setSleepTimerEnabled(isChecked);

    private final CompoundButton.OnCheckedChangeListener autoBookmarkListener =
            (buttonView, isChecked) -> settingsDao.setAutoBookmark(isChecked);

    private final CompoundButton.OnCheckedChangeListener audioAutoAdvanceListener =
            (buttonView, isChecked) -> settingsDao.setAudioAutoAdvanceChapter(isChecked);

    private final CompoundButton.OnCheckedChangeListener bluetoothAutoResumeListener =
            (buttonView, isChecked) -> settingsDao.setBluetoothAutoResume(isChecked);

    private final CompoundButton.OnCheckedChangeListener ttsDialogueSwitchListener =
            (buttonView, isChecked) -> {
                settingsDao.setTtsDialogueEnabled(isChecked);
                updateTtsDialogueRowEnabled(isChecked);
                syncActiveTtsConfig();
            };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeHelper.applySavedLocale(this);
        settingsDao = new SettingsDao(this);
        appliedThemeMode = ThemeHelper.getCurrentThemeSignature(this);
        appliedLanguageTag = settingsDao.getLanguageTag();
        ThemeHelper.applyTheme(this, false);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_profile_settings);

        titleDao = new TitleDao(this);
        bindViews();

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                UiSessionHelper.navigateToBottomNavTarget(ProfileSettingsActivity.this, LibraryActivity.class);
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!ThemeHelper.getCurrentThemeSignature(this).equals(appliedThemeMode)
                || !settingsDao.getLanguageTag().equals(appliedLanguageTag)) {
            recreate();
            return;
        }
        UiSessionHelper.syncBottomNavigation(this, R.id.nav_profilo);
        miniPlayerListener = UiSessionHelper.attachMiniPlayer(this);
        renderAllSettings();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (miniPlayerListener != null) {
            PlaybackSessionManager.getInstance().removeListener(miniPlayerListener);
            miniPlayerListener = null;
        }
    }

    @Override
    protected void onDestroy() {
        if (ttsDownloadDialog != null && ttsDownloadDialog.isShowing()) {
            ttsDownloadDialog.dismiss();
            ttsDownloadDialog = null;
        }
        super.onDestroy();
        ioExecutor.shutdownNow();
    }

    private void bindViews() {
        tvProfileInitials = findViewById(R.id.tvProfileInitials);
        tvProfileName = findViewById(R.id.tvProfileName);
        tvEbookFolderPath = findViewById(R.id.tvEbookFolderPath);
        tvEbookFolderStats = findViewById(R.id.tvEbookFolderStats);
        tvAudioFolderPath = findViewById(R.id.tvAudioFolderPath);
        tvAudioFolderStats = findViewById(R.id.tvAudioFolderStats);
        btnScanFolders = findViewById(R.id.btnScanFolders);

        switchSleepTimer = findViewById(R.id.switchSleepTimer);
        btnSleepWindow = findViewById(R.id.btnSleepWindow);
        btnInterval15 = findViewById(R.id.btnInterval15);
        btnInterval30 = findViewById(R.id.btnInterval30);
        btnInterval45 = findViewById(R.id.btnInterval45);
        btnInterval60 = findViewById(R.id.btnInterval60);

        tvCurrentTheme = findViewById(R.id.tvCurrentTheme);
        tvCurrentAccent = findViewById(R.id.tvCurrentAccent);
        layoutAccentSwatches = findViewById(R.id.layoutAccentSwatches);
        tvCurrentLanguage = findViewById(R.id.tvCurrentLanguage);
        btnDefaultSpeed = findViewById(R.id.btnDefaultSpeed);
        btnAudioResumeRewind = findViewById(R.id.btnAudioResumeRewind);
        switchAudioAutoAdvance = findViewById(R.id.switchAudioAutoAdvance);
        btnAudioMetadataSource = findViewById(R.id.btnAudioMetadataSource);
        btnBluetoothSkipMode = findViewById(R.id.btnBluetoothSkipMode);
        switchBluetoothAutoResume = findViewById(R.id.switchBluetoothAutoResume);
        switchAutoBookmark = findViewById(R.id.switchAutoBookmark);

        tvTtsModelStatus = findViewById(R.id.tvTtsModelStatus);
        btnTtsModelAction = findViewById(R.id.btnTtsModelAction);
        rowTtsNarratorVoice = findViewById(R.id.rowTtsNarratorVoice);
        tvTtsNarratorVoice = findViewById(R.id.tvTtsNarratorVoice);
        switchTtsDialogue = findViewById(R.id.switchTtsDialogue);
        rowTtsDialogueVoice = findViewById(R.id.rowTtsDialogueVoice);
        tvTtsDialogueVoice = findViewById(R.id.tvTtsDialogueVoice);
        rowTtsSpeed = findViewById(R.id.rowTtsSpeed);
        tvTtsSpeed = findViewById(R.id.tvTtsSpeed);

        findViewById(R.id.btnEditProfile).setOnClickListener(v -> showEditProfileDialog());
        findViewById(R.id.btnPickEbookFolder).setOnClickListener(v -> {
            PermissionHelper.requestMissingPermissions(this);
            pickEbookFolderLauncher.launch(parseUriOrNull(settingsDao.getEbookFolderUri()));
        });
        findViewById(R.id.btnPickAudioFolder).setOnClickListener(v -> {
            PermissionHelper.requestMissingPermissions(this);
            pickAudioFolderLauncher.launch(parseUriOrNull(settingsDao.getAudioFolderUri()));
        });
        btnScanFolders.setOnClickListener(v -> scanConfiguredFolders());

        btnSleepWindow.setOnClickListener(v -> showSleepWindowPickers());
        btnInterval15.setOnClickListener(v -> updateSleepInterval(15));
        btnInterval30.setOnClickListener(v -> updateSleepInterval(30));
        btnInterval45.setOnClickListener(v -> updateSleepInterval(45));
        btnInterval60.setOnClickListener(v -> updateSleepInterval(60));

        findViewById(R.id.rowThemeSelector).setOnClickListener(v -> showThemePickerDialog());
        findViewById(R.id.rowLanguageSelector).setOnClickListener(v -> showLanguagePickerDialog());
        btnDefaultSpeed.setOnClickListener(v -> showDefaultSpeedDialog());
        btnAudioResumeRewind.setOnClickListener(v -> showResumeRewindDialog());
        btnAudioMetadataSource.setOnClickListener(v -> showAudioMetadataSourceDialog());
        btnBluetoothSkipMode.setOnClickListener(v -> showBluetoothSkipModeDialog());

        btnTtsModelAction.setOnClickListener(v -> {
            if (TtsModelManager.isModelReady(this)) {
                confirmDeleteTtsModel();
            } else {
                showTtsDownloadProgressDialog();
            }
        });
        rowTtsNarratorVoice.setOnClickListener(v -> showTtsVoicePickerDialog(true));
        rowTtsDialogueVoice.setOnClickListener(v -> showTtsVoicePickerDialog(false));
        rowTtsSpeed.setOnClickListener(v -> showTtsSpeedDialog());

        BottomNavigationView bottomNav = findViewById(R.id.bottomNavigation);
        UiSessionHelper.bindBottomNavigation(this, bottomNav, R.id.nav_profilo);
    }

    private void renderAllSettings() {
        String profileName = settingsDao.getProfileName(getString(R.string.default_profile_name));
        if (profileName.isEmpty()) {
            profileName = getString(R.string.default_profile_name);
        }
        tvProfileName.setText(profileName);
        tvProfileInitials.setText(computeInitials(profileName));

        String ebookUriStr = settingsDao.getEbookFolderUri();
        tvEbookFolderPath.setText(ebookUriStr.isEmpty()
                ? getString(R.string.settings_folder_not_set)
                : FileScanner.queryReadablePathLabel(Uri.parse(ebookUriStr)));

        String audioUriStr = settingsDao.getAudioFolderUri();
        tvAudioFolderPath.setText(audioUriStr.isEmpty()
                ? getString(R.string.settings_folder_not_set)
                : FileScanner.queryReadablePathLabel(Uri.parse(audioUriStr)));

        int bookCount = titleDao.countByType(com.logininc.ereader.persistence.DatabaseContract.TitleEntry.TYPE_BOOK);
        int audioCount = titleDao.countByType(com.logininc.ereader.persistence.DatabaseContract.TitleEntry.TYPE_AUDIOBOOK);
        tvEbookFolderStats.setText(getString(R.string.format_titles_count, bookCount));
        tvAudioFolderStats.setText(getString(R.string.format_titles_count, audioCount));

        switchSleepTimer.setOnCheckedChangeListener(null);
        switchSleepTimer.setChecked(settingsDao.isSleepTimerEnabled());
        switchSleepTimer.setOnCheckedChangeListener(sleepSwitchListener);

        btnSleepWindow.setText(String.format(
                Locale.ROOT,
                "%02d:%02d — %02d:%02d",
                settingsDao.getSleepStartHour(),
                settingsDao.getSleepStartMin(),
                settingsDao.getSleepEndHour(),
                settingsDao.getSleepEndMin()
        ));

        updateIntervalButtons(settingsDao.getSleepIntervalMinutes());

        String themeMode = settingsDao.getThemeMode();
        tvCurrentTheme.setText(getThemeDisplayName(themeMode));

        String accentCode = settingsDao.getAccentColor();
        tvCurrentAccent.setText(getAccentDisplayName(accentCode));
        renderAccentSwatches(accentCode);

        tvCurrentLanguage.setText(getLanguageDisplayName(settingsDao.getLanguageTag()));
        btnDefaultSpeed.setText(formatSpeed(settingsDao.getDefaultAudioSpeed()));
        btnAudioResumeRewind.setText(formatRewindSeconds(settingsDao.getAudioResumeRewindSec()));

        switchAudioAutoAdvance.setOnCheckedChangeListener(null);
        switchAudioAutoAdvance.setChecked(settingsDao.isAudioAutoAdvanceChapter());
        switchAudioAutoAdvance.setOnCheckedChangeListener(audioAutoAdvanceListener);
        btnAudioMetadataSource.setText(getMetadataSourceDisplayName(settingsDao.getAudioMetadataSource()));
        btnBluetoothSkipMode.setText(getBluetoothSkipModeDisplayName(settingsDao.getBluetoothSkipMode()));

        switchBluetoothAutoResume.setOnCheckedChangeListener(null);
        switchBluetoothAutoResume.setChecked(settingsDao.isBluetoothAutoResume());
        switchBluetoothAutoResume.setOnCheckedChangeListener(bluetoothAutoResumeListener);

        switchAutoBookmark.setOnCheckedChangeListener(null);
        switchAutoBookmark.setChecked(settingsDao.isAutoBookmark());
        switchAutoBookmark.setOnCheckedChangeListener(autoBookmarkListener);

        renderTtsSettings();
    }

    private void renderTtsSettings() {
        boolean modelReady = TtsModelManager.isModelReady(this);
        if (modelReady) {
            long sizeBytes = TtsModelManager.getModelSizeBytes(this);
            String sizeLabel = Formatter.formatShortFileSize(this, sizeBytes);
            tvTtsModelStatus.setText(getString(R.string.settings_tts_model_ready_fmt, sizeLabel));
            btnTtsModelAction.setText(R.string.action_delete);
        } else {
            tvTtsModelStatus.setText(R.string.settings_tts_model_not_installed);
            btnTtsModelAction.setText(R.string.tts_download_btn);
        }

        String narratorId = settingsDao.getTtsNarratorVoice();
        tvTtsNarratorVoice.setText(TtsVoiceCatalog.getVoiceOrDefault(narratorId).displayName);

        boolean dialogueEnabled = settingsDao.isTtsDialogueEnabled();
        switchTtsDialogue.setOnCheckedChangeListener(null);
        switchTtsDialogue.setChecked(dialogueEnabled);
        switchTtsDialogue.setOnCheckedChangeListener(ttsDialogueSwitchListener);

        String dialogueId = settingsDao.getTtsDialogueVoice();
        tvTtsDialogueVoice.setText(TtsVoiceCatalog.getVoiceOrDefault(dialogueId).displayName);
        updateTtsDialogueRowEnabled(dialogueEnabled);

        tvTtsSpeed.setText(formatSpeed(settingsDao.getTtsSpeed()));
    }

    private void updateTtsDialogueRowEnabled(boolean enabled) {
        rowTtsDialogueVoice.setEnabled(enabled);
        rowTtsDialogueVoice.setClickable(enabled);
        rowTtsDialogueVoice.setAlpha(enabled ? 1f : 0.45f);
    }

    private void syncActiveTtsConfig() {
        TtsPlaybackManager tts = TtsPlaybackManager.getInstance();
        if (tts.isActive()) {
            tts.setConfig(new TtsPlaybackManager.TtsConfig(
                    settingsDao.getTtsNarratorVoice(),
                    settingsDao.isTtsDialogueEnabled(),
                    settingsDao.getTtsDialogueVoice(),
                    settingsDao.getTtsSpeed()
            ));
        }
    }

    private void showTtsVoicePickerDialog(boolean isNarrator) {
        List<TtsVoiceCatalog.Voice> voices = TtsVoiceCatalog.getVoices();
        String[] labels = new String[voices.size()];
        String currentId = isNarrator ? settingsDao.getTtsNarratorVoice() : settingsDao.getTtsDialogueVoice();
        int checked = 0;
        for (int i = 0; i < voices.size(); i++) {
            TtsVoiceCatalog.Voice v = voices.get(i);
            labels[i] = v.displayName;
            if (v.id.equals(currentId)) {
                checked = i;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle(isNarrator ? R.string.tts_narrator_voice : R.string.tts_dialogue_voice)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    String chosenId = voices.get(which).id;
                    if (isNarrator) {
                        settingsDao.setTtsNarratorVoice(chosenId);
                        if (chosenId.equals(settingsDao.getTtsDialogueVoice())) {
                            settingsDao.setTtsDialogueVoice(TtsVoiceCatalog.getOppositeDefaultVoiceId(chosenId));
                        }
                    } else {
                        settingsDao.setTtsDialogueVoice(chosenId);
                    }
                    renderTtsSettings();
                    syncActiveTtsConfig();
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void showTtsSpeedDialog() {
        float current = settingsDao.getTtsSpeed();
        String[] labels = new String[TTS_SPEED_OPTIONS.length];
        int checked = 2;
        for (int i = 0; i < TTS_SPEED_OPTIONS.length; i++) {
            labels[i] = formatSpeed(TTS_SPEED_OPTIONS[i]);
            if (Math.abs(TTS_SPEED_OPTIONS[i] - current) < 0.03f) {
                checked = i;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.tts_speed_title)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    settingsDao.setTtsSpeed(TTS_SPEED_OPTIONS[which]);
                    renderTtsSettings();
                    syncActiveTtsConfig();
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void confirmDeleteTtsModel() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.settings_tts_delete_confirm_title)
                .setMessage(R.string.settings_tts_delete_confirm_msg)
                .setPositiveButton(R.string.action_delete, (dialog, which) -> {
                    TtsPlaybackManager.getInstance().stop(this);
                    ioExecutor.execute(() -> {
                        TtsModelManager.deleteModel(this);
                        runOnUiThread(() -> {
                            if (!isFinishing() && !isDestroyed()) {
                                Toast.makeText(this, R.string.settings_tts_deleted, Toast.LENGTH_SHORT).show();
                                renderTtsSettings();
                            }
                        });
                    });
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void showTtsDownloadProgressDialog() {
        if (ttsDownloadDialog != null && ttsDownloadDialog.isShowing()) {
            return;
        }
        int pad = Math.round(20f * getResources().getDisplayMetrics().density);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, pad / 2, pad, pad / 2);

        TextView tvStatus = new TextView(this);
        tvStatus.setText(R.string.tts_download_message);
        tvStatus.setTextColor(resolveAttrColor(R.attr.ereaderTextSecondary));
        container.addView(tvStatus);

        ProgressBar progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        pbLp.topMargin = Math.round(14f * getResources().getDisplayMetrics().density);
        progressBar.setLayoutParams(pbLp);
        progressBar.setMax(100);
        progressBar.setIndeterminate(true);
        container.addView(progressBar);

        ttsDownloadDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.tts_download_title)
                .setView(container)
                .setCancelable(false)
                .setNegativeButton(R.string.action_cancel, (d, w) -> TtsModelManager.cancelDownload())
                .create();
        ttsDownloadDialog.show();

        TtsModelManager.downloadModel(this, new TtsModelManager.DownloadListener() {
            @Override
            public void onProgress(long processedBytes, long totalBytes, @NonNull TtsModelManager.Phase phase) {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (phase == TtsModelManager.Phase.EXTRACTING) {
                    progressBar.setIndeterminate(true);
                    tvStatus.setText(R.string.tts_extracting);
                } else {
                    long effectiveTotal = totalBytes > 0 ? totalBytes : TtsVoiceCatalog.MODEL_APPROX_SIZE_BYTES;
                    int pct = (int) Math.min(100L, Math.max(0L, (processedBytes * 100L) / Math.max(1L, effectiveTotal)));
                    progressBar.setIndeterminate(false);
                    progressBar.setProgress(pct);
                    tvStatus.setText(getString(
                            R.string.tts_downloading_fmt,
                            Formatter.formatShortFileSize(ProfileSettingsActivity.this, processedBytes),
                            Formatter.formatShortFileSize(ProfileSettingsActivity.this, effectiveTotal)
                    ));
                }
            }

            @Override
            public void onCompleted(@NonNull File modelDir) {
                dismissTtsDownloadDialog();
                if (!isFinishing() && !isDestroyed()) {
                    Toast.makeText(ProfileSettingsActivity.this, R.string.tts_download_ready, Toast.LENGTH_SHORT).show();
                    renderTtsSettings();
                }
            }

            @Override
            public void onCancelled() {
                dismissTtsDownloadDialog();
                if (!isFinishing() && !isDestroyed()) {
                    Toast.makeText(ProfileSettingsActivity.this, R.string.tts_download_cancelled, Toast.LENGTH_SHORT).show();
                    renderTtsSettings();
                }
            }

            @Override
            public void onError(@NonNull String message) {
                dismissTtsDownloadDialog();
                if (!isFinishing() && !isDestroyed()) {
                    Toast.makeText(
                            ProfileSettingsActivity.this,
                            getString(R.string.tts_download_error, message),
                            Toast.LENGTH_LONG
                    ).show();
                    renderTtsSettings();
                }
            }
        });
    }

    private void dismissTtsDownloadDialog() {
        if (ttsDownloadDialog != null) {
            if (ttsDownloadDialog.isShowing()) {
                ttsDownloadDialog.dismiss();
            }
            ttsDownloadDialog = null;
        }
    }

    private void showResumeRewindDialog() {
        String[] labels = new String[RESUME_REWIND_OPTIONS_SEC.length];
        int current = settingsDao.getAudioResumeRewindSec();
        int checked = 1;
        for (int i = 0; i < RESUME_REWIND_OPTIONS_SEC.length; i++) {
            int sec = RESUME_REWIND_OPTIONS_SEC[i];
            labels[i] = formatRewindSeconds(sec);
            if (sec == current) {
                checked = i;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.settings_audio_resume_rewind)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    int sec = RESUME_REWIND_OPTIONS_SEC[which];
                    settingsDao.setAudioResumeRewindSec(sec);
                    btnAudioResumeRewind.setText(formatRewindSeconds(sec));
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    @NonNull
    private String formatRewindSeconds(int seconds) {
        if (seconds <= 0) {
            return getString(R.string.settings_audio_resume_rewind_off);
        }
        return getString(R.string.settings_audio_resume_rewind_sec_fmt, seconds);
    }

    private void showAudioMetadataSourceDialog() {
        String[] codes = {
                SettingsDao.METADATA_SOURCE_FILE,
                SettingsDao.METADATA_SOURCE_AUDNEXUS
        };
        String[] labels = {
                getString(R.string.settings_metadata_source_file),
                getString(R.string.settings_metadata_source_audnexus)
        };
        String current = settingsDao.getAudioMetadataSource();
        int checked = SettingsDao.METADATA_SOURCE_AUDNEXUS.equals(current) ? 1 : 0;
        new AlertDialog.Builder(this)
                .setTitle(R.string.settings_audio_metadata_source)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    settingsDao.setAudioMetadataSource(codes[which]);
                    btnAudioMetadataSource.setText(labels[which]);
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    @NonNull
    private String getMetadataSourceDisplayName(@NonNull String code) {
        if (SettingsDao.METADATA_SOURCE_AUDNEXUS.equals(code)) {
            return getString(R.string.settings_metadata_source_audnexus);
        }
        return getString(R.string.settings_metadata_source_file);
    }

    private void showBluetoothSkipModeDialog() {
        String[] codes = {
                SettingsDao.BLUETOOTH_SKIP_TIME,
                SettingsDao.BLUETOOTH_SKIP_CHAPTER
        };
        String[] labels = {
                getString(R.string.settings_bt_skip_time),
                getString(R.string.settings_bt_skip_chapter)
        };
        int checked = SettingsDao.BLUETOOTH_SKIP_CHAPTER.equals(settingsDao.getBluetoothSkipMode()) ? 1 : 0;
        new AlertDialog.Builder(this)
                .setTitle(R.string.settings_bt_skip_mode)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    settingsDao.setBluetoothSkipMode(codes[which]);
                    btnBluetoothSkipMode.setText(labels[which]);
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    @NonNull
    private String getBluetoothSkipModeDisplayName(@NonNull String code) {
        if (SettingsDao.BLUETOOTH_SKIP_CHAPTER.equals(code)) {
            return getString(R.string.settings_bt_skip_chapter);
        }
        return getString(R.string.settings_bt_skip_time);
    }

    private void onFolderPicked(@NonNull Uri treeUri, boolean isAudio) {
        //TODO
    }

    private void scanConfiguredFolders() {
        //TODO
    }

    private void showEditProfileDialog() {
        final EditText input = new EditText(this);
        input.setText(settingsDao.getProfileName(getString(R.string.default_profile_name)));
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, pad / 2, pad, 0);
        container.addView(input);

        new AlertDialog.Builder(this)
                .setTitle(R.string.settings_edit_profile_title)
                .setView(container)
                .setPositiveButton(R.string.action_save, (dialog, which) -> {
                    String entered = input.getText() != null ? input.getText().toString().trim() : "";
                    if (!entered.isEmpty()) {
                        settingsDao.setProfileName(entered);
                        renderAllSettings();
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void showSleepWindowPickers() {
        int startH = settingsDao.getSleepStartHour();
        int startM = settingsDao.getSleepStartMin();
        TimePickerDialog startPicker = new TimePickerDialog(
                this,
                (view, hourOfDay, minute) -> showEndWindowPicker(hourOfDay, minute),
                startH,
                startM,
                true
        );
        startPicker.setTitle(R.string.settings_sleep_start_picker);
        startPicker.show();
    }

    private void showEndWindowPicker(int startHour, int startMin) {
        int endH = settingsDao.getSleepEndHour();
        int endM = settingsDao.getSleepEndMin();
        TimePickerDialog endPicker = new TimePickerDialog(
                this,
                (view, hourOfDay, minute) -> {
                    settingsDao.setSleepWindow(startHour, startMin, hourOfDay, minute);
                    renderAllSettings();
                },
                endH,
                endM,
                true
        );
        endPicker.setTitle(R.string.settings_sleep_end_picker);
        endPicker.show();
    }

    private void updateSleepInterval(int minutes) {
        settingsDao.setSleepIntervalMinutes(minutes);
        updateIntervalButtons(minutes);
    }

    private void updateIntervalButtons(int selectedMinutes) {
        styleIntervalButton(btnInterval15, selectedMinutes == 15);
        styleIntervalButton(btnInterval30, selectedMinutes == 30);
        styleIntervalButton(btnInterval45, selectedMinutes == 45);
        styleIntervalButton(btnInterval60, selectedMinutes == 60);
    }

    private void styleIntervalButton(@NonNull MaterialButton button, boolean selected) {
        if (selected) {
            button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                    resolveAttrColor(com.google.android.material.R.attr.colorPrimaryContainer)));
            button.setTextColor(getColor(R.color.white));
        } else {
            button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                    android.graphics.Color.TRANSPARENT));
            button.setTextColor(resolveAttrColor(R.attr.ereaderTextSecondary));
        }
    }

    private int resolveAttrColor(int attrRes) {
        android.util.TypedValue tv = new android.util.TypedValue();
        getTheme().resolveAttribute(attrRes, tv, true);
        return tv.data;
    }

    private void showThemePickerDialog() {
        String current = settingsDao.getThemeMode();
        String[] labels = new String[THEME_CODES.length];
        int checked = 0;
        for (int i = 0; i < THEME_CODES.length; i++) {
            labels[i] = getThemeDisplayName(THEME_CODES[i]);
            if (THEME_CODES[i].equals(current)) {
                checked = i;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.settings_theme_title)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    String chosen = THEME_CODES[which];
                    dialog.dismiss();
                    if (!chosen.equals(current)) {
                        settingsDao.setThemeMode(chosen);
                        recreate();
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void showLanguagePickerDialog() {
        String current = settingsDao.getLanguageTag();
        String[] labels = new String[LANGUAGE_TAGS.length];
        int checked = 0;
        for (int i = 0; i < LANGUAGE_TAGS.length; i++) {
            labels[i] = getLanguageDisplayName(LANGUAGE_TAGS[i]);
            if (LANGUAGE_TAGS[i].equals(current)) {
                checked = i;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.settings_language_title)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    String chosen = LANGUAGE_TAGS[which];
                    dialog.dismiss();
                    if (!chosen.equals(current)) {
                        settingsDao.setLanguageTag(chosen);
                        appliedLanguageTag = chosen;
                        LocaleListCompat beforeLocales = AppCompatDelegate.getApplicationLocales();
                        ThemeHelper.applySavedLocale(this);
                        LocaleListCompat desired = chosen.isEmpty()
                                ? LocaleListCompat.getEmptyLocaleList()
                                : LocaleListCompat.forLanguageTags(chosen);
                        if (desired.toLanguageTags().equals(beforeLocales.toLanguageTags())) {
                            recreate();
                        } else {
                            renderAllSettings();
                        }
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void showDefaultSpeedDialog() {
        float current = settingsDao.getDefaultAudioSpeed();
        String[] labels = new String[SPEED_OPTIONS.length];
        int checked = 1;
        for (int i = 0; i < SPEED_OPTIONS.length; i++) {
            labels[i] = formatSpeed(SPEED_OPTIONS[i]);
            if (Math.abs(SPEED_OPTIONS[i] - current) < 0.05f) {
                checked = i;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.settings_default_speed)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    settingsDao.setDefaultAudioSpeed(SPEED_OPTIONS[which]);
                    renderAllSettings();
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void clearCacheAndRefresh() {
        deleteDirectoryContents(new File(getFilesDir(), "covers"));
        deleteDirectoryContents(getCacheDir());
        Toast.makeText(this, R.string.settings_cache_cleared, Toast.LENGTH_SHORT).show();
        renderAllSettings();
    }

    private long computeCacheSizeBytes() {
        return directorySize(new File(getFilesDir(), "covers")) + directorySize(getCacheDir());
    }

    private long directorySize(@NonNull File dir) {
        if (!dir.exists()) {
            return 0L;
        }
        File[] files = dir.listFiles();
        if (files == null) {
            return 0L;
        }
        long sum = 0L;
        for (File f : files) {
            sum += f.isDirectory() ? directorySize(f) : f.length();
        }
        return sum;
    }

    private void deleteDirectoryContents(@NonNull File dir) {
        if (!dir.exists()) {
            return;
        }
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        for (File f : files) {
            if (f.isDirectory()) {
                deleteDirectoryContents(f);
            }
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    private void renderAccentSwatches(@NonNull String activeAccent) {
        layoutAccentSwatches.removeAllViews();
        float density = getResources().getDisplayMetrics().density;
        int outerSize = (int) (44 * density);
        int innerSize = (int) (30 * density);
        int strokePx = (int) (2.5f * density);
        int ringColor = resolveAttrColor(R.attr.ereaderTextPrimary);

        for (String code : ACCENT_CODES) {
            boolean selected = code.equals(activeAccent);
            android.widget.FrameLayout cell = new android.widget.FrameLayout(this);
            LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(0, outerSize, 1f);
            cell.setLayoutParams(cellLp);
            cell.setClickable(true);
            cell.setFocusable(true);
            cell.setContentDescription(getAccentDisplayName(code));

            View dot = new View(this);
            android.widget.FrameLayout.LayoutParams dotLp = new android.widget.FrameLayout.LayoutParams(
                    innerSize, innerSize, android.view.Gravity.CENTER);
            dot.setLayoutParams(dotLp);

            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            bg.setColor(ContextCompat.getColor(this, ThemeHelper.getAccentSwatchColorRes(code)));
            if (selected) {
                bg.setStroke(strokePx, ringColor);
                dot.setScaleX(1.12f);
                dot.setScaleY(1.12f);
            }
            dot.setBackground(bg);

            cell.addView(dot);
            cell.setOnClickListener(v -> {
                if (!code.equals(settingsDao.getAccentColor())) {
                    settingsDao.setAccentColor(code);
                    recreate();
                }
            });
            layoutAccentSwatches.addView(cell);
        }
    }

    @NonNull
    private String getAccentDisplayName(@NonNull String code) {
        switch (code) {
            case SettingsDao.ACCENT_BLUE:
                return getString(R.string.accent_blue);
            case SettingsDao.ACCENT_EMERALD:
                return getString(R.string.accent_emerald);
            case SettingsDao.ACCENT_AMBER:
                return getString(R.string.accent_amber);
            case SettingsDao.ACCENT_CORAL:
                return getString(R.string.accent_coral);
            case SettingsDao.ACCENT_TEAL:
                return getString(R.string.accent_teal);
            case SettingsDao.ACCENT_PURPLE:
            default:
                return getString(R.string.accent_purple);
        }
    }

    @NonNull
    private String getThemeDisplayName(@NonNull String code) {
        switch (code) {
            case SettingsDao.THEME_LIGHT:
                return getString(R.string.theme_light);
            case SettingsDao.THEME_SEPIA:
                return getString(R.string.theme_sepia);
            case SettingsDao.THEME_DARK:
            default:
                return getString(R.string.theme_dark);
        }
    }

    @NonNull
    private String getLanguageDisplayName(@NonNull String tag) {
        if ("it".equals(tag)) {
            return getString(R.string.lang_italian);
        }
        if ("en".equals(tag)) {
            return getString(R.string.lang_english);
        }
        return getString(R.string.lang_system);
    }

    @NonNull
    private String computeInitials(@NonNull String name) {
        String[] parts = name.trim().split("\\s+");
        if (parts.length == 0 || parts[0].isEmpty()) {
            return "L";
        }
        if (parts.length == 1) {
            return parts[0].substring(0, Math.min(2, parts[0].length())).toUpperCase(Locale.ROOT);
        }
        String first = parts[0].substring(0, 1);
        String second = parts[1].substring(0, 1);
        return (first + second).toUpperCase(Locale.ROOT);
    }

    @NonNull
    private String formatSpeed(float speed) {
        if (Math.abs(speed - Math.round(speed)) < 0.01f) {
            return String.format(Locale.ROOT, "%.1fx", speed);
        }
        return speed + "x";
    }

    @Nullable
    private Uri parseUriOrNull(@NonNull String raw) {
        return raw.isEmpty() ? null : Uri.parse(raw);
    }
}
