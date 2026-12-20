package com.luca.essentialmedia;

import android.content.ComponentName;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.SystemClock;
import android.view.KeyEvent;

import java.util.List;

public final class MediaHelper {

    public static boolean isActiveMediaSessionPlaying(Context ctx) {
        try {
            MediaSessionManager msm = (MediaSessionManager) ctx.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm != null) {
                ComponentName cn = new ComponentName(ctx, MediaNotifService.class);
                List<MediaController> controllers = msm.getActiveSessions(cn);
                for (MediaController mc : controllers) {
                    PlaybackState st = mc.getPlaybackState();
                    if (st != null) {
                        int s = st.getState();
                        if (s == PlaybackState.STATE_PLAYING || s == PlaybackState.STATE_BUFFERING) {
                            return true;
                        }
                    }
                }
            }
        } catch (SecurityException ignored) {
        }
        return false;
    }

    public static boolean isAnyMediaPlaying(Context ctx) {
        if (isActiveMediaSessionPlaying(ctx)) {
            return true;
        }
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        return am != null && am.isMusicActive();
    }

    public static boolean isNonSessionAudioActive(Context ctx) {
        if (isActiveMediaSessionPlaying(ctx)) {
            return false;
        }
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        return am != null && am.isMusicActive();
    }

    public static boolean isStreamMuted(Context ctx) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        return am != null && am.isStreamMute(AudioManager.STREAM_MUSIC);
    }

    public static void muteMusicStream(Context ctx) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        if (cur > 0) {
            AppPrefs.setSavedMusicVolume(ctx, cur);
        }
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0);
    }

    public static void unmuteMusicStream(Context ctx) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0);
        if (!am.isStreamMute(AudioManager.STREAM_MUSIC) && am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
            int saved = AppPrefs.getSavedMusicVolume(ctx);
            if (saved > 0) {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, saved, 0);
            }
        }
    }

    /**
     * Toggles playback via active MediaController first for lower latency, falling back to media key.
     * Returns true if media was playing before toggle (so caller paused it).
     */
    public static boolean togglePlayPause(Context ctx, boolean wasPlaying) {
        boolean handled = false;
        try {
            MediaSessionManager msm = (MediaSessionManager) ctx.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm != null) {
                ComponentName cn = new ComponentName(ctx, MediaNotifService.class);
                List<MediaController> controllers = msm.getActiveSessions(cn);
                if (!controllers.isEmpty()) {
                    MediaController target = null;
                    for (MediaController mc : controllers) {
                        PlaybackState st = mc.getPlaybackState();
                        if (st != null && (st.getState() == PlaybackState.STATE_PLAYING
                            || st.getState() == PlaybackState.STATE_BUFFERING)) {
                            target = mc;
                            break;
                        }
                    }
                    if (target == null) target = controllers.get(0);
                    if (wasPlaying) {
                        target.getTransportControls().pause();
                    } else {
                        target.getTransportControls().play();
                    }
                    handled = true;
                }
            }
        } catch (SecurityException ignored) {
        }
        if (!handled) {
            dispatchMediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
        }
        return wasPlaying;
    }

    public static boolean togglePlayPause(Context ctx) {
        return togglePlayPause(ctx, isAnyMediaPlaying(ctx));
    }

    public static void pauseAll(Context ctx) {
        boolean pausedViaSession = false;
        try {
            MediaSessionManager msm = (MediaSessionManager) ctx.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm != null) {
                ComponentName cn = new ComponentName(ctx, MediaNotifService.class);
                for (MediaController mc : msm.getActiveSessions(cn)) {
                    PlaybackState st = mc.getPlaybackState();
                    if (st != null && st.getState() == PlaybackState.STATE_PLAYING) {
                        mc.getTransportControls().pause();
                        pausedViaSession = true;
                    }
                }
            }
        } catch (SecurityException ignored) {
        }
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (!pausedViaSession && am != null && am.isMusicActive()) {
            dispatchMediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PAUSE);
        }
    }

    public static void stealAndDropAudioFocus(Context ctx) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        AudioFocusRequest req = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build())
            .build();
        am.requestAudioFocus(req);
        try {
            Thread.sleep(150);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        am.abandonAudioFocusRequest(req);
    }

    public static void dispatchMediaKey(Context ctx, int keyCode) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        long now = SystemClock.uptimeMillis();
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
        am.dispatchMediaKeyEvent(new KeyEvent(now, now + 10, KeyEvent.ACTION_UP, keyCode, 0));
    }
}
