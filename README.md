# Worminal

A lightweight, rootless Linux terminal for Android 8.0 and newer, with an English interface.

- Termux terminal emulator and view, extra keys, hardware shortcuts and multiple sessions.
- Material You dynamic colors, light/dark themes and terminal font controls.
- Debian (glibc) by default, curated distros, Docker Hub search and image references.
- Distro logos loaded from Docker Hub metadata, with a local cache for offline use. Images without a logo and imported archives use a generic terminal icon.
- Local or direct-URL rootfs imports: tar, gzip, xz and zstd.
- Shared `/root` exposed as **Worminal Home** through Android's Storage Access Framework.
- Network turbo enabled by default: foreground service, wake/Wi-Fi locks and parallel rootfs downloads. Actual speed depends on the network and server.

## Install

Open [Actions](https://github.com/prada101010/worminal/actions), select a successful build and download **Worminal-APKs**. Extract the ZIP and install an APK. On first launch, select **Install Debian (glibc)** or choose another distro.

In a compatible file manager, use its storage/folder picker and select **Worminal Home**. Files saved there appear under `/root` in every distro.

## Builds and releases

GitHub Actions fetches the Termux runtime for ARM64, ARMv7, x86_64 and x86, then builds debug and release APKs using JDK 17, Gradle 8.9 and Android SDK 35. A `v*` tag also publishes the APKs to GitHub Releases.

Release signing uses repository secrets `WORMINAL_KEYSTORE_BASE64`, `WORMINAL_KEYSTORE_PASSWORD`, `WORMINAL_KEY_ALIAS` and `WORMINAL_KEY_PASSWORD`. Without those secrets, builds use a generated debug key; signatures may differ between CI runs, requiring uninstall/reinstall (which deletes app data) instead of an in-place update.

The app targets Android SDK 28 to allow execution from private app storage. PRoot runs Linux userspace without root; it does not provide a separate kernel or virtual machine. Device-specific execution and background restrictions can still apply.

## Upstream projects

Worminal uses [Termux terminal components](https://github.com/termux/termux-app/tree/v0.118.3), [Termux PRoot](https://github.com/termux/proot), [Termux packages](https://github.com/termux/termux-packages), [Material Components](https://github.com/material-components/material-components-android), [XZ for Java](https://tukaani.org/xz/java.html), and [Airlift Aircompressor](https://github.com/airlift/aircompressor). Upstream components retain their respective licenses.
