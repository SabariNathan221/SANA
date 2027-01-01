import numpy as np
import librosa

SAMPLE_RATE = 16000
DURATION = 2
SAMPLES = SAMPLE_RATE * DURATION
N_MFCC = 40


def load_audio(file_path):
    audio, sr = librosa.load(
        file_path,
        sr=SAMPLE_RATE,
        mono=True
    )

    audio = librosa.util.fix_length(
        audio,
        size=SAMPLES
    )

    audio = librosa.util.normalize(audio)

    return audio


def extract_features(audio):
    mfcc = librosa.feature.mfcc(
        y=audio,
        sr=SAMPLE_RATE,
        n_mfcc=N_MFCC,
        n_fft=512,
        hop_length=160
    )

    return mfcc.astype(np.float32)


def preprocess_audio(file_path):
    audio = load_audio(file_path)
    features = extract_features(audio)

    return features


if __name__ == "__main__":
    test_audio = np.zeros(SAMPLES, dtype=np.float32)

    features = extract_features(test_audio)

    print("SANA Audio Preprocessing Ready")
    print("Sample Rate:", SAMPLE_RATE)
    print("Audio Duration:", DURATION, "seconds")
    print("Audio Samples:", SAMPLES)
    print("Feature Shape:", features.shape)