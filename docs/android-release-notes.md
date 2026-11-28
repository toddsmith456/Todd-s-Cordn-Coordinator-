## Todd's Coordinator 0.5.16 for Android

- The Coordinators panel is collapsed by default; tap it to switch, add, rename or remove coordinators. Its header shows the selected coordinator and count.
- Choose Conservative, Balanced or Aggressive automatic recovery. Health checks are local and passive; a healthy status cannot verify end-to-end delivery.
- Optional scheduled restarts include hourly, once daily and twice daily. Reboot resume is separately opt-in.
- Low-memory devices use a smaller executor pool, and local recovery diagnostics are bounded and avoid message contents and identifiers.

### Important limitations

Reliability is not a guarantee of uninterrupted operation. Android power restrictions, force-stop, network conditions and relay availability can prevent delivery or automatic restart. A Stop request that cannot be saved because of a storage error must be retried after resolving that error. The cause of the previously reported long-running messaging interruption has not been established.

### Install / update

Choose the APK for your device's architecture: **arm64** or **armv7**. Install over the existing Todd fork; **do not uninstall or clear app data** unless you intend to reset identity and state.

Signing-certificate SHA-256: `80f84f7d629664ebeca758e31b8a1e712c10d89f6efebec4dca2bb37ef0997d2`.
