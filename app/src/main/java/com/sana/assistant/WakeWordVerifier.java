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
