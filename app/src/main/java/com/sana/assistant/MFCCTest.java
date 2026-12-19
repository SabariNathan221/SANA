package com.sana.assistant;

import android.content.Context;
import android.util.Log;

import java.io.DataInputStream;
import java.io.IOException;

public class MFCCTest {

    private static final String TAG = "SANA_MFCC";

    private static float[] loadFloatArray(
            Context context,
            String fileName,
            int size
    ) throws IOException {

        float[] values = new float[size];

        try (DataInputStream stream =
                     new DataInputStream(
                             context.getAssets().open(fileName)
                     )) {

            for (int i = 0; i < size; i++) {

                int bits = Integer.reverseBytes(
                        stream.readInt()
                );

                values[i] = Float.intBitsToFloat(bits);
            }
        }

        return values;
    }

    public static void runTest(Context context) {

        try {

            Log.d(TAG, "Starting SANA MFCC Test");

            // Load Python reference audio

            float[] audio = loadFloatArray(
                    context,
                    "test_audio.bin",
                    32000
            );

            // Load Python reference MFCC

            float[] expected = loadFloatArray(
                    context,
                    "test_mfcc.bin",
                    40 * 201
            );

            // Generate Android MFCC

            MFCCExtractor extractor =
                    new MFCCExtractor(context);

            long startTime = System.nanoTime();

            float[][] actual = extractor.extract(audio);

            long elapsedTime =
                    (System.nanoTime() - startTime) / 1000000;

            double totalError = 0;
            double maxError = 0;
            double squaredError = 0;

            float minimum = Float.MAX_VALUE;
            float maximum = -Float.MAX_VALUE;

            double total = 0;

            int count = 0;

            // Compare Python and Java values

            for (int i = 0; i < 40; i++) {

                for (int j = 0; j < 201; j++) {

                    float pythonValue =
                            expected[i * 201 + j];

                    float javaValue = actual[i][j];

                    if (!Float.isFinite(javaValue)
                            || !Float.isFinite(pythonValue)) {
                        throw new IllegalStateException(
                                "Non-finite MFCC value"
                        );
                    }

                    double error = Math.abs(
                            pythonValue - javaValue
                    );

                    totalError += error;

                    squaredError += error * error;

                    maxError = Math.max(
                            maxError,
                            error
                    );

                    minimum = Math.min(
                            minimum,
                            javaValue
                    );

                    maximum = Math.max(
                            maximum,
                            javaValue
                    );

                    total += javaValue;

                    count++;
                }
            }

            double meanError = totalError / count;

            double rmse = Math.sqrt(
                    squaredError / count
            );

            Log.d(TAG, "============================");
            Log.d(TAG, "SANA MFCC TEST RESULTS");
            Log.d(TAG, "============================");

            Log.d(TAG, "Compared values: " + count);

            Log.d(TAG, "Minimum MFCC: " + minimum);

            Log.d(TAG, "Maximum MFCC: " + maximum);

            Log.d(TAG, "Mean MFCC: " + total / count);

            Log.d(TAG, "Mean absolute error: " + meanError);

            Log.d(TAG, "Maximum error: " + maxError);

            Log.d(TAG, "RMSE: " + rmse);

            Log.d(TAG, "Processing time: "
                    + elapsedTime + " ms");

            if (meanError < 0.01 && maxError < 0.1) {

                Log.d(TAG, "MFCC TEST PASSED");

            } else {

                Log.w(TAG, "MFCC TEST NEEDS REVIEW");
            }

        } catch (Exception e) {

            Log.e(TAG, "MFCC TEST FAILED", e);
        }
    }
}