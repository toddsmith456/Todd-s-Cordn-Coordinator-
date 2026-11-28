## Todd's Coordinator 0.5.17 for Android

- The Coordinators panel is collapsed by default; tap it to switch, add, rename or remove coordinators. Its header shows the selected coordinator and count.
- Choose Conservative, Balanced or Aggressive automatic recovery. Balanced is the default; Aggressive escalates sooner on the same local fault evidence. Health checks are local and passive; a healthy status cannot verify end-to-end delivery.
- Optional scheduled restarts include hourly, once daily and twice daily. Reboot resume is separately opt-in.
- Fixed a transport startup race that could miss messages delivered immediately after subscribing.
- Low-memory devices use a smaller executor pool, and local recovery diagnostics are bounded and avoid message contents and identifiers.

### Important limitations

Reliability is not a guarantee of uninterrupted operation. Android power restrictions, force-stop, network conditions and relay availability can prevent delivery or automatic restart; scheduled restarts require Android's Alarms & reminders permission and may be delayed by the system. A Stop request that cannot be saved because of a storage error must be retried after resolving that error. The cause of the previously reported long-running messaging interruption has not been established.

Existing subscription queues and backlog fetches are not memory-bounded. A very large backlog or slow consumer can increase memory usage; this release does not silently drop messages to enforce a limit.

### Install / update

Choose the APK for your device's architecture: **arm64** or **armv7**. Install over the existing Todd fork; **do not uninstall or clear app data** unless you intend to reset identity and state.

Signing-certificate SHA-256: `80f84f7d629664ebeca758e31b8a1e712c10d89f6efebec4dca2bb37ef0997d2`.
