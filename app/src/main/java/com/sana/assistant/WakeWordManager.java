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
    private static final int WINDOW = 32000, HOP = 8000;
    private static final String TAG = "SANA_WAKE";

    public WakeWordManager(Context context, WakeWordListener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }
    // Public lifecycle methods are called on the main thread.
    public void initialize() { startListening(); }
    public boolean isInitialized() { return session != null && session.ready; }
    public boolean isListening() { return session != null && !session.cancelled; }
    public void startListening() {
        if (released || session != null) return;
        Session s = new Session();
        session = s;
        listener.onStatusChanged("Loading SANA wake word model...");
        new Thread(() -> run(s), "SANA-wake-inference").start();
    }
    private static class Session {
        volatile boolean cancelled, ready, finished;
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
            handler.post(() -> { if (session == s && !s.cancelled) listener.onStatusChanged("Offline wake test - no conversation"); });
            while (!s.cancelled) {
                short[] audio = s.windows.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (s.captureError != null) throw new IllegalStateException(s.captureError);
                if (audio == null) continue;
                float score = detector.predict(audio);

                double energy = 0.0;

                for (short sample : audio) {
                    double value = sample / 32768.0;
                    energy += value * value;
                }

                double rms = Math.sqrt(energy / audio.length);

                boolean match = score >= 0.80f;

                Log.i(TAG,
                    "OFFLINE_AUDIT: Score=" + score
                    + " RMS=" + rms
                    + " Match=" + match);

                // Diagnostic only.
                // Never start a Gemini conversation.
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
            final String failure = error;
            handler.post(() -> {
                if (session != s || released) return;
                session = null;
                if (failure != null) listener.onError(failure);
                else if (hit) { listener.onStatusChanged("Wake word detected"); listener.onWakeWordDetected(); }
            });
        }
    }
    private void capture(Session s) {
        short[] window = new short[WINDOW];
        short[] chunk = new short[HOP];
        int filled = 0;
        try {
            while (!s.cancelled) {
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
    public void stopListening() { if (session != null) session.stopCapture(); }
    public void release() { released = true; stopListening(); }
    public void stopAndThen(Runnable action) {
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
