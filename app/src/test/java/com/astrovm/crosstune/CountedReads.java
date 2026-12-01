package com.astrovm.crosstune;

import static org.robolectric.util.reflector.Reflector.reflector;

import android.content.ComponentName;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicInteger;
import org.robolectric.annotation.Filter;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.annotation.Resetter;
import org.robolectric.shadows.ShadowAudioManager;
import org.robolectric.shadows.ShadowMediaController;
import org.robolectric.shadows.ShadowMediaSessionManager;
import org.robolectric.util.reflector.Direct;
import org.robolectric.util.reflector.ForType;

/**
 * The calls into Android's session service that reading a session takes on a phone, counted: which sessions there are,
 * each one's metadata, playback state and where it plays, and each cover picture taken out of its metadata; and the
 * call into its audio service that asks whether music plays. Like a phone,
 * each metadata read is a new copy, with a new picture, as Binder makes one for each (Issue #1370).
 */
public final class CountedReads {
    static final AtomicInteger active = new AtomicInteger();
    static final AtomicInteger metadata = new AtomicInteger();
    static final AtomicInteger states = new AtomicInteger();
    static final AtomicInteger routes = new AtomicInteger();
    static final AtomicInteger pictures = new AtomicInteger();
    static final AtomicInteger sounding = new AtomicInteger();
    /** Set while a copy is made, which a phone makes in Binder, not by reading its picture. */
    private static final ThreadLocal<Boolean> copying = ThreadLocal.withInitial(() -> false);
    /** Run with the app's package after each metadata read on the thread that sets it, as a read that's late to return. */
    static final ThreadLocal<Consumer<String>> afterMetadata = ThreadLocal.withInitial(() -> app -> {});
    /** Run with the app's package as a callback is registered on its session, before Android has it. */
    static volatile Consumer<String> beforeCallback = app -> {};

    private CountedReads() {}

    static void reset() {
        active.set(0);
        metadata.set(0);
        states.set(0);
        routes.set(0);
        pictures.set(0);
        sounding.set(0);
    }

    static String counts() {
        return "sessions " + active.get() + ", metadata " + metadata.get() + ", states " + states.get() + ", routes " + routes.get() + ", pictures " + pictures.get() + ", sounding " + sounding.get();
    }

    private static final String[] PICTURES = {MediaMetadata.METADATA_KEY_ART, MediaMetadata.METADATA_KEY_ALBUM_ART, MediaMetadata.METADATA_KEY_DISPLAY_ICON};

    @Implements(MediaController.class)
    public static class Controller extends ShadowMediaController {
        @RealObject private MediaController real;

        @Implementation
        @Override
        protected MediaMetadata getMetadata() {
            metadata.incrementAndGet();
            MediaMetadata said = super.getMetadata();
            if (said == null) return null;
            MediaMetadata copy;
            copying.set(true);
            try {
                MediaMetadata.Builder making = new MediaMetadata.Builder(said);
                for (String key : PICTURES) {
                    Bitmap picture = said.getBitmap(key);
                    if (picture != null) making.putBitmap(key, picture.copy(picture.getConfig(), false));
                }
                copy = making.build();
            } finally {
                copying.set(false);
            }
            afterMetadata.get().accept(real.getPackageName());
            return copy;
        }

        // A filter, as Robolectric's own: Android's registerCallback runs after it, which tells the callback.
        @Filter
        @Override
        protected void registerCallback(MediaController.Callback callback, Handler handler) {
            beforeCallback.accept(real.getPackageName());
            super.registerCallback(callback, handler);
        }

        @Implementation
        @Override
        protected PlaybackState getPlaybackState() {
            states.incrementAndGet();
            return super.getPlaybackState();
        }

        @Implementation
        @Override
        protected MediaController.PlaybackInfo getPlaybackInfo() {
            routes.incrementAndGet();
            return super.getPlaybackInfo();
        }
    }

    @Implements(MediaSessionManager.class)
    public static class Sessions extends ShadowMediaSessionManager {
        /** The sessions listeners Android has from the app now. */
        static final Set<MediaSessionManager.OnActiveSessionsChangedListener> listening = new HashSet<>();

        @Implementation
        @Override
        protected List<MediaController> getActiveSessions(ComponentName ignoredNotificationListener) {
            active.incrementAndGet();
            return super.getActiveSessions(ignoredNotificationListener);
        }

        @Implementation
        @Override
        protected void addOnActiveSessionsChangedListener(MediaSessionManager.OnActiveSessionsChangedListener listener, ComponentName notificationListener, Handler handler) {
            listening.add(listener);
            super.addOnActiveSessionsChangedListener(listener, notificationListener, handler);
        }

        @Implementation
        @Override
        protected void removeOnActiveSessionsChangedListener(MediaSessionManager.OnActiveSessionsChangedListener listener) {
            listening.remove(listener);
            super.removeOnActiveSessionsChangedListener(listener);
        }

        @Resetter
        public static void reset() {
            listening.clear();
            ShadowMediaSessionManager.reset();
        }
    }

    @Implements(AudioManager.class)
    public static class Audio extends ShadowAudioManager {
        @Implementation
        @Override
        protected boolean isMusicActive() {
            sounding.incrementAndGet();
            return super.isMusicActive();
        }
    }

    @Implements(MediaMetadata.class)
    public static class Metadata {
        @RealObject private MediaMetadata real;

        @Implementation
        protected Bitmap getBitmap(String key) {
            if (!copying.get()) pictures.incrementAndGet();
            return reflector(Original.class, real).getBitmap(key);
        }
    }

    @ForType(MediaMetadata.class)
    interface Original {
        @Direct
        Bitmap getBitmap(String key);
    }
}
