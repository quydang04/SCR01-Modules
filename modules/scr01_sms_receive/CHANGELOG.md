## 0.1.5 (2026-12-22)

- Dynamic default-`HOME` launcher detection in `home_ready()` so third-party launchers (e.g., Nova Launcher) do not stall boot for 90 seconds before refreshing inbound SMS capability.

## 0.1.4

- Imported into the `quydang04/SCR01-Modules` monorepo with `updateJson` support for KernelSU-Next in-app updates.
- Original module by **Earrmouth / Aaron** unchanged (`payload/AccentColorCinnamonOverlay.apk` SHA-256 preserved).
- Brings SMS send & receive back to SCR01 (`SCR01KDU1AVK2`) using Fossify Messages and Samsung's Cinnamon theme overlay channel, with Surfing TPROXY UID-1000 bypass watcher and full `rollback.sh`.
