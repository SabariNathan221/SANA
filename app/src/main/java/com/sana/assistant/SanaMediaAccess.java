
package com.sana.assistant;

import android.content.ComponentName;
import android.content.Context;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;

public class SanaMediaAccess
        extends NotificationListenerService {

    public static boolean playFromSearch(
            Context context,
            String packageName,
            String query
    ) {

        try {

            MediaSessionManager manager =
                    (MediaSessionManager)
                    context.getSystemService(
                            Context.MEDIA_SESSION_SERVICE
                    );

            if (manager == null) {
                return false;
            }

            ComponentName listener =
                    new ComponentName(
                            context,
                            SanaMediaAccess.class
                    );

            MediaController selected = null;

            for (MediaController controller :
                    manager.getActiveSessions(listener)) {

                if (!packageName.equals(
                        controller.getPackageName())) {
                    continue;
                }

                PlaybackState state =
                        controller.getPlaybackState();

                if (state == null) {
                    continue;
                }

                if ((state.getActions()
                        & PlaybackState.ACTION_PLAY_FROM_SEARCH)
                        == 0) {
                    continue;
                }

                if (selected != null) {
                    return false;
                }

                selected = controller;
            }

            if (selected == null) {
                return false;
            }

            selected.getTransportControls()
                    .playFromSearch(query, new Bundle());

            return true;

        } catch (Exception e) {
            return false;
        }
    }
}
