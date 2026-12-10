#!/usr/bin/env bash
set -euo pipefail

if [ "$#" -lt 3 ] || [ "$#" -gt 4 ]; then
  echo "Usage: $0 <release_apk> <test_apk> <log_output_path> [summary_md_path]" >&2
  exit 2
fi

RELEASE_APK="$1"
TEST_APK="$2"
LOG_FILE="$3"
SUMMARY_MD="${4:-}"

SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
export ANDROID_HOME="$SDK_DIR"
export ANDROID_SDK_ROOT="$SDK_DIR"
export PATH="$SDK_DIR/cmdline-tools/latest/bin:$SDK_DIR/platform-tools:$SDK_DIR/emulator:$PATH"

SYS_IMG="system-images;android-34;default;x86_64"
AVD_NAME="ci_test"
EMU_LOG="/tmp/ci-emulator.log"
EMU_PID=""

cleanup() {
  local rc=$?
  set +e
  echo "=== Stopping Android Emulator (fast teardown) ==="
  adb -s emulator-5554 emu kill >/dev/null 2>&1 || true
  if [ -n "$EMU_PID" ]; then
    for _ in 1 2 3; do
      if ! kill -0 "$EMU_PID" 2>/dev/null; then
        break
      fi
      sleep 1
    done
    kill -9 "$EMU_PID" 2>/dev/null || true
  fi
  pkill -9 -f "qemu-system-.*${AVD_NAME}" 2>/dev/null || true
  pkill -9 -f "netsimd" 2>/dev/null || true
  adb kill-server >/dev/null 2>&1 || true
  exit "$rc"
}
trap cleanup EXIT

if [ -e /dev/kvm ]; then
  echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules >/dev/null
  sudo udevadm control --reload-rules || true
  sudo udevadm trigger --name-match=kvm || true
  sudo chmod 666 /dev/kvm || true
fi

echo "=== Ensuring Android Emulator & API 34 system image ==="
yes | sdkmanager --licenses >/dev/null 2>&1 || true
if [ ! -x "$SDK_DIR/emulator/emulator" ]; then
  sdkmanager --install "emulator" --channel=0 >/dev/null
fi
if [ ! -d "$SDK_DIR/system-images/android-34/default/x86_64" ]; then
  sdkmanager --install "$SYS_IMG" --channel=0 >/dev/null
fi

echo "=== Creating AVD ($AVD_NAME) ==="
echo no | avdmanager create avd --force -n "$AVD_NAME" -k "$SYS_IMG" --device "pixel_6" >/dev/null

echo "=== Launching headless emulator ==="
adb start-server >/dev/null
"$SDK_DIR/emulator/emulator" \
  -avd "$AVD_NAME" \
  -no-window \
  -no-audio \
  -no-boot-anim \
  -no-snapshot \
  -camera-back none \
  -gpu swiftshader_indirect \
  -memory 2048 \
  </dev/null >"$EMU_LOG" 2>&1 &
EMU_PID=$!

echo "=== Waiting for emulator boot (max 180s) ==="
BOOT_DEADLINE=$((SECONDS + 180))
while true; do
  if ! kill -0 "$EMU_PID" 2>/dev/null; then
    echo "ERROR: Emulator process exited prematurely!" >&2
    tail -n 60 "$EMU_LOG" >&2 || true
    exit 1
  fi
  BOOT_STATE="$(adb -s emulator-5554 shell getprop sys.boot_completed 2>/dev/null | tr -d '\r\n' || true)"
  if [ "$BOOT_STATE" = "1" ]; then
    break
  fi
  if [ "$SECONDS" -ge "$BOOT_DEADLINE" ]; then
    echo "ERROR: Timed out waiting for emulator boot (last state='$BOOT_STATE')" >&2
    tail -n 60 "$EMU_LOG" >&2 || true
    exit 1
  fi
  sleep 2
done
echo "Emulator booted in ${SECONDS}s."

adb -s emulator-5554 shell settings put global window_animation_scale 0.0 >/dev/null 2>&1 || true
adb -s emulator-5554 shell settings put global transition_animation_scale 0.0 >/dev/null 2>&1 || true
adb -s emulator-5554 shell settings put global animator_duration_scale 0.0 >/dev/null 2>&1 || true
adb -s emulator-5554 shell input keyevent 82 >/dev/null 2>&1 || true

VERIFY_ARGS=("$RELEASE_APK" "$TEST_APK" "$LOG_FILE")
if [ -n "$SUMMARY_MD" ]; then
  VERIFY_ARGS=(--summary-md "$SUMMARY_MD" "${VERIFY_ARGS[@]}")
fi

echo "=== Running E2E verification script (timeout 240s) ==="
timeout 240 bash scripts/verify_release_apk.sh "${VERIFY_ARGS[@]}"
