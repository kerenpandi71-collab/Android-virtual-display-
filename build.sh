#!/usr/bin/env bash
# Build manual APK Virtual Display tanpa Gradle/AndroidX.
# Kebutuhan: JDK 17, Android SDK (platform 34 + build-tools 34.0.0),
# Kotlin compiler (kotlinc), curl + unzip untuk mengambil Shizuku API.
set -euo pipefail
cd "$(dirname "$0")"

export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/.toolchain/jdk}"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/workspace/.toolchain/sdk}}"
BT="$SDK/build-tools/34.0.0"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
OUT="${OUT:-$PWD/VirtualDisplay.apk}"
KS_PASS="${KEYSTORE_PASS:-android}"
SHIZUKU_VERSION="${SHIZUKU_VERSION:-13.1.5}"

# Cari kotlinc: $KOTLINC_HOME, toolchain lokal, lalu PATH.
if [ -n "${KOTLINC_HOME:-}" ]; then
  KOTLINC="$KOTLINC_HOME/bin/kotlinc"
  KOTLIN_STDLIB="$KOTLINC_HOME/lib/kotlin-stdlib.jar"
elif [ -x "$HOME/workspace/.toolchain/kotlinc/bin/kotlinc" ]; then
  KOTLINC="$HOME/workspace/.toolchain/kotlinc/bin/kotlinc"
  KOTLIN_STDLIB="$HOME/workspace/.toolchain/kotlinc/lib/kotlin-stdlib.jar"
else
  KOTLINC="$(command -v kotlinc)"
  KOTLIN_STDLIB="$(dirname "$(dirname "$KOTLINC")")/lib/kotlin-stdlib.jar"
fi
echo "kotlinc: $KOTLINC"
echo "sdk: $SDK"

rm -rf build
mkdir -p build/gen build/gen-aidl build/classes build/dex build/deps "$(dirname "$OUT")"

echo "== unduh Shizuku API $SHIZUKU_VERSION dari Maven Central =="
for artifact in api provider aidl shared; do
  aar="build/deps/shizuku-$artifact.aar"
  curl -fsSL --retry 3 -o "$aar" \
    "https://repo1.maven.org/maven2/dev/rikka/shizuku/$artifact/$SHIZUKU_VERSION/$artifact-$SHIZUKU_VERSION.aar"
  mkdir -p "build/deps/$artifact"
  unzip -q -o "$aar" -d "build/deps/$artifact"
  test -f "build/deps/$artifact/classes.jar"
done
SHIZUKU_JARS="build/deps/api/classes.jar:build/deps/provider/classes.jar:build/deps/aidl/classes.jar:build/deps/shared/classes.jar"

echo "== aapt2 compile =="
"$BT/aapt2" compile --dir res -o build/compiled.zip

echo "== aapt2 link =="
"$BT/aapt2" link -o build/unsigned.apk \
  -I "$ANDROID_JAR" \
  --manifest AndroidManifest.xml \
  --java build/gen \
  --min-sdk-version 26 \
  --target-sdk-version 34 \
  build/compiled.zip

echo "== aidl =="
# -p framework.aidl: agar tipe parcelable framework (android.view.Surface)
# dikenal compiler AIDL.
"$BT/aidl" -Isrc -p"$SDK/platforms/android-34/framework.aidl" --out=build/gen-aidl \
  src/com/kerenpandi/virtualdisplay/IPrivilegedService.aidl
find build/gen-aidl -name '*.java'

echo "== kotlinc =="
find src -name '*.kt' > build/kotlin-sources.txt
cat build/kotlin-sources.txt
"$KOTLINC" \
  -classpath "$ANDROID_JAR:$SHIZUKU_JARS" \
  -jvm-target 1.8 \
  -d build/classes \
  @build/kotlin-sources.txt \
  build/gen-aidl/com/kerenpandi/virtualdisplay/IPrivilegedService.java
test -f build/classes/com/kerenpandi/virtualdisplay/MainActivity.class
test -f build/classes/com/kerenpandi/virtualdisplay/SecondaryHomeActivity.class
test -f build/classes/com/kerenpandi/virtualdisplay/PrivilegedService.class

echo "== javac (kelas Java hasil generate: AIDL + R) =="
# PENTING: kotlinc memakai file .java di atas hanya untuk resolusi simbol dan
# TIDAK meng-emit .class untuknya. Tanpa langkah javac ini, kelas AIDL
# IPrivilegedService (superclass PrivilegedService) hilang dari APK dan
# aplikasi crash NoClassDefFoundError saat izin Shizuku diberikan (v2.0).
javac -source 8 -target 8 \
  -classpath "$ANDROID_JAR:build/classes:$SHIZUKU_JARS" \
  -d build/classes \
  build/gen-aidl/com/kerenpandi/virtualdisplay/IPrivilegedService.java \
  build/gen/com/kerenpandi/virtualdisplay/R.java
test -f build/classes/com/kerenpandi/virtualdisplay/IPrivilegedService.class
test -f 'build/classes/com/kerenpandi/virtualdisplay/IPrivilegedService$Stub.class'
test -f 'build/classes/com/kerenpandi/virtualdisplay/IPrivilegedService$Stub$Proxy.class'

echo "== d8 =="
jar cf build/classes.jar -C build/classes .
"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 --output build/dex \
  build/classes.jar \
  "$KOTLIN_STDLIB" \
  build/deps/api/classes.jar \
  build/deps/provider/classes.jar \
  build/deps/aidl/classes.jar \
  build/deps/shared/classes.jar
test -f build/dex/classes.dex

echo "== verifikasi isi dex (cegah regresi kelas hilang) =="
DEXDUMP_OUT="$("$BT/dexdump" build/dex/classes.dex)"
for descriptor in \
  'Lcom/kerenpandi/virtualdisplay/PrivilegedService;' \
  'Lcom/kerenpandi/virtualdisplay/IPrivilegedService;' \
  'Lcom/kerenpandi/virtualdisplay/IPrivilegedService$Stub;' \
  'Lcom/kerenpandi/virtualdisplay/IPrivilegedService$Stub$Proxy;' \
  'Lcom/kerenpandi/virtualdisplay/ShizukuShell;' \
  'Lcom/kerenpandi/virtualdisplay/MainActivity;' \
  'Lcom/kerenpandi/virtualdisplay/SecondaryHomeActivity;' \
  'Lcom/kerenpandi/virtualdisplay/DrawerBridge;' \
  'Lcom/kerenpandi/virtualdisplay/BlackBerryInputMethodService;' \
  'Lcom/kerenpandi/virtualdisplay/ImeBridge;' \
  'Lcom/kerenpandi/virtualdisplay/SessionController;' \
  'Lcom/kerenpandi/virtualdisplay/OverlayDisplayService;' \
  'Lcom/kerenpandi/virtualdisplay/OverlayBridge;' \
  'Lcom/kerenpandi/virtualdisplay/FloatingSettings;' \
  'Lcom/kerenpandi/virtualdisplay/FloatingFrameOverlayView;' \
  'Lcom/kerenpandi/virtualdisplay/RemoteControl;' \
  'Lcom/kerenpandi/virtualdisplay/RemoteServer;' \
  'Lcom/kerenpandi/virtualdisplay/RemoteProtocol;'; do
  if ! grep -qF "Class descriptor  : '$descriptor'" <<<"$DEXDUMP_OUT"; then
    echo "GAGAL: kelas $descriptor tidak ada di classes.dex" >&2
    exit 1
  fi
  echo "ok: $descriptor"
done

# v4.3.0: freeform sistem dibuang; kelasnya tidak boleh ada di dex.
if grep -qF "FloatingWindowActivity" <<<"$DEXDUMP_OUT"; then
  echo "GAGAL: FloatingWindowActivity masih ada di classes.dex" >&2
  exit 1
fi
echo "ok: FloatingWindowActivity tidak ada di dex (bukan freeform sistem)"

echo "== package dex =="
(cd build/dex && zip -q -j ../unsigned.apk classes.dex)

echo "== zipalign =="
"$BT/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk

if [ ! -f keystore.jks ]; then
  echo "== buat keystore lokal (tidak untuk di-commit) =="
  keytool -genkeypair -keystore keystore.jks -alias virtualdisplay \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$KS_PASS" -keypass "$KS_PASS" \
    -dname "CN=Virtual Display, O=Keren Pandi, C=ID" >/dev/null 2>&1
fi

echo "== sign =="
"$BT/apksigner" sign --ks keystore.jks --ks-key-alias virtualdisplay \
  --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --out "$OUT" build/aligned.apk

echo "== verify =="
"$BT/apksigner" verify --verbose --print-certs "$OUT" | head -5
"$BT/zipalign" -c -v 4 "$OUT" | tail -2
"$BT/aapt2" dump badging "$OUT" | head -8
ls -lh "$OUT"
echo "SELESAI: $OUT"
