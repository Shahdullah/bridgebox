# Bridgebox v0.1

A local chat between your laptop and phone. No account, no internet, no app on the phone.

## Run

Install Rust from https://rustup.rs, then in this folder:

    cargo run --release -- --watch /path/to/project/app/build/outputs/apk/debug

`--watch` is optional. New builds appear in the chat by themselves.

1. Run bridgebox; its window opens. Allow it on private networks.
2. Open the phone app, tap the laptop, press Accept on the laptop. No app: use "Browser link".

Allow Bridgebox through the firewall on private networks only.

## Limits

- **Not encrypted yet.** Use it only on your own Wi-Fi or hotspot.
- Anyone with the link can use the chat. To reset it, delete `bridgebox-files/.token`.
- The phone must tap Download, then Install.
- Downloads can resume if the browser supports it. Uploads restart from the beginning.
- Files stay in `bridgebox-files/` until you delete them.

## Android app and builds

GitHub Actions (`.github/workflows/build.yml`) builds the Windows `.exe` and a signed APK on each push.
The APK needs four repository secrets: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.
Download both from the **latest** release. In the app, paste the "Phone" link.
APKs are not installed silently: Android asks you to confirm.
