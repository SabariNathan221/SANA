
package com.sana.assistant;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.TextView;

public class MainActivity extends Activity {

    private static final int MIC_PERMISSION = 101;

    private static final int NOTIFICATION_PERMISSION = 102;

    private static final long CONFIRMATION_TIMEOUT = 8000;

    private static MainActivity activeActivity;

    private final Handler handler =
            new Handler(Looper.getMainLooper());

    private AlertDialog confirmationDialog;

    private TextView statusText;

    private TextView userText;

    private TextView responseText;

    private Button startButton;

    private SanaForegroundService service;

    private boolean bound = false;

    private boolean visible = false;

    private boolean resumed = false;

    private boolean bindingRequested = false;


    // ==========================================
    // ACTION CONFIRMATION CALLBACK
    // ==========================================

    public interface ConfirmationCallback {

        void onResult(boolean approved);
    }


    // ==========================================
    // FOREGROUND ACTIVITY CHECK
    // ==========================================

    public static boolean isActivityAvailable() {

        MainActivity activity = activeActivity;

        return activity != null &&
                activity.visible &&
                activity.resumed &&
                !activity.isFinishing() &&
                !activity.isDestroyed();
    }


    // ==========================================
    // REQUEST APPLICATION LAUNCH CONFIRMATION
    // ==========================================

    public static void requestAppConfirmation(
            String appName,
            ConfirmationCallback callback
    ) {

        new Handler(Looper.getMainLooper()).post(() -> {

            MainActivity activity = activeActivity;

            if (!isActivityAvailable() || activity == null) {

                callback.onResult(false);

                return;
            }

            activity.showAppConfirmation(
                    appName,
                    callback
            );
        });
    }


    // ==========================================
    // SHOW CONFIRMATION DIALOG
    // ==========================================

    private void showAppConfirmation(
            String appName,
            ConfirmationCallback callback
    ) {

        if (!visible ||
                !resumed ||
                isFinishing() ||
                isDestroyed()) {

            callback.onResult(false);

            return;
        }

        if (confirmationDialog != null) {

            callback.onResult(false);

            return;
        }

        final boolean[] completed = {false};

        final boolean[] approved = {false};

        AlertDialog dialog =
                new AlertDialog.Builder(this)

                        .setTitle("Open " + appName + "?")

                        .setMessage(
                                "SANA wants to open "
                                        + appName
                                        + " on your phone."
                        )

                        .setPositiveButton(
                                "Allow",
                                (d, which) -> {

                                    approved[0] =
                                            isActivityAvailable()
                                                    && activeActivity == this;
                                }
                        )

                        .setNegativeButton(
                                "Cancel",
                                (d, which) -> {

                                    approved[0] = false;
                                }
                        )

                        .setCancelable(true)

                        .create();

        confirmationDialog = dialog;

        Runnable timeout = () -> {

            if (!completed[0]) {

                approved[0] = false;

                dialog.dismiss();
            }
        };

        dialog.setOnDismissListener(d -> {

            handler.removeCallbacks(timeout);

            if (confirmationDialog == dialog) {

                confirmationDialog = null;
            }

            if (!completed[0]) {

                completed[0] = true;

                callback.onResult(
                        approved[0] &&
                                isActivityAvailable() &&
                                activeActivity == this
                );
            }
        });

        try {

            dialog.show();

            dialog.setCanceledOnTouchOutside(false);

            handler.postDelayed(
                    timeout,
                    CONFIRMATION_TIMEOUT
            );

        } catch (Exception e) {

            confirmationDialog = null;

            handler.removeCallbacks(timeout);

            if (!completed[0]) {

                completed[0] = true;

                callback.onResult(false);
            }
        }
    }


    // ==========================================
    // CANCEL PENDING CONFIRMATION
    // ==========================================

    private void cancelPendingConfirmation() {

        if (confirmationDialog != null) {

            confirmationDialog.dismiss();
        }
    }


    // ==========================================
    // SANA ENGINE LISTENER
    // ==========================================

    private final SanaEngineListener listener =
            new SanaEngineListener() {

                @Override
                public void onStatusChanged(String status) {

                    statusText.setText(status);
                }

                @Override
                public void onUserTextChanged(String text) {

                    userText.setText(text);
                }

                @Override
                public void onResponseTextChanged(String text) {

                    responseText.setText(text);
                }

                @Override
                public void onConversationStateChanged(
                        boolean running) {

                    if (!running) {

                        cancelPendingConfirmation();
                    }

                    if (!SanaForegroundService.isServiceRunning()) {

                        startButton.setText("START SANA");

                    } else {

                        startButton.setText(
                                running
                                        ? "STOP CONVERSATION"
                                        : "TALK TO SANA"
                        );
                    }
                }
            };


    // ==========================================
    // FOREGROUND SERVICE CONNECTION
    // ==========================================

    private final ServiceConnection connection =
            new ServiceConnection() {

                @Override
                public void onServiceConnected(
                        ComponentName name,
                        IBinder binder) {

                    if (!visible) return;

                    SanaForegroundService.LocalBinder localBinder =
                            (SanaForegroundService.LocalBinder) binder;

                    service = localBinder.getService();

                    bound = true;

                    service.attachListener(listener);
                }

                @Override
                public void onServiceDisconnected(
                        ComponentName name) {

                    cancelPendingConfirmation();

                    service = null;

                    bound = false;

                    statusText.setText("SANA disconnected");

                    startButton.setText("START SANA");
                }
            };


    // ==========================================
    // ACTIVITY CREATION
    // ==========================================

    @Override
    protected void onCreate(Bundle savedInstanceState) {

        super.onCreate(savedInstanceState);

        setContentView(R.layout.activity_main);

        setVolumeControlStream(
                android.media.AudioManager.STREAM_MUSIC);

        statusText = findViewById(R.id.statusText);

        userText = findViewById(R.id.userText);

        responseText = findViewById(R.id.responseText);

        startButton = findViewById(R.id.startButton);

        statusText.setText("SANA is ready");

        startButton.setText("START SANA");

        startButton.setOnClickListener(v -> {

            if (bound &&
                    service != null &&
                    SanaForegroundService.isServiceRunning()) {

                service.toggleConversation();

            } else {

                checkPermissionsAndStart();
            }
        });
    }


    // ==========================================
    // ACTIVITY START
    // ==========================================

    @Override
    protected void onStart() {

        super.onStart();

        visible = true;

        if (SanaForegroundService.isServiceRunning()) {

            startAndBindService();

        } else {

            statusText.setText(
                    "Press START SANA to enable background listening");

            startButton.setText("START SANA");
        }
    }


    // ==========================================
    // ACTIVITY RESUME
    // ==========================================

    @Override
    protected void onResume() {

        super.onResume();

        resumed = true;

        activeActivity = this;
    }


    // ==========================================
    // ACTIVITY PAUSE
    // ==========================================

    @Override
    protected void onPause() {

        resumed = false;

        if (activeActivity == this) {

            activeActivity = null;
        }

        cancelPendingConfirmation();

        super.onPause();
    }


    // ==========================================
    // CHECK REQUIRED PERMISSIONS
    // ==========================================

    private void checkPermissionsAndStart() {

        if (!visible) return;

        if (checkSelfPermission(
                Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {

            requestPermissions(
                    new String[]{
                            Manifest.permission.RECORD_AUDIO
                    },
                    MIC_PERMISSION
            );

            return;
        }

        if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(
                        Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {

            requestPermissions(
                    new String[]{
                            Manifest.permission.POST_NOTIFICATIONS
                    },
                    NOTIFICATION_PERMISSION
            );

            return;
        }

        startAndBindService();
    }


    // ==========================================
    // START AND BIND FOREGROUND SERVICE
    // ==========================================

    private void startAndBindService() {

        if (!visible) return;

        Intent intent =
                new Intent(this, SanaForegroundService.class);

        intent.setAction(
                SanaForegroundService.ACTION_START);

        try {

            if (!SanaForegroundService.isServiceRunning()) {

                startForegroundService(intent);
            }

            if (!bindingRequested) {

                bindingRequested = bindService(
                        intent,
                        connection,
                        Context.BIND_AUTO_CREATE
                );
            }

        } catch (Exception e) {

            statusText.setText(
                    "Service error: " + e.getMessage());
        }
    }


    // ==========================================
    // PERMISSION RESULT
    // ==========================================

    @Override
    public void onRequestPermissionsResult(
            int requestCode,
            String[] permissions,
            int[] grantResults) {

        super.onRequestPermissionsResult(
                requestCode,
                permissions,
                grantResults
        );

        if (requestCode == MIC_PERMISSION ||
                requestCode == NOTIFICATION_PERMISSION) {

            if (grantResults.length > 0 &&
                    grantResults[0] ==
                            PackageManager.PERMISSION_GRANTED) {

                checkPermissionsAndStart();

            } else {

                statusText.setText(
                        "Required permission denied");
            }
        }
    }


    // ==========================================
    // ACTIVITY STOP
    // ==========================================

    @Override
    protected void onStop() {

        visible = false;

        resumed = false;

        if (activeActivity == this) {

            activeActivity = null;
        }

        cancelPendingConfirmation();

        if (service != null) {

            service.detachListener(listener);
        }

        if (bindingRequested) {

            unbindService(connection);

            bindingRequested = false;
        }

        bound = false;

        service = null;

        // Background voice engine continues running.

        super.onStop();
    }


    // ==========================================
    // ACTIVITY DESTROY
    // ==========================================

    @Override
    protected void onDestroy() {

        resumed = false;

        visible = false;

        if (activeActivity == this) {

            activeActivity = null;
        }

        cancelPendingConfirmation();

        handler.removeCallbacksAndMessages(null);

        super.onDestroy();
    }
}
