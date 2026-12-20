# Extensions, extension stores, and sources

## The model in one sentence

An extension is a separately installed, signed APK that exposes one or more `Source` objects; the app verifies its signature/trust, loads it through a child-first classloader, registers its sources in `AndroidSourceManager`, and keeps a stub source row so library entries survive the extension being absent.

## Extension APK format

Required/recognized pieces (see `app/src/main/java/eu/kanade/tachiyomi/extension/util/ExtensionLoader.kt`):

| Item | Value |
| --- | --- |
| Feature flag | `tachiyomi.extension` in the APK's requested features |
| Source classes | metadata `tachiyomi.extension.class`, semicolon-separated class names; a leading `.` is relative to the package |
| Source factory | metadata `tachiyomi.extension.factory` |
| Extension name | metadata `tachiyomix.name`, falling back to the app label after `Tachiyomi: ` |
| Extension lib version | metadata `tachiyomix.extensionLib` (float), falling back to the prefix of `versionName` |
| NSFW | metadata `tachiyomi.extension.nsfw` = 1 or `tachiyomix.contentWarning` > 0 |
| Supported lib versions | `1.4`, `1.6` (`SUPPORTED_LIB_VERSIONS`) |
| Signature | APK must be signed; signatures are SHA-256 hashes |

Each APK produces an `Extension.Installed` containing its `sources: List<Source>`, `pkgName`, version code/name, lib version, language (single source language or `all`), NSFW flag, icon, shared/private flag, `signatureHash` and `storeName` (KMK). Multiple sources per APK are normal; source ids are defined by the extension and are not derived from the package name.

## Shared vs private installations

| Kind | Location | Installed by |
| --- | --- | --- |
| Shared | Android package manager | `LEGACY` (`ExtensionInstallActivity` intent), `PACKAGEINSTALLER` (PackageInstaller session in `ExtensionInstallService`), `SHIZUKU` (Shizuku user service) |
| Private | `<app filesDir>/exts/<package>.ext` | `PRIVATE`: `ExtensionLoader.installPrivateExtensionFile` copies the APK and marks it read-only |

Selection (`selectExtensionPackage`):

- Only one of shared/private exists → use it.
- Both exist → use the one with the higher `versionCode`; a tie goes to the **shared** package.

Private install rules:

- Reject a lower version than the installed one (no downgrades).
- Require signatures; the new signatures must contain all signatures of the current package.
- Copy to `<pkg>.ext`, set read-only, notify added/replaced through `ExtensionInstallReceiver`.

`installer` preference: `BasePreferences.ExtensionInstaller` (`LEGACY`, `PACKAGEINSTALLER`, `SHIZUKU`, `PRIVATE`). `ExtensionManager.installExtension`/`updateExtension` download the APK to `cacheDir/extension_<pkg>_<signatureHash>.apk`, check `isSignedLikeInstalled` (KMK) to fail early on key mismatch, then dispatch to the chosen installer.

## Download and install pipeline

```text
store index (JSON/protobuf/legacy)
        │ ExtensionStoreService
        ▼
ExtensionStoreRepositoryImpl ──► extension_store table
        │ fetchExtensions(disabledRepos)
        ▼
ExtensionApi.findExtensions ──► ExtensionManager.availableExtensionsFlow
        │ install/update (match by package + signing key)
        ▼
ExtensionInstaller (download cache APK, signature check)
        │ LEGACY / PACKAGEINSTALLER / SHIZUKU / PRIVATE
        ▼
package installed or private file copied
        │ ExtensionInstallReceiver (package broadcasts)
        ▼
ExtensionLoader.loadExtensionFromPkgName
        ▼
ExtensionManager.installedExtensionsFlow ──► AndroidSourceManager ──► sources map + stubs
```

`InstallStep`: `Idle`, `Pending`, `Downloading`, `Installing`, `Installed`, `Error`. `ExtensionManager.cancelInstallUpdateExtension` uses the same `pkgName + "_" + signatureHash` key.

The update check (`ExtensionApi.checkForUpdates`) is limited to once per day unless forced from the available list. `ExtensionUpdateNotifier` prompts for updates and clears when none remain; `ext_updates_count` is a preference.

## Extension identity and matching

`domain/src/main/java/eu/kanade/tachiyomi/extension/model/ExtensionMatching.kt`:

```kotlin
val Extension.identityKey: String get() = "${pkgName}_$signatureHash"

fun Extension.isSameExtensionAs(other: Extension) =
    pkgName == other.pkgName && signatureHash == other.signatureHash

fun Extension.Installed.findAvailable(available: Iterable<Extension.Available>) =
    available.filter { isSameExtensionAs(it) }
        .maxWithOrNull(AvailableExtensionVersionComparator)

fun Extension.Installed.isOutdatedComparedTo(available: Extension.Available) =
    available.versionCode > versionCode || available.libVersion > libVersion
```

Consequences:

- The same package name published by two stores is **two different extension lines**; only the one with the matching signing key can update the installed APK.
- A newer lib version alone can trigger an update even when the version code is unchanged.
- `ExtensionManager.findAvailableExtensions` deduplicates available entries by `identityKey`, keeping the newest by version code then lib version (`AvailableExtensionVersionComparator`).
- `ExtensionManager.availableExtensionMapFlow` is keyed by `identityKey`; `getExtensionPackage(sourceId)` searches `installedExtensionsFlow` and returns the package for any source id in that extension.

## Trust and signature verification

`TrustExtension` (`app/src/main/java/eu/kanade/domain/extension/interactor/TrustExtension.kt`):

- Debug builds trust everything.
- Fingerprints containing the built-in `KOMIKKU_SIGNATURE` are trusted.
- Fingerprints matching any saved extension store's `signingKey` are trusted.
- Otherwise the exact `pkgName:versionCode:signatureHash` must be in the `trusted_extensions` preference (set via the trust dialog).
- `trust()` stores only the latest `pkgName:versionCode:signatureHash` entry for that package.
- `revokeAll()` clears the whole set (Advanced settings).

`ExtensionLoader.getSignatures` uses `signingCertificateHistory` (or `apkContentsSigners` when multiple signers) and SHA-256. No signature, an untrusted signature, or a version-name/lib-version mismatch yields `LoadResult.Error`/`LoadResult.Untrusted`; nothing is loaded.

**Do not bypass these checks when changing the installer or loader.** They are the only defense against a store/APK replacing an installed extension signed by another key.

## Extension stores

A store is a URL serving an index. It is stored in the `extension_store` table:

```sql
extension_store(
    index_url TEXT PRIMARY KEY,
    name TEXT,
    badge_label TEXT,
    signing_key TEXT,
    contact_website TEXT,
    contact_discord TEXT,
    is_legacy INTEGER AS Boolean,
    extension_list_url TEXT
)
```

`ExtensionStoreService` (`data/src/main/java/mihon/data/extension/service/ExtensionStoreService.kt`) detects the format from the first byte:

- `[` → legacy `index.min.json`; if the URL is not already `/index.min.json`, it is rejected; then `repo.json` is fetched (`NetworkLegacyExtensionRepo`). If `index_v2` is present, the fetch follows it.
- `{` → `NetworkLegacyExtensionRepo` (`repo.json`) or modern `NetworkExtensionStore` JSON.
- otherwise → protobuf `NetworkExtensionStore`.
- gzip payloads are decompressed.

Modern stores can point at a separate `extensionListUrl`; legacy stores list extensions in `index.min.json` with APKs at `<base>/apk/<pkg>.apk` and icons at `<base>/icon/<pkg>.png`.

`ExtensionStoreRepositoryImpl`:

- `insert(url)` fetches and upserts.
- `insertFromPreference(url, name)` migrates old repo preferences with `NO_SIGNING_KEY`.
- `refreshAll()` fetches every saved store, refuses to overwrite a store whose URL now serves a **different signing key** (`ExtensionStore.canBeRefreshedTo`), records `ChangedExtensionStore`, handles index URL moves (`renamed`), and keeps a store that the user removed during the fetch deleted.
- `fetchExtensions(disabledRepos)` skips disabled stores, fetches in parallel, and maps a key change to `ExtensionStoreChangedException`.
- Store icons: GitHub-hosted stores show the owner avatar; label is `badgeLabel` or `name`.

`RefreshExtensionStores` (`app/.../domain/extension/interactor`) wraps refresh and remaps disabled store URLs when a store moves. `ExtensionManager.warnAboutChangedStores` toasts the user for enabled stores that need to be removed/re-added.

Store UI: `Settings → Browse → Extension stores` (`ExtensionStoresScreenModel`, `presentation/.../browse/components/`). Stores can be added, removed, disabled, refreshed; `extensionStores` can be included in backups.

Active store data lives in a shared app-state preference (`ExtensionStoreRepositoryImpl` serializes it as JSON), not in the per-profile `extension_store` table. The old table is read once per profile to migrate existing rows into the shared list. `ExtensionStore.isVaultExclusive` is false for normal stores (visible in both profiles) and true for stores added while the vault is active (hidden from the standard profile; visible in the vault). `ExtensionStoreRepositoryImpl` filters by the active profile, and `ExtensionStoreRestorer` writes restored stores through the repository. Extensions from vault-exclusive stores are automatically added to `VaultPreferences.vaultExclusiveExtensions`, and extension details lock their per-extension switch while the store exists; normal stores keep the per-extension switch configurable. `ExtensionManager.onExtensionStoreRemoved` clears the store association when a store is removed (the extension mark persists). See [vault.md](vault.md).

## Loading, registration, and stub sources

`ExtensionManager`:

- `init { initExtensions(); ExtensionInstallReceiver(...).register(context) }`.
- `initExtensions()` calls `ExtensionLoader.loadExtensions(context)` and fills `installedExtensionMapFlow` (successes) and `untrustedExtensionMapFlow` (untrusted, filtered against the blacklist); source registration also drops blacklisted source ids.
- `findAvailableExtensions()` fetches stores, warns about changed stores, enables additional device sub-languages on first run, dedupes available entries, updates `hasUpdate`/`isObsolete`/`storeName` on installed entries, and builds `availableExtensionsSourcesData` for stubs.
- `trust(extension)` persists trust and loads/registers the extension.
- Install receiver callbacks add/update/remove extension entries and refresh the pending-update count.
- `getExtensionPackage(sourceId)` / `getExtensionPackageAsFlow` map a source id to its APK package (used by incognito).
- `getSourceData(id)` returns the `StubSource` data of an available extension source.

`AndroidSourceManager` (`app/src/main/java/eu/kanade/tachiyomi/source/AndroidSourceManager.kt`):

- Collects `ExtensionManager.installedExtensionsFlow` combined with `ExhPreferences.enableExhentai` and `isHentaiEnabled`.
- Builds a `ConcurrentHashMap<Long, Source>` starting with `LocalSource` (`id = 0`), E-Hentai/ExHentai built-in sources when hentai is enabled, and `MergedSource` (`id = 6969`).
- Adds every installed extension source (`extension.sources`), wrapping delegated sources (`Pururin`, `MangaDex`, `8Muses`, `NHentai`, `LANraragi`) in `EnhancedHttpSource` when the qualified class matches.
- Removes blacklisted source ids (`BlacklistedSources.BLACKLISTED_EXT_SOURCES`) with the hentai-enabled gate; `HIDDEN_SOURCES` is used separately by `getVisibleSources()`/`getVisibleOnlineSources()`.
- Publishes `sources` and sets `isInitialized`.
- `registerStubSource` upserts the `sources` stub row (`_id`, `lang`, `name`) when the name/lang changed and renames download folders if needed.
- `get(sourceId)` returns only installed sources; `getOrStub(sourceId)` falls back to the `sources` row, then `availableExtensionsSourcesData`, then an empty stub.
- `getStubSources()` returns stored stubs that are not currently installed.

Source IDs are the contract: `mangas.source` stores `Source.id`. Removing an extension does not delete library/history rows; the stub keeps the id, name and language so the UI can still show the entry and offer migration/removal.

## Extension settings and UI

- `ExtensionsTab` / `ExtensionsScreenModel` / `ExtensionFilterScreenModel`: list installed/updates/untrusted/available, filter by language/NSFW, trust dialog, install/update/uninstall, update all.
- `ExtensionDetailsScreenModel`: details, trust, uninstall, source list, incognito switch (`preferences.incognitoExtensions.changes()`), clear cookies, source preferences entry.
- `SourcePreferencesScreen`: per-source settings stored through preferences; `clearCookies` removes cookies for the source's URLs.
- `GetExtensionsByType` partitions installed into updates + installed, and exposes untrusted + available (excluding package+signature already installed/untrusted, filtered by language and NSFW). Available entries are flattened per source for the list (`pkgName = "<pkg>-<sourceId>"` for display only).
- Advanced settings can revoke all trusted extensions.
- NSFW source visibility (`showNsfwSource`) is read lazily by `ExtensionLoader` and requires an app restart (the settings screen says so); it gates loading NSFW APKs and listing NSFW extensions.

## Interactions with other features

- **Library**: `mangas.source` is the source id; extension removal leaves library rows intact. Stubs prevent orphan crashes. Merged entries are synthetic.
- **Incognito**: per-extension state is keyed by the APK package (`getExtensionPackage(sourceId)`); one toggle covers all sources in the APK. EH/local have special package names.
- **Backup/sync**: `extensionStores` are backed up (`BackupExtensionStore`), not the APKs themselves. Restored stores keep their signing keys, so installed extensions remain updatable. Source ids are not stable across different extensions, so library matching relies on source id/url.
- **Migration**: migrating a manga to another source changes `mangas.source`/`url`; extension removal/installation does not.
- **Downloads**: source folder names come from `source.toString()`; `DownloadManager.renameSource` handles a source rename in stubs.

## Key files

- Loader/manager: `app/.../extension/util/ExtensionLoader.kt`, `ExtensionManager.kt`, `ExtensionInstallReceiver.kt`, `ExtensionInstaller.kt`, `ExtensionInstallService.kt`, `ExtensionInstallActivity.kt`.
- Installers: `app/.../extension/installer/Installer.kt`, `PackageInstallerInstaller.kt`, `ShizukuInstaller.kt`.
- Models: `domain/src/main/java/eu/kanade/tachiyomi/extension/model/Extension.kt`, `ExtensionMatching.kt`, `app/.../extension/model/InstallStep.kt`, `LoadResult.kt`.
- API/update check: `app/.../extension/api/ExtensionApi.kt`, `ExtensionUpdateNotifier.kt`.
- Trust: `app/.../domain/extension/interactor/TrustExtension.kt`, `SourcePreferences.trustedExtensions`.
- Stores: `data/.../mihon/data/extension/service/ExtensionStoreService.kt`, `repository/ExtensionStoreRepositoryImpl.kt`, `model/NetworkExtensionStore.kt`, `NetworkLegacyExtensionRepo.kt`, `NetworkLegacyExtension.kt`; `domain/.../mihon/domain/extension/`; `extension_store.sq`.
- Source registration: `app/src/main/java/eu/kanade/tachiyomi/source/AndroidSourceManager.kt`, `SourceExtensions.kt`, `data/src/main/sqldelight/tachiyomi/data/sources.sq`, `data/src/main/java/tachiyomi/data/source/StubSourceRepositoryImpl.kt`, `domain/.../source/model/StubSource.kt`.
- Source ABI: `source-api/src/commonMain/kotlin/eu/kanade/tachiyomi/source/` (`Source.kt`, `CatalogueSource.kt`, `HttpSource.kt`, `SourceFactory.kt`), `source-api/.../exh/source/SourceIds.kt`.
- UI: `app/.../ui/browse/extension/`, `app/.../presentation/browse/`, `app/.../presentation/more/settings/screen/browse/`.

## Checklist when changing extension behavior

1. Does the change keep `pkgName + signatureHash` as the identity? Never match by package alone.
2. Does it preserve trust, signature, downgrade, and store-key-change checks?
3. Does loading still reject unsupported lib versions and unsigned/untrusted APKs?
4. Does private installation stay inside `filesDir/exts` and read-only?
5. Does source registration still publish stubs for missing extensions, and keep `mangas.source` stable?
6. Does the installer flow emit `Installing`/`Installed`/`Error` and clean cache files?
7. Does the change respect NSFW settings and blacklists?
8. If store parsing changes, test JSON, protobuf, legacy `repo.json`/`index.min.json`, gzip, and `index_v2`.
9. Check the incognito package lookup (`getExtensionPackage`) and backup of extension stores.
10. For `source-api` changes, consider extension ABI compatibility and bump the lib version only with the extension ecosystem.
