package com.sana.assistant;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Binder;
import android.os.IBinder;
import android.util.Log;

public class SanaForegroundService extends Service {

    private static final String TAG = "SANA_SERVICE";

    private static final String CHANNEL_ID =
            "sana_background_channel";

    private static final int NOTIFICATION_ID = 1001;

    public static final String ACTION_START =
            "com.sana.assistant.START_SERVICE";

    public static final String ACTION_STOP =
            "com.sana.assistant.STOP_SERVICE";

    private static volatile boolean serviceRunning = false;

    private SanaVoiceEngine engine;

    private SanaEngineListener uiListener;

    private boolean stopping = false;

    private String status = "SANA stopped";

    private String userText = "You:";

    private String responseText = "SANA:";

    private boolean conversationRunning = false;

    private final IBinder binder = new LocalBinder();

    public class LocalBinder extends Binder {

        public SanaForegroundService getService() {

            return SanaForegroundService.this;
        }
    }

    public static boolean isServiceRunning() {

        return serviceRunning;
    }

    public void attachListener(SanaEngineListener listener) {

        uiListener = listener;

        listener.onStatusChanged(status);

        listener.onUserTextChanged(userText);

        listener.onResponseTextChanged(responseText);

        listener.onConversationStateChanged(
                conversationRunning);
    }

    public void detachListener(SanaEngineListener listener) {

        if (uiListener == listener) {

            uiListener = null;
        }
    }

    public void toggleConversation() {

        if (engine == null || stopping) return;

        if (engine.isRunning()) {

            engine.stopConversation();

        } else {

            engine.startConversation();
        }
    }

    @Override
    public void onCreate() {

        super.onCreate();

        createNotificationChannel();

        Log.d(TAG, "Foreground service created");

        // Installed applications detection
        AppManager appManager = new AppManager(this);

        org.json.JSONArray apps =
                appManager.getInstalledApps();

        Log.d("SANA_APPS", "Total apps: " + apps.length());

        for (int i = 0; i < apps.length(); i++) {

            org.json.JSONObject app = apps.optJSONObject(i);

            if (app != null) {

                Log.d("SANA_APPS",
                        app.optString("app_name")
                                + " --> "
                                + app.optString("package_name"));
            }
        }
    }

    @Override
    public int onStartCommand(
            Intent intent,
            int flags,
            int startId) {

        String action = intent == null
                ? null : intent.getAction();

        if (ACTION_STOP.equals(action)) {

            stopSanaService();

            return START_NOT_STICKY;
        }

        if (!ACTION_START.equals(action)) {

            if (!serviceRunning) stopSelf();

            return START_NOT_STICKY;
        }

        if (serviceRunning || stopping) {

            return START_NOT_STICKY;
        }

        try {

            Notification notification =
                    createNotification();

            if (Build.VERSION.SDK_INT >= 30) {

                startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                );

            } else {

                startForeground(
                        NOTIFICATION_ID,
                        notification
                );
            }

            serviceRunning = true;

            engine = new SanaVoiceEngine(
                    this,
                    new SanaEngineListener() {

                        @Override
                        public void onStatusChanged(String value) {

                            status = value;

                            if (uiListener != null) {

                                uiListener.onStatusChanged(value);
                            }
                        }

                        @Override
                        public void onUserTextChanged(String value) {

                            userText = value;

                            if (uiListener != null) {

                                uiListener.onUserTextChanged(value);
                            }
                        }

                        @Override
                        public void onResponseTextChanged(String value) {

                            responseText = value;

                            if (uiListener != null) {

                                uiListener.onResponseTextChanged(value);
                            }
                        }

                        @Override
                        public void onConversationStateChanged(
                                boolean running) {

                            conversationRunning = running;

                            if (uiListener != null) {

                                uiListener.onConversationStateChanged(
                                        running);
                            }
                        }
                    }
            );

            engine.start();

            Log.d(TAG, "Background voice engine started");

        } catch (Exception e) {

            Log.e(TAG, "Service startup failed", e);

            stopSanaService();
        }

        return START_NOT_STICKY;
    }

    private void createNotificationChannel() {

        NotificationChannel channel =
                new NotificationChannel(
                        CHANNEL_ID,
                        "SANA Background Assistant",
                        NotificationManager.IMPORTANCE_LOW
                );

        channel.setDescription(
                "Keeps SANA available in the background");

        channel.setShowBadge(false);

        NotificationManager manager =
                getSystemService(NotificationManager.class);

        if (manager != null) {

            manager.createNotificationChannel(channel);
        }
    }

    private Notification createNotification() {

        Intent openIntent =
                new Intent(this, MainActivity.class);

        openIntent.setFlags(
                Intent.FLAG_ACTIVITY_SINGLE_TOP |
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
        );

        PendingIntent openPendingIntent =
                PendingIntent.getActivity(
                        this,
                        100,
                        openIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT |
                                PendingIntent.FLAG_IMMUTABLE
                );

        Intent stopIntent =
                new Intent(this, SanaForegroundService.class);

        stopIntent.setAction(ACTION_STOP);

        PendingIntent stopPendingIntent =
                PendingIntent.getService(
                        this,
                        101,
                        stopIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT |
                                PendingIntent.FLAG_IMMUTABLE
                );

        Notification.Builder builder =
                new Notification.Builder(this, CHANNEL_ID)

                        .setContentTitle("SANA Assistant")

                        .setContentText(
                                "Background voice assistant enabled")

                        .setSmallIcon(
                                android.R.drawable.ic_btn_speak_now)

                        .setContentIntent(openPendingIntent)

                        .setOngoing(true)

                        .setOnlyAlertOnce(true)

                        .setShowWhen(false)

                        .setCategory(Notification.CATEGORY_SERVICE)

                        .addAction(
                                android.R.drawable.ic_menu_close_clear_cancel,
                                "Stop SANA",
                                stopPendingIntent
                        );

        if (Build.VERSION.SDK_INT >= 31) {

            builder.setForegroundServiceBehavior(
                    Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }

        return builder.build();
    }

    private void stopSanaService() {

        if (stopping) return;

        stopping = true;

        Runnable finish = () -> {

            engine = null;

            serviceRunning = false;

            conversationRunning = false;

            status = "SANA stopped";

            stopForeground(STOP_FOREGROUND_REMOVE);

            if (uiListener != null) {

                uiListener.onStatusChanged(status);

                uiListener.onConversationStateChanged(false);
            }

            stopping = false;

            stopSelf();

            Log.d(TAG, "SANA stopped");
        };

        if (engine != null) {

            engine.shutdown(finish);

        } else {

            finish.run();
        }
    }

    @Override
    public IBinder onBind(Intent intent) {

        return binder;
    }

    @Override
    public void onDestroy() {

        uiListener = null;

        if (engine != null && !stopping) {

            SanaVoiceEngine old = engine;

            engine = null;

            old.shutdown(() ->
                    Log.d(TAG, "Voice engine released"));
        }

        serviceRunning = false;

        stopForeground(STOP_FOREGROUND_REMOVE);

        super.onDestroy();
    }
}
