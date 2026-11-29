#!/usr/bin/env bash
# Runs the laptop tests that need nothing but the compiled app: BreakdownTest, CrateTest,
# DecodeTest, GuideTest, OutputOpenTest, ProductCodeTest, VolumeTest. Used by .github/workflows/build.yml after
# `./gradlew assembleRelease`, and by hand the same way (F-014, 19.11.2026).
#
#   ./gradlew --no-daemon assembleRelease && bash tools/run-public-tests.sh
#
# Needs: the Gradle build output in build-gradle/, the Android SDK (ANDROID_HOME, or sdk.dir in
# local.properties) and the ZXing jar in the Gradle cache. Exits 1 on the first failing test.
set -u
cd "$(dirname "$0")/.." || exit 1
fail() { echo "TESTS FAIL: $1"; exit 1; }

CLASSES=build-gradle/intermediates/javac/release/compileReleaseJavaWithJavac/classes
R_JAR=$(find build-gradle/intermediates/compile_and_runtime_r_class_jar -name R.jar | head -n1)
[ -d "$CLASSES" ] || fail "no compiled classes in $CLASSES (run ./gradlew assembleRelease first)"
[ -f "$R_JAR" ] || fail "no R.jar under build-gradle"

SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
[ -n "$SDK" ] || SDK=$(sed -n 's/^sdk\.dir=//p' local.properties 2>/dev/null | head -n1)
ANDROID_JAR=$(find "$SDK/platforms" -maxdepth 2 -name android.jar 2>/dev/null | sort -V | tail -n1)
[ -f "$ANDROID_JAR" ] || fail "no android.jar under '$SDK'"

ZXING=$(find "${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2" -name 'core-3.5.3.jar' 2>/dev/null | head -n1)
[ -f "$ZXING" ] || fail "no core-3.5.3.jar in the Gradle cache"

W=$(mktemp -d "${TMPDIR:-/tmp}/public-tests.XXXXXX") || exit 1
trap 'rm -rf "$W"' EXIT
# CrateSheet and others name Material and AppCompat classes in their signatures, so the JVM wants
# them even for a pure function: take each library's classes.jar out of its .aar in the Gradle cache.
mkdir -p "$W/libs"
n=0
while IFS= read -r aar; do
  n=$((n + 1))
  unzip -p "$aar" classes.jar > "$W/libs/lib$n.jar" 2>/dev/null || rm -f "$W/libs/lib$n.jar"
done < <(find "${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1" \( -path '*com.google.android.material*' -o -path '*androidx.appcompat*' -o -path '*androidx.core*' \) -name '*.aar' 2>/dev/null)
LIBS=$(find "$W/libs" -name '*.jar' | tr '\n' ':')
CP="$CLASSES:$R_JAR:$ANDROID_JAR:$ZXING:$LIBS"

javac -d "$W" -cp "$CP" tools/BreakdownTest.java tools/CrateTest.java tools/DecodeTest.java \
  tools/GuideTest.java tools/OutputOpenTest.java tools/ProductCodeTest.java tools/VolumeTest.java > "$W/javac.log" 2>&1 \
  || { cat "$W/javac.log"; fail "the tests do not compile"; }

# Each test prints its own success line; a missing line counts as a failure.
expect() { case $1 in BreakdownTest) echo "Aufteilung: 10000 Listen geprüft, 0 Fehler";; CrateTest) echo "Kasten und Statistik: 0 Fehler";;
  DecodeTest|OutputOpenTest|ProductCodeTest|VolumeTest) echo "ALL TESTS PASSED";; GuideTest) echo "Pfade: [0-9]+";; esac; }
for t in BreakdownTest CrateTest DecodeTest GuideTest OutputOpenTest VolumeTest; do
  java -cp "$W:$CP" "app.pfandcounter.$t" > "$W/$t.out" 2>&1 || { tail -n 20 "$W/$t.out"; fail "$t exited with an error"; }
  grep -qiE '^(FAIL|falsch|FEHLER)|Exception' "$W/$t.out" && { tail -n 20 "$W/$t.out"; fail "$t reported a failure"; }
  grep -qxE "$(expect "$t")" "$W/$t.out" || { tail -n 20 "$W/$t.out"; fail "$t did not print '$(expect "$t")'"; }
  echo "$t OK"
done
java -cp "$W:$CP" app.pfandcounter.ProductCodeTest res/raw/deposits.tsv > "$W/ProductCodeTest.out" 2>&1 \
  || { tail -n 20 "$W/ProductCodeTest.out"; fail "ProductCodeTest exited with an error"; }
grep -qxE "$(expect ProductCodeTest)" "$W/ProductCodeTest.out" || { tail -n 20 "$W/ProductCodeTest.out"; fail "ProductCodeTest did not print its success line"; }
echo "ProductCodeTest OK"
echo "TESTS OK"
