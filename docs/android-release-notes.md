## Todd's Coordinator 0.5.18 for Android

- Fixed: removing an extra coordinator could remain blocked with "Stop the coordinator and wait before changing data" even after the coordinator had stopped. Running-state detection now checks the coordinator worker directly, so Stop, Delete and data actions unlock reliably.

- Fixed: the recovery-mode choice and the restart schedule could fail to save or silently revert to their previous values. Both now persist correctly and are saved independently for each coordinator.

- Stop stays available whenever a coordinator is still marked to run — including when automatic recovery is retrying after a failure — and Delete stays disabled until the coordinator has fully stopped.

- The Coordinators panel is collapsed by default; tap it to switch, add, rename or remove coordinators. Choose Conservative, Balanced or Aggressive automatic recovery; scheduled restarts are separately opt-in, and reboot resume is its own opt-in.

### Important limitations

Reliability is not a guarantee of uninterrupted operation. Android power restrictions, force-stop, network conditions and relay availability can prevent delivery or automatic restart; scheduled restarts require Android's Alarms & reminders permission and may be delayed by the system. A Stop request that cannot be saved because of a storage error must be retried after resolving that error. The cause of the previously reported long-running messaging interruption has not been established.

Existing subscription queues and backlog fetches are not memory-bounded. A very large backlog or slow consumer can increase memory usage; this release does not silently drop messages to enforce a limit.

### Install / update

Choose the APK for your device's architecture: **arm64** or **armv7**. Install over the existing Todd fork; **do not uninstall or clear app data** unless you intend to reset identity and state.

Signing-certificate SHA-256: `80f84f7d629664ebeca758e31b8a1e712c10d89f6efebec4dca2bb37ef0997d2`.
