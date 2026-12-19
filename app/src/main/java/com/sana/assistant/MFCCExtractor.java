
package com.sana.assistant;

import android.content.Context;

import java.io.IOException;
import java.io.InputStream;
import java.io.DataInputStream;

public class MFCCExtractor {

    public static final int SAMPLE_RATE = 16000;
    public static final int AUDIO_LENGTH = 32000;
    public static final int N_FFT = 512;
    public static final int HOP_LENGTH = 160;
    public static final int N_MELS = 128;
    public static final int N_MFCC = 40;
    public static final int N_FRAMES = 201;

    private final float[][] melFilters;
    private final float[][] dctMatrix;
    private final double[] hannWindow;

    public MFCCExtractor(Context context) throws IOException {

        melFilters = loadMatrix(
                context,
                "mel_filters.bin",
                N_MELS,
                N_FFT / 2 + 1
        );

        dctMatrix = loadMatrix(
                context,
                "dct_matrix.bin",
                N_MFCC,
                N_MELS
        );

        hannWindow = new double[N_FFT];

        for (int i = 0; i < N_FFT; i++) {
            hannWindow[i] =
                    0.5 - 0.5 * Math.cos(
                            2.0 * Math.PI * i / N_FFT
                    );
        }
    }

    private float[][] loadMatrix(
            Context context,
            String fileName,
            int rows,
            int cols
    ) throws IOException {

        float[][] matrix = new float[rows][cols];

        try (
                InputStream input =
                        context.getAssets().open(fileName);

                DataInputStream stream =
                        new DataInputStream(input)
        ) {

            for (int i = 0; i < rows; i++) {
                for (int j = 0; j < cols; j++) {

                    int bits = Integer.reverseBytes(
                            stream.readInt()
                    );

                    matrix[i][j] =
                            Float.intBitsToFloat(bits);
                }
            }
        }

        return matrix;
    }

    public float[][] extract(short[] pcmAudio) {

        float[] audio = new float[AUDIO_LENGTH];

        int length = Math.min(
                pcmAudio.length,
                AUDIO_LENGTH
        );

        for (int i = 0; i < length; i++) {
            audio[i] = pcmAudio[i] / 32768.0f;
        }

        return extract(audio);
    }

    public float[][] extract(float[] inputAudio) {

        float[] audio = new float[AUDIO_LENGTH];

        System.arraycopy(
                inputAudio,
                0,
                audio,
                0,
                Math.min(inputAudio.length, AUDIO_LENGTH)
        );

        // Peak normalization

        float maxAmplitude = 0;

        for (float sample : audio) {
            maxAmplitude = Math.max(
                    maxAmplitude,
                    Math.abs(sample)
            );
        }

        if (maxAmplitude >= Float.MIN_NORMAL) {

            for (int i = 0; i < audio.length; i++) {
                audio[i] /= maxAmplitude;
            }
        }

        // Center padding, matching librosa

        int padding = N_FFT / 2;

        float[] paddedAudio =
                new float[AUDIO_LENGTH + padding * 2];

        System.arraycopy(
                audio,
                0,
                paddedAudio,
                padding,
                AUDIO_LENGTH
        );

        float[][] melSpectrogram =
                new float[N_MELS][N_FRAMES];

        double[] real = new double[N_FFT];
        double[] imag = new double[N_FFT];

        double[] powerSpectrum =
                new double[N_FFT / 2 + 1];

        // Short-time Fourier Transform

        for (int frame = 0; frame < N_FRAMES; frame++) {

            int start = frame * HOP_LENGTH;

            for (int i = 0; i < N_FFT; i++) {

                real[i] =
                        paddedAudio[start + i]
                                * hannWindow[i];

                imag[i] = 0;
            }

            fft(real, imag);

            // Power spectrum

            for (int k = 0; k <= N_FFT / 2; k++) {

                powerSpectrum[k] =
                        real[k] * real[k]
                                + imag[k] * imag[k];
            }

            // Apply Mel filter bank

            for (int mel = 0; mel < N_MELS; mel++) {

                double sum = 0;

                for (int k = 0; k <= N_FFT / 2; k++) {

                    sum += melFilters[mel][k]
                            * powerSpectrum[k];
                }

                melSpectrogram[mel][frame] = (float) sum;
            }
        }

        // Convert power to decibels

        float maxDb = -Float.MAX_VALUE;

        for (int mel = 0; mel < N_MELS; mel++) {

            for (int frame = 0; frame < N_FRAMES; frame++) {

                float db = (float) (
                        10.0 * Math.log10(
                                Math.max(
                                        1e-10,
                                        melSpectrogram[mel][frame]
                                )
                        )
                );

                melSpectrogram[mel][frame] = db;

                maxDb = Math.max(maxDb, db);
            }
        }

        // Apply librosa top_db = 80

        float minDb = maxDb - 80.0f;

        for (int mel = 0; mel < N_MELS; mel++) {

            for (int frame = 0; frame < N_FRAMES; frame++) {

                melSpectrogram[mel][frame] =
                        Math.max(
                                melSpectrogram[mel][frame],
                                minDb
                        );
            }
        }

        // Discrete Cosine Transform

        float[][] mfcc =
                new float[N_MFCC][N_FRAMES];

        for (int coefficient = 0;
             coefficient < N_MFCC;
             coefficient++) {

            for (int frame = 0;
                 frame < N_FRAMES;
                 frame++) {

                double sum = 0;

                for (int mel = 0; mel < N_MELS; mel++) {

                    sum += dctMatrix[coefficient][mel]
                            * melSpectrogram[mel][frame];
                }

                mfcc[coefficient][frame] = (float) sum;
            }
        }

        return mfcc;
    }

    // Fast Fourier Transform

    private void fft(double[] real, double[] imag) {

        int n = real.length;

        for (int i = 1, j = 0; i < n; i++) {

            int bit = n >> 1;

            while ((j & bit) != 0) {
                j ^= bit;
                bit >>= 1;
            }

            j ^= bit;

            if (i < j) {

                double temp = real[i];
                real[i] = real[j];
                real[j] = temp;

                temp = imag[i];
                imag[i] = imag[j];
                imag[j] = temp;
            }
        }

        for (int len = 2; len <= n; len <<= 1) {

            double angle = -2 * Math.PI / len;

            double wLenReal = Math.cos(angle);
            double wLenImag = Math.sin(angle);

            for (int i = 0; i < n; i += len) {

                double wReal = 1;
                double wImag = 0;

                for (int j = 0; j < len / 2; j++) {

                    int u = i + j;
                    int v = i + j + len / 2;

                    double vReal =
                            real[v] * wReal
                                    - imag[v] * wImag;

                    double vImag =
                            real[v] * wImag
                                    + imag[v] * wReal;

                    real[v] = real[u] - vReal;
                    imag[v] = imag[u] - vImag;

                    real[u] += vReal;
                    imag[u] += vImag;

                    double nextReal =
                            wReal * wLenReal
                                    - wImag * wLenImag;

                    wImag =
                            wReal * wLenImag
                                    + wImag * wLenReal;

                    wReal = nextReal;
                }
            }
        }
    }
}
