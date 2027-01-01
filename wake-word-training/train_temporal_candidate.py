from pathlib import Path
from datetime import datetime

import numpy as np
import tensorflow as tf
import librosa
import soundfile as sf

from tensorflow.keras import layers
from sklearn.model_selection import train_test_split
from sklearn.utils.class_weight import compute_class_weight

from audio_preprocessing import extract_features

ROOT = Path(__file__).resolve().parent

DATASET = ROOT / "dataset"
PREVIOUS = ROOT / "wake_audit_wav"

LIVE = (
    ROOT / "live_capture" /
    "CAP_20261231174545"
)

OUTPUT = ROOT / "models" / (
    "temporal_" +
    datetime.now().strftime("%Y%m%d_%H%M%S")
)

OUTPUT.mkdir(parents=True, exist_ok=False)

SR = 16000
WINDOW = 32000
HOP = 8000

rng = np.random.default_rng(42)
tf.keras.utils.set_random_seed(42)

X_train, y_train = [], []
X_val, y_val = [], []

backgrounds = []
positive_sources = []

def fixed(audio):

    return librosa.util.fix_length(
        audio, size=WINDOW
    )

def read_pcm(file):

    return np.fromfile(
        file,
        dtype="<i2"
    ).astype(np.float32) / 32768.0

def read_wav(file):

    audio, _ = librosa.load(
        str(file), sr=SR, mono=True
    )

    return audio.astype(np.float32)

def feature(audio):

    return extract_features(
        librosa.util.normalize(
            fixed(audio)
        )
    )

def add(audio, label, validation=False):

    mfcc = feature(audio)

    if validation:

        X_val.append(mfcc)
        y_val.append(label)

    else:

        X_train.append(mfcc)
        y_train.append(label)

def windows(audio):

    if len(audio) < WINDOW:

        yield fixed(audio)
        return

    for start in range(
        0, len(audio) - WINDOW + 1, HOP
    ):

        yield audio[start:start + WINDOW]

def best_window(audio):

    if len(audio) <= WINDOW:

        return fixed(audio)

    energy = np.concatenate(
        (
            [0.0],
            np.cumsum(
                audio ** 2,
                dtype=np.float64
            )
        )
    )

    starts = np.arange(
        0, len(audio) - WINDOW + 1, 160
    )

    totals = (
        energy[starts + WINDOW] -
        energy[starts]
    )

    start = int(starts[np.argmax(totals)])

    return audio[start:start + WINDOW]

def augment(audio):

    audio = librosa.util.normalize(
        fixed(audio)
    )

    trimmed, _ = librosa.effects.trim(
        audio,
        top_db=30,
        frame_length=512,
        hop_length=160
    )

    result = audio.copy()

    if 0 < len(trimmed) < WINDOW:

        result = np.zeros(
            WINDOW,
            dtype=np.float32
        )

        position = int(
            rng.integers(
                0,
                WINDOW - len(trimmed) + 1
            )
        )

        result[
            position:position + len(trimmed)
        ] = trimmed

    if backgrounds and rng.random() < 0.75:

        noise = backgrounds[
            int(rng.integers(len(backgrounds)))
        ]

        noise = librosa.util.normalize(noise)

        result += (
            noise * rng.uniform(0.01, 0.15)
        )

    return result

print("===== ORIGINAL DATASET =====")

for category, label in [
    ("positive", 1),
    ("negative", 0)
]:

    files = sorted(
        (DATASET / category).glob("*.wav")
    )

    train_files, val_files = train_test_split(
        files,
        test_size=0.20,
        random_state=42
    )

    for file in train_files:

        audio = read_wav(file)

        add(audio, label)

        if label == 0:

            backgrounds.append(fixed(audio))

        else:

            positive_sources.append((audio, 2))

    for file in val_files:

        add(
            read_wav(file),
            label,
            validation=True
        )

print("===== PREVIOUS NEGATIVE AUDIO =====")

for file in sorted(
    (PREVIOUS / "negative").glob("*.wav")
):

    for segment in windows(read_wav(file)):

        add(segment, 0)

        backgrounds.append(segment)

print("===== LIVE NEGATIVE AUDIO =====")

for file in sorted(
    LIVE.glob("*_neg_*.pcm")
):

    validation = file.stem.endswith("_neg_tamil")

    for segment in windows(read_pcm(file)):

        add(
            segment,
            0,
            validation=validation
        )

        if not validation:

            backgrounds.append(segment)

    print(
        file.name,
        "VALIDATION" if validation else "TRAINING"
    )

print("===== LIVE POSITIVE AUDIO =====")

for file in sorted(
    LIVE.glob("*_pos_*.pcm")
):

    clip = best_window(
        read_pcm(file)
    )

    validation = file.stem.endswith("_4")

    add(
        clip,
        1,
        validation=validation
    )

    if not validation:

        positive_sources.append((clip, 18))

    print(
        file.name,
        "VALIDATION" if validation else "TRAINING"
    )

print("===== SUPPLEMENTARY POSITIVES =====")

for file in sorted(
    (PREVIOUS / "positive").glob("*.wav")
):

    clip = best_window(
        read_wav(file)
    )

    add(clip, 1)

    positive_sources.append((clip, 3))

print("===== AUDIO AUGMENTATION =====")

for audio, repetitions in positive_sources:

    for _ in range(repetitions):

        add(augment(audio), 1)

X_train = np.asarray(
    X_train,
    dtype=np.float32
)[..., None]

X_val = np.asarray(
    X_val,
    dtype=np.float32
)[..., None]

y_train = np.asarray(
    y_train,
    dtype=np.int64
)

y_val = np.asarray(
    y_val,
    dtype=np.int64
)

weights = compute_class_weight(
    class_weight="balanced",
    classes=np.array([0, 1]),
    y=y_train
)

class_weights = {
    0: float(weights[0]),
    1: float(weights[1])
}

val_class_weights = compute_class_weight(
    class_weight="balanced",
    classes=np.array([0, 1]),
    y=y_val
)

val_weights = val_class_weights[
    y_val
].astype(np.float32)

print("\n===== DATASET SUMMARY =====")

print("Training samples:", len(X_train))
print("Validation samples:", len(X_val))
print("Input shape:", X_train.shape[1:])
print("Class weights:", class_weights)

print("\n===== TEMPORAL CNN ARCHITECTURE =====")

inputs = layers.Input(
    shape=(40, 201, 1)
)

normalizer = layers.Normalization(
    axis=1,
    name="mfcc_normalization"
)

normalizer.adapt(X_train)

x = normalizer(inputs)

x = layers.Conv2D(
    16, (3, 5),
    padding="same",
    use_bias=False
)(x)

x = layers.BatchNormalization()(x)
x = layers.Activation("relu")(x)

x = layers.MaxPooling2D(
    (2, 2)
)(x)

x = layers.Conv2D(
    32, (3, 3),
    padding="same",
    use_bias=False
)(x)

x = layers.BatchNormalization()(x)
x = layers.Activation("relu")(x)

x = layers.MaxPooling2D(
    (2, 2)
)(x)

x = layers.Conv2D(
    48, (3, 3),
    padding="same",
    activation="relu"
)(x)

# Preserve the time sequence.
# Shape becomes: 50 time steps x 480 features.

x = layers.Permute(
    (2, 1, 3)
)(x)

x = layers.Reshape(
    (50, 480)
)(x)

x = layers.Dense(
    64,
    activation="relu"
)(x)

x = layers.Conv1D(
    64, 5,
    padding="same",
    activation="relu"
)(x)

x = layers.Conv1D(
    64, 3,
    dilation_rate=2,
    padding="same",
    activation="relu"
)(x)

x = layers.Conv1D(
    64, 3,
    dilation_rate=4,
    padding="same",
    activation="relu"
)(x)

average = layers.GlobalAveragePooling1D()(x)
maximum = layers.GlobalMaxPooling1D()(x)

x = layers.Concatenate()(
    [average, maximum]
)

x = layers.Dense(
    32,
    activation="relu"
)(x)

x = layers.Dropout(0.25)(x)

outputs = layers.Dense(
    1,
    activation="sigmoid"
)(x)

model = tf.keras.Model(
    inputs=inputs,
    outputs=outputs,
    name="SANA_Temporal_CNN"
)

model.compile(
    optimizer=tf.keras.optimizers.Adam(
        learning_rate=0.001
    ),
    loss="binary_crossentropy",
    metrics=["accuracy"]
)

model.summary()

print("\n===== TRAINING TEMPORAL CNN =====")

model.fit(
    X_train,
    y_train,
    validation_data=(
        X_val,
        y_val,
        val_weights
    ),
    class_weight=class_weights,
    epochs=60,
    batch_size=32,
    callbacks=[
        tf.keras.callbacks.ReduceLROnPlateau(
            monitor="val_loss",
            factor=0.5,
            patience=4,
            min_lr=0.00001
        ),
        tf.keras.callbacks.EarlyStopping(
            monitor="val_loss",
            patience=12,
            restore_best_weights=True
        )
    ],
    verbose=2
)

model.save(
    OUTPUT / "sana_wake_word.keras"
)

model.export(
    str(OUTPUT / "saved_model")
)

print("\n===== TFLITE EXPORT =====")

converter = tf.lite.TFLiteConverter.from_saved_model(
    str(OUTPUT / "saved_model")
)

converter.optimizations = [
    tf.lite.Optimize.DEFAULT
]

path = OUTPUT / "sana_wake_word.tflite"

path.write_bytes(
    converter.convert()
)

interpreter = tf.lite.Interpreter(
    model_path=str(path)
)

interpreter.allocate_tensors()

input_index = interpreter.get_input_details()[0]["index"]
output_index = interpreter.get_output_details()[0]["index"]

print(
    "TFLite input:",
    interpreter.get_input_details()[0]["shape"]
)

print(
    "TFLite output:",
    interpreter.get_output_details()[0]["shape"]
)

print("\n===== TEMPORAL MODEL AUDIT =====")

results = []

for file in sorted(LIVE.glob("*.pcm")):

    positive = "_pos_" in file.name

    validation = (
        file.stem.endswith("_4")
        if positive else
        file.stem.endswith("_neg_tamil")
    )

    scores = []

    for segment in windows(read_pcm(file)):

        item = feature(segment).reshape(
            1, 40, 201, 1
        ).astype(np.float32)

        interpreter.set_tensor(
            input_index,
            item
        )

        interpreter.invoke()

        scores.append(
            float(
                interpreter.get_tensor(
                    output_index
                )[0][0]
            )
        )

    score = max(scores)

    results.append(
        (positive, score, validation)
    )

    name = file.stem.replace(
        "CAP_20261231174545_", ""
    )

    print(
        name,
        "| Score:", round(score, 6),
        "|", "VALIDATION" if validation else "TRAINING",
        "|",
        "PASS" if (score >= 0.80) == positive
        else "FAIL"
    )

print("\n===== THRESHOLD COMPARISON =====")

for threshold in [
    0.50, 0.65, 0.80, 0.90, 0.95
]:

    tp = tn = fp = fn = 0

    for positive, score, validation in results:

        detected = score >= threshold

        if positive:

            tp += int(detected)
            fn += int(not detected)

        else:

            fp += int(detected)
            tn += int(not detected)

    print(
        f"Threshold={threshold:.2f} | "
        f"TP={tp} TN={tn} FP={fp} FN={fn}"
    )

print("\n===== RESERVED VALIDATION RESULTS =====")

for positive, score, validation in results:

    if validation:

        print(
            "POSITIVE" if positive else "NEGATIVE",
            "| Score:", round(score, 6),
            "|",
            "PASS" if (score >= 0.80) == positive
            else "FAIL"
        )

print("\n===== TEMPORAL MODEL CREATED =====")

print("Model path:", path)
print("Model size:", path.stat().st_size, "bytes")
print("Previous models unchanged.")
print("===== TEMPORAL TRAINING COMPLETED =====")

