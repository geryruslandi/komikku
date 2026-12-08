# Build and project structure

## Toolchain

| Item | Value | Source |
| --- | --- | --- |
| Gradle | 9.3.1 (wrapper) | `gradle/wrapper/gradle-wrapper.properties` |
| JDK for builds | 21 | `.github/.java-version`, `CONTRIBUTING.md` |
| JVM bytecode target | 17 | `gradle/mihon.versions.toml` (`java`), `gradle/build-logic/.../configurations/Kotlin.kt` |
| Kotlin | 2.4.20 | `gradle/libs.versions.toml` |
| Android Gradle Plugin | 8.13.2 | `gradle/libs.versions.toml` |
| Compile / target SDK | 36 / 36 | `gradle/mihon.versions.toml` |
| Min SDK | 26 | `gradle/mihon.versions.toml` |
| Application ID | `app.gery.komikku` | `app/build.gradle.kts` |
| Version | `versionName` / `versionCode` in `app/build.gradle.kts` (do not copy numbers into code) | `app/build.gradle.kts` |

Build types and application ID suffixes:

| Build type | Suffix | Notes |
| --- | --- | --- |
| `debug` | `.dev` | Pseudo-locales enabled, version suffix with commit count |
| `release` | – | R8 minify unless `-Pdisable-code-shrink` |
| `releaseTest` | `.rt` | Release, no minify |
| `foss` | `.foss` | Release variant for FOSS distribution; updater treats it as FOSS |
| `preview` | `.beta` | CI default, debug signing, commit-count suffix |
| `benchmark` | `.benchmark` | Profileable |

ABI splits are enabled (`armeabi-v7a`, `arm64-v8a`, `x86`, `x86_64`) with a universal APK.

## Modules

```text
app ──► domain ──► source-api
 │         ▲
 ├──► data ┘
 ├──► core:common, core:archive, core-metadata
 ├──► presentation-core ──► source-api
 ├──► source-local ──► source-api
 ├──► presentation-widget
 └──► i18n, i18n-sy, i18n-kmk, flagkit, telemetry
```

| Module | Kind | What lives here |
| --- | --- | --- |
| `app` | Android application | All UI, ScreenModels, Voyager navigation, activities, workers, Android services, extension runtime, DI, app-specific domain code |
| `domain` | Android library | Domain models, repository interfaces, interactors, app-wide preference classes; no UI, no SQLDelight implementation |
| `data` | Android library | SQLDelight database (`tachiyomi.data`), queries, migrations, mappers, repository implementations, extension-store network models |
| `core:common` | Android library | Network (`NetworkHelper`, OkHttp), security (`SecurityPreferences`, SQLCipher password), preferences (`PreferenceStore`), storage/folder helpers, logging |
| `core:archive` | Android library | Archive readers (CBZ/ZIP/EPUB) |
| `core-metadata` | Android library | Comic metadata parsers |
| `source-api` | KMP library | Extension ABI: `Source`, `CatalogueSource`, `HttpSource`, `SManga`/`SChapter`/`Page`, filters, enhanced/delegated source types, stable source-id constants |
| `source-local` | KMP library | Built-in local source (folders/CBZ/EPUB) |
| `presentation-core` | Android library | Shared Compose components, theme, icons, common paging/screen utilities |
| `presentation-widget` | Android library | Glance widget |
| `i18n` | KMP + Moko | Mihon strings → `tachiyomi.i18n.MR` |
| `i18n-sy` | KMP + Moko | TachiyomiSY strings → `tachiyomi.i18n.sy.SYMR` |
| `i18n-kmk` | KMP + Moko | Komikku strings → `tachiyomi.i18n.kmk.KMR` |
| `flagkit` | Android library | Country flag drawables |
| `telemetry` | Android library | Firebase/Crashlytics wrapper, no-op unless enabled |
| `macrobenchmark` | Android test | Startup/performance benchmarks |
| `gradle/build-logic` | Included build | Convention plugins, SDK/JVM config, Spotless, build tasks |

Module names are available through Gradle typesafe project accessors: `projects.core.common`, `projects.i18nKmk`, `projects.sourceApi`, etc.

## Build logic (`gradle/build-logic`)

`gradle/build-logic` is an included build, wired from `settings.gradle.kts` with `pluginManagement { includeBuild("gradle/build-logic") }`. It has its own `libs` and `mihonx` catalogs (`gradle/build-logic/settings.gradle.kts`).

Main files under `gradle/build-logic/src/main/kotlin/`:

| File | Purpose |
| --- | --- |
| `PluginAndroidApplication.kt` | App plugin: Android application + Kotlin Android + lint; shared Android config and JUnit Platform tests |
| `PluginAndroidBase.kt` | Shared Android/Kotlin setup used by the other Android plugins |
| `PluginAndroidLibrary.kt` | Library plugin: Android library + Kotlin Android + lint + tests |
| `PluginAndroidTest.kt` | Android test module plugin |
| `PluginComposeAndroid.kt` | Adds Compose support |
| `PluginKotlinMultiplatform.kt` | KMP plugin used by `source-api` and `source-local` |
| `PluginSpotless.kt` | Spotless (ktlint, trailing whitespace, final newline) |
| `mihon/gradle/BuildConfig.kt` | `-P` flags |
| `mihon/gradle/Commands.kt` | Git-derived build fields |
| `mihon/gradle/configurations/Android.kt` | SDK/NDK levels and Android defaults |
| `mihon/gradle/configurations/Kotlin.kt` | Java/JVM targets and compiler config |
| `mihon/gradle/extensions/` | Catalog, plugin and project helpers |
| `mihon/gradle/tasks/GenerateLocalesConfigTask.kt`, `ReplaceShortcutsPlaceholderTask.kt` | Resource/build tasks |

Version catalogs are declared in `settings.gradle.kts`:

- `gradle/libs.versions.toml` → `libs` (dependencies, Kotlin, AGP and plugin versions)
- `gradle/mihon.versions.toml` → `mihonx` (min/compile/target SDK, NDK, Java, convention plugin IDs)
- `gradle/sy.versions.toml` → `sylibs`

`RepositoriesMode.FAIL_ON_PROJECT_REPOS` is enabled: declare repositories in `settings.gradle.kts`, not in module files.

## Commands and CI

```bash
./gradlew spotlessApply                    # format Kotlin/KTS/XML
./gradlew spotlessCheck                    # mandatory CI gate
./gradlew :app:compileDebugKotlin          # fast source check
./gradlew assembleDebug                    # debug APK
./gradlew assemblePreview                  # CI-equivalent variant
./gradlew assemblePreview -Pinclude-telemetry -Penable-updater  # full upstream CI build
./gradlew testReleaseUnitTest              # CI unit tests
./gradlew test                             # all unit tests
./gradlew :data:generateSqlDelightInterface
./gradlew verifySqlDelightMigration        # CI check after .sq/.sqm changes
./gradlew installDebug
```

CI (`.github/workflows/`):

- `build_pull_request.yml`: dependency review → wrapper validation → JDK 21 → `spotlessCheck` → `assemblePreview` → `testReleaseUnitTest` → `verifySqlDelightMigration` → APK signing on authorized forks.
- `build_push.yml`: full build on `master` with telemetry/updater flags.
- `build_release.yml`: release from `v*` tags.
- `build_preview.yml` / `build_dispatch_preview.yml`: manual preview builds.
- `build_benchmark.yml`: manual benchmarks.

Common issues: Gradle OOM → `./gradlew --stop` and retry (`org.gradle.jvmargs=-Xmx4g`); Spotless failure → `spotlessApply`; SQLDelight error → regenerate; telemetry build without `google-services.json`/`client_secrets.json` → omit telemetry or add CI secrets.

## Full package map (`app`)

```text
app/src/main/java/
├── eu/kanade/
│   ├── core/                     # app-only helpers (preferences, utils)
│   ├── domain/                   # app-specific interactors, extension use cases, sync prefs
│   │   ├── base/                 # BasePreferences (incognito, downloaded-only, installer)
│   │   ├── chapter/              # SetReadStatus, SyncChaptersWithSource
│   │   ├── connections/          # Discord/tracker connection preferences
│   │   ├── download/
│   │   ├── extension/            # TrustExtension, extension filtering/refresh
│   │   ├── manga/                # UpdateManga, SmartSearchMerge, metadata
│   │   ├── source/               # SourcePreferences, GetIncognitoState, ToggleIncognito
│   │   ├── sync/                 # WebDAV/Drive sync preferences
│   │   └── track/
│   ├── presentation/             # stateless Compose per feature
│   │   ├── browse/ library/ manga/ history/ updates/ more/
│   │   ├── reader/ (appbars, components, settings)
│   │   ├── vault/                 # vault locked/unlock gate screens
│   │   ├── theme/ components/ util/ ...
│   └── tachiyomi/
│       ├── App.kt                # Application, DI bootstrap, logging, Coil, WorkManager, migrations
│       ├── crash/                # crash handler/activity
│       ├── data/                 # Android-side services
│       │   ├── backup/           # create/restore models
│       │   ├── cache/            # CoverCache
│       │   ├── coil/             # fetchers/keyers/decoder
│       │   ├── connections/      # Discord RPC
│       │   ├── database/         # DB inspector helpers
│       │   ├── download/         # DownloadManager/Provider/Cache, Downloader
│       │   ├── export/ saver/
│       │   ├── library/          # LibraryUpdateJob, MetadataUpdateJob, notifier
│       │   ├── notification/
│       │   ├── preference/
│       │   ├── sync/             # WebDAV/Drive sync jobs
│       │   ├── track/            # trackers
│       │   ├── updater/
│       │   └── vault/            # profile switching, lifecycle lock, pending handoff
│       ├── di/                   # AppModule, PreferenceModule, SYPreferenceModule
│       ├── extension/            # ExtensionManager, api, installer, model, util
│       ├── source/               # AndroidSourceManager, source extensions
│       ├── ui/                   # Voyager screens and ScreenModels
│       │   ├── base/ main/ home/ # activities, navigation shell, tabs
│       │   ├── library/ history/ updates/ stats/
│       │   ├── browse/           # extension, source browse/feed, migration
│       │   ├── manga/            # details, merged, notes, track
│       │   ├── reader/           # ReaderActivity/ViewModel, loader, viewer, settings
│       │   ├── category/ download/ more/ setting/ webview/ deeplink/ security/
│       │   └── libraryUpdateError/
│       ├── util/                 # chapter, lang, storage, system, view
│       └── widget/               # legacy widget helpers + material dialogs
├── exh/                          # TachiyomiSY enhanced sources and features
│   ├── eh/ md/ recs/ search/ smartsearch/ source/ uconfig/ ui/ log/ util/
│   └── favorites/ pagepreview/ metadata/
└── mihon/
    ├── core/                     # design system, migration framework
    ├── domain/                   # migration/source/upcoming interactors
    ├── feature/                  # migration, upcoming
    └── app/shizuku/
```

Other modules:

```text
domain/src/main/java/
├── eu/kanade/tachiyomi/extension/model/   # Extension data classes (shared with app/data)
├── exh/source/                            # ExhPreferences, source helpers
├── mihon/domain/                          # chapter, extension, manga, upcoming
└── tachiyomi/domain/                      # backup, category, chapter, download, history,
                                           # library, libraryUpdateError, libraryUpdateErrorMessage,
                                           # manga, release, source, storage, track, updates, vault

data/src/main/java/
├── mihon/data/extension/                  # store network models/service/repository
└── tachiyomi/data/                        # category, chapter, history, libraryUpdateError*,
                                           # manga, release, source, track, updates

data/src/main/sqldelight/tachiyomi/
├── data/                                  # *.sq tables and queries
├── view/                                  # libraryView, historyView, updatesView, ...
└── migrations/                            # 1.sqm ... N.sqm (append-only)
```

`app/src/main/java/eu/kanade/tachiyomi` is the Mihon-era package root (namespace `eu.kanade.tachiyomi` even though the application ID is `app.gery.komikku`).

## Where each layer belongs

1. **Compose UI** lives in `app/.../presentation/<feature>/` and takes state + lambdas; it must not resolve interactors.
2. **Screen/StateModel** lives in `app/.../ui/<feature>/` and extends Voyager `ScreenModel` or `StateScreenModel`; it owns `screenModelScope`/`ioCoroutineScope` and calls domain interactors.
3. **Domain logic** lives in `domain/.../interactor/` (one class per operation, verb names such as `GetHistory`, `RemoveHistory`, `UpdateManga`) or `app/.../domain/...` for app-specific cases. Register interactors in `DomainModule`, `KMKDomainModule` or `SYDomainModule`.
4. **Repository interface** lives in `domain/.../repository/`; **implementation** in `data/.../<area>/<Name>RepositoryImpl.kt`, constructed with `DatabaseHandler`.
5. **SQL** lives in `data/src/main/sqldelight/tachiyomi/data/*.sq`; read-only aggregate views in `view/*.sq`. Mappers live next to the implementation.
6. **Android services** (notifications, downloads, workers, extension runtime) live in `app/.../data/` or `app/.../extension/`.
7. **Shared utilities** go to `core:common` if reusable by data/domain; app-only helpers stay in `app/.../util/`.

Rules of thumb:

- `domain` must stay free of Compose/Android UI; it may use Android types where unavoidable (e.g. `UniFile`).
- `data` must not depend on `app`.
- `source-api` changes affect extension ABI: avoid breaking method signatures; add defaults for new members.
- Prefer `StateScreenModel<State>`; use `screenModelScope` for screen-bound work and injected application scopes/services for long-lived work.

## Runtime startup

`App.onCreate` (`app/src/main/java/eu/kanade/tachiyomi/App.kt`) roughly:

1. `patchInjekt()`, telemetry init, crash handler, Conscrypt (API < 29), WebView data-dir suffix.
2. Detect the main process; import `PreferenceModule`; `VaultSession.init` consumes the one-shot vault handoff; clear vault notifications when the active profile is the standard library; apply and observe the vault close settings.
3. Import `AppModule` → `DomainModule` → `KMKDomainModule` → `SYPreferenceModule` → `SYDomainModule`.
4. Logging (XLog/Logcat), notification channels, `ProcessLifecycleOwner` observer.
5. Vault lifecycle in the main process: register `VaultActivityLifecycleCallbacks` and the `ACTION_SCREEN_OFF` receiver so backgrounding/screen-off locks the vault and the close timer/close-on-screen-off behavior runs.
6. Incognito flow: show/hide ongoing "disable incognito" notification and register/unregister its receiver.
7. Initialize widget and WorkManager.
8. `initializeMigrator()` runs app preference/settings migrations (`app/.../mihon/core/migration/`); the vault has its own migration version key seeded from the standard profile.
9. `newImageLoader()` builds Coil with OkHttp, manga-cover fetchers/keyers, archive/page-preview fetchers, disk/memory cache.
10. `onStart` triggers sync-on-resume and starts Discord RPC.

DI notes:

- `AppModule` registers `SqlDriver`, `Database`, `NetworkHelper`, `JavaScriptEngine`, `SourceManager` (`AndroidSourceManager`), `ExtensionManager`, download/cache managers, `StorageManager`, trackers, status holders.
- Some expensive singletons are initialized asynchronously on the main executor (network, source manager, database, download manager, custom-manga manager).
- `SourceManager` is an interface in `domain`; the app implementation is `AndroidSourceManager`.
- `ExtensionManager` and `AndroidSourceManager` are lazy singletons: constructing `AndroidSourceManager` starts collecting `ExtensionManager.installedExtensionsFlow`.

## Navigation and entry points

- `MainActivity` is the single launcher activity and hosts `Navigator(HomeScreen)`.
- `HomeScreen` owns the five tab roots via Voyager `TabNavigator`: Library, Updates, History, Browse, More.
- Most features are Voyager `Screen`s pushed onto the navigator; settings are nested screens.
- Not Voyager: `ReaderActivity` (reader window + `ReaderViewModel`), `WebViewActivity`, `CrashActivity`, `DeepLinkActivity`, `ExtensionInstallActivity`, `TrackLoginActivity`, `GoogleDriveLoginActivity`, EhLoginActivity, `UnlockActivity`, `VaultUnlockActivity`.
- Reader entry: `ReaderActivity.newIntent(context, mangaId, chapterId)`.
- Reader is a separate activity because it has its own lifecycle, orientation, menu, and viewer state; `ReaderViewModel` uses a `viewModelScope`, not a ScreenModel scope.
- Deep links and search intents are handled in `MainActivity` / `DeepLinkActivity`.

## Data layer

- SQLDelight database class `tachiyomi.data.Database`; queries are generated from `.sq` files.
- `DatabaseHandler` wraps driver access: `await`, `awaitList`, `awaitOne`, `awaitOneOrNull`, `subscribeToList`, `subscribeToOne`, paging. Repositories should use it rather than touching the driver directly.
- Foreign keys are enabled. Cascades are relied on (e.g. chapters → history).
- Driver: bundled SQLite by default; SQLCipher when `SecurityPreferences.encryptDatabase` is on. DB name is `tachiyomi.db` (or `CbzCrypto.DATABASE_NAME` when encrypted). The private vault uses `tachiyomiVault.db` / `tachiyomiEncryptedVault.db`. `cacheSize = 0` in debug to keep Database Inspector usable.
- Schema changes: add `migrations/<next>.sqm`, update the `.sq`, update mappers, run `:data:generateSqlDelightInterface`, then `verifySqlDelightMigration`. Never edit an existing migration.
- Preferences use `PreferenceStore` (`AndroidPreferenceStore` over default `SharedPreferences`). App-state secrets use `Preference.appStateKey(...)`/`privateKey(...)` helpers. Add new preferences to the relevant `*Preferences` class rather than reading SharedPreferences directly. Id-based preferences (categories, manga ids, source selection) use `VaultSession.profileKey(...)`.
- Long-lived state that must survive process death goes to the DB or preferences; do not rely on `GlobalScope` singletons.

## Internationalization

- `i18n` (`MR`), `i18n-sy` (`SYMR`), `i18n-kmk` (`KMR`) are Moko Resources KMP modules.
- Only edit `src/commonMain/moko-resources/base/strings.xml` and `plurals.xml`; Weblate owns all other locales.
- New Komikku strings always go to `i18n-kmk` and are referenced through `KMR` (`import tachiyomi.i18n.kmk.KMR`).
- Reuse existing `MR`/`SYMR` entries when they already say the right thing.
- `presentation-core` provides `stringResource`/`pluralStringResource`; `core/common` provides `Context.stringResource`.
- Locale config for Android 13+ is generated by `LocalesConfigTask` into `i18n/build/generated/mihon/android/res`.

## Conventions

- Fork markers: `// KMK -->` / `// KMK <--` for every Komikku addition or edit; keep existing `// SY`/`// EXH` blocks intact and nest `KMK` inside them when editing.
- Logging: Komikku/EXH code uses `xLogD`/`xLogE` from `exh.log`; Mihon code uses `logcat { }` from `tachiyomi.core.common.util.system`. Avoid `android.util.Log`.
- Coroutines: use `withIOContext`, `withUIContext`, `launchIO` on a known scope; avoid top-level `GlobalScope` helpers for lifecycle-bound work.
- Images: Coil 3 only.
- Serialization: Kotlinx Serialization (JSON/protobuf); SQLDelight column adapters for `Date`, `List`, `JsonObject`.
- Tests: JUnit Jupiter + Kotest assertions + MockK; tests live in `domain/src/test` and `app/src/test`. Run a single class with `./gradlew :domain:testReleaseUnitTest --tests "*.ClassName"`.
- Formatting: Spotless/ktlint; trim trailing whitespace, end files with newline.

## Recipes

### Add a domain operation

1. Create `domain/src/main/java/tachiyomi/domain/<area>/interactor/<Verb>.kt`.
2. Depend on repository interfaces in the constructor.
3. Register it with `addFactory { <Verb>(get()) }` in `app/src/main/java/eu/kanade/domain/DomainModule.kt`, `KMKDomainModule.kt` or `SYDomainModule.kt`.
4. Call it from the ScreenModel (keep DB/network work off the main thread).

### Add a screen

1. Create `ui/<feature>/<Name>Screen.kt` (Voyager `Screen`) and `<Name>ScreenModel.kt` (`StateScreenModel` or `ScreenModel`).
2. Put composables in `presentation/<feature>/`.
3. Resolve dependencies in the ScreenModel with `Injekt.get()` / `injectLazy()`.
4. Add strings to `i18n-kmk` base; wrap any edits to existing upstream files in `KMK` markers.
5. Add navigation from the relevant tab/screen.

### Change a database table

1. Append `migrations/<N+1>.sqm` with the ALTER/CREATE statements.
2. Update the `.sq` table and queries.
3. Update the mapper and repository implementation.
4. Run `./gradlew :data:generateSqlDelightInterface` and `./gradlew verifySqlDelightMigration`.
5. Check backup/restore and sync models if the new column must survive a backup.

### Add a preference

1. Add a property to the matching `*Preferences` class (e.g. `LibraryPreferences`, `HistoryPreferences`, `SourcePreferences`, `BasePreferences`).
2. Use a stable string key; use `Preference.appStateKey(...)` for app-state values that should not be backed up as user settings, and `VaultSession.profileKey(...)` for values that hold ids from the active database.
3. Expose it in a settings screen and migrate old keys if renaming.

### Add a string

1. Add to `i18n-kmk/src/commonMain/moko-resources/base/strings.xml` (or `plurals.xml`).
2. Import `tachiyomi.i18n.kmk.KMR` and use `stringResource(KMR.strings.…)`.
3. Never touch non-base locales.

## Key files

- `settings.gradle.kts` – included modules, version catalogs, repositories.
- `app/build.gradle.kts` – application ID, versions, build types, dependencies.
- `gradle/build-logic/src/main/kotlin/` – SDK/JVM/flags/build helpers and convention plugins.
- `App.kt` – startup and DI.
- `app/src/main/java/eu/kanade/tachiyomi/di/AppModule.kt` – singleton graph.
- `app/src/main/java/eu/kanade/domain/{DomainModule,KMKDomainModule,SYDomainModule}.kt` – interactor factories.
- `app/src/main/java/eu/kanade/tachiyomi/ui/home/HomeScreen.kt` – tab roots.
- `data/src/main/sqldelight/tachiyomi/` – schema, views, migrations.
- `domain/src/main/java/tachiyomi/domain/` – domain model and repository contracts.
- `data/src/main/java/tachiyomi/data/` – repository implementations.
- `source-api/src/commonMain/kotlin/eu/kanade/tachiyomi/source/` – extension ABI.
