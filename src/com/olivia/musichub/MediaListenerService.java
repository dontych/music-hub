package com.olivia.musichub;

import android.content.ComponentName;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.service.notification.NotificationListenerService;

import java.util.List;

/**
 * Доступ к тому, что сейчас играет в VK Музыке (и других плеерах).
 * Android даёт это только приложению с доступом к уведомлениям,
 * который пользователь включает сам в настройках телефона.
 * Через MediaController можно видеть трек и управлять воспроизведением:
 * play/pause, следующий/предыдущий, перемотка.
 */
public class MediaListenerService extends NotificationListenerService {

    public static MediaController controller;
    public static String controllerPackage = "";
    public static Runnable onChanged;

    private MediaSessionManager sessionManager;
    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsListener =
            controllers -> pickController(controllers);

    private final MediaController.Callback callback = new MediaController.Callback() {
        @Override public void onMetadataChanged(android.media.MediaMetadata metadata) { notifyChanged(); }
        @Override public void onPlaybackStateChanged(PlaybackState state) { notifyChanged(); }
        @Override public void onSessionDestroyed() {
            controller = null;
            controllerPackage = "";
            notifyChanged();
        }
    };

    @Override
    public void onListenerConnected() {
        sessionManager = (MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE);
        if (sessionManager == null) return;
        ComponentName component = new ComponentName(this, MediaListenerService.class);
        try {
            sessionManager.addOnActiveSessionsChangedListener(sessionsListener, component);
            pickController(sessionManager.getActiveSessions(component));
        } catch (SecurityException ignored) {}
    }

    @Override
    public void onListenerDisconnected() {
        if (sessionManager != null) {
            try {
                sessionManager.removeOnActiveSessionsChangedListener(sessionsListener);
            } catch (Exception ignored) {}
        }
        controller = null;
        controllerPackage = "";
        notifyChanged();
    }

    private void pickController(List<MediaController> controllers) {
        MediaController chosen = null;
        if (controllers != null) {
            // Сначала VK Музыка / ВКонтакте, потом любой играющий плеер.
            for (MediaController c : controllers) {
                String pkg = c.getPackageName();
                if (pkg != null && (pkg.contains("vk") || pkg.contains("vkontakte"))) {
                    chosen = c;
                    break;
                }
            }
            if (chosen == null) {
                for (MediaController c : controllers) {
                    PlaybackState state = c.getPlaybackState();
                    if (state != null
                            && state.getState() == PlaybackState.STATE_PLAYING) {
                        chosen = c;
                        break;
                    }
                }
            }
            if (chosen == null && !controllers.isEmpty()) chosen = controllers.get(0);
        }
        if (controller != null && controller != chosen) {
            try { controller.unregisterCallback(callback); } catch (Exception ignored) {}
        }
        controller = chosen;
        controllerPackage = chosen == null ? "" : chosen.getPackageName();
        if (chosen != null) {
            try { chosen.registerCallback(callback); } catch (Exception ignored) {}
        }
        notifyChanged();
    }

    private void notifyChanged() {
        Runnable r = onChanged;
        if (r != null) r.run();
    }
}
