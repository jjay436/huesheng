#!/bin/bash
# 汇声（QingBo）构建脚本：aapt2 -> javac -> d8 -> 重打包 -> zipalign -> apksigner
#
# 依赖（都要先进 PATH，或按下面的环境变量给出）：
#   ANDROID_HOME  Android SDK（用到 platforms/android-35/android.jar、build-tools 里的 aapt2/d8/zipalign/apksigner）
#   JAVA_HOME     JDK 17
# 签名（不入库，自己准备 keystore）：
#   QINGBO_KS       keystore 文件路径
#   QINGBO_KS_PASS  keystore 口令
#   QINGBO_KEY_ALIAS（可选，默认 qingbo）
#   QINGBO_BUILD_TOOLS（可选，build-tools 不在 $ANDROID_HOME/build-tools 时指定）
# 用法示例：
#   ANDROID_HOME=~/Android/Sdk JAVA_HOME=~/jdk17 \
#   QINGBO_KS=~/keys/release.jks QINGBO_KS_PASS=****** bash build.sh
set -e
cd "$(dirname "$0")"

# --- 工具链 ---
if [ -z "$ANDROID_HOME" ] && [ -n "$ANDROID_SDK_ROOT" ]; then ANDROID_HOME=$ANDROID_SDK_ROOT; fi
[ -n "$ANDROID_HOME" ] || { echo "缺 ANDROID_HOME"; exit 1; }
[ -n "$JAVA_HOME" ] || { echo "缺 JAVA_HOME"; exit 1; }
# build-tools 可以单独指定（有些便携 SDK 把它解在别处）
if [ -n "$QINGBO_BUILD_TOOLS" ]; then
  BT=$QINGBO_BUILD_TOOLS
else
  BT=$(ls -d "$ANDROID_HOME"/build-tools/* 2>/dev/null | sort -V | tail -1)
fi
ANDROID_JAR=$(ls "$ANDROID_HOME"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -1)
export PATH=$JAVA_HOME/bin:$BT:$PATH
[ -n "$BT" ] && [ -n "$ANDROID_JAR" ] || { echo "找不到 build-tools 或 android.jar"; exit 1; }

# --- 签名 ---
[ -n "$QINGBO_KS" ] || { echo "缺 QINGBO_KS（keystore 路径）"; exit 1; }
[ -n "$QINGBO_KS_PASS" ] || { echo "缺 QINGBO_KS_PASS（keystore 口令）"; exit 1; }
ALIAS=${QINGBO_KEY_ALIAS:-qingbo}

OUT=out
APK=qingbo.apk
LIBJARS=$(ls libs/annotation.jar libs/guava.jar libs/failureaccess.jar libs/jlayer.jar libs/*/classes.jar | paste -sd:)

rm -rf $OUT && mkdir -p $OUT/gen $OUT/classes $OUT/dex

echo "[1/6] aapt2 compile"
aapt2 compile --dir res -o $OUT/res.zip

echo "[2/6] aapt2 link"
aapt2 link -o $OUT/base.apk \
  -I "$ANDROID_JAR" \
  --manifest AndroidManifest.xml \
  --min-sdk-version 21 --target-sdk-version 34 \
  --java $OUT/gen \
  --auto-add-overlay \
  -A assets \
  $OUT/res.zip

echo "[3/6] javac"
find src $OUT/gen -name "*.java" > $OUT/sources.txt
set +e
javac -nowarn -encoding UTF-8 -source 8 -target 8 \
  -classpath "$ANDROID_JAR:$LIBJARS" \
  -d $OUT/classes @$OUT/sources.txt > $OUT/javac.log 2>&1
JC=$?
set -e
grep -vE "bootstrap class path|source value 8|target value 8|obsolete|^[0-9]+ warning" $OUT/javac.log || true
if [ $JC -ne 0 ]; then echo "javac FAILED (exit $JC)"; exit 1; fi

echo "[4/6] d8"
jar cf $OUT/classes.jar -C $OUT/classes .
d8 --min-api 21 --lib "$ANDROID_JAR" --release \
  --output $OUT/dex \
  $OUT/classes.jar $(echo "$LIBJARS" | tr ':' ' ')

echo "[5/6] repack + zipalign"
python3 - <<'PY'
import zipfile, os
src, dst = "out/base.apk", "out/packed.apk"
with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED) as zout:
    for n in zin.namelist():
        info = zin.getinfo(n)
        if n == "resources.arsc":
            zi = zipfile.ZipInfo(n, date_time=info.date_time)
            zi.compress_type = zipfile.ZIP_STORED
            zi.external_attr = info.external_attr
            zout.writestr(zi, zin.read(n))
        else:
            zout.writestr(n, zin.read(n))
    for f in sorted(os.listdir("out/dex")):
        if f.endswith(".dex"):
            zout.write(os.path.join("out/dex", f), f)
print("packed ->", dst)
PY
zipalign -f -p 4 $OUT/packed.apk $OUT/aligned.apk

echo "[6/6] sign"
apksigner sign --ks "$QINGBO_KS" --ks-pass "pass:$QINGBO_KS_PASS" \
  --key-pass "pass:$QINGBO_KS_PASS" --ks-key-alias "$ALIAS" \
  --min-sdk-version 21 --out $APK $OUT/aligned.apk

apksigner verify --print-certs $APK | head -3
ls -l $APK
