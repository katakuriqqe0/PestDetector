from pathlib import Path

import tensorflow as tf
from tensorflow.keras import layers, models


ROOT = Path(__file__).resolve().parents[1]
DATASET_DIR = ROOT / "model" / "pest"
TRAIN_DIR = DATASET_DIR / "train"
TEST_DIR = DATASET_DIR / "test"
ASSETS_DIR = ROOT / "app" / "src" / "main" / "assets"
MODEL_OUT = ASSETS_DIR / "pest_model.tflite"
LABELS_OUT = ASSETS_DIR / "labels.txt"

IMG_SIZE = (224, 224)
BATCH_SIZE = 32
EPOCHS_HEAD = 12
EPOCHS_FINE_TUNE = 5
SEED = 123


def require_dataset() -> None:
    if not TRAIN_DIR.exists() or not TEST_DIR.exists():
        raise FileNotFoundError(
            f"Dataset must contain train/test folders: {TRAIN_DIR} and {TEST_DIR}"
        )


def build_dataset(path: Path, shuffle: bool) -> tf.data.Dataset:
    return tf.keras.utils.image_dataset_from_directory(
        path,
        image_size=IMG_SIZE,
        batch_size=BATCH_SIZE,
        shuffle=shuffle,
        seed=SEED,
        label_mode="int",
    )


def optimize_dataset(dataset: tf.data.Dataset) -> tf.data.Dataset:
    return dataset.cache().prefetch(tf.data.AUTOTUNE)


def build_model(class_count: int) -> tf.keras.Model:
    data_augmentation = tf.keras.Sequential(
        [
            layers.RandomFlip("horizontal"),
            layers.RandomRotation(0.08),
            layers.RandomZoom(0.12),
            layers.RandomContrast(0.12),
        ],
        name="augmentation",
    )

    base_model = tf.keras.applications.MobileNetV2(
        input_shape=(224, 224, 3),
        include_top=False,
        weights="imagenet",
    )
    base_model.trainable = False

    inputs = layers.Input(shape=(224, 224, 3), name="image")
    x = data_augmentation(inputs)
    x = tf.keras.applications.mobilenet_v2.preprocess_input(x)
    x = base_model(x, training=False)
    x = layers.GlobalAveragePooling2D()(x)
    x = layers.Dropout(0.35)(x)
    x = layers.Dense(128, activation="relu")(x)
    x = layers.Dropout(0.25)(x)
    outputs = layers.Dense(class_count, activation="softmax", name="pest")(x)

    model = models.Model(inputs, outputs)
    model.compile(
        optimizer=tf.keras.optimizers.Adam(learning_rate=1e-3),
        loss="sparse_categorical_crossentropy",
        metrics=["accuracy"],
    )
    return model


def fine_tune(model: tf.keras.Model) -> None:
    base_model = next(layer for layer in model.layers if layer.name.startswith("mobilenetv2"))
    base_model.trainable = True

    for layer in base_model.layers[:-35]:
        layer.trainable = False

    model.compile(
        optimizer=tf.keras.optimizers.Adam(learning_rate=1e-5),
        loss="sparse_categorical_crossentropy",
        metrics=["accuracy"],
    )


def export_tflite(model: tf.keras.Model, labels: list[str]) -> None:
    ASSETS_DIR.mkdir(parents=True, exist_ok=True)

    converter = tf.lite.TFLiteConverter.from_keras_model(model)
    converter.optimizations = [tf.lite.Optimize.DEFAULT]
    tflite_model = converter.convert()

    MODEL_OUT.write_bytes(tflite_model)
    LABELS_OUT.write_text("\n".join(labels) + "\n", encoding="utf-8")


def main() -> None:
    require_dataset()

    train_ds = build_dataset(TRAIN_DIR, shuffle=True)
    test_ds = build_dataset(TEST_DIR, shuffle=False)
    class_names = list(train_ds.class_names)

    print(f"Classes ({len(class_names)}): {class_names}")
    print(f"Train: {TRAIN_DIR}")
    print(f"Test: {TEST_DIR}")

    train_ds = optimize_dataset(train_ds)
    test_ds = optimize_dataset(test_ds)

    model = build_model(len(class_names))
    callbacks = [
        tf.keras.callbacks.EarlyStopping(
            monitor="val_accuracy",
            patience=4,
            restore_best_weights=True,
        )
    ]

    model.fit(
        train_ds,
        validation_data=test_ds,
        epochs=EPOCHS_HEAD,
        callbacks=callbacks,
    )

    fine_tune(model)
    model.fit(
        train_ds,
        validation_data=test_ds,
        epochs=EPOCHS_FINE_TUNE,
        callbacks=callbacks,
    )

    loss, accuracy = model.evaluate(test_ds, verbose=0)
    print(f"Test accuracy: {accuracy:.4f}")
    print(f"Test loss: {loss:.4f}")

    export_tflite(model, class_names)
    print(f"Saved model: {MODEL_OUT}")
    print(f"Saved labels: {LABELS_OUT}")


if __name__ == "__main__":
    main()
