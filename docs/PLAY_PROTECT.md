# Android Play Protect Hygiene

Every release build runs [`scripts/verify_play_protect_hygiene.sh`](../scripts/verify_play_protect_hygiene.sh) automatically in CI (`.github/workflows/android-release.yml`) before publishing an APK.

## Automated checks
The script fails the release pipeline if any of the following regress:
- **Valid APK signature (v2 + v3)** verified with `apksigner` and **not** signed with an Android debug certificate (`CN=Android Debug`).
- **Modern `targetSdkVersion`** (`>= 35`).
- **Release-only flags**: `android:debuggable` and `android:testOnly` are not enabled.
- **No cleartext HTTP**: `android:usesCleartextTraffic="false"` and `@xml/network_security_config` (`cleartextTrafficPermitted="false"`).
- **No high-risk permissions**: blocks permissions commonly flagged by malware heuristics (`REQUEST_INSTALL_PACKAGES`, `SYSTEM_ALERT_WINDOW`, `BIND_ACCESSIBILITY_SERVICE`, `MANAGE_EXTERNAL_STORAGE`, `QUERY_ALL_PACKAGES`, SMS/call/contacts/location/camera/mic, etc.).
- **Dynamic code loading & native libs**: checks DEX files for `DexClassLoader` / `InMemoryDexClassLoader` and reports `.so` count and exported components.

## Why Play Protect can still show "Unrecognized app"
Static hygiene checks eliminate technical malware triggers, but Google Play Protect also evaluates **developer/certificate reputation** for sideloaded APKs. To minimize or remove the *"Unrecognized app"* / *"Scan app"* prompt:
1. **Keep one stable, private release signing key** across all releases by setting GitHub repository secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` (instead of relying on a public fallback keystore committed in git).
2. **Submit false-positive appeals** if a signed release is ever flagged, via Google's Play Protect appeal form, or distribute through Google Play Console where the signing key is verified by Google.

## Running locally
```bash
./gradlew assembleRelease
bash scripts/verify_play_protect_hygiene.sh app/build/outputs/apk/release/app-release.apk
```
