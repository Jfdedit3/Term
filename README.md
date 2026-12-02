# Term — Ubuntu ARM64 for Android

Native Android application with a local Ubuntu 24.04 LTS userland. No root, separate Termux installation or remote server required. ARM64 only.

- PRoot (userspace path translation), real Linux PTY, xterm.js, interactive Bash.
- Ubuntu Base archive bundled inside APK and verified against Ubuntu SHA256SUMS during build.
- First start extracts Ubuntu to private persistent storage. Later sessions reuse it.
- Android keyboard, Ctrl/Esc/Tab/arrows, terminal clear and restart.
- Example: `apt update && apt install -y git curl python3 nano`.

Build: install JDK 17, Android SDK 35, NDK 28.2.13676358, CMake 3.22.1, Gradle 8.9, Node/npm, git and curl. Set ANDROID_HOME then run `bash scripts/prepare.sh && gradle :app:assembleDebug`.

GitHub Actions builds the ARM64 debug APK. This is a first version; runtime behavior on physical Android devices has not yet been verified. Target SDK 28 is an intentional compatibility choice for executing Linux userland under Android; this is for sideloading, not Play Store submission. PRoot is not a VM or security boundary, does not provide kernel root, systemd or GPU virtualization. Do not execute untrusted shell commands. CI re-signs the debug APK with a permanent user-provided key and verifies its signature before uploading. The first transition from an old debug key requires uninstalling the old APK unless the certificates match. Subsequent updates signed with the same permanent key preserve app data.

Upstream: [Ubuntu Base](https://cdimages.ubuntu.com/ubuntu-base/releases/24.04/release/), [PRoot static Android source](https://github.com/berilevi/proot-static), [xterm.js](https://github.com/xtermjs/xterm.js). Corresponding PRoot source and revision are uploaded with each successful build. xterm license files are included in APK assets. Ubuntu package licenses are included in the rootfs.

Version 1.0.1: Ubuntu gzip rootfs uses a neutral .bin asset name and is stored without additional compression. CI verifies its exact SHA256 and all required runtime files before uploading the APK.

Version 1.0.2: tar hardlinks are materialized as file copies (preserving executable permission) instead of Android link(2), which may be denied by SELinux. Startup errors include archive paths and stack traces. Failed staging extraction is retried on next launch.

Version 1.0.3: foreground session service with persistent notification, stop action, partial wake lock and 512 KiB output replay on reattach. Default packages (curl wget git unzip zip ca-certificates nano python3 nodejs npm) are installed via APT on first session, including existing Ubuntu installations, and retried on failure. Internet is required for this initial setup. Android force-stop, battery restrictions, low memory and reboot can still terminate the session. Wake lock increases battery use.

Version 1.0.4: let PRoot select its normal seccomp tracing mode instead of forcing PROOT_NO_SECCOMP=1; disable glibc rseq in the guest for Android compatibility; check physical cwd, stat and GPG before automatic APT setup. Persist APT sandbox user root inside the rootless guest (not Android root). APT repository signature and TLS verification remain enabled. Existing Ubuntu data are retained.

### Permanent APK signing

Configure repository Actions secrets `TERM_KEYSTORE_BASE64` (Base64 of the JKS), `TERM_KEYSTORE_PASSWORD`, `TERM_KEY_ALIAS`, and `TERM_KEY_PASSWORD`. The CI job refuses to publish without all four. Keep the original key and passwords backed up securely outside GitHub. Never commit signing material.

Version 1.0.5: `upd` requests the native Android updater, independent of APT/curl. It reads the public GitHub release manifest, checks version, SHA256, package identity and signing certificate, then opens the system installer for explicit user confirmation. Enable install unknown apps for Term if asked. CI publishes immutable versioned signed releases. Stop/restart uses timed PTY polling, SIGHUP then SIGKILL when necessary, and cancellation during extraction. Forced stop can interrupt writes; avoid stopping during important package operations.

Version 1.0.6: up to eight independent PTY sessions sharing one Ubuntu installation. Tap + for a new session, tap a tab to switch, long-press to rename or close, or use the sessions menu. Each session has its own process, working directory and recent output buffer. APT bootstrap runs only once per service lifetime to avoid concurrent package setup. Foreground notification stops all sessions; the in-app stop/restart controls affect the selected session. Android update installs still interrupt running processes.

Version 1.0.7: automatic recovery of interrupted dpkg configurations and broken package dependencies before default package installation. APT waits up to 60 seconds for package locks; lock files are never manually deleted. Bootstrap can retry when its owning session exits. Includes multi-session UI from 1.0.6.

Version 1.0.8: explicitly align APK before signing, validate signed APK alignment and ZIP integrity, compare APK signing certificate and package identity against the published v1.0.5 release, and require a higher version code before publishing. CI fails rather than publishing an incompatible update. This checks the published baseline, not a separately installed APK with a different certificate.

Version 1.0.9: synchronize missing Android primary and supplementary GIDs into Ubuntu's /etc/group before starting any terminal. Preserve existing group names, memberships and permissions. This avoids login-shell warnings without hiding stderr or changing Android permissions. Applies to existing installations as well as fresh ones.

Version 1.0.10: Logs ZIP button in the header. Export device/runtime metadata, session status and bounded persistent app events/crash traces. Optionally include recent terminal output (current and last four closed sessions in memory) and APT/dpkg log tails, which may contain personal data. Save via Android document picker or share via FileProvider; no automatic upload. No full home, credentials database or keystore is collected. Event logs rotate at 512 KiB and exports are cached locally (five recent archives).
