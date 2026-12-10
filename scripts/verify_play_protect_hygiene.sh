#!/usr/bin/env bash
# Static "Play Protect hygiene" checks for a release APK.
#
# These checks remove the common technical reasons a sideloaded APK gets flagged
# (debug/untrusted signing, outdated targetSdk, debuggable build, risky permissions,
# cleartext traffic, dynamic code loading). They CANNOT guarantee that Play Protect
# will never show an "unrecognized app" warning: that is a reputation decision by
# Google (see docs/PLAY_PROTECT.md).
set -uo pipefail

APK="${1:-}"
MIN_TARGET_SDK="${MIN_TARGET_SDK:-35}"
SUMMARY_MD="${2:-}"

if [ -z "$APK" ] || [ ! -f "$APK" ]; then
  echo "Usage: $0 <release.apk> [summary.md]" >&2
  exit 2
fi

find_tool() {
  local name="$1" found
  found="$(command -v "$name" 2>/dev/null || true)"
  if [ -n "$found" ]; then echo "$found"; return; fi
  for root in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" "$HOME/Android/Sdk"; do
    [ -d "$root/build-tools" ] || continue
    found="$(ls -d "$root"/build-tools/*/ 2>/dev/null | sort -V | tail -n1)"
    [ -n "$found" ] && [ -x "${found}${name}" ] && { echo "${found}${name}"; return; }
  done
}

APKSIGNER="$(find_tool apksigner)"
AAPT2="$(find_tool aapt2)"
if [ -z "$APKSIGNER" ] || [ -z "$AAPT2" ]; then
  echo "ERROR: apksigner/aapt2 not found (set ANDROID_HOME)" >&2
  exit 2
fi

FAILS=0
ROWS=()
check() { # name status detail
  local icon="✅"
  [ "$2" = "FAIL" ] && { icon="❌"; FAILS=$((FAILS + 1)); }
  [ "$2" = "WARN" ] && icon="⚠️"
  ROWS+=("| $1 | $icon | $3 |")
  echo "[$2] $1 - $3"
}

BADGING="$("$AAPT2" dump badging "$APK" 2>/dev/null)"
XMLTREE="$("$AAPT2" dump xmltree --file AndroidManifest.xml "$APK" 2>/dev/null)"
SIGN_OUT="$("$APKSIGNER" verify --verbose --print-certs "$APK" 2>&1)"
SIGN_RC=$?

# 1. Signature validity & schemes
if [ "$SIGN_RC" -eq 0 ]; then check "APK signature verifies" PASS "apksigner OK"; else check "APK signature verifies" FAIL "apksigner failed"; fi
echo "$SIGN_OUT" | grep -q "v2 scheme.*true" && check "Signature scheme v2" PASS "present" || check "Signature scheme v2" FAIL "missing"
echo "$SIGN_OUT" | grep -q "v3 scheme.*true" && check "Signature scheme v3 (key rotation)" PASS "present" || check "Signature scheme v3 (key rotation)" WARN "missing"

# 2. Not signed with an Android debug certificate
if echo "$SIGN_OUT" | grep -qiE "CN=Android Debug|O=Android, C=US"; then
  check "Not signed with debug certificate" FAIL "debug certificate detected"
else
  check "Not signed with debug certificate" PASS "custom certificate"
fi
SHA="$(echo "$SIGN_OUT" | grep -i "certificate SHA-256 digest" | head -n1 | awk '{print $NF}')"
[ -n "$SHA" ] && check "Signing certificate fingerprint" PASS "SHA-256 ${SHA} (keep it stable across releases)"

# 3. targetSdk
TARGET="$(echo "$BADGING" | sed -n "s/.*targetSdkVersion:'\([0-9]*\)'.*/\1/p" | head -n1)"
if [ -n "$TARGET" ] && [ "$TARGET" -ge "$MIN_TARGET_SDK" ]; then
  check "targetSdkVersion >= ${MIN_TARGET_SDK}" PASS "targetSdk=${TARGET}"
else
  check "targetSdkVersion >= ${MIN_TARGET_SDK}" FAIL "targetSdk=${TARGET:-unknown}"
fi

# 4. Not debuggable / test-only
if echo "$XMLTREE" | grep -qE 'android:debuggable\([^)]*\)=((true)|(\(type 0x12\)0xffffffff))'; then
  check "Not debuggable" FAIL "android:debuggable=true"
else
  check "Not debuggable" PASS "release build"
fi
if echo "$XMLTREE" | grep -qE 'android:testOnly\([^)]*\)=((true)|(\(type 0x12\)0xffffffff))'; then
  check "Not testOnly" FAIL "android:testOnly=true"
else
  check "Not testOnly" PASS "ok"
fi

# 5. Cleartext traffic & network security config
if echo "$XMLTREE" | grep -qE 'android:usesCleartextTraffic\([^)]*\)=((false)|(\(type 0x12\)0x0))'; then
  check "Cleartext HTTP disabled" PASS "usesCleartextTraffic=false"
else
  check "Cleartext HTTP disabled" FAIL "usesCleartextTraffic not explicitly false"
fi
if echo "$XMLTREE" | grep -qE 'android:networkSecurityConfig\([^)]*\)='; then
  check "Network security config" PASS "network_security_config declared"
else
  check "Network security config" WARN "networkSecurityConfig not set"
fi

# 6. Permissions that commonly trigger malware heuristics
FORBIDDEN="REQUEST_INSTALL_PACKAGES SYSTEM_ALERT_WINDOW BIND_ACCESSIBILITY_SERVICE BIND_DEVICE_ADMIN \
READ_SMS SEND_SMS RECEIVE_SMS READ_CALL_LOG WRITE_CALL_LOG PROCESS_OUTGOING_CALLS READ_CONTACTS \
MANAGE_EXTERNAL_STORAGE QUERY_ALL_PACKAGES RECORD_AUDIO CAMERA ACCESS_FINE_LOCATION READ_PHONE_STATE \
REQUEST_DELETE_PACKAGES RECEIVE_BOOT_COMPLETED USE_FULL_SCREEN_INTENT"
PERMS="$(echo "$BADGING" | sed -n "s/^uses-permission[^:]*: name='\([^']*\)'.*/\1/p")"
BAD=""
for p in $FORBIDDEN; do echo "$PERMS" | grep -q "android.permission.$p\$" && BAD="$BAD $p"; done
if [ -z "$BAD" ]; then
  check "No high-risk permissions" PASS "$(echo "$PERMS" | sed 's/android.permission.//' | tr '\n' ' ')"
else
  check "No high-risk permissions" FAIL "found:${BAD}"
fi

# 7. No dynamic code loading / secondary dex downloads
TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT
unzip -q -o "$APK" 'classes*.dex' -d "$TMP" 2>/dev/null
if grep -qlE "dalvik/system/DexClassLoader|dalvik/system/InMemoryDexClassLoader" "$TMP"/classes*.dex 2>/dev/null; then
  check "No dynamic dex loading in app code" WARN "DexClassLoader reference found (may come from a library)"
else
  check "No dynamic dex loading in app code" PASS "none"
fi
NATIVE="$(unzip -l "$APK" | grep -c '\.so$' || true)"
check "Native libraries" PASS "${NATIVE} .so file(s)"

# 8. Exported components must be explicit (Android 12+) - aapt2 already rejects missing, so list them
EXPORTED="$(echo "$XMLTREE" | grep -cE 'android:exported\([^)]*\)=((true)|(\(type 0x12\)0xffffffff))' || true)"
check "Exported components reviewed" PASS "${EXPORTED} exported (launcher, media session, external open)"

echo
if [ -n "$SUMMARY_MD" ]; then
  {
    echo "### Play Protect hygiene checks"
    echo
    echo "| Check | Result | Detail |"
    echo "|---|:--:|---|"
    printf '%s\n' "${ROWS[@]}"
    echo
    echo "> Static checks only: Play Protect may still show an *unrecognized app* notice for new sideloaded developers."
  } >> "$SUMMARY_MD"
fi

if [ "$FAILS" -gt 0 ]; then
  echo "Play Protect hygiene: ${FAILS} check(s) FAILED" >&2
  exit 1
fi
echo "Play Protect hygiene: all blocking checks passed"
