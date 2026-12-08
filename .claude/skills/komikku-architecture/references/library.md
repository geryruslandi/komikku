# Library storage and flows

## The model in one sentence

A manga is in the library when its row in the `mangas` table has `favorite = 1`; nothing else stores membership. Categories are a many-to-many overlay, and `libraryView` derives the per-manga counters the Library tab displays.

## Database

### `mangas` (`data/src/main/sqldelight/tachiyomi/data/mangas.sq`)

Library-relevant columns:

| Column | Meaning |
| --- | --- |
| `_id` | Manga id referenced by `chapters.manga_id` and `mangas_categories.manga_id` |
| `source` | Numeric `Source.id` (extension-defined; `6969` = merged source) |
| `url` | Manga URL inside the source |
| `favorite` | **Library membership flag** (`INTEGER AS Boolean`) |
| `date_added` | Set to `now` when favorited, `0` when removed |
| `favorite_modified_at` | Set by the `update_last_favorited_at_mangas` trigger on `favorite` updates; used by sync |
| `last_update` / `next_update` | Library update scheduling |
| `update_strategy` | `ALWAYS_UPDATE` / `ONLY_FETCH_ONCE` |
| `calculate_interval` | Custom fetch interval |
| `initialized` | Details/chapters have been fetched at least once |
| `viewer` | Reader mode override |
| `chapter_flags` | Per-manga chapter sort/filter/display flags |
| `cover_last_modified` | Cover cache invalidation key |
| `last_modified_at`, `version` | Sync/backup change tracking; triggers bump `version` on URL/description/favorite changes and when `is_syncing = 0` |
| `notes`, `memo` | User notes and extension metadata |

The `mangas` table has no `category_id`; categories live in the join table.

### `categories` and `mangas_categories`

```sql
categories(_id, name, sort, flags, manga_order, hidden)
mangas_categories(_id, manga_id, category_id)
```

- `_id = 0` is the system/default category, inserted at schema creation; a trigger prevents deleting it.
- `sort` orders category tabs; `flags` stores per-category sort/display settings; `hidden` is a Komikku addition (`categories.sq`).
- `manga_order` is a legacy text column (a `List<Long>` adapter); do not build new behavior on it.
- `mangas_categories` cascades on manga/category deletion and bumps the manga version on insert.
- "No category" means no row in `mangas_categories` for that manga.

### `merged` (TachiyomiSY/Komikku)

`merged` maps a real manga (`manga_id`) to a synthetic merged entry (`merge_id`), with flags for info/chapters/downloads and chapter sort/priority. The merged entry is a `mangas` row whose `source = MERGED_SOURCE_ID` (`6969`). Children remain normal library entries.

## `libraryView` (`data/src/main/sqldelight/tachiyomi/view/libraryView.sq`)

This view is the Library tab's read model. It has two branches:

1. **Normal sources** (`M.source <> 6969`): left-join a per-manga aggregate of `chapters` (excluding `excluded_scanlators`), `history` (`max(last_read)` as `lastRead`), and `mangas_categories` (`group_concat(category_id)` as `categories`, default `'0'`).
2. **Merged sources** (`M.source = 6969`): the same aggregates computed across `merged.manga_id` children, grouped by `merge_id`.

Aggregate fields:

| Field | Meaning |
| --- | --- |
| `totalCount` | Chapters after excluded scanlators |
| `readCount` | `sum(chapters.read)` |
| `bookmarkCount` | `sum(chapters.bookmark)` |
| `bookmarkReadCount` | KMK: bookmarked chapters that are also read |
| `latestUpload` | Newest `chapters.date_upload` |
| `chapterFetchedAt` | Newest `chapters.date_fetch` |
| `lastRead` | Newest `history.last_read` for the manga |
| `categories` | Comma-separated category ids; `'0'` when uncategorized |

Queries:

- `library`: `SELECT * FROM libraryView WHERE favorite = 1` → `MangaRepository.getLibraryManga()` / `getLibraryMangaAsFlow()`, exposed through `GetLibraryManga`.
- `readMangaNonLibrary`: `favorite = 0 AND readCount != 0` → used for backup "read entries".
- `MangaRepositoryImpl` maps view rows to `LibraryManga` (`data/src/main/java/tachiyomi/data/manga/MangaMapper.kt`).

`LibraryManga` (`domain/src/main/java/tachiyomi/domain/library/model/LibraryManga.kt`) carries `manga`, `categories`, `totalChapters`, `readCount`, `bookmarkCount`, `bookmarkReadCount`, `chapterFlags`, `latestUpload`, `chapterFetchedAt`, `lastRead`; `unreadCount` applies the manga's bookmark chapter filter.

## Display and preferences

`LibraryPreferences` (`domain/src/main/java/tachiyomi/domain/library/service/LibraryPreferences.kt`) stores:

- Display: `displayMode`, `sortingMode`, column counts, cover ratios/colors, category tabs, badges.
- Filters: downloaded/unread/started/bookmarked/completed/custom interval/tracker/categories, each as `TriState`.
- Categories: `defaultCategory` (`-1` = ask, `0` = default/system), `lastUsedCategory`, update include/exclude sets, `showHiddenCategories`.
- Updates: interval, device restrictions, manga restrictions, `groupLibraryUpdateType`, last-updated timestamp.
- Chapter defaults (sort/filter/display) and swipe actions.

`LibrarySort` supports alphabetical, last read, last update, unread count, total chapters, latest chapter, fetch date, date added, tracker mean, tag list (SY), random. The UI/grouping logic is in `LibraryScreenModel`.

## Adding a manga to the library

Main entry: `MangaScreenModel.toggleFavorite()` (`app/src/main/java/eu/kanade/tachiyomi/ui/manga/MangaScreenModel.kt`), also used from History/Browse/Bulk actions.

1. If already favorite → remove (below).
2. If not favorite and `checkDuplicate` is on, `GetDuplicateLibraryManga` runs the `getDuplicateLibraryManga` query (title `LIKE` match or shared tracker remote id) and shows a duplicate dialog instead of adding.
3. `UpdateManga.awaitUpdateFavorite(id, true)` sets `favorite = 1` and `date_added = now`.
4. Category choice:
   - `defaultCategory` resolves to a user category → add to it.
   - `defaultCategory == 0` or no user categories → leave uncategorized.
   - otherwise show the category dialog; `moveMangaToCategoriesAndAddToLibrary` adds and moves.
5. `AddTracks.bindEnhancedTrackers` may bind trackers (MangaDex etc.) to the new library entry.

Other add paths (`HistoryScreenModel.addFavorite`, `BrowseSourceScreenModel`, `BulkFavoriteScreenModel`) follow the same favorite + category + tracker rules.

## Removing from the library

`UpdateManga.awaitUpdateFavorite(id, false)` sets `favorite = 0` and `date_added = 0`.

- The manga, its chapters, and its history rows stay in the database.
- Covers are removed from the cover cache (`Manga.removeCovers()`; local source covers are preserved) and `cover_last_modified` is bumped.
- The UI optionally offers to delete downloads.
- Non-library manga are only physically deleted by database cleanup (below) or `DeleteMangaById`.

## Covers

`CoverCache` (`app/src/main/java/eu/kanade/tachiyomi/data/cache/CoverCache.kt`):

- Normal covers: `<external files dir>/covers/<md5(thumbnailUrl)>`.
- Custom covers: `<external files dir>/covers/custom/<md5(mangaId)>`.
- If external storage is unavailable, it falls back to `<filesDir>/covers/...`.
- Coil uses `MangaCoverFetcher`/`MangaCoverKeyer`; a changed `coverLastModified` invalidates cached images.
- Custom covers only apply to library entries (`favorite = 1`).
- Local-source covers come from the local files, not this cache.

## Downloads

`DownloadProvider`/`DownloadManager` use `<base storage>/downloads/<source name>/<manga title>/<chapter>`. Local-source files live in the local source directory instead (`findSourceDir` returns `StorageManager.getLocalSourceDirectory()` for `LocalSource`). Directory names are sanitized by `DiskUtil.buildValidFilename`; `disallowNonAsciiFilenames` is a library preference. Downloads are keyed by source/manga/chapter names and URLs, not by the `history` table.

## Library updates

`LibraryUpdateJob` (`app/src/main/java/eu/kanade/tachiyomi/data/library/LibraryUpdateJob.kt`) is a WorkManager `CoroutineWorker`:

- Work names: automatic periodic (`WORK_NAME_AUTO`) and manual (`WORK_NAME_MANUAL`); an automatic run retries if a manual run is in progress.
- Targets: `CHAPTERS` (default), `SYNC_FOLLOWS`, `PUSH_FAVORITES` (SY).
- Queue: `GetLibraryManga.await()`, optionally restricted to a category, a SY library group (track status/source/status/ungrouped), or explicit manga ids; update include/exclude category sets apply.
- Manga restrictions: unread, non-completed, non-read, outside release period; `ONLY_FETCH_ONCE` mangas with chapters are skipped.
- Device restrictions: Wi-Fi, charging, network-not-metered.
- For each manga: fetch metadata/chapters through `UpdateMangaFromRemote`, merge chapters through `SyncChaptersWithSource`, optionally download new chapters, mark duplicate chapters read, write library update errors.
- Foreground notification + progress (`LibraryUpdateNotifier`), `LibraryUpdateStatus` banner.
- **Incognito does not affect library updates**; it only suppresses the reader-created history row (chapter read state and progress are still saved).

## Cleanup and non-library manga

`ClearDatabaseScreen` (`app/src/main/java/eu/kanade/presentation/more/settings/screen/advanced/ClearDatabaseScreen.kt`) lists sources with non-library manga. Removing them:

- `mangasQueries.deleteNonLibraryManga(sourceIds, keepReadManga)`: deletes `favorite = 0` mangas for the selected sources, optionally keeping mangas that have read chapters or `last_page_read != 0`; never deletes merged children referenced by `merged`.
- `historyQueries.removeResettedHistory()`: deletes history rows whose `last_read = 0` (the rows hidden by "remove from history"). This is when their `time_read` stops counting toward total read duration.

Deleting a manga (`DeleteMangaById`) cascades chapters → history via foreign keys.

## Backup and sync

`BackupOptions` (`app/src/main/java/eu/kanade/tachiyomi/data/backup/create/BackupOptions.kt`) controls:

- `libraryEntries` – favorite mangas.
- `readEntries` – non-library mangas with read chapters (`getReadMangaNotInLibrary()`).
- `categories` – category list (and membership via manga/category restore).
- `history` – per-manga `BackupHistory(url, lastRead, readDuration)`.
- `customInfo`, `tracking`, `appSettings`, `extensionStores`, `sourceSettings`, saved searches/feeds.

`BackupCreator` includes favorites + read non-library entries + all merged mangas. `MangaBackupCreator` writes history only when `options.history`; `MangaRestorer.restoreHistory` matches chapters by URL, upserts history, takes the max `readAt`, and adds only the duration delta. WebDAV/Google Drive sync reuses the same backup payload.

## Interplay with other features

- **History**: `historyView` and `libraryView` both use `history.last_read`; library counters do not include history rows. Removing a manga from the library does not delete history.
- **Incognito**: reading in incognito still updates `chapters.read`/`last_page_read`, so library unread badges and resume position move, while the History tab gets no new entry. Existing library state is otherwise untouched.
- **Extensions**: `mangas.source` is a source id; removing/uninstalling an extension does not remove library rows. Stub sources keep the manga identifiable and listed (see [extensions.md](extensions.md)).
- **Private vault**: each profile has its own `mangas`, `categories`, `history` and downloads; nothing crosses databases. Vault-exclusive extensions are hidden from the standard profile at the extension layer (see [vault.md](vault.md)).
- **Merged manga**: the synthetic library entry has `source = 6969`; its counts come from children. Deleting children is guarded in cleanup.

## Key files

- Schema/views: `data/src/main/sqldelight/tachiyomi/data/mangas.sq`, `categories.sq`, `mangas_categories.sq`, `merged.sq`, `data/src/main/sqldelight/tachiyomi/view/libraryView.sq`.
- Repository: `data/src/main/java/tachiyomi/data/manga/MangaRepositoryImpl.kt`, `data/src/main/java/tachiyomi/data/manga/MangaMapper.kt`.
- Domain: `domain/src/main/java/tachiyomi/domain/manga/model/Manga.kt`, `domain/library/model/LibraryManga.kt`, `domain/library/service/LibraryPreferences.kt`.
- Interactors: `domain/src/main/java/tachiyomi/domain/manga/interactor/GetLibraryManga.kt`, `GetFavorites.kt`, `GetDuplicateLibraryManga.kt`; `app/.../domain/manga/interactor/UpdateManga.kt`.
- UI: `app/src/main/java/eu/kanade/tachiyomi/ui/library/LibraryScreenModel.kt`, `ui/manga/MangaScreenModel.kt`, `presentation/library/`.
- Covers/downloads: `app/.../data/cache/CoverCache.kt`, `app/.../data/download/DownloadProvider.kt`, `DownloadManager.kt`.
- Update job: `app/.../data/library/LibraryUpdateJob.kt`, `LibraryUpdateNotifier.kt`, `app/.../presentation/settings/.../LibraryUpdate*`.
- Backup: `app/.../data/backup/create/`, `restore/`, `models/BackupManga.kt`, `models/BackupHistory.kt`.

## Checklist when changing library behavior

1. Is membership still only `mangas.favorite`? Do not introduce a second flag/table.
2. If a counter changes, update `libraryView.sq`, the mapper, `LibraryManga`, and both normal/merged branches.
3. If a new column is added, add an `.sqm`, update `.sq`, mapper, backup model, and run `verifySqlDelightMigration`.
4. Check category 0 behavior and hidden categories.
5. Check non-library cleanup (`keepReadManga`) and merged guards.
6. Check backup/restore and sync round-trips.
7. Check incognito: library state should not depend on reader history writes.
