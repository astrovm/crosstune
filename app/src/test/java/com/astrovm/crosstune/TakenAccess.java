package com.astrovm.crosstune;

import android.content.ComponentName;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.os.Handler;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.Resetter;
import org.robolectric.shadows.ShadowMediaSessionManager;

/**
 * Notification access taken away and given back, as Android's session service and the app's MediaSessionManager take
 * it. The service drops each sessions listener that isn't allowed any more, and tells it once there are none
 * (MediaSessionService.updateActiveSessionListeners). The app's manager still has it, and ignores the same listener
 * added again ("Attempted to add session listener twice, ignoring."), so it's never told again. Without access, asking
 * for the sessions or a listener throws.
 */
@Implements(MediaSessionManager.class)
public class TakenAccess extends ShadowMediaSessionManager {
    /** The listeners the app's manager has, as its own map of them. */
    private static final Set<MediaSessionManager.OnActiveSessionsChangedListener> added = new LinkedHashSet<>();
    private static boolean allowed = true;

    @Implementation
    @Override
    protected List<MediaController> getActiveSessions(ComponentName notificationListener) {
        if (!allowed) throw new SecurityException("Missing permission to control media.");
        return super.getActiveSessions(notificationListener);
    }

    @Implementation
    @Override
    protected void addOnActiveSessionsChangedListener(MediaSessionManager.OnActiveSessionsChangedListener listener, ComponentName notificationListener, Handler handler) {
        if (!added.add(listener)) return;
        if (!allowed) {
            added.remove(listener);
            throw new SecurityException("Missing permission to control media.");
        }
        super.addOnActiveSessionsChangedListener(listener, notificationListener, handler);
    }

    @Implementation
    @Override
    protected void removeOnActiveSessionsChangedListener(MediaSessionManager.OnActiveSessionsChangedListener listener) {
        added.remove(listener);
        super.removeOnActiveSessionsChangedListener(listener);
    }

    /** Access taken away: the service drops each listener, and tells it there are no sessions. */
    void take() {
        allowed = false;
        for (MediaSessionManager.OnActiveSessionsChangedListener listener : new ArrayList<>(added)) {
            super.removeOnActiveSessionsChangedListener(listener);
            listener.onActiveSessionsChanged(new ArrayList<>());
        }
    }

    /** Access given back. A dropped listener stays dropped till it's removed and added again. */
    void give() {
        allowed = true;
    }

    @Resetter
    public static void reset() {
        added.clear();
        allowed = true;
        ShadowMediaSessionManager.reset();
    }
}
