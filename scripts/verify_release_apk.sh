#!/usr/bin/env bash
set -euo pipefail
set -E

usage() {
  echo "Usage: $0 [--preflight-only] [--summary-md <path>] <release_apk> <test_apk> [log_output_path]" >&2
}

PREFLIGHT_ONLY=0
SUMMARY_MD=""
POSITIONAL=()

while [ "$#" -gt 0 ]; do
  case "$1" in
    --preflight-only)
      PREFLIGHT_ONLY=1
      shift
      ;;
    --summary-md)
      if [ "$#" -lt 2 ]; then
        echo "ERROR: --summary-md requires a file path argument" >&2
        exit 2
      fi
      SUMMARY_MD="$2"
      shift 2
      ;;
    --help|-h)
      usage
      exit 0
      ;;
    --)
      shift
      while [ "$#" -gt 0 ]; do
        POSITIONAL+=("$1")
        shift
      done
      ;;
    -*)
      echo "ERROR: Unknown option: $1" >&2
      usage
      exit 2
      ;;
    *)
      POSITIONAL+=("$1")
      shift
      ;;
  esac
done

if [ "${#POSITIONAL[@]}" -lt 2 ] || [ "${#POSITIONAL[@]}" -gt 3 ]; then
  usage
  exit 2
fi

RELEASE_APK="${POSITIONAL[0]}"
TEST_APK="${POSITIONAL[1]}"
LOG_FILE="${POSITIONAL[2]:-e2e-instrumentation.log}"

STAGE_LOG="$(mktemp)"
CURRENT_STAGE=""
CURRENT_STAGE_START=0
FAIL_REASON=""

on_err() {
  local lineno="$1"
  local cmd="$2"
  if [ -z "$FAIL_REASON" ]; then
    FAIL_REASON="Command failed at line ${lineno}: ${cmd}"
  fi
}

stage_start() {
  CURRENT_STAGE="$1"
  CURRENT_STAGE_START="$SECONDS"
  echo "=== Stage: $CURRENT_STAGE ==="
}

stage_pass() {
  local dur=$((SECONDS - CURRENT_STAGE_START))
  printf '%s\tOK\t%s\t\n' "$CURRENT_STAGE" "$dur" >> "$STAGE_LOG"
  CURRENT_STAGE=""
}

finalize_summary() {
  local rc=$?
  set +e
  if [ "$rc" -ne 0 ] && [ -n "$CURRENT_STAGE" ]; then
    local dur=$((SECONDS - CURRENT_STAGE_START))
    local clean_reason="${FAIL_REASON//$'\t'/ }"
    clean_reason="${clean_reason//$'\n'/ }"
    printf '%s\tFAILED\t%s\t%s\n' "$CURRENT_STAGE" "$dur" "$clean_reason" >> "$STAGE_LOG"
  fi

  if [ -n "$SUMMARY_MD" ]; then
    mkdir -p "$(dirname "$(realpath -m "$SUMMARY_MD")")"
    python3 - "$SUMMARY_MD" "$STAGE_LOG" "$PREFLIGHT_ONLY" "$rc" "$FAIL_REASON" "$LOG_FILE" <<'PYEOF'
import os
import re
import sys

summary_path, stage_log_path, preflight_str, rc_str, fail_reason, log_file = sys.argv[1:7]
preflight_only = (preflight_str == "1")
rc = int(rc_str)

if preflight_only:
    planned = [
        "Preflight: Clean APK & Fixtures",
        "Preflight: Signing Certificates",
    ]
    heading = "APK Pre-flight Verification"
else:
    planned = [
        "Preflight: Clean APK & Fixtures",
        "Preflight: Signing Certificates",
        "Emulator Boot Wait",
        "Install Release & Test APKs",
        "Run E2E Instrumentation",
        "Validate E2E Results",
    ]
    heading = "Release APK E2E Verification"

recorded = {}
failed_stage = None
failed_detail = fail_reason.strip()
if os.path.isfile(stage_log_path):
    with open(stage_log_path, "r", encoding="utf-8", errors="replace") as f:
        for line in f:
            line = line.rstrip("\n")
            if not line:
                continue
            parts = line.split("\t", 3)
            name = parts[0]
            status = parts[1] if len(parts) > 1 else "FAILED"
            dur = parts[2] if len(parts) > 2 else "0"
            detail = parts[3] if len(parts) > 3 else ""
            recorded[name] = (status, dur, detail)
            if status == "FAILED":
                failed_stage = name
                if detail:
                    failed_detail = detail

lines = [f"### {heading}", ""]
if rc == 0:
    banner = "✅ **APK Pre-flight Checks Passed**" if preflight_only else "✅ **Release APK E2E Verification Passed**"
    lines.append(banner)
else:
    if failed_stage:
        lines.append(f"❌ **Blocked at stage:** `{failed_stage}`")
    else:
        lines.append(f"❌ **Verification failed before stage execution** (exit code `{rc}`)")
    if failed_detail:
        lines.append("")
        lines.append(f"> **Reason:** {failed_detail}")

lines.extend(["", "| Stage | Status | Duration |", "|---|---|---:|"])
for st in planned:
    if st in recorded:
        status, dur, _ = recorded[st]
        badge = "✅ OK" if status == "OK" else "❌ FAILED"
        dur_str = f"{dur}s"
    else:
        badge = "⏭️ NOT REACHED"
        dur_str = "-"
    lines.append(f"| {st} | {badge} | {dur_str} |")

if not preflight_only and os.path.isfile(log_file):
    with open(log_file, "r", encoding="utf-8", errors="replace") as f:
        raw_log = f.read().replace("\r\n", "\n").replace("\r", "\n")

    tests_order = []
    tests_status = {}
    test_stacks = {}
    cur_class = ""
    cur_test = ""
    cur_stack = []
    in_stack = False
    result_msgs = []

    for ln in raw_log.splitlines():
        if ln.startswith("INSTRUMENTATION_STATUS: "):
            in_stack = False
            kv = ln[len("INSTRUMENTATION_STATUS: "):]
            if kv.startswith("class="):
                cur_class = kv[len("class="):].strip()
            elif kv.startswith("test="):
                cur_test = kv[len("test="):].strip()
            elif kv.startswith("stack="):
                in_stack = True
                first = kv[len("stack="):]
                cur_stack = [first] if first else []
        elif ln.startswith("INSTRUMENTATION_STATUS_CODE: "):
            in_stack = False
            code_str = ln[len("INSTRUMENTATION_STATUS_CODE: "):].strip()
            if cur_class and cur_test:
                key = (cur_class, cur_test)
                if key not in tests_status:
                    tests_order.append(key)
                if code_str == "1":
                    tests_status.setdefault(key, "⚠️ INCOMPLETE")
                elif code_str == "0":
                    tests_status[key] = "✅ PASS"
                elif code_str in ("-3", "-4"):
                    tests_status[key] = "⏭️ SKIPPED"
                elif code_str in ("-1", "-2"):
                    tests_status[key] = "❌ FAIL"
                    if cur_stack:
                        test_stacks[key] = "\n".join(cur_stack[:25]).strip()
                cur_stack = []
        elif ln.startswith("INSTRUMENTATION_RESULT: "):
            in_stack = False
            kv = ln[len("INSTRUMENTATION_RESULT: "):]
            if kv.startswith("shortMsg=") or kv.startswith("longMsg="):
                result_msgs.append(kv)
        elif ln.startswith("INSTRUMENTATION_CODE: "):
            in_stack = False
        elif in_stack:
            cur_stack.append(ln)

    if tests_order:
        lines.extend([
            "",
            "#### Instrumentation Test Cases",
            "",
            "| Test Class | Test Method | Result |",
            "|---|---|---|",
        ])
        for cls, mth in tests_order:
            short_cls = cls.rsplit(".", 1)[-1]
            res_badge = tests_status.get((cls, mth), "⚠️ INCOMPLETE")
            lines.append(f"| `{short_cls}` | `{mth}` | {res_badge} |")

    if test_stacks or result_msgs:
        lines.extend(["", "#### Instrumentation Failure Details", ""])
        for msg in result_msgs:
            lines.append(f"- `{msg}`")
        for (cls, mth), stack in test_stacks.items():
            short_cls = cls.rsplit(".", 1)[-1]
            lines.extend([
                f"- **`{short_cls}#{mth}`**",
                "  <details><summary>Stack trace (first 25 lines)</summary>",
                "",
                "  ```text",
                *[f"  {s}" for s in stack.splitlines()],
                "  ```",
                "",
                "  </details>",
            ])

lines.append("")
with open(summary_path, "w", encoding="utf-8") as f:
    f.write("\n".join(lines))
PYEOF
  fi

  rm -f "$STAGE_LOG"
  exit "$rc"
}

trap 'on_err "$LINENO" "$BASH_COMMAND"' ERR
trap finalize_summary EXIT

if [ ! -f "$RELEASE_APK" ]; then
  FAIL_REASON="Release APK not found: $RELEASE_APK"
  echo "ERROR: $FAIL_REASON" >&2
  exit 1
fi
if [ ! -f "$TEST_APK" ]; then
  FAIL_REASON="Test APK not found: $TEST_APK"
  echo "ERROR: $FAIL_REASON" >&2
  exit 1
fi

stage_start "Preflight: Clean APK & Fixtures"
set +e
PREFLIGHT_OUT="$(python3 - "$RELEASE_APK" "$TEST_APK" <<'PYEOF'
import sys
import zipfile

release_apk, test_apk = sys.argv[1], sys.argv[2]

with zipfile.ZipFile(release_apk, "r") as zf:
    leaked = [name for name in zf.namelist() if name.startswith("assets/ci_fixtures/")]
    if leaked:
        print(f"Release APK contains test fixtures: {leaked}")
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
        print(f"Test APK is missing required fixtures: {missing}")
        sys.exit(1)

print("OK: Release APK is clean (0 test fixtures) and test APK bundles all 5 required fixtures.")
PYEOF
)"
PREFLIGHT_RC=$?
set -e
if [ "$PREFLIGHT_RC" -ne 0 ]; then
  FAIL_REASON="$PREFLIGHT_OUT"
  echo "ERROR: $FAIL_REASON" >&2
  exit "$PREFLIGHT_RC"
fi
echo "$PREFLIGHT_OUT"
stage_pass

stage_start "Preflight: Signing Certificates"
APKSIGNER="${APKSIGNER:-}"
if [ -z "$APKSIGNER" ]; then
  for sdk_dir in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" "/usr/local/lib/android/sdk" "$HOME/Android/Sdk"; do
    if [ -n "$sdk_dir" ] && [ -d "$sdk_dir/build-tools" ]; then
      found="$(find "$sdk_dir/build-tools" -maxdepth 2 -name apksigner 2>/dev/null | sort -V | tail -n 1 || true)"
      if [ -n "$found" ]; then
        APKSIGNER="$found"
        break
      fi
    fi
  done
fi
if [ -z "$APKSIGNER" ] && command -v apksigner >/dev/null 2>&1; then
  APKSIGNER="$(command -v apksigner)"
fi

if [ -n "$APKSIGNER" ]; then
  echo "Using apksigner: $APKSIGNER"
  set +e
  REL_CERTS="$("$APKSIGNER" verify --print-certs "$RELEASE_APK" 2>&1)"
  REL_VERIFY_RC=$?
  set -e
  if [ "$REL_VERIFY_RC" -ne 0 ]; then
    FAIL_REASON="Release APK failed apksigner verify (exit ${REL_VERIFY_RC})"
    echo "ERROR: $FAIL_REASON" >&2
    printf '%s\n' "$REL_CERTS" >&2
    exit "$REL_VERIFY_RC"
  fi

  set +e
  TEST_CERTS="$("$APKSIGNER" verify --print-certs "$TEST_APK" 2>&1)"
  TEST_VERIFY_RC=$?
  set -e
  if [ "$TEST_VERIFY_RC" -ne 0 ]; then
    FAIL_REASON="Test APK failed apksigner verify (exit ${TEST_VERIFY_RC})"
    echo "ERROR: $FAIL_REASON" >&2
    printf '%s\n' "$TEST_CERTS" >&2
    exit "$TEST_VERIFY_RC"
  fi

  set +e
  CERT_CHECK_OUT="$(python3 - "$REL_CERTS" "$TEST_CERTS" 2>&1 <<'PYEOF'
import re
import sys

rel_certs, test_certs = sys.argv[1], sys.argv[2]

def extract_sha256_digests(output):
    digests = set()
    for line in output.splitlines():
        if "source stamp" in line.lower():
            continue
        m = re.search(r"certificate\s+SHA-256\s+digest:\s*([0-9a-fA-F:]+)", line, re.IGNORECASE)
        if m:
            digests.add(m.group(1).replace(":", "").lower())
    return sorted(digests)

rel_digests = extract_sha256_digests(rel_certs)
test_digests = extract_sha256_digests(test_certs)

if not rel_digests or not test_digests:
    print(f"Could not extract certificate SHA-256 digests (Release={rel_digests}, Test={test_digests})")
    sys.exit(1)

if rel_digests != test_digests:
    print(f"APK signing certificate mismatch (Release={rel_digests}, Test={test_digests})")
    sys.exit(1)

print(f"OK: Both APKs verified with matching signing certificate SHA-256: {', '.join(rel_digests)}")
PYEOF
)"
  CERT_CHECK_RC=$?
  set -e
  if [ "$CERT_CHECK_RC" -ne 0 ]; then
    FAIL_REASON="$CERT_CHECK_OUT"
    echo "ERROR: $FAIL_REASON" >&2
    echo "--- Release APK apksigner output ---" >&2
    printf '%s\n' "$REL_CERTS" >&2
    echo "--- Test APK apksigner output ---" >&2
    printf '%s\n' "$TEST_CERTS" >&2
    exit 1
  fi
  echo "$CERT_CHECK_OUT"
else
  echo "WARN: apksigner not found; skipping explicit certificate comparison."
fi
stage_pass

if [ "$PREFLIGHT_ONLY" -eq 1 ]; then
  exit 0
fi

mkdir -p "$(dirname "$(realpath -m "$LOG_FILE")")"

stage_start "Emulator Boot Wait"
adb wait-for-device
BOOT_DEADLINE=$((SECONDS + 180))
while true; do
  BOOT_STATE="$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r\n' || true)"
  if [ "$BOOT_STATE" = "1" ]; then
    break
  fi
  if [ "$SECONDS" -ge "$BOOT_DEADLINE" ]; then
    FAIL_REASON="Timed out waiting for sys.boot_completed=1 (last state='$BOOT_STATE')"
    echo "ERROR: $FAIL_REASON" >&2
    exit 1
  fi
  sleep 2
done
adb shell wm dismiss-keyguard >/dev/null 2>&1 || true
adb shell input keyevent 82 >/dev/null 2>&1 || true
stage_pass

stage_start "Install Release & Test APKs"
adb uninstall com.logininc.ereader >/dev/null 2>&1 || true
adb uninstall com.logininc.ereader.test >/dev/null 2>&1 || true

adb install -r -g "$RELEASE_APK"
adb install -r "$TEST_APK"

adb shell pm grant com.logininc.ereader android.permission.READ_MEDIA_AUDIO >/dev/null 2>&1 || true
adb shell pm grant com.logininc.ereader android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb shell pm grant com.logininc.ereader android.permission.READ_EXTERNAL_STORAGE >/dev/null 2>&1 || true

adb logcat -c
stage_pass

stage_start "Run E2E Instrumentation"
set +e
adb shell am instrument -w -r \
  -e class com.logininc.ereader.ExampleInstrumentedTest,com.logininc.ereader.ReleaseVerificationE2ETest \
  -e ereader_require_fixtures true \
  com.logininc.ereader.test/androidx.test.runner.AndroidJUnitRunner | tee "$LOG_FILE"
INSTR_RC=${PIPESTATUS[0]}
set -e
if [ "$INSTR_RC" -ne 0 ]; then
  FAIL_REASON="am instrument exited with code ${INSTR_RC}"
  exit "$INSTR_RC"
fi
stage_pass

stage_start "Validate E2E Results"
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
  FAIL_REASON="Instrumentation output failed validation (see test failure details and logcat)"
  echo "=== Recent relevant logcat lines ===" >&2
  adb logcat -d -t 250 | grep -E "AndroidRuntime|TestRunner|M4BParser|AudioImporter|EpubImporter|PlaybackSessionManager|EReader" >&2 || adb logcat -d -t 250 >&2 || true
  exit 1
fi
stage_pass
