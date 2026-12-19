package com.sana.assistant;

import android.content.Context;
import android.util.Log;

import java.io.DataInputStream;

public class WakeWordTest {

    private static final String TAG = "SANA_AI_TEST";

    public static void runTest(Context context) {

        Log.d(TAG, "Starting SANA AI Model Test");

        try (WakeWordDetector detector =
                     new WakeWordDetector(context)) {

            float[] audio = new float[32000];

            // Load existing reference voice sample

            try (DataInputStream stream =
                         new DataInputStream(
                                 context.getAssets()
                                         .open("test_audio.bin")
                         )) {

                for (int i = 0; i < audio.length; i++) {

                    int bits = Integer.reverseBytes(
                            stream.readInt()
                    );

                    audio[i] = Float.intBitsToFloat(bits);
                }
            }

            // Test 1: Hey SANA audio

            long start = System.nanoTime();

            float positiveScore = detector.predict(audio);

            long elapsed =
                    (System.nanoTime() - start) / 1000000;

            // Test 2: Silence

            float[] silence = new float[32000];

            float silenceScore = detector.predict(silence);

            // Test 3: Random background noise

            float[] noise = new float[32000];

            java.util.Random random =
                    new java.util.Random(42);

            for (int i = 0; i < noise.length; i++) {

                noise[i] = (random.nextFloat() * 2 - 1)
                        * 0.02f;
            }

            float noiseScore = detector.predict(noise);

            boolean positivePassed = positiveScore >= 0.80f;
            boolean silencePassed = silenceScore < 0.80f;
            boolean noisePassed = noiseScore < 0.80f;

            Log.d(TAG, "============================");
            Log.d(TAG, "SANA AI TEST RESULTS");
            Log.d(TAG, "============================");

            Log.d(TAG, "Hey SANA score: " + positiveScore);

            Log.d(TAG, "Silence score: " + silenceScore);

            Log.d(TAG, "Noise score: " + noiseScore);

            Log.d(TAG, "Processing time: " + elapsed + " ms");

            Log.d(TAG, "Wake word test: "
                    + (positivePassed ? "PASSED" : "FAILED"));

            Log.d(TAG, "Silence test: "
                    + (silencePassed ? "PASSED" : "FAILED"));

            Log.d(TAG, "Noise test: "
                    + (noisePassed ? "PASSED" : "FAILED"));

            if (positivePassed && silencePassed && noisePassed) {

                Log.d(TAG, "SANA AI MODEL TEST PASSED");

            } else {

                Log.w(TAG, "SANA AI MODEL NEEDS REVIEW");
            }

        } catch (Exception e) {

            Log.e(TAG, "SANA AI MODEL TEST FAILED", e);
        }
    }
}