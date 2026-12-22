#!/usr/bin/env bash
# Run the offline Java and synthetic list-builder checks after the release build (C-040).
# Requires a JDK with --release 17, Python 3.11+, unzip, mkfifo and the cached build dependencies.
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

# Keep test data out of other runs, even if TMPDIR is unset (C-039, C-040).
W=$(mktemp -d "${TMPDIR:-$PWD/build-gradle}/public-tests.XXXXXX") || exit 1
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

# Keep the public test list explicit: a missing program must fail compilation (C-040).
tests=(SaveTest ListTest CameraLookupTest RulesTest HistoryDayTest QuantityTest UiTest
       BreakdownTest CrateTest DecodeTest GuideTest OutputOpenTest VolumeTest ProductCodeTest
       ShortcutTest ContributionTest)
sources=()
for t in "${tests[@]}"; do sources+=("tools/$t.java"); done
javac --release 17 -d "$W" -cp "$CP" tools/fixtures/*.java "${sources[@]}" > "$W/javac.log" 2>&1 \
  || { cat "$W/javac.log"; fail "the tests do not compile"; }

# Each test prints its own success line. Keep the diagnostics for failing runs.
for t in "${tests[@]}"; do
  work="$W/work-$t"
  mkdir -p "$work" || fail "cannot create test directory"
  argument="$work"
  expect='ALL TESTS PASSED'
  case "$t" in
    BreakdownTest) expect='Aufteilung: 10000 Listen geprüft, 0 Fehler' ;;
    CrateTest) expect='Kasten und Statistik: 0 Fehler' ;;
    GuideTest) expect='Pfade: [0-9]+' ;;
    ProductCodeTest) argument=res/raw/deposits.tsv ;;
  esac
  log="$W/$t.out"
  TMPDIR="$work" java -Djava.io.tmpdir="$work" -cp "$W:$CP" "app.pfandcounter.$t" "$argument" > "$log" 2>&1 \
    || { tail -n 20 "$log"; fail "$t exited with an error"; }
  grep -qiE '^(FAIL|falsch|FEHLER)|Exception' "$log" && { tail -n 20 "$log"; fail "$t reported a failure"; }
  grep -qxE "$expect" "$log" || { tail -n 20 "$log"; fail "$t did not print '$expect'"; }
  grep -E '^(Verified list rows:|Pfade:|Long digit and space runs:|Aufteilung:)' "$log" || true
  echo "$t OK"
done
TMPDIR="$W" python3 -B tools/seed_build_test.py || fail "seed build tests"
echo "TESTS OK"
