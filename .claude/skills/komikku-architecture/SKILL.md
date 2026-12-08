---
name: komikku-architecture
description: Komikku project knowledge for AI agents: toolchain, build commands, Gradle modules and package layout, runtime architecture, and the exact storage and flow models for the library, read history, incognito mode, the private vault, and extensions/sources. Use when onboarding to this repository, answering how Komikku is structured or built, how library entries or reading history are stored, what incognito mode does, how the private vault locks and closes, or when changing extension loading, installation, trust, stores, and source registration.
---

# Komikku architecture and data model

Use this skill when a task needs more than one file of context: understanding the build, finding where a feature lives, changing the database or repositories, touching the reader's history writes, adjusting incognito behavior, changing vault isolation or lock/close behavior, or working on extensions and sources.

`AGENTS.md` stays authoritative for day-to-day rules (feature branch, `// KMK` markers, `KMR` strings, Spotless). This skill is the map of how the app actually works. **When code and this skill disagree, the code wins**; update the skill after verifying the behavior.

## Open the matching reference

| Question | Reference |
| --- | --- |
| How is the build configured? Where does a file belong? What is the full module/package layout? | [references/build-and-structure.md](references/build-and-structure.md) |
| How are library entries, categories, covers, downloads, and library updates stored? | [references/library.md](references/library.md) |
| How are reading history and chapter progress stored? What exactly does incognito mode block? | [references/history-and-incognito.md](references/history-and-incognito.md) |
| How does the private vault isolate its library, and when does it lock instead of close? | [references/vault.md](references/vault.md) |
| How do extensions, extension stores, signing/trust, installers, and source registration work? | [references/extensions.md](references/extensions.md) |

## At a glance

- **App**: `app.gery.komikku`; debug suffix `.dev`, release test `.rt`, FOSS `.foss`, preview `.beta`, benchmark `.benchmark`.
- **Platform**: min SDK 26, target/compile SDK 36, JVM bytecode 17. Build with **JDK 21** and the Gradle wrapper (**9.3.1**).
- **Stack**: Kotlin, Jetpack Compose + Material 3, Voyager navigation, Injekt DI, SQLDelight over bundled SQLite or SQLCipher, OkHttp 5, Coil 3, Kotlinx Serialization, WorkManager.
- **Fork layers**: Mihon base (no marker), TachiyomiSY (`// SY -->` … `// SY <--`), Komikku (`// KMK -->` … `// KMK <--`). Never add new `// SY`/`// EXH` blocks.
- **Main tabs**: Library, Updates, History, Browse, More (`app/src/main/java/eu/kanade/tachiyomi/ui/home/HomeScreen.kt`).
- **Private vault**: a separate library/profile with its own database, covers, downloads, notification tag and per-profile preferences. It locks on background/screen-off and closes (restarts into the standard library) per its close settings; see [references/vault.md](references/vault.md).
- **Application entry**: `App.onCreate` installs Injekt modules, logging, notifications, migrations and Coil; `MainActivity` hosts the Voyager tree; `ReaderActivity` owns the reader window.

## Build in 30 seconds

```bash
./gradlew spotlessApply                    # format (Kotlin/KTS/XML)
./gradlew spotlessCheck                    # CI gate, must pass
./gradlew :app:compileDebugKotlin          # fast compile check
./gradlew assembleDebug                    # debug APK
./gradlew testReleaseUnitTest              # CI unit tests
./gradlew verifySqlDelightMigration        # CI check after schema changes
```

CI (`.github/workflows/build_pull_request.yml`) runs `spotlessCheck`, `assemblePreview`, `testReleaseUnitTest`, then `verifySqlDelightMigration`. Upstream PRs build with `-Pinclude-telemetry -Penable-updater`; forks without the secrets build plain `assemblePreview`.

Common `-P` flags (from `gradle/build-logic/src/main/kotlin/mihon/gradle/BuildConfig.kt`):

| Flag | Effect |
| --- | --- |
| `-Pinclude-telemetry` | Firebase Analytics + Crashlytics; needs `google-services.json` |
| `-Penable-updater` | In-app update checker |
| `-Pdisable-code-shrink` | Skip R8 minification |
| `-Pinclude-dependency-info` | Dependency metadata in the APK |

Useful variants: `assembleDebug`, `assemblePreview` (CI default), `assembleRelease`, `assembleReleaseTest`, `assembleFoss`, `assembleBenchmark`.

## Module map

| Module | Responsibility |
| --- | --- |
| `app` | Android app: UI, ScreenModels, navigation, readers, workers, extensions, DI, Android data services |
| `domain` | Domain models, interactors, repository interfaces, preferences for library/history/etc.; no UI |
| `data` | SQLDelight schema/queries/migrations and `*RepositoryImpl` |
| `core:common` | Network, security, preferences, storage helpers shared by app/domain/data |
| `core:archive` | CBZ/ZIP/EPUB archive readers |
| `core-metadata` | Comic metadata parsing (ComicInfo, EPUB, etc.) |
| `source-api` | KMP extension ABI (`Source`, `CatalogueSource`, `HttpSource`, filters, enhanced/delegated source types) |
| `source-local` | Built-in local source (CBZ/EPUB/folders) |
| `presentation-core` | Shared Compose components, theme, icons, paging utilities |
| `presentation-widget` | Glance home-screen widget |
| `i18n`, `i18n-sy`, `i18n-kmk` | Moko resource strings: `MR`, `SYMR`, `KMR` |
| `flagkit` | Country flag drawables used by source/language UI |
| `telemetry` | Firebase/Crashlytics no-op unless telemetry is enabled |
| `macrobenchmark` | CI-only macrobenchmarks |
| `gradle/build-logic` | Included build with convention plugins (`mihon.plugins.*`), SDK/JVM config, Spotless rules and build tasks |

Dependency direction:

```text
app ──► domain ──► source-api
 │         ▲
 ├──► data ┘
 ├──► presentation-core ──► source-api
 ├──► source-api / source-local
 └──► core:common / core:archive / core-metadata / i18n*
```

`data` implements the repository interfaces declared in `domain`; the app wires everything through Injekt. Never make `domain` depend on `data` or on Android UI.

## Project structure: where things live

Most features follow the same slice across modules. Using **History** as the example:

| Layer | Path |
| --- | --- |
| Voyager screen/tab + ScreenModel | `app/src/main/java/eu/kanade/tachiyomi/ui/history/` |
| Stateless Compose UI | `app/src/main/java/eu/kanade/presentation/history/` |
| Domain model/interactor/repository interface | `domain/src/main/java/tachiyomi/domain/history/` |
| Repository implementation | `data/src/main/java/tachiyomi/data/history/` |
| SQL schema/queries | `data/src/main/sqldelight/tachiyomi/data/history.sq`, `.../view/historyView.sq` |

The same pattern applies to Library (`ui/library`, `presentation/library`, `domain/library`, `data/manga` + `data/category`, `libraryView.sq`), Incognito (`ui/reader` + `app/domain/source`, `SourcePreferences`, `SourceExtensions`) and Extensions (`ui/browse/extension`, `presentation/browse`, `app/extension`, `domain/.../extension`, `data/.../extension`, `extension_store.sq` + `sources.sq`).

Package roots in `app`:

- `eu.kanade.tachiyomi.ui` – feature screens, ScreenModels, tabs, activities, reader.
- `eu.kanade.presentation` – composables grouped by feature.
- `eu.kanade.domain` – app-specific interactors/preferences (registered in `DomainModule`, `KMKDomainModule`, `SYDomainModule`).
- `eu.kanade.tachiyomi.data` – Android-side services (backup, downloads, library job, tracking, notifications, sync, cache).
- `eu.kanade.tachiyomi.extension` – `ExtensionManager`, loader, installer, store API.
- `eu.kanade.tachiyomi.source` – `AndroidSourceManager`, source helper extensions.
- `exh` – TachiyomiSY enhanced sources (E-Hentai, MangaDex, NHentai, recommendations), metadata, logs.
- `mihon` – upstream Mihon features (migration, upcoming) and design-system additions.

For the full tree (including `exh`, `mihon`, `presentation`, `data`, `domain` and the SQLDelight layout), build logic, startup order and add-a-feature recipes, read [references/build-and-structure.md](references/build-and-structure.md).

## Core mental models

### 1. Library storage = `mangas.favorite`

There is **no separate library table**. A manga is in the library when its row in `mangas` has `favorite = 1`; `date_added` is set when it is favorited. Categories are many-to-many via `mangas_categories`; category `0` is the system/default category. `libraryView.sq` joins chapters, history, excluded scanlators and categories to produce the counts (`totalCount`, `readCount`, `bookmarkCount`, `lastRead`, `categories`) that the Library tab consumes as `LibraryManga`. The view has a second branch for merged manga (`MERGED_SOURCE_ID = 6969`).

Covers live in `<external files dir>/covers` (hashed thumbnail URL) and `<external files dir>/covers/custom` (hashed manga id); `coverLastModified` invalidates them. Downloads live under `<base storage>/downloads/<source>/<manga>/<chapter>`.

Details and the add/remove/update/backup flows: [references/library.md](references/library.md).

### 2. Read history is two separate stores

- **`history` table** – one row per `chapter_id` (`UNIQUE`), with `last_read` (the moment it was last read) and additive `time_read` (session duration). This is what the History tab and "resume" use.
- **`chapters.read` + `chapters.last_page_read`** – per-chapter read flag and page progress, shown in manga chapter lists and used for unread counts.

The reader writes chapter progress on every page (`ReaderViewModel.updateChapterProgress`) and writes the history row on pause and when switching chapters (`ReaderActivity.onPause` → `updateHistory`). Marking chapters read/unread from menus only touches `chapters`, not `history`. Deleting a chapter or manga cascades to `history` rows.

**Removal semantics matter:** `RemoveHistory.await`/`awaitManga` do **not** delete rows; they set `last_read = 0`, which hides the entry from `historyView` but keeps `time_read` for total reading statistics. Only `awaitAll` deletes every row, and `removeResettedHistory` purges reset rows (used by database cleanup). Do not "simplify" this into a DELETE.

Details: [references/history-and-incognito.md](references/history-and-incognito.md).

### 3. Incognito gates reader writes, it does not erase history

Incognito is enabled either globally (`BasePreferences.incognitoMode`, key `incognito_mode`) or per extension (`SourcePreferences.incognitoExtensions`, set of APK package names; E-Hentai/local have special package names). `GetIncognitoState` resolves it for a source; `ReaderViewModel.incognitoMode` is a lazy snapshot used to skip:

- `history` upserts (`updateHistory` returns early),
- tracker chapter updates (`updateTrackChapterRead`),
- sync triggers from chapter open/read and completion side effects (duplicate handling, delete-after-read, EH auto-mark).

It does **not** skip chapter progress: `chapters.last_page_read` and `chapters.read` are still updated, so unread counts and resume position track incognito reads. Secondary effects: Discord RPC hides title/chapter/thumbnail, browse/feed do not persist `lastUsedSource`, secure-screen mode `INCOGNITO` enables `FLAG_SECURE` (the private vault forces it independently), an ongoing notification can disable it, and the reader closes when the global switch is turned off. It does **not** block browsing, downloading, library adds, or library updates, and it does **not** delete or rewrite existing history.

Details, including lifecycle and caveats: [references/history-and-incognito.md](references/history-and-incognito.md).

### 4. Extensions are signed APKs plus a store index

Extensions are separate APKs with the `tachiyomi.extension` feature and metadata pointing at `Source`/`SourceFactory` classes. They are either **shared** (system-installed via package installer, session installer or Shizuku) or **private** (`<filesDir>/exts/<package>.ext`, read-only; the app copies them itself). `ExtensionLoader` verifies the lib version (1.4/1.6), signature, trust and NSFW setting, builds a `ChildFirstPathClassLoader`, and returns `Extension.Installed` with its sources. `ExtensionManager` holds the installed/available/untrusted flows and reacts to package broadcasts.

Available extensions come from user-added **extension stores** (`extension_store` table). A store is identified by its signing key; a URL that starts serving another key is rejected. Matching for updates uses package name **and** signing key. Installation rejects downgrades and signature mismatches.

`AndroidSourceManager` merges installed extension sources with built-ins (`LocalSource`, E-Hentai/ExHentai, `MergedSource`), removes blacklisted entries, and registers stub sources in the `sources` table so library entries from uninstalled extensions still resolve by source id. Source ids are stored in `mangas.source`; incognito resolves an extension package from a source id.

Details: [references/extensions.md](references/extensions.md).

### 5. The private vault is a separate process profile

The vault is not a filter over the standard library: it has its own SQLite database (`tachiyomiVault.db`, or `tachiyomiEncryptedVault.db` with encryption), cover cache (`private_vault/covers`), downloads (`private_vault/downloads`), notification tag and per-profile preferences. Switching profiles always restarts the process, so the database driver, caches and directories are chosen once at startup and never mixed.

`VaultSession` is process-scoped and defines the two distinct actions:

- **Lock** asks for the device credential and keeps the vault active. The vault locks on process start, whenever the app leaves the foreground, and when the screen turns off.
- **Close** ends the session and restarts into the standard library. It happens after the configured background close timeout, when the screen turns off if that setting is enabled, from the manual "Close private vault" action, or on the next launch after process death.

The reader's timer button only pauses the close timeout; it does not bypass the lock, screen-off closing, manual closing or process death. The vault settings section, backup/restore and exclusive extensions are described in [references/vault.md](references/vault.md).

## Invariants: do not break these

1. **Library membership** is `mangas.favorite`; never add a second library table or a parallel membership flag.
2. **History and chapter progress are different concepts.** Keep `history` (last read + duration) and `chapters.read`/`last_page_read` separate.
3. **History removal = `last_read = 0`**, not row deletion. Keep `time_read` unless the user explicitly clears all history or the database is cleaned.
4. **Incognito gate applies to reading history, not chapter progress.** Every new reading-history write must check incognito; progress writes intentionally continue so read state and resume position stay accurate.
5. **Extension identity is package name + signing key.** Do not relax signature checks, downgrade protection, or store key-change detection.
6. **Source identity is the numeric `Source.id`**, persisted in `mangas.source`. Multiple sources can share one extension package, so never equate a source with its APK.
7. **Schema changes need a new `.sqm` migration**, updated `.sq`, and `verifySqlDelightMigration`; never edit old migrations.
8. **Komikku strings go to `i18n-kmk` (`KMR`)**; upstream `MR`/`SYMR` entries stay upstream-owned.
9. **Wrap app changes in `// KMK -->` / `// KMK <--`** and run Spotless before finishing (see `AGENTS.md`).
10. **The vault is a separate profile, not a filtered library.** Any code reading or writing the database, cover cache, downloads, notifications or id-based preferences must use the active profile selected by `VaultSession`; id keys use `VaultSession.profileKey` and end in `__vault` inside the vault.
11. **Lock and close are different.** Backgrounding or turning the screen off locks the vault and asks for the device credential; only the configured close timeout, screen-off close setting, manual close or process death ends the session and returns to the standard library. Do not make lock actions restart the app or close actions leave vault content reachable.

## Where to change what

| Task | Start here |
| --- | --- |
| Add a library-related field | `mangas.sq` + `MangaMapper` + `domain/manga/model/Manga` + `libraryView.sq` if the UI needs it |
| Change how history is written | `ReaderViewModel.updateChapterProgress` / `updateHistory`, `HistoryRepositoryImpl`, `history.sq` |
| Change history tab/filter behavior | `HistoryScreenModel`, `HistoryPreferences`, `historyView.sq` |
| Change incognito scope or UI | `BasePreferences`, `SourcePreferences`, `GetIncognitoState`, `ToggleIncognito`, `ReaderViewModel`, `ReaderRecordingPolicy`, settings/browse/extension screens |
| Change vault lock or close behavior | `VaultSession`, `VaultCloseSettings`, `VaultManager`, `SecureActivityDelegate`, `SettingsVaultScreen`, `ReaderActivity` (close-timeout button) |
| Make a feature vault-aware | `VaultSession.profileKey` / `isActive`, `VaultPreferences`, the relevant preferences/store, storage, backup or worker guard |
| Change vault settings, backup or import UI | `SettingsVaultScreen`, `VaultPreferences`, backup/restore options and jobs |
| Load/trust/install extensions | `ExtensionLoader`, `ExtensionManager`, `ExtensionInstaller`, `app/extension/installer/` |
| Extension store format/refresh | `data/.../extension/service/ExtensionStoreService`, `ExtensionStoreRepositoryImpl`, `extension_store.sq` |
| Register sources or handle uninstalled ones | `AndroidSourceManager`, `StubSourceRepository`, `sources.sq` |
| Add a new screen | `ui/<feature>/` (Screen + ScreenModel) and `presentation/<feature>/`; wire DI only if needed |
| Add a domain operation | `domain/.../interactor/` + register in `DomainModule`/`KMKDomainModule`/`SYDomainModule` |
| Add a preference | the matching `*Preferences` class; use plain SharedPreferences keys, `profileKey(...)` for id-based values and `appStateKey(...)` for internal state |
| Add a string | `i18n-kmk/src/commonMain/moko-resources/base/strings.xml`, use `KMR` |

## Suggested reading order for a new contributor

1. `AGENTS.md` – rules and conventions.
2. This file – mental models.
3. [references/build-and-structure.md](references/build-and-structure.md) – modules, startup, layers, recipes.
4. [references/library.md](references/library.md) – library data and flows.
5. [references/history-and-incognito.md](references/history-and-incognito.md) – history/progress and incognito.
6. [references/vault.md](references/vault.md) – private vault isolation, lock/close lifecycle, backups and extensions.
7. [references/extensions.md](references/extensions.md) – extension/source pipeline.
8. The feature's `ui/` + `presentation/` files while following the reference.

## Keeping this skill accurate

These files are the source of truth when something looks stale:

- Build: `settings.gradle.kts`, `app/build.gradle.kts`, `gradle/build-logic/src/main/kotlin/`, `gradle/*.versions.toml`, `.github/workflows/`.
- Library: `data/src/main/sqldelight/tachiyomi/data/mangas.sq`, `categories.sq`, `mangas_categories.sq`, `merged.sq`, `view/libraryView.sq`, `domain/.../library/`, `ui/library/`.
- History/incognito: `data/src/main/sqldelight/tachiyomi/data/history.sq`, `view/historyView.sq`, `ReaderViewModel.kt`, `ReaderActivity.kt`, `GetIncognitoState.kt`, `ToggleIncognito.kt`, `SourceExtensions.kt`.
- Vault: `domain/.../vault/`, `VaultManager.kt`, `App.kt`, `SecureActivityDelegate.kt`, `SettingsVaultScreen.kt`, storage/cache/download/backup/sync guards.
- Extensions: `app/.../extension/`, `domain/.../extension/`, `data/.../extension/`, `data/src/main/sqldelight/tachiyomi/data/extension_store.sq`, `sources.sq`, `AndroidSourceManager.kt`.

If you change a behavior described here, update the corresponding reference in the same change.
