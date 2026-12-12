## Todd's Coordinator 0.5.19

This release updates the coordinator core and server to restore upstream parity while retaining the fork's reliability safeguards and multi-instance behavior. It also includes the Android service safety fixes and signed Android builds.

### Android

- Fixed: removing an extra coordinator could remain blocked with "Stop the coordinator and wait before changing data" after the worker had stopped. Running-state detection now checks the coordinator worker directly, so Stop, Delete and data actions unlock reliably.
- Fixed: recovery-mode choice and restart schedule could fail to save or revert. Both now persist independently per coordinator.
- Stop stays available while a coordinator is marked to run, including during automatic recovery retry; Delete stays disabled until it has fully stopped.
- The Coordinators panel starts collapsed. Recovery mode, scheduled restarts and reboot resume remain separately configurable.
- Android APKs are provided for **arm64** and **armv7**.
- The Android service keeps multi-instance operation and safety behavior while sharing the upstream coordinator/server parity work.

### Linux server

- ARM64 Debian package installs the `cordn-server` binary, systemd unit, and environment configuration. Configure `/etc/cordn/cordn.env` before starting the service.

### Linux desktop

- Desktop GUI packages are available as DEB and RPM for x86_64 and arm64.

### Important limitations

Reliability is not a guarantee of uninterrupted operation. Power restrictions, force-stop, network conditions and relay availability can prevent delivery or automatic restart. Scheduled restarts may be delayed by the operating system. A Stop request that cannot be saved because of a storage error must be retried after resolving that error. The cause of the previously reported long-running messaging interruption has not been established.

Existing subscription queues and backlog fetches are not memory-bounded. A very large backlog or slow consumer can increase memory usage; this release does not silently drop messages to enforce a limit.

### Install / update

Install over the existing app; **do not uninstall or clear app data** unless you intend to reset identity and state. Choose the APK for the device architecture, or install the matching Linux package. Review the server service configuration before enabling it.

Signing-certificate SHA-256: `80f84f7d629664ebeca758e31b8a1e712c10d89f6efebec4dca2bb37ef0997d2`.
