package com.logininc.ereader.tts;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.logininc.ereader.R;
import com.logininc.ereader.screen.EbookReaderActivity;
import com.logininc.ereader.util.NavigationFlowHelper;

/**
 * Foreground service hosting offline neural TTS playback, Android {@link MediaSession}
 * lockscreen/Bluetooth headset controls, AudioFocus, and {@code ACTION_AUDIO_BECOMING_NOISY} handling.
 */
public class TtsPlaybackService extends Service {

    private static final String TAG = "TtsPlaybackService";

    public static final String CHANNEL_ID = "ereader_tts_playback";
    public static final int NOTIFICATION_ID = 4102;

    public static final String ACTION_START = "com.logininc.ereader.tts.action.START";
    public static final String ACTION_PLAY_PAUSE = "com.logininc.ereader.tts.action.PLAY_PAUSE";
    public static final String ACTION_PREV = "com.logininc.ereader.tts.action.PREV";
    public static final String ACTION_NEXT = "com.logininc.ereader.tts.action.NEXT";
    public static final String ACTION_STOP = "com.logininc.ereader.tts.action.STOP";

    @Nullable
    private MediaSession mediaSession;
    @Nullable
    private AudioManager audioManager;
    @Nullable
    private AudioFocusRequest audioFocusRequest;
    private boolean hasAudioFocus = false;
    private boolean resumeOnFocusGain = false;
    private boolean noisyReceiverRegistered = false;

    private final AudioManager.OnAudioFocusChangeListener focusChangeListener = focusChange -> {
        TtsPlaybackManager manager = TtsPlaybackManager.getInstance();
        switch (focusChange) {
            case AudioManager.AUDIOFOCUS_LOSS:
                hasAudioFocus = false;
                resumeOnFocusGain = false;
                manager.setAudioDucking(false);
                if (manager.isPlaying()) {
                    manager.pause();
                }
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                hasAudioFocus = false;
                manager.setAudioDucking(false);
                if (manager.isPlaying()) {
                    resumeOnFocusGain = true;
                    manager.pause();
                }
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                manager.setAudioDucking(true);
                break;
            case AudioManager.AUDIOFOCUS_GAIN:
                hasAudioFocus = true;
                manager.setAudioDucking(false);
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false;
                    manager.resume(this);
                }
                break;
            default:
                break;
        }
    };

    private final BroadcastReceiver becomingNoisyReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) {
                TtsPlaybackManager manager = TtsPlaybackManager.getInstance();
                if (manager.isPlaying()) {
                    resumeOnFocusGain = false;
                    manager.pause();
                }
            }
        }
    };

    public static void startService(@NonNull Context context) {
        Intent intent = new Intent(context.getApplicationContext(), TtsPlaybackService.class);
        intent.setAction(ACTION_START);
        ContextCompat.startForegroundService(context.getApplicationContext(), intent);
    }

    public static void stopService(@NonNull Context context) {
        Intent intent = new Intent(context.getApplicationContext(), TtsPlaybackService.class);
        context.getApplicationContext().stopService(intent);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        createNotificationChannel();
        initMediaSession();
        registerNoisyReceiver();
        TtsPlaybackManager.getInstance().attachService(this);
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        TtsPlaybackManager manager = TtsPlaybackManager.getInstance();

        if (ACTION_STOP.equals(action)) {
            manager.stop(this);
            stopForegroundCompat();
            stopSelf();
            return START_NOT_STICKY;
        }

        if (ACTION_PLAY_PAUSE.equals(action)) {
            manager.togglePlayPause(this);
        } else if (ACTION_PREV.equals(action)) {
            manager.previousSegment();
        } else if (ACTION_NEXT.equals(action)) {
            manager.nextSegment();
        }

        startOrUpdateForegroundNotification();
        return START_NOT_STICKY;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        TtsPlaybackManager manager = TtsPlaybackManager.getInstance();
        if (!manager.isPlaying()) {
            manager.stop(this);
            stopSelf();
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        TtsPlaybackManager.getInstance().detachService(this);
        abandonAudioFocus();
        unregisterNoisyReceiver();
        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.release();
            mediaSession = null;
        }
        stopForegroundCompat();
        super.onDestroy();
    }

    public boolean requestAudioFocus() {
        if (audioManager == null) {
            return true;
        }
        if (hasAudioFocus) {
            return true;
        }
        int result;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build();
            audioFocusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(false)
                    .setOnAudioFocusChangeListener(focusChangeListener)
                    .build();
            result = audioManager.requestAudioFocus(audioFocusRequest);
        } else {
            //noinspection deprecation
            result = audioManager.requestAudioFocus(
                    focusChangeListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN
            );
        }
        hasAudioFocus = (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
        return hasAudioFocus;
    }

    public void abandonAudioFocus() {
        hasAudioFocus = false;
        resumeOnFocusGain = false;
        if (audioManager == null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (audioFocusRequest != null) {
                audioManager.abandonAudioFocusRequest(audioFocusRequest);
                audioFocusRequest = null;
            }
        } else {
            //noinspection deprecation
            audioManager.abandonAudioFocus(focusChangeListener);
        }
    }

    public void updatePlaybackNotification() {
        startOrUpdateForegroundNotification();
    }

    private void initMediaSession() {
        mediaSession = new MediaSession(this, TAG);
        mediaSession.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                TtsPlaybackManager.getInstance().resume(TtsPlaybackService.this);
            }

            @Override
            public void onPause() {
                TtsPlaybackManager.getInstance().pause();
            }

            @Override
            public void onSkipToNext() {
                TtsPlaybackManager.getInstance().nextSegment();
            }

            @Override
            public void onSkipToPrevious() {
                TtsPlaybackManager.getInstance().previousSegment();
            }

            @Override
            public void onStop() {
                TtsPlaybackManager.getInstance().stop(TtsPlaybackService.this);
            }
        });
        mediaSession.setActive(true);
    }

    private void startOrUpdateForegroundNotification() {
        TtsPlaybackManager manager = TtsPlaybackManager.getInstance();
        TtsPlaybackManager.State state = manager.getState();
        boolean isPlaying = state == TtsPlaybackManager.State.PLAYING
                || state == TtsPlaybackManager.State.LOADING;

        String title = manager.getBookTitle();
        if (title.isEmpty()) {
            title = getString(R.string.app_name);
        }
        String subtitle = manager.getChapterTitle();
        TtsSegment seg = manager.getCurrentSegment();
        if (subtitle.isEmpty() && seg != null) {
            subtitle = seg.text;
        }

        updateMediaSessionState(title, subtitle, state, manager.getConfig().speed);

        Notification notification = buildNotification(title, subtitle, isPlaying,
                manager.getCurrentTitleId(), manager.getCurrentChapterIndex());

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                );
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Unable to update foreground notification", t);
        }
    }

    private void updateMediaSessionState(
            @NonNull String title,
            @NonNull String subtitle,
            @NonNull TtsPlaybackManager.State state,
            float speed
    ) {
        if (mediaSession == null) {
            return;
        }
        MediaMetadata metadata = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle)
                .build();
        mediaSession.setMetadata(metadata);

        int pbState;
        switch (state) {
            case PLAYING:
                pbState = PlaybackState.STATE_PLAYING;
                break;
            case LOADING:
                pbState = PlaybackState.STATE_BUFFERING;
                break;
            case PAUSED:
                pbState = PlaybackState.STATE_PAUSED;
                break;
            default:
                pbState = PlaybackState.STATE_STOPPED;
                break;
        }
        long actions = PlaybackState.ACTION_PLAY
                | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_SKIP_TO_NEXT
                | PlaybackState.ACTION_STOP;

        PlaybackState playbackState = new PlaybackState.Builder()
                .setActions(actions)
                .setState(pbState, PlaybackState.PLAYBACK_POSITION_UNKNOWN, speed)
                .build();
        mediaSession.setPlaybackState(playbackState);
    }

    @NonNull
    private Notification buildNotification(
            @NonNull String title,
            @NonNull String subtitle,
            boolean isPlaying,
            int titleId,
            int chapterIndex
    ) {
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);

        PendingIntent prevIntent = buildServiceActionIntent(ACTION_PREV, 101);
        PendingIntent playPauseIntent = buildServiceActionIntent(ACTION_PLAY_PAUSE, 102);
        PendingIntent nextIntent = buildServiceActionIntent(ACTION_NEXT, 103);
        PendingIntent stopIntent = buildServiceActionIntent(ACTION_STOP, 104);

        builder.setSmallIcon(R.drawable.ic_voice)
                .setContentTitle(title)
                .setContentText(subtitle)
                .setOngoing(isPlaying)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentIntent(buildReaderContentIntent(titleId, chapterIndex))
                .setDeleteIntent(stopIntent)
                .addAction(new Notification.Action.Builder(
                        R.drawable.ic_skip_previous,
                        "Prev",
                        prevIntent
                ).build())
                .addAction(new Notification.Action.Builder(
                        isPlaying ? R.drawable.ic_pause : R.drawable.ic_play,
                        isPlaying ? "Pause" : "Play",
                        playPauseIntent
                ).build())
                .addAction(new Notification.Action.Builder(
                        R.drawable.ic_skip_next,
                        "Next",
                        nextIntent
                ).build())
                .addAction(new Notification.Action.Builder(
                        R.drawable.ic_close,
                        "Stop",
                        stopIntent
                ).build());

        Notification.MediaStyle mediaStyle = new Notification.MediaStyle()
                .setShowActionsInCompactView(0, 1, 2);
        if (mediaSession != null) {
            mediaStyle.setMediaSession(mediaSession.getSessionToken());
        }
        builder.setStyle(mediaStyle);

        return builder.build();
    }

    @NonNull
    private PendingIntent buildServiceActionIntent(@NonNull String action, int requestCode) {
        Intent intent = new Intent(this, TtsPlaybackService.class);
        intent.setAction(action);
        return PendingIntent.getService(
                this,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
    }

    @NonNull
    private PendingIntent buildReaderContentIntent(int titleId, int chapterIndex) {
        Intent openIntent = new Intent(this, EbookReaderActivity.class);
        if (titleId > 0) {
            openIntent.putExtra(NavigationFlowHelper.EXTRA_TITLE_ID, titleId);
        }
        if (chapterIndex > 0) {
            openIntent.putExtra(NavigationFlowHelper.EXTRA_CHAPTER_INDEX, chapterIndex);
        }
        openIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(
                this,
                200,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm == null) {
                return;
            }
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "Book TTS Playback",
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setShowBadge(false);
            channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(channel);
        }
    }

    private void registerNoisyReceiver() {
        if (noisyReceiverRegistered) {
            return;
        }
        IntentFilter filter = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        ContextCompat.registerReceiver(this, becomingNoisyReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
        noisyReceiverRegistered = true;
    }

    private void unregisterNoisyReceiver() {
        if (!noisyReceiverRegistered) {
            return;
        }
        try {
            unregisterReceiver(becomingNoisyReceiver);
        } catch (IllegalArgumentException ignored) {
        }
        noisyReceiverRegistered = false;
    }

    private void stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            //noinspection deprecation
            stopForeground(true);
        }
    }
}
