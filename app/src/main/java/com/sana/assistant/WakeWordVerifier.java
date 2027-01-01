package com.sana.assistant;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;

public class WakeWordVerifier implements AutoCloseable {

    private static final String TAG = "SANA_VERIFY";

    private static final String ASSET_MODEL = "model-en-us";

    private static final String WAKE_GRAMMAR =
            "[\"sana\", \"hey sana\", "
            + "\"center\", \"summer\", "
            + "\"her center\", \"the center\", "
            + "\"hey center\", \"[unk]\"]";

    private static final Object MODEL_LOCK = new Object();

    private final Model model;
    private final File traceFlag;

    public WakeWordVerifier(Context context) throws IOException {

        traceFlag = new File(
                context.getFilesDir(),
                "sana_wake_test.flag"
        );

        File modelDirectory;

        synchronized (MODEL_LOCK) {

            modelDirectory = new File(
                    context.getNoBackupFilesDir(),
                    "sana-vosk-en-us-v1"
            );

            File marker = new File(modelDirectory, ".ready");

            if (!marker.isFile()) {

                Log.i(TAG, "Preparing offline speech model");

                copyAssetTree(
                        context.getAssets(),
                        ASSET_MODEL,
                        modelDirectory
                );

                if (!marker.createNewFile() && !marker.isFile()) {
                    throw new IOException("Could not mark model ready");
                }
            }
        }

        model = new Model(modelDirectory.getAbsolutePath());

        Log.i(TAG, "Offline wake verification ready");
    }

    private static void copyAssetTree(
            AssetManager assets,
            String path,
            File destination
    ) throws IOException {

        String[] children = assets.list(path);

        if (children != null && children.length > 0) {

            if (!destination.exists() && !destination.mkdirs()) {
                throw new IOException("Could not create model directory");
            }

            for (String child : children) {

                copyAssetTree(
                        assets,
                        path + "/" + child,
                        new File(destination, child)
                );
            }

        } else {

            File parent = destination.getParentFile();

            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw new IOException("Could not create parent directory");
            }

            try (InputStream input = assets.open(path);
                 FileOutputStream output = new FileOutputStream(destination)) {

                byte[] buffer = new byte[16384];

                int length;

                while ((length = input.read(buffer)) != -1) {
                    output.write(buffer, 0, length);
                }
            }
        }
    }

    public synchronized boolean matchesAnswerCommand(short[] audio) {

        String[] commands = {
                "answer call",
                "answer the call",
                "attend call",
                "attend the call",
                "call attend",
                "pick up the call",
                "call attend pannu",
                "call answer pannu"
        };

        return !recognizeCallCommand(audio, commands).isEmpty();
    }

    public synchronized boolean matchesEndCommand(short[] audio) {

        String[] commands = {
                "end call",
                "end the call",
                "cut call",
                "cut the call",
                "disconnect the call",
                "hang up",
                "hang up the call",
                "call cut pannu"
        };

        return !recognizeCallCommand(audio, commands).isEmpty();
    }

    public synchronized String incomingAction(short[] audio) {

        String[] commands = {
                "answer call",
                "answer the call",
                "attend call",
                "attend the call",
                "call attend",
                "pick up the call",
                "call attend pannu",
                "call answer pannu",

                "answer call on speaker",
                "answer the call on speaker",
                "answer the call and turn on speaker",
                "answer the call and turn on the speaker",
                "answer call and enable speaker",
                "attend call and turn on speaker",
                "attend the call on speaker",
                "pick up the call on speaker",
                "call attend and speaker on",
                "call attend panni speaker podu",
                "call attend pannu speaker podu"
        };

        String text = recognizeCallCommand(audio, commands);

        if (text.isEmpty()) {
            return "";
        }

        return text.contains("speaker")
                ? "answer_speaker" : "answer";
    }

    private String recognizeCallCommand(
            short[] audio,
            String[] commands
    ) {

        java.util.Set<String> accepted =
                new java.util.HashSet<>();

        org.json.JSONArray grammar = new org.json.JSONArray();

        for (String command : commands) {

            for (String prefix : new String[]{
                    "", "hey sana ", "sana "
            }) {

                String phrase = prefix + command;
                accepted.add(phrase);
                grammar.put(phrase);
            }
        }

        grammar.put("do not answer the call");
        grammar.put("do not attend the call");
        grammar.put("do not end the call");
        grammar.put("do not cut the call");
        grammar.put("do not hang up");
        grammar.put("[unk]");

        java.nio.ByteBuffer pcm =
                java.nio.ByteBuffer.allocate(audio.length * 2)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN);

        for (short sample : audio) {
            pcm.putShort(sample);
        }

        byte[] bytes = pcm.array();

        try (org.vosk.Recognizer recognizer =
                     new org.vosk.Recognizer(
                             model, 16000.0f, grammar.toString()
                     )) {

            recognizer.setWords(true);

            org.json.JSONObject first = null;

            if (recognizer.acceptWaveForm(bytes, bytes.length)) {
                first = new org.json.JSONObject(
                        recognizer.getResult());
            }

            org.json.JSONObject last =
                    new org.json.JSONObject(
                            recognizer.getFinalResult());

            if (first != null
                    && !first.optString("text", "").trim().isEmpty()) {

                if (!last.optString("text", "").trim().isEmpty()) {
                    return "";
                }

                last = first;
            }

            String text = last.optString("text", "")
                    .trim()
                    .toLowerCase(java.util.Locale.ROOT)
                    .replaceAll("\\s+", " ");

            if (!accepted.contains(text)) {
                return "";
            }

            org.json.JSONArray words =
                    last.optJSONArray("result");

            if (words == null || words.length() == 0) {
                return "";
            }

            for (int i = 0; i < words.length(); i++) {

                if (words.getJSONObject(i)
                        .optDouble("conf", 0.0) < 0.85) {
                    return "";
                }
            }

            android.util.Log.i(
                    "SANA_FAST",
                    "Explicit offline call command recognized");

            return text;

        } catch (Exception e) {

            android.util.Log.w(
                    "SANA_FAST",
                    "Offline command recognition unavailable");

            return "";
        }
    }

    public boolean verify(short[] audio) {

        long start = android.os.SystemClock.elapsedRealtime();

        ByteBuffer pcm = ByteBuffer
                .allocate(audio.length * 2)
                .order(ByteOrder.LITTLE_ENDIAN);

        for (short sample : audio) {
            pcm.putShort(sample);
        }

        byte[] bytes = pcm.array();

        try (Recognizer recognizer = new Recognizer(model, 16000.0f, WAKE_GRAMMAR)) {

            String text = "";

            if (recognizer.acceptWaveForm(bytes, bytes.length)) {

                text = new JSONObject(recognizer.getResult())
                        .optString("text", "");
            }

            text = (text + " " +
                    new JSONObject(recognizer.getFinalResult())
                            .optString("text", ""))
                    .toLowerCase(Locale.ROOT)
                    .trim()
                    .replaceAll("\\s+", " ");

            long traceAge = System.currentTimeMillis()
                    - traceFlag.lastModified();

            if (traceFlag.isFile()
                    && traceAge >= 0
                    && traceAge < 90000L) {

                Log.d(TAG, "WAKE TEST TEXT: [" + text + "]");
            }

            boolean accepted =
                    text.equals("sana")
                    || text.equals("hey sana");

            Log.i(TAG,
                    "Offline verification: "
                    + (accepted ? "ACCEPTED" : "REJECTED")
                    + " | Duration: "
                    + (android.os.SystemClock.elapsedRealtime() - start)
                    + " ms");

            return accepted;

        } catch (Exception e) {

            Log.e(TAG, "Wake verification failed", e);

            return false;
        }
    }

    @Override
    public void close() {
        model.close();
    }
}
