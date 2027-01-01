package com.sana.assistant;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.telecom.TelecomManager;
import android.telecom.VideoProfile;
import android.telephony.TelephonyManager;
import android.os.SystemClock;
import android.util.Log;

public final class SanaFastCall {

    private static final String TAG = "SANA_FAST";

    private static volatile WakeWordVerifier offline;
    private static boolean loading = false;
    private static volatile boolean speakerRequested = false;

    private SanaFastCall() {}

    public static synchronized void prepare(Context context) {

        if (offline != null || loading) {
            return;
        }

        loading = true;

        Context app = context.getApplicationContext();

        new Thread(() -> {

            try {
                offline = new WakeWordVerifier(app);

                Log.i(TAG, "OFFLINE CALL MODEL READY");

            } catch (Exception | LinkageError e) {

                Log.e(TAG, "Offline model initialization failed", e);

            } finally {

                synchronized (SanaFastCall.class) {
                    loading = false;
                }
            }

        }, "SANA-fast-model").start();
    }

    public static int callState(Context context) {

        try {

            if (context.checkSelfPermission(
                    Manifest.permission.READ_PHONE_STATE)
                    != PackageManager.PERMISSION_GRANTED) {
                return -1;
            }

            TelephonyManager manager =
                    (TelephonyManager) context.getSystemService(
                            Context.TELEPHONY_SERVICE);

            return manager == null
                    ? -1 : manager.getCallState();

        } catch (Exception e) {
            return -1;
        }
    }

    public static boolean isRinging(Context context) {

        return callState(context)
                == TelephonyManager.CALL_STATE_RINGING;
    }

    public static boolean isCallActive(Context context) {

        return callState(context)
                == TelephonyManager.CALL_STATE_OFFHOOK;
    }

    public static boolean matches(short[] audio) {

        WakeWordVerifier recognizer = offline;

        return recognizer != null
                && recognizer.matchesAnswerCommand(audio);
    }

    public static String incomingAction(short[] audio) {

        WakeWordVerifier recognizer = offline;

        return recognizer == null
                ? "" : recognizer.incomingAction(audio);
    }

    public static boolean isSpeakerActive(Context context) {

        try {
            android.media.AudioManager audio =
                    (android.media.AudioManager)
                    context.getSystemService(Context.AUDIO_SERVICE);

            if (audio == null) {
                return false;
            }

            if (android.os.Build.VERSION.SDK_INT >= 31) {

                android.media.AudioDeviceInfo device =
                        audio.getCommunicationDevice();

                return device != null
                        && device.getType()
                        == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER;
            }

            return audio.isSpeakerphoneOn();

        } catch (Exception e) {
            return false;
        }
    }

    public static synchronized void clearSpeakerRequest(Context context) {

        if (!speakerRequested) {
            return;
        }

        try {
            android.media.AudioManager audio =
                    (android.media.AudioManager)
                    context.getSystemService(Context.AUDIO_SERVICE);

            if (audio != null) {

                if (android.os.Build.VERSION.SDK_INT >= 31) {
                    audio.clearCommunicationDevice();
                } else {
                    audio.setSpeakerphoneOn(false);
                }
            }

            Log.i(TAG, "Speaker routing request cleared");

        } catch (Exception e) {

            Log.w(TAG, "Could not clear speaker route");

        } finally {

            speakerRequested = false;
        }
    }

    public static String enableSpeaker(Context context) {

        if (!isCallActive(context)) {
            return "No connected call";
        }

        if (isSpeakerActive(context)) {
            return "Call connected; speaker already active";
        }

        long start = SystemClock.elapsedRealtime();

        try {

            android.media.AudioManager audio =
                    (android.media.AudioManager)
                    context.getSystemService(Context.AUDIO_SERVICE);

            if (audio == null) {
                return "Call connected; speaker unavailable";
            }

            if (android.os.Build.VERSION.SDK_INT >= 31) {

                android.media.AudioDeviceInfo speaker = null;

                for (android.media.AudioDeviceInfo device :
                        audio.getAvailableCommunicationDevices()) {

                    if (device.getType() ==
                            android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {

                        speaker = device;
                        break;
                    }
                }

                if (speaker == null) {
                    return "Call connected; speaker route unavailable";
                }

                if (!audio.setCommunicationDevice(speaker)) {
                    return "Call connected; speaker request rejected";
                }

                speakerRequested = true;

            } else {

                audio.setSpeakerphoneOn(true);
                speakerRequested = true;
            }

            long deadline =
                    SystemClock.elapsedRealtime() + 1500L;

            while (SystemClock.elapsedRealtime() < deadline) {

                if (!isCallActive(context)) {
                    clearSpeakerRequest(context);
                    return "Call ended during speaker routing";
                }

                if (isSpeakerActive(context)) {

                    Log.i(TAG, "SPEAKER ROUTE VERIFIED: "
                            + (SystemClock.elapsedRealtime() - start)
                            + " ms");

                    return "Call connected with speaker";
                }

                Thread.sleep(50L);
            }

            clearSpeakerRequest(context);

            return "Call connected; speaker route not verified";

        } catch (InterruptedException e) {

            Thread.currentThread().interrupt();
            clearSpeakerRequest(context);

            return "Speaker routing interrupted";

        } catch (Exception e) {

            clearSpeakerRequest(context);

            Log.e(TAG, "Speaker routing failed", e);

            return "Call connected; Android rejected speaker control";
        }
    }

    public static String answerAndSpeaker(Context context) {

        String result = answer(context);

        if (!"Call connected".equals(result)
                || !isCallActive(context)) {
            return result;
        }

        String speakerResult = enableSpeaker(context);

        if (isSpeakerActive(context)) {
            return speakerResult;
        }

        if (!isCallActive(context)) {
            return speakerResult;
        }

        Log.i(TAG, "SPEAKER ACCESSIBILITY FALLBACK");

        boolean requested = new ActionExecutor()
                .enableVisibleCallSpeaker(context);

        if (!requested) {
            return speakerResult;
        }

        try {

            long deadline =
                    SystemClock.elapsedRealtime() + 1500L;

            while (SystemClock.elapsedRealtime() < deadline) {

                if (!isCallActive(context)) {
                    return "Call ended";
                }

                if (isSpeakerActive(context)) {

                    Log.i(TAG, "SPEAKER UI ROUTE VERIFIED");

                    return "Call connected with speaker";
                }

                Thread.sleep(50L);
            }

        } catch (InterruptedException e) {

            Thread.currentThread().interrupt();
        }

        return "Call connected; speaker activation not verified";
    }

    public static boolean matchesEnd(short[] audio) {

        WakeWordVerifier recognizer = offline;

        return recognizer != null
                && recognizer.matchesEndCommand(audio);
    }

    public static boolean isPrivateCallRoute(Context context) {

        try {
            android.media.AudioManager audio =
                    (android.media.AudioManager)
                    context.getSystemService(Context.AUDIO_SERVICE);

            if (audio == null) {
                return false;
            }

            if (android.os.Build.VERSION.SDK_INT >= 31) {

                android.media.AudioDeviceInfo device =
                        audio.getCommunicationDevice();

                if (device == null) {
                    return false;
                }

                switch (device.getType()) {

                    case android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE:
                    case android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET:
                    case android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
                    case android.media.AudioDeviceInfo.TYPE_BLE_HEADSET:
                    case android.media.AudioDeviceInfo.TYPE_USB_HEADSET:
                        return true;

                    default:
                        return false;
                }
            }

            return !audio.isSpeakerphoneOn();

        } catch (Exception e) {
            return false;
        }
    }

    public static String end(Context context) {

        if (!isCallActive(context)) {
            return "No active call";
        }

        if (!isPrivateCallRoute(context)) {
            return "Voice hangup unavailable on speakerphone";
        }

        if (android.os.Build.VERSION.SDK_INT < 28) {
            return "Native call ending unavailable";
        }

        if (context.checkSelfPermission(
                Manifest.permission.ANSWER_PHONE_CALLS)
                != PackageManager.PERMISSION_GRANTED) {

            return "Call permission required";
        }

        long start = SystemClock.elapsedRealtime();

        try {
            TelecomManager telecom =
                    (TelecomManager) context.getSystemService(
                            Context.TELECOM_SERVICE);

            if (telecom == null || !isCallActive(context)) {
                return "No active call";
            }

            boolean accepted = telecom.endCall();

            if (!accepted) {
                return "Call disconnect rejected by Android";
            }

            Log.i(TAG, "CALL END DISPATCH: "
                    + (SystemClock.elapsedRealtime() - start)
                    + " ms");

            long deadline = SystemClock.elapsedRealtime() + 1500L;

            while (SystemClock.elapsedRealtime() < deadline) {

                if (callState(context)
                        == TelephonyManager.CALL_STATE_IDLE) {

                    Log.i(TAG, "CALL ENDED VERIFIED: "
                            + (SystemClock.elapsedRealtime() - start)
                            + " ms");

                    return "Call ended";
                }

                Thread.sleep(50L);
            }

            return "Call end requested; outcome not verified";

        } catch (InterruptedException e) {

            Thread.currentThread().interrupt();

            return "Call end verification interrupted";

        } catch (Exception e) {

            Log.e(TAG, "Call disconnect failed", e);

            return "Android denied call disconnect";
        }
    }

    public static String answer(Context context) {

        if (context.checkSelfPermission(
                Manifest.permission.ANSWER_PHONE_CALLS)
                != PackageManager.PERMISSION_GRANTED) {

            return "Call answering permission required";
        }

        if (!isRinging(context)) {
            return "No incoming call";
        }

        long start = SystemClock.elapsedRealtime();

        try {

            TelecomManager telecom =
                    (TelecomManager) context.getSystemService(
                            Context.TELECOM_SERVICE);

            if (telecom == null) {
                return "Call control unavailable";
            }

            telecom.acceptRingingCall(
                    VideoProfile.STATE_AUDIO_ONLY);

            Log.i(TAG, "CALL ANSWER DISPATCH: "
                    + (SystemClock.elapsedRealtime() - start)
                    + " ms");

            long deadline = SystemClock.elapsedRealtime() + 1500L;

            while (SystemClock.elapsedRealtime() < deadline) {

                if (isCallActive(context)) {

                    Log.i(TAG, "CALL CONNECTED: "
                            + (SystemClock.elapsedRealtime() - start)
                            + " ms");

                    return "Call connected";
                }

                Thread.sleep(50L);
            }

            return "Call answer requested; connection not verified";

        } catch (InterruptedException e) {

            Thread.currentThread().interrupt();

            return "Call verification interrupted";

        } catch (Exception e) {

            Log.e(TAG, "Call answering failed", e);

            return "Android rejected call answering";
        }
    }
}
