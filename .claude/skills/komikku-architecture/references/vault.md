# Private vault

The private vault is a second library profile built into Komikku. It is not a filter over the standard library: it has its own database, caches, downloads, notification tag and per-profile preferences, selected once when the process starts.

## The two actions: lock and close

| Action | What happens | Triggers |
| --- | --- | --- |
| **Lock** | The vault stays active but asks for the device credential (PIN/pattern/password) before content is shown. | Process start; app leaves the foreground; screen turns off. |
| **Close** | The session ends and the app restarts into the standard library. | Background close timeout; close on screen off (when enabled); manual "Close private vault"; process death (the next launch starts in the standard library). |

They are deliberately not the same. Backgrounding and screen-off only *lock*; only the configured close conditions, a manual close or process death end the session. The reader's timer button pauses only the close timeout.

`VaultSession` is process-scoped. It is never persisted, and `VaultManager` always switches profiles through a full restart so the database driver, cover cache, download directories and per-profile preferences are chosen once.

## Entry and exit

- **Enter**: the hidden Library gesture (three taps on the Library title, `LibraryToolbar.tripleTapTitle`) opens `PrivateVaultDialog` in `LibraryTab`. If the device has a secure lock screen, `VaultManager.requestSwitch(enter = true)` writes a one-shot pending flag and restarts. `VaultPreferences.pendingEnter` is read and cleared by `VaultManager.consumePendingEnter` in the main process before the database is created.
- **Device security**: `VaultManager.isDeviceSecure` requires a keyguard and, on Android 11+, `DEVICE_CREDENTIAL` authentication support.
- **Close**: "Close private vault" in the vault settings or the Library dialog calls `VaultManager.requestSwitch(enter = false)`. `VaultManager.close` cancels vault notifications, marks the session as ending and restarts with the pending flag cleared.
- **Pending switch**: `VaultManager.canSwitch` refuses to restart while a download, library update, backup/restore or sync is running. The switch is queued and reported with `private_vault_job_running`; when it eventually runs, the process restarts.
- **Process death**: the handoff is one-shot; any launch that did not consume a pending enter starts in the standard library.

## Lock lifecycle

- `VaultSession.init(active, closeSettings)` sets `requiresAuth = true` on every process start and resets the temporary close-timeout pause.
- `VaultActivityLifecycleCallbacks` runs only in the main app process. When the last app activity stops, it calls `VaultSession.onAppBackgrounded()`: the vault locks immediately and records the background timestamp. The `ACTION_SCREEN_OFF` receiver also calls `VaultSession.onScreenOff()`.
- `VaultSession.onAppBackgrounded()` and `onScreenOff()` skip the lock while `VaultSession.isAuthenticating` is true, because the system credential prompt can background the app on older Android versions.
- `MainActivity` draws `VaultLockedScreen` over the vault UI while the vault is active and `requiresAuth` is true. The navigation tree stays composed behind it (after the first unlock of the process) so the Voyager back stack and screen state survive a lock, exactly like the standard library behind `UnlockActivity`; before that first unlock only the neutral screen is composed. The lock screen is opaque, consumes Back, blocks pointer input and hides the UI behind it from accessibility. Other vault surfaces rely on `SecureActivityDelegate.onResume`, which starts `VaultUnlockActivity` when authentication is required.
- `VaultUnlockActivity` uses a device-credential-only `BiometricPrompt` on Android 11+; Android 10 and older fall back to the system confirm-credentials screen. Back or "Use standard library" closes the vault. A successful unlock calls `VaultSession.onAuthenticated()`, cancels a queued expiry switch via `VaultManager.onVaultUnlocked()` and returns to the previous screen.
- `SecureActivityDelegate` also forces `FLAG_SECURE` while the vault is active and skips the normal app-lock activity because the vault prompt already used the device credential.

## Close lifecycle

`VaultSession.shouldEndSessionOnForeground()` decides whether the vault should close when an activity resumes:

1. `screenTurnedOff` wins when close-on-screen-off is enabled.
2. The temporary close-timeout pause suppresses the background-time check.
3. A negative close timeout (`NEVER`) never closes from time.
4. Otherwise it compares elapsed background time with `closeAfterSeconds`.

When it returns true, `SecureActivityDelegate` calls `VaultManager.requestSwitch(enter = false, cancelOnUnlock = true)`. If a job blocks the switch, the session is kept alive with `VaultSession.deferEndSession()`: authentication is required and the timers are cleared, so the user can unlock and wait for the queued switch.

`VaultSession.markSessionEnding()` clears the temporary close-timeout pause; a close never carries the pause over to the next session.

## Settings and the reader button

`VaultCloseSettings` holds the configurable close behavior:

- `closeAfterSeconds`: `IMMEDIATELY` (0), `DEFAULT_CLOSE_AFTER_SECONDS` (30), other fixed durations, or `NEVER` (-1).
- `closeOnScreenOff`: whether turning the screen off closes the vault; the vault still locks on screen-off when this is disabled.

`VaultPreferences.closeAfter` and `closeOnScreenOff` persist them. They are shared between profiles, not `profileKey`-scoped, because they describe the vault and are read when `VaultPreferences` may be created before `VaultSession.init`. Existing keys keep their original `vault_lock_*` strings so values set before the terminology correction survive.

`SettingsVaultScreen` is the **Private vault** settings section. It is visible only while the vault is active (`isEnabled = VaultSession.isActive`) and contains:

- **Closing behavior**: close timeout and close-on-screen-off.
- **Backup and restore**: vault backup, vault restore, import of a standard Komikku backup, and the manual close action.

The Settings main list adds this screen after Security only in the vault, and Settings search includes it while active.

`ReaderActivity` shows the leading reader-bottom-bar timer button only when `VaultSession.canPauseCloseTimeout` is true (vault active and a finite timeout configured). It toggles `VaultSession.isCloseTimeoutPaused`, which suppresses only the elapsed-time close check. It does not bypass locking, screen-off closing, manual closing or process death, and it is cleared on `init()`, `markSessionEnding()` and setting the close timeout to `NEVER`.

## Profile isolation

| Area | Standard profile | Vault profile |
| --- | --- | --- |
| Database | `tachiyomi.db` or `CbzCrypto.DATABASE_NAME` when encrypted | `tachiyomiVault.db` or `tachiyomiEncryptedVault.db` |
| Covers | `covers/` and `covers/custom/` | `private_vault/covers/` and `private_vault/covers/custom/` |
| Downloads | `<base storage>/downloads/` | `<base storage>/private_vault/downloads/` |
| Active download queue | `active_downloads` preference file | `active_downloads_vault` |
| queued tracker updates | `tracking_queue` preference file | `tracking_queue_vault` |
| Notifications | normal | tagged `vault`; `cancelVaultNotifications()` removes them when the vault closes or a process starts in the standard library |
| App migration version | `eh_last_version_code` | `eh_last_version_code__vault`, seeded from the standard value |

Preferences that hold profile-specific IDs use `VaultSession.profileKey(key)`, which appends `__vault` inside the vault. Current examples:

- `BasePreferences.incognitoMode`
- `SourcePreferences.enabledLanguages`, `disabledSources`, `incognitoExtensions`, `lastUsedSource`
- `DownloadPreferences.removeExcludeCategories`, `downloadNewChapterCategories`, `downloadNewChapterCategoriesExclude`
- `LibraryPreferences.coverRatios`, `coverColors`, `filterCategoriesInclude`, `filterCategoriesExclude`, `defaultCategory`, `lastUsedCategory`, `updateCategories`, `updateCategoriesExclude`
- `ExhPreferences.ehIncognitoMode`
- the app migration version

`VaultSession.isVaultKey(key)` reports whether a key has the suffix. `PreferenceBackupCreator` filters vault keys out unless the vault is active.

Shared on purpose:

- `VaultPreferences.closeAfter`, `closeOnScreenOff` (vault behavior, read before the profile is active).
- `VaultPreferences.vaultExclusiveExtensions` (the standard profile must know which packages to hide).
- Global, non-id settings (theme, reader settings, etc.) remain shared across profiles.

## Background work and side effects

- `LibraryUpdateJob` manual work carries `KEY_IS_VAULT`; a worker queued by one profile exits if it starts in the other.
- `SyncDataJob` is a no-op in the vault: syncing would mix the vault with standard cloud data.
- `Downloader` refuses to start while the vault is locked (`requiresAuth` true), so queued downloads wait for the unlock.
- `DownloadStore` and `DelayedTrackingStore` use separate preference files per profile.
- Discord RPC returns early in the vault, so no vault title, chapter or cover is exposed.
- The home-screen widgets are forced into their locked state while the vault is active; they never show vault covers.
- Notifications posted in the vault are tagged `vault`; they are canceled on close and when a standard-library process starts.
- Vault-exclusive extensions are filtered at the `ExtensionManager` level, so the standard profile does not list their sources anywhere. The extension stays installed and can only be managed or removed in the vault.

## Backups and import

- `BackupOptions.vaultDefaults` excludes app settings, extension stores, source settings and private settings: a vault backup contains library data only.
- `RestoreOptions.vaultDefaults` restores library entries, categories and saved searches/feeds, but not app settings, extension stores or source settings.
- `BackupCreateJob` and `BackupRestoreJob` abort when the job's vault flag does not match the active profile.
- Vault backup files use a `_vault` suffix (`BackupCreator.getFilename(vault = true)`).
- "Import standard Komikku backup" starts `RestoreBackupScreen(isVault = true)` and restores a normal backup into the vault without importing app settings or extension stores.
- `PreferenceBackupCreator` drops `__vault` preference keys from a standard backup and includes them in a vault backup.

## Vault-exclusive extensions

`VaultPreferences.vaultExclusiveExtensions` is a shared set of APK package names. `ExtensionManager` and the extension list/detail UI use `VaultPreferences.isHidden(pkgName, exclusive)` and `vaultExclusiveExtensions.changes()`. Outside the vault, a marked extension and all of its sources are hidden from Browse, global search, feeds and migration; the library entries stay but their sources do not resolve until the extension is available again. Inside the vault, the extension is listed with the "Vault only" badge and can be toggled in extension details via `ToggleVaultExclusiveExtension`.

### Vault-exclusive extension stores

Extension stores are stored in a shared app-state preference list (`ExtensionStoreRepositoryImpl`) rather than in the per-profile database, so the standard and vault profiles see the same normal stores. Each store has an internal `isVaultExclusive` flag:

- Normal stores added in the standard library have `isVaultExclusive = false` and are visible in both profiles.
- Stores added while the vault is active get `isVaultExclusive = true`; the standard profile hides them and cannot add, refresh, or remove them. The vault can see both normal and vault-exclusive stores.
- There is no store-level toggle in the UI. A "Vault only" badge marks private stores in the vault.

On first use in each profile, `ExtensionStoreRepositoryImpl` migrates rows from that profile's old `extension_store` table into the shared list: standard rows become normal stores, vault rows become vault-exclusive stores.

- Installing or updating an extension from a vault-exclusive store, refreshing the available extensions, and loading installed extensions at vault startup mark matching packages in `vaultExclusiveExtensions`. Extensions from normal stores do not become vault-exclusive automatically; their per-extension switch stays configurable.
- `ExtensionLoader` attaches the matched `ExtensionStore` to loaded `Extension.Installed`; `ExtensionManager.isFromVaultExclusiveStore` reports whether an extension comes from a vault-exclusive store (`VaultPreferences.isFromVaultStore`).
- While an extension comes from a vault-exclusive store, extension details force the per-extension switch on and disabled and explain that the extension is always vault-only. Removing the store clears the store association (`ExtensionManager.onExtensionStoreRemoved`) and re-enables the per-extension switch, but the package stays in `vaultExclusiveExtensions` until the user unmarks it.

There is a known limitation for sources left in Browse > Migrate after a vault-exclusive extension is uninstalled; see `ISSUES.md`.

## Adding vault-aware behavior

1. Decide whether the data belongs to a profile. If it contains an id from the active database, wrap the key with `VaultSession.profileKey`.
2. If the code reads or writes the database, covers, downloads, notifications or profile preferences, verify it checks `VaultSession.isActive` (and `requiresAuth` where appropriate) or goes through the existing manager that does.
3. Never persist the vault session or its close-timeout pause; only the one-shot pending enter is persisted.
4. If the feature has background workers, carry a profile flag in the input data and bail out on a mismatch.
5. If the feature has backup data, add it to the vault options/filters and check both create/restore jobs.
6. Do not expose vault titles, covers or notifications outside the vault (widgets, Discord, normal notification tags).
7. Do not make a lock action restart the process or a close action leave vault content reachable.
8. Add or update `VaultSessionTest` and `VaultScopedPreferencesTest` for lock/close and profile-scoping changes.

## Key files

- Session/Settings: `domain/src/main/java/tachiyomi/domain/vault/VaultSession.kt`, `VaultCloseSettings.kt`, `domain/.../vault/service/VaultPreferences.kt`.
- Switching/lifecycle: `app/.../data/vault/VaultManager.kt`, `VaultActivityLifecycleCallbacks.kt`, `app/.../App.kt`, `app/.../ui/base/delegate/SecureActivityDelegate.kt`.
- UI: `app/.../ui/security/VaultUnlockActivity.kt`, `app/.../presentation/vault/VaultScreens.kt`, `app/.../ui/main/MainActivity.kt`, `app/.../presentation/more/settings/screen/SettingsVaultScreen.kt`, `app/.../ui/library/LibraryTab.kt`.
- Profile storage: `app/.../di/AppModule.kt`, `domain/.../storage/service/StorageManager.kt`, `app/.../data/cache/CoverCache.kt`, `app/.../data/download/DownloadStore.kt`, `app/.../data/download/Downloader.kt`, `app/.../data/notification/NotificationExtensions.kt`.
- Backups: `app/.../data/backup/create/BackupOptions.kt`, `BackupCreateJob.kt`, `data/backup/restore/RestoreOptions.kt`, `BackupRestoreJob.kt`, `data/backup/create/creators/PreferenceBackupCreator.kt`.
- Extension isolation: `app/.../extension/ExtensionManager.kt`, `app/.../domain/extension/interactor/ToggleVaultExclusiveExtension.kt`, `app/.../ui/browse/extension/ExtensionsScreenModel.kt`, `app/.../ui/browse/extension/details/ExtensionDetailsScreenModel.kt`.
- Tests: `domain/src/test/java/tachiyomi/domain/vault/`, `app/src/test/java/eu/kanade/domain/vault/`.
