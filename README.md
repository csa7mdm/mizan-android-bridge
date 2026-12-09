# mizan-android-bridge

Optional, 100% FOSS Android companion APK for [Mizan](https://github.com/csa7mdm/mizan) (distributed via GitHub Releases & F-Droid).

## Why?
While Mizan's built-in `/companion` PWA works in any mobile browser with zero install, `mizan-android-bridge` adds native Android OS capabilities without Google Play Services or Firebase:
- **Zero-FCM Background Push:** Direct LAN / Tailscale SSE Foreground Service for approval gates and budget alerts.
- **Hardware Keystore & Offline TOTP:** AES-256-GCM `EncryptedSharedPreferences` + RFC 6238 TOTP matching `qr-totp-offline`.
- **F-Droid Clean:** Zero proprietary blobs, `dependenciesInfo` stripped for reproducible builds, target release APK `<= 4 MB`.

## Milestones
- **M1 (Scaffolded):** Kotlin + Jetpack Compose 3-tab UI, Keystore `TokenStore`, RFC 6238 TOTP, QR `PairingClient`, `/health` verifier, LAN/Tailscale `network_security_config.xml`.
- **M2 (Next):** SSE Foreground Service + Lock-Screen inline Approve/Reject `BroadcastReceiver`.
- **M3:** `ACTION_SEND` share receiver, `BiometricPrompt`, signed GitHub Release APK + F-Droid metadata.
