package com.sana.assistant;

import android.content.ComponentName;
import android.content.Context;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.util.Log;
import android.service.notification.NotificationListenerService;

public class SanaMediaAccess
        extends NotificationListenerService {

    private static final String TAG = "SANA_MEDIA";

    public static boolean playFromSearch(
            Context context,
            String packageName,
            String query
    ) {
        return "dispatched".equals(
                requestSearch(context, packageName, query));
    }

    public static String requestSearch(
            Context context,
            String packageName,
            String query
    ) {
        boolean dispatchStarted = false;

        try {
            MediaSessionManager manager =
                    (MediaSessionManager)
                    context.getSystemService(
                            Context.MEDIA_SESSION_SERVICE);

            if (manager == null) {
                return "unavailable";
            }

            ComponentName listener = new ComponentName(
                    context, SanaMediaAccess.class);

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

                long actions = state.getActions();

                Log.i(TAG, "MEDIA SESSION FOUND: " + packageName);
                Log.i(TAG, "SUPPORTED ACTIONS: " + actions);

                if ((actions &
                        PlaybackState.ACTION_PLAY_FROM_SEARCH) == 0) {

                    Log.i(TAG, "SEARCH PLAYBACK: NOT SUPPORTED");
                    continue;
                }

                if (selected != null) {
                    Log.w(TAG, "Multiple matching sessions");
                    return "unavailable";
                }

                selected = controller;
            }

            if (selected == null) {
                Log.i(TAG, "No compatible search media session");
                return "unavailable";
            }

            dispatchStarted = true;

            selected.getTransportControls()
                    .playFromSearch(query, new Bundle());

            Log.i(TAG, "NATIVE PLAYBACK REQUEST DISPATCHED");

            return "dispatched";

        } catch (Exception e) {

            Log.w(TAG, "Native media request: "
                    + e.getClass().getSimpleName());

            return dispatchStarted ? "unknown" : "unavailable";
        }
    }
}
