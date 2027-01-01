package com.sana.assistant;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;

public class WakeWordManager {
    public interface WakeWordListener {
        void onWakeWordDetected();
        void onStatusChanged(String status);
        void onError(String error);
    }
    private final Context context;
    private final WakeWordListener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Session session;
    private boolean released;
    private boolean waitForCallToEnd;

    private final Runnable resumeAfterCall =
            this::startListening;
    private static final int WINDOW = 32000, HOP = 8000;
    private static final String TAG = "SANA_WAKE";

    public WakeWordManager(Context context, WakeWordListener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;

        SanaFastCall.prepare(this.context);
    }
    // Public lifecycle methods are called on the main thread.
    public void initialize() { startListening(); }
    public boolean isInitialized() { return session != null && session.ready; }
    public boolean isListening() { return session != null && !session.cancelled; }
    public void startListening() {
        if (released || session != null) return;

        handler.removeCallbacks(resumeAfterCall);

        if (SanaFastCall.isCallActive(context)) {

            if (waitForCallToEnd
                    || !SanaFastCall.isPrivateCallRoute(context)) {

                listener.onStatusChanged(
                        "Call in progress - local microphone unavailable");

                handler.postDelayed(resumeAfterCall, 1000L);

                return;
            }

        } else {

            waitForCallToEnd = false;

            SanaFastCall.clearSpeakerRequest(context);
        }
        Session s = new Session();

        s.callOnly = SanaFastCall.isCallActive(context);
        session = s;
        listener.onStatusChanged("Loading SANA wake word model...");
        new Thread(() -> run(s), "SANA-wake-inference").start();
    }
    private static class Session {
        volatile boolean cancelled, ready, finished;
        volatile boolean callInterrupted;
        volatile boolean callOnly;
        volatile String captureError;
        final ArrayBlockingQueue<short[]> windows = new ArrayBlockingQueue<>(1);
        AudioRecord recorder;
        Thread capture;
        synchronized void stopCapture() {
            cancelled = true;
            if (recorder != null) {
                try { recorder.stop(); } catch (Exception ignored) {}
            }
        }
    }
    private void run(Session s) {
        boolean detected = false;
        String fastCallStatus = null;
        String error = null;
        try (WakeWordDetector detector = new WakeWordDetector(context)) {
            detector.predict(new short[WINDOW]); // warm up before capture
            if (s.cancelled) return;
            int min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            if (min <= 0) throw new IllegalStateException("Unsupported microphone format");
            synchronized (s) {
                if (s.cancelled) return;
                s.recorder = new AudioRecord(MediaRecorder.AudioSource.MIC, 16000,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                        Math.max(min * 2, 8192));
                if (s.recorder.getState() != AudioRecord.STATE_INITIALIZED)
                    throw new IllegalStateException("Microphone initialization failed");
                s.recorder.startRecording();
                if (s.recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING)
                    throw new IllegalStateException("Microphone did not start");
            }
            s.ready = true;
            s.capture = new Thread(() -> capture(s), "SANA-wake-capture");
            s.capture.start();
            handler.post(() -> { if (session == s && !s.cancelled) listener.onStatusChanged("Say \"Hey Sana\""); });
            while (!s.cancelled) {
                short[] audio = s.windows.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (s.captureError != null) throw new IllegalStateException(s.captureError);
                if (audio == null) continue;
                // RMS filter + 2 consecutive matches (see WakeWordDetector.detect)
                if (detector.detect(audio)) {

                    // Call audio must never activate Gemini Live.
                    if (s.callOnly
                            || SanaFastCall.isCallActive(context)) {

                        if (SanaFastCall.isCallActive(context)) {

                            android.util.Log.i(
                                    "SANA_FAST",
                                    "LOCAL CALL END MODE");

                            fastCallStatus = handleFastEnd(s, audio);

                        } else {

                            fastCallStatus =
                                    "Call state changed - restarting standby";
                        }

                        break;
                    }

                    if (SanaFastCall.isRinging(context)) {

                        android.util.Log.i(
                                "SANA_FAST",
                                "Incoming call: local execution selected");

                        fastCallStatus = handleFastCall(s, audio);
                        break;
                    }

                    if (SanaFastCall.isCallActive(context)) {
                        fastCallStatus = "Call in progress - SANA paused";
                        break;
                    }
                    Log.i(TAG, "Hey SANA detected");
                    detected = true;
                    break;
                }
            }
        } catch (Exception | LinkageError e) {
            if (!s.cancelled) { error = e.toString(); Log.e(TAG, "Wake word failure", e); }
        } finally {
            s.stopCapture();
            if (s.capture != null) {
                boolean interrupted = false;
                while (s.capture.isAlive()) {
                    try { s.capture.join(); } catch (InterruptedException e) { interrupted = true; }
                }
                if (interrupted) Thread.currentThread().interrupt();
            }
            synchronized (s) {
                if (s.recorder != null) { s.recorder.release(); s.recorder = null; }
            }
            s.finished = true;
            final boolean hit = detected;

            final String localResult = fastCallStatus != null
                    ? fastCallStatus
                    : (s.callInterrupted
                        ? "Call in progress - SANA paused" : null);
            final String failure = error;
            handler.post(() -> {
                if (session != s || released) return;
                session = null;
                if (localResult != null) {

                    if (s.callInterrupted
                            && SanaFastCall.isCallActive(context)) {

                        waitForCallToEnd = true;
                    }

                    listener.onStatusChanged(localResult);

                    handler.removeCallbacks(resumeAfterCall);

                    handler.postDelayed(resumeAfterCall, 500L);

                    return;
                }

                if (failure != null) listener.onError(failure);
                else if (hit) { listener.onStatusChanged("Wake word detected"); listener.onWakeWordDetected(); }
            });
        }
    }
    private String handleFastCall(
            Session s,
            short[] initialAudio
    ) throws InterruptedException {

        short[] combined = initialAudio.clone();

        long deadline =
                android.os.SystemClock.elapsedRealtime() + 3000L;

        long earliestDispatch =
                android.os.SystemClock.elapsedRealtime() + 500L;

        String action = "";

        while (!s.cancelled
                && SanaFastCall.isRinging(context)
                && android.os.SystemClock.elapsedRealtime() < deadline) {

            action = SanaFastCall.incomingAction(combined);

            long now = android.os.SystemClock.elapsedRealtime();

            if (!action.isEmpty()
                    && now >= earliestDispatch
                    && trailingQuiet(combined)) {
                break;
            }

            short[] next = s.windows.poll(
                    150,
                    java.util.concurrent.TimeUnit.MILLISECONDS);

            if (next != null) {

                int append = Math.min(HOP, next.length);
                int oldLength = combined.length;

                if (oldLength + append <= 96000) {

                    combined = java.util.Arrays.copyOf(
                            combined, oldLength + append);

                    System.arraycopy(
                            next,
                            next.length - append,
                            combined,
                            oldLength,
                            append);
                }
            }
        }

        if (s.cancelled || !SanaFastCall.isRinging(context)) {
            return "Call request cancelled";
        }

        // Evaluate all captured command audio once more.
        action = SanaFastCall.incomingAction(combined);

        if (action.isEmpty()) {
            return "Call command not confirmed";
        }

        synchronized (s) {

            if (s.cancelled
                    || !SanaFastCall.isRinging(context)) {
                return "Call request cancelled";
            }

            s.stopCapture();

            if ("answer_speaker".equals(action)) {

                android.util.Log.i(
                        "SANA_FAST",
                        "COMPOUND CALL: ANSWER AND SPEAKER");

                return SanaFastCall.answerAndSpeaker(context);
            }

            return SanaFastCall.answer(context);
        }
    }

    private boolean trailingQuiet(short[] audio) {

        int length = Math.min(3200, audio.length);

        if (length == 0) {
            return false;
        }

        double energy = 0.0;

        for (int i = audio.length - length;
                i < audio.length; i++) {

            double value = audio[i] / 32768.0;
            energy += value * value;
        }

        double rms = Math.sqrt(energy / length);

        return rms < 0.008;
    }

    private String handleFastEnd(
            Session s,
            short[] initialAudio
    ) throws InterruptedException {

        short[] candidate = initialAudio;

        long deadline =
                android.os.SystemClock.elapsedRealtime() + 2000L;

        while (!s.cancelled
                && SanaFastCall.isCallActive(context)
                && SanaFastCall.isPrivateCallRoute(context)
                && android.os.SystemClock.elapsedRealtime() < deadline) {

            if (candidate != null
                    && SanaFastCall.matchesEnd(candidate)) {

                synchronized (s) {

                    if (s.cancelled
                            || !SanaFastCall.isCallActive(context)) {
                        return "Call end cancelled";
                    }

                    s.stopCapture();

                    return SanaFastCall.end(context);
                }
            }

            candidate = s.windows.poll(
                    100,
                    java.util.concurrent.TimeUnit.MILLISECONDS);
        }

        return "Call end command not confirmed";
    }

    private void capture(Session s) {
        short[] window = new short[WINDOW];
        short[] chunk = new short[HOP];
        int filled = 0;
        try {
            while (!s.cancelled) {

                if (SanaFastCall.isCallActive(context)) {

                    s.callOnly = true;

                    if (!SanaFastCall.isPrivateCallRoute(context)) {
                        s.callInterrupted = true;
                        s.stopCapture();
                        return;
                    }

                } else if (s.callOnly) {

                    // Discard call-period audio before returning
                    // to ordinary wake listening.
                    s.callInterrupted = true;
                    s.stopCapture();
                    return;
                }

                if (s.callOnly
                        && android.os.Build.VERSION.SDK_INT >= 29) {

                    android.media.AudioRecordingConfiguration config =
                            s.recorder.getActiveRecordingConfiguration();

                    if (config != null && config.isClientSilenced()) {

                        android.util.Log.w(
                                "SANA_FAST",
                                "Android silenced microphone during call");

                        s.callInterrupted = true;
                        s.stopCapture();
                        return;
                    }
                }

                int offset = 0;
                while (offset < HOP && !s.cancelled) {
                    int n = s.recorder.read(chunk, offset, HOP - offset);
                    if (n <= 0) { if (!s.cancelled) s.captureError = "AudioRecord.read: " + n; return; }
                    offset += n;
                }
                if (s.cancelled) break;
                System.arraycopy(window, HOP, window, 0, WINDOW - HOP);
                System.arraycopy(chunk, 0, window, WINDOW - HOP, HOP);
                filled = Math.min(WINDOW, filled + HOP);
                if (filled == WINDOW) {
                    short[] copy = Arrays.copyOf(window, WINDOW);
                    s.windows.poll(); // retain latest window if inference is busy
                    s.windows.offer(copy);
                }
            }
        } catch (Exception e) { if (!s.cancelled) s.captureError = e.toString(); }
    }
    // Stop capture synchronously; worker owns release and signals completion.
    public void stopListening() {

        SanaFastCall.clearSpeakerRequest(context);

        handler.removeCallbacks(resumeAfterCall);

        if (session != null) {
            session.stopCapture();
        }
    }
    public void release() { released = true; stopListening(); }
    public void stopAndThen(Runnable action) {

        handler.removeCallbacks(resumeAfterCall);
        Session s = session;
        if (s == null) { action.run(); return; }
        session = null; // suppress pending wake callback
        s.stopCapture();
        waitForRelease(s, action);
    }
    private void waitForRelease(Session s, Runnable action) {
        // Worker sets finished only after releasing the microphone.
        if (s.finished) action.run();
        else handler.postDelayed(() -> waitForRelease(s, action), 30);
    }
}