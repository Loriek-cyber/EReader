#!/usr/bin/env bash
set -euo pipefail

if [ "$#" -lt 2 ] || [ "$#" -gt 3 ]; then
  echo "Usage: $0 <release_apk> <test_apk> [log_output_path]" >&2
  exit 2
fi

RELEASE_APK="$1"
TEST_APK="$2"
LOG_FILE="${3:-e2e-instrumentation.log}"

if [ ! -f "$RELEASE_APK" ]; then
  echo "ERROR: Release APK not found: $RELEASE_APK" >&2
  exit 1
fi
if [ ! -f "$TEST_APK" ]; then
  echo "ERROR: Test APK not found: $TEST_APK" >&2
  exit 1
fi

mkdir -p "$(dirname "$(realpath -m "$LOG_FILE")")"

echo "=== Pre-flight 1: Verify clean release APK and bundled androidTest fixtures ==="
python3 - "$RELEASE_APK" "$TEST_APK" <<'PYEOF'
import sys
import zipfile

release_apk, test_apk = sys.argv[1], sys.argv[2]

with zipfile.ZipFile(release_apk, "r") as zf:
    leaked = [name for name in zf.namelist() if name.startswith("assets/ci_fixtures/")]
    if leaked:
        print(f"ERROR: Release APK contains test fixtures: {leaked}", file=sys.stderr)
        sys.exit(1)

expected = {
    "assets/ci_fixtures/manifest.json",
    "assets/ci_fixtures/random_audiobook.m4b",
    "assets/ci_fixtures/random_ebook.epub",
    "assets/ci_fixtures/random_audiobook_metadata.json",
    "assets/ci_fixtures/random_ebook_metadata.json",
}
with zipfile.ZipFile(test_apk, "r") as zf:
    names = set(zf.namelist())
    missing = sorted(expected - names)
    if missing:
        print(f"ERROR: Test APK is missing required fixtures: {missing}", file=sys.stderr)
        sys.exit(1)

print("OK: Release APK is clean (0 test fixtures) and test APK bundles all 5 required fixtures.")
PYEOF

echo "=== Pre-flight 2: Verify APK signatures and matching signing certificates ==="
APKSIGNER=""
if command -v apksigner >/dev/null 2>&1; then
  APKSIGNER="$(command -v apksigner)"
else
  for sdk_dir in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" "$HOME/Android/Sdk"; do
    if [ -n "$sdk_dir" ] && [ -d "$sdk_dir/build-tools" ]; then
      found="$(find "$sdk_dir/build-tools" -maxdepth 2 -name apksigner 2>/dev/null | sort -V | tail -n 1 || true)"
      if [ -n "$found" ]; then
        APKSIGNER="$found"
        break
      fi
    fi
  done
fi

if [ -n "$APKSIGNER" ]; then
  REL_CERTS="$("$APKSIGNER" verify --print-certs "$RELEASE_APK" 2>&1)"
  TEST_CERTS="$("$APKSIGNER" verify --print-certs "$TEST_APK" 2>&1)"
  REL_SHA="$(printf '%s\n' "$REL_CERTS" | grep -E "Signer #1 certificate SHA-256 digest:" | head -n 1 || true)"
  TEST_SHA="$(printf '%s\n' "$TEST_CERTS" | grep -E "Signer #1 certificate SHA-256 digest:" | head -n 1 || true)"
  if [ -z "$REL_SHA" ] || [ "$REL_SHA" != "$TEST_SHA" ]; then
    echo "ERROR: APK signing certificate mismatch!" >&2
    echo "Release: $REL_SHA" >&2
    echo "Test:    $TEST_SHA" >&2
    exit 1
  fi
  echo "OK: Both APKs verified with matching certificate ($REL_SHA)."
else
  echo "WARN: apksigner not found; skipping explicit certificate comparison."
fi

echo "=== Device prep: waiting for Android emulator/device boot ==="
adb wait-for-device
BOOT_DEADLINE=$((SECONDS + 180))
while true; do
  BOOT_STATE="$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r\n' || true)"
  if [ "$BOOT_STATE" = "1" ]; then
    break
  fi
  if [ "$SECONDS" -ge "$BOOT_DEADLINE" ]; then
    echo "ERROR: Timed out waiting for sys.boot_completed=1 (last state='$BOOT_STATE')" >&2
    exit 1
  fi
  sleep 2
done

adb shell wm dismiss-keyguard >/dev/null 2>&1 || true
adb shell input keyevent 82 >/dev/null 2>&1 || true

echo "=== Installing exact release APK and release-signed instrumentation APK ==="
adb uninstall com.logininc.ereader >/dev/null 2>&1 || true
adb uninstall com.logininc.ereader.test >/dev/null 2>&1 || true

adb install -r -g "$RELEASE_APK"
adb install -r "$TEST_APK"

adb shell pm grant com.logininc.ereader android.permission.READ_MEDIA_AUDIO >/dev/null 2>&1 || true
adb shell pm grant com.logininc.ereader android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb shell pm grant com.logininc.ereader android.permission.READ_EXTERNAL_STORAGE >/dev/null 2>&1 || true

adb logcat -c

echo "=== Running E2E verification against installed release APK ==="
set +e
adb shell am instrument -w -r \
  -e class com.logininc.ereader.ExampleInstrumentedTest,com.logininc.ereader.ReleaseVerificationE2ETest \
  -e ereader_require_fixtures true \
  com.logininc.ereader.test/androidx.test.runner.AndroidJUnitRunner | tee "$LOG_FILE"
INSTR_RC=${PIPESTATUS[0]}
set -e

echo "=== Validating instrumentation output ==="
if ! python3 - "$LOG_FILE" "$INSTR_RC" <<'PYEOF'
import re
import sys

log_path, rc_str = sys.argv[1], sys.argv[2]
rc = int(rc_str)
with open(log_path, "r", encoding="utf-8", errors="replace") as f:
    raw = f.read().replace("\r\n", "\n").replace("\r", "\n")

forbidden = [
    "FAILURES!!!",
    "Process crashed",
    "INSTRUMENTATION_STATUS: stack=",
    "INSTRUMENTATION_FAILED",
    "INSTRUMENTATION_RESULT: shortMsg=",
    "INSTRUMENTATION_CODE: 0",
]
errors = [marker for marker in forbidden if marker in raw]

if not re.search(r"OK \([1-9][0-9]* tests?\)", raw):
    errors.append("Missing passing summary 'OK (<N> tests)'")
if "INSTRUMENTATION_CODE: -1" not in raw:
    errors.append("Missing 'INSTRUMENTATION_CODE: -1'")
if rc != 0:
    errors.append(f"am instrument exited with non-zero code {rc}")

if errors:
    print("ERROR: Release APK E2E verification FAILED:", file=sys.stderr)
    for err in errors:
        print(f"  - {err}", file=sys.stderr)
    sys.exit(1)

match = re.search(r"OK \(([1-9][0-9]* tests?)\)", raw)
print(f"SUCCESS: Release APK passed E2E instrumentation ({match.group(1)}).")
PYEOF
then
  echo "=== Recent relevant logcat lines ===" >&2
  adb logcat -d -t 250 | grep -E "AndroidRuntime|TestRunner|M4BParser|AudioImporter|EpubImporter|PlaybackSessionManager|EReader" >&2 || adb logcat -d -t 250 >&2 || true
  exit 1
fi
