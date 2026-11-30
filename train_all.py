from pathlib import Path
import csv, hashlib, json, random, shutil
import numpy as np
from PIL import Image
import tensorflow as tf
from sklearn.metrics import confusion_matrix, classification_report, accuracy_score
from sklearn.model_selection import train_test_split
from sklearn.pipeline import make_pipeline
from sklearn.preprocessing import StandardScaler
from sklearn.svm import SVC
from skimage.color import rgb2gray
from skimage.feature import hog
import joblib

SEED = 42
random.seed(SEED); np.random.seed(SEED); tf.random.set_seed(SEED)
ROOT, OUT = Path("dataset"), Path("output")
OUT.mkdir(exist_ok=True)

def folder(name):
    choices = [ROOT/name, ROOT/name.replace("_", " ")]
    return next((p for p in choices if p.exists()), choices[0])

rows, seen, rejected = [], {}, []
for label, name in [(1, "ball"), (0, "no_ball")]:
    for p in folder(name).glob("*"):
        try:
            raw = p.read_bytes(); digest = hashlib.sha256(raw).hexdigest()
            with Image.open(p) as im: w, h = im.size
            if digest in seen:
                rejected.append((str(p), "duplicate", seen[digest])); continue
            seen[digest] = str(p)
            if min(w, h) < 32:
                rejected.append((str(p), "too_small", "")); continue
            rows.append((str(p), label, w, h))
        except Exception as e:
            rejected.append((str(p), "invalid", str(e)))

counts = {"ball":sum(r[1]==1 for r in rows), "no_ball":sum(r[1]==0 for r in rows)}
if min(counts.values()) < 20:
    raise SystemExit(f"Need at least 20 images per class: {counts}")

paths=np.array([r[0] for r in rows]); labels=np.array([r[1] for r in rows])
p_train, p_tmp, y_train, y_tmp = train_test_split(paths, labels, test_size=.30, stratify=labels, random_state=SEED)
p_val, p_test, y_val, y_test = train_test_split(p_tmp, y_tmp, test_size=.50, stratify=y_tmp, random_state=SEED)

def load_image(path, label):
    x=tf.io.read_file(path); x=tf.io.decode_image(x, channels=3, expand_animations=False)
    x=tf.image.resize_with_pad(x, 160, 160); return tf.cast(x, tf.float32), tf.cast(label, tf.float32)
def ds(p,y,shuffle=False):
    d=tf.data.Dataset.from_tensor_slices((p,y)).map(load_image, num_parallel_calls=tf.data.AUTOTUNE)
    if shuffle: d=d.shuffle(len(p), seed=SEED, reshuffle_each_iteration=True)
    return d.batch(16).prefetch(tf.data.AUTOTUNE)

train_ds, val_ds, test_ds = ds(p_train,y_train,True), ds(p_val,y_val), ds(p_test,y_test)
augment=tf.keras.Sequential([tf.keras.layers.RandomFlip("horizontal"),tf.keras.layers.RandomRotation(.04),tf.keras.layers.RandomZoom(.08)])
base=tf.keras.applications.MobileNetV2(input_shape=(160,160,3),include_top=False,weights="imagenet")
base.trainable=False
inp=tf.keras.Input((160,160,3)); x=augment(inp); x=tf.keras.applications.mobilenet_v2.preprocess_input(x)
x=base(x,training=False); x=tf.keras.layers.GlobalAveragePooling2D()(x); x=tf.keras.layers.Dropout(.25)(x)
out=tf.keras.layers.Dense(1,activation="sigmoid")(x); model=tf.keras.Model(inp,out)
model.compile(optimizer=tf.keras.optimizers.Adam(2e-4),loss="binary_crossentropy",metrics=["accuracy"])
callbacks=[tf.keras.callbacks.EarlyStopping(monitor="val_loss",patience=7,restore_best_weights=True),tf.keras.callbacks.ReduceLROnPlateau(monitor="val_loss",patience=3,factor=.4)]
history=model.fit(train_ds,validation_data=val_ds,epochs=40,callbacks=callbacks,verbose=2)

probs=model.predict(test_ds,verbose=0).reshape(-1); pred=(probs>=.5).astype(int)
tn,fp,fn,tp=confusion_matrix(y_test,pred,labels=[0,1]).ravel()
report={"class_mapping":{"no_ball":0,"ball":1},"counts":counts,"split":{"train":len(p_train),"validation":len(p_val),"test":len(p_test)},"cnn":{"accuracy":float(accuracy_score(y_test,pred)),"no_ball_as_ball":int(fp),"ball_as_no_ball":int(fn),"confusion_matrix":[[int(tn),int(fp)],[int(fn),int(tp)]]}}

mis=OUT/"misclassified"; shutil.rmtree(mis,ignore_errors=True); mis.mkdir()
with (OUT/"misclassified.csv").open("w",newline="") as f:
    w=csv.writer(f); w.writerow(["file","truth","prediction","ball_probability"])
    for p,t,q,pr in zip(p_test,y_test,pred,probs):
        if t!=q:
            w.writerow([p,"ball" if t else "no_ball","ball" if q else "no_ball",float(pr)])
            shutil.copy2(p,mis/(Path(p).name))

def hog_features(ps):
    z=[]
    for p in ps:
        a=np.asarray(Image.open(p).convert("RGB").resize((128,128)))/255.
        z.append(hog(rgb2gray(a),orientations=9,pixels_per_cell=(8,8),cells_per_block=(2,2)))
    return np.asarray(z)
svm=make_pipeline(StandardScaler(),SVC(kernel="rbf",class_weight="balanced"))
svm.fit(hog_features(p_train),y_train); sp=svm.predict(hog_features(p_test))
stn,sfp,sfn,stp=confusion_matrix(y_test,sp,labels=[0,1]).ravel()
report["svm"]={"accuracy":float(accuracy_score(y_test,sp)),"no_ball_as_ball":int(sfp),"ball_as_no_ball":int(sfn),"confusion_matrix":[[int(stn),int(sfp)],[int(sfn),int(stp)]]}
joblib.dump(svm,OUT/"hog_svm_model.joblib")

converter=tf.lite.TFLiteConverter.from_keras_model(model); converter.optimizations=[tf.lite.Optimize.DEFAULT]
(OUT/"model.tflite").write_bytes(converter.convert())
(OUT/"model_labels.txt").write_text("ball_output=1\nthreshold=0.65\n")
(OUT/"metrics.json").write_text(json.dumps(report,ensure_ascii=False,indent=2))
with (OUT/"rejected.csv").open("w",newline="") as f: csv.writer(f).writerows([["file","reason","detail"],*rejected])
print(json.dumps(report,ensure_ascii=False,indent=2))
