from pathlib import Path
import tensorflow as tf

ROOT = Path("dataset")
OUT = Path("output")
OUT.mkdir(exist_ok=True)

ds = tf.keras.utils.image_dataset_from_directory(
    ROOT, labels="inferred", label_mode="binary", image_size=(224, 224),
    batch_size=8, validation_split=0.2, subset="both", seed=42
)
train, val = ds
model = tf.keras.Sequential([
    tf.keras.layers.Rescaling(1./255),
    tf.keras.layers.Conv2D(16, 3, activation="relu"),
    tf.keras.layers.MaxPooling2D(),
    tf.keras.layers.Conv2D(32, 3, activation="relu"),
    tf.keras.layers.GlobalAveragePooling2D(),
    tf.keras.layers.Dense(1, activation="sigmoid")
])
model.compile(optimizer="adam", loss="binary_crossentropy", metrics=["accuracy"])
callbacks = [
    tf.keras.callbacks.EarlyStopping(
        monitor="val_accuracy", patience=8, mode="max", restore_best_weights=True
    )
]
model.fit(train, validation_data=val, epochs=50, callbacks=callbacks)

# Report validation errors: class 0 = ball, class 1 = no_ball.
y_true = []
y_pred = []
for images, labels in val:
    probs = model.predict(images, verbose=0).reshape(-1)
    y_true.extend(labels.numpy().astype(int).reshape(-1))
    y_pred.extend((probs >= 0.5).astype(int))
tp = sum(t == 1 and p == 1 for t, p in zip(y_true, y_pred))
tn = sum(t == 0 and p == 0 for t, p in zip(y_true, y_pred))
fp = sum(t == 0 and p == 1 for t, p in zip(y_true, y_pred))
fn = sum(t == 1 and p == 0 for t, p in zip(y_true, y_pred))
total = max(1, len(y_true))
metrics = (f"validation_total={len(y_true)}\n"
           f"accuracy={(tp + tn) / total:.4f}\n"
           f"confusion_matrix=[[{tn},{fp}],[{fn},{tp}]]\n"
           f"no_ball_as_ball_false_positive={fp}\n"
           f"ball_as_no_ball_false_negative={fn}\n")
(OUT / "validation_metrics.txt").write_text(metrics)
print(metrics)
converter = tf.lite.TFLiteConverter.from_keras_model(model)
(OUT / "model.tflite").write_bytes(converter.convert())
print("created", OUT / "model.tflite")
