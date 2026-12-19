
package com.sana.assistant;

import android.content.Context;
import android.util.Log;

import org.tensorflow.lite.Interpreter;

import java.io.InputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public class WakeWordDetector implements AutoCloseable {

    private static final String TAG = "SANA_DETECTOR";

    private static final String MODEL_NAME =
            "sana_wake_word.tflite";

    private static final float THRESHOLD = 0.80f;

    private final Interpreter interpreter;

    private final MFCCExtractor mfccExtractor;

    private final ByteBuffer modelBuffer;

    private boolean closed = false;

    public WakeWordDetector(Context context)
            throws IOException {

        mfccExtractor = new MFCCExtractor(context);

        modelBuffer = loadModel(context);

        Interpreter.Options options =
                new Interpreter.Options();

        options.setNumThreads(2);

        interpreter = new Interpreter(
                modelBuffer,
                options
        );

        Log.d(TAG, "SANA AI model loaded successfully");
    }

    private ByteBuffer loadModel(Context context)
            throws IOException {

        byte[] modelBytes;

        try (InputStream input =
                     context.getAssets().open(MODEL_NAME)) {

            java.io.ByteArrayOutputStream output =
                    new java.io.ByteArrayOutputStream();

            byte[] buffer = new byte[4096];

            int length;

            while ((length = input.read(buffer)) != -1) {

                output.write(buffer, 0, length);
            }

            modelBytes = output.toByteArray();
        }

        ByteBuffer model = ByteBuffer.allocateDirect(
                modelBytes.length
        );

        model.order(ByteOrder.nativeOrder());

        model.put(modelBytes);

        model.rewind();

        return model;
    }

    public synchronized float predict(short[] audio) {

        ensureOpen();

        float[][] mfcc = mfccExtractor.extract(audio);

        return predictFeatures(mfcc);
    }

    public synchronized float predict(float[] audio) {

        ensureOpen();

        float[][] mfcc = mfccExtractor.extract(audio);

        return predictFeatures(mfcc);
    }

    private float predictFeatures(float[][] mfcc) {

        float[][][][] input =
                new float[1][40][201][1];

        for (int i = 0; i < 40; i++) {

            for (int j = 0; j < 201; j++) {

                input[0][i][j][0] = mfcc[i][j];
            }
        }

        float[][] output = new float[1][1];

        interpreter.run(input, output);

        float score = output[0][0];

        Log.d(TAG, "Wake word score: " + score);

        return score;
    }

    public boolean detect(short[] audio) {

        return predict(audio) >= THRESHOLD;
    }

    private void ensureOpen() {

        if (closed) {

            throw new IllegalStateException(
                    "WakeWordDetector is closed"
            );
        }
    }

    @Override
    public synchronized void close() {

        if (!closed) {

            interpreter.close();

            closed = true;

            Log.d(TAG, "SANA AI model released");
        }
    }
}
