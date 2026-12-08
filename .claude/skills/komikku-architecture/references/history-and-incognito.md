# Reading history, chapter progress, and incognito mode

This file covers two coupled areas: what the app records when a chapter is read, and what incognito mode suppresses.

## Part 1: reading history and progress

### Two separate stores

| Store | Table/columns | Answers |
| --- | --- | --- |
| Reading history | `history` (`chapter_id UNIQUE`, `last_read`, `time_read`) | When was this chapter last read, and for how long? |
| Chapter progress | `chapters.read`, `chapters.last_page_read` | Has this chapter been read, and which page was reached? |

They are intentionally independent:

- Marking a chapter read/unread from the UI changes only `chapters`, not `history`.
- Outside incognito, reading a chapter creates/updates a `history` row; progress always lives on `chapters`.
- Deleting a chapter or manga cascades to its `history` row through the foreign key.

### `history` schema

`data/src/main/sqldelight/tachiyomi/data/history.sq`:

```sql
CREATE TABLE history(
    _id INTEGER NOT NULL PRIMARY KEY,
    chapter_id INTEGER NOT NULL UNIQUE,
    last_read INTEGER AS Date,
    time_read INTEGER NOT NULL,
    FOREIGN KEY(chapter_id) REFERENCES chapters (_id) ON DELETE CASCADE
);
```

- `last_read` is a `Date` mapped through `DateColumnAdapter`; the value `0` means "removed from history" (epoch 0), not `NULL`.
- `time_read` is accumulated in **milliseconds**.
- The `upsert` query inserts a row or, on the unique `chapter_id`, updates `last_read` and adds the session duration:

```sql
INSERT INTO history(chapter_id, last_read, time_read)
VALUES (:chapterId, :readAt, :time_read)
ON CONFLICT(chapter_id)
DO UPDATE SET
    last_read = :readAt,
    time_read = time_read + :time_read
```

- `getReadDuration()` is `SELECT coalesce(sum(time_read), 0) FROM history` and feeds the Stats screen through `GetTotalReadDuration`.
- Indexes: `history_history_chapter_id_index`, plus `idx_history_last_read` for `last_read > 0`.

### When history is written

`ReaderViewModel` (`app/src/main/java/eu/kanade/tachiyomi/ui/reader/ReaderViewModel.kt`):

1. On reader resume, `ReaderActivity.onResume` calls `restartReadTimer()`, setting `chapterReadStartTime = now`.
2. On reader pause, `ReaderActivity.onPause` calls `updateHistory()`.
3. When switching to another chapter, `loadNewChapter()` calls `updateHistory()` then `restartReadTimer()`.

`updateHistory()`:

```kotlin
getCurrentChapter()?.let { readerChapter ->
    if (incognitoMode) return@let
    val chapterId = readerChapter.chapter.id!!
    val endTime = Date()
    val sessionReadDuration = chapterReadStartTime?.let { endTime.time - it } ?: 0
    upsertHistory.await(HistoryUpdate(chapterId, endTime, sessionReadDuration))
    chapterReadStartTime = null
}
```

So a history row records the **last time the chapter was read** (written on pause or chapter switch), and each session adds its duration. Once a chapter is loaded, opening the reader and immediately closing it still writes a row with a small duration, unless incognito is on.

### When chapter progress is written

`updateChapterProgress(readerChapter, page)` runs as pages change:

- Updates UI state (`currentPage`) and `readerChapter.requestedPage`.
- If the page is not an error:
  - `readerChapter.chapter.last_page_read = pageIndex`.
  - On the last page (or the extra page added by SY), the chapter is marked read: without incognito, `updateChapterProgressOnComplete()` runs (EH auto-mark, tracker, delete-after-read, duplicate handling); with incognito, only `readerChapter.chapter.read = true` is set.
  - Persists through `UpdateChapter.await(ChapterUpdate(id, read, lastPageRead))`, **including in incognito mode**.

Consequences:

- A chapter becomes `read = true` when the final page is reached, when the user marks it read manually, or through duplicate/EH auto-marking rules; otherwise it stays unread even if multiple pages were viewed.
- `last_page_read` is page-index progress and is what the manga screen uses to offer "resume".
- `read`/`last_page_read` changes bump `chapters.version` and the parent `mangas.version` via triggers (unless `is_syncing = 1`).

### Read-side queries and History tab

`data/src/main/sqldelight/tachiyomi/view/historyView.sq` builds one row per history entry joined with its manga/chapter and a per-manga aggregate:

- `max_last_read` finds the chapter with `MAX(history.last_read)` per manga; the outer join keeps only that chapter (`maxReadAtChapterId = historyView.chapterId`), so the tab shows one entry per manga: its most recent chapter.
- Fields: `readAt` (= `history.last_read`), `readDuration` (= `history.time_read`), chapter/manga ids, title/thumbnail/source/favorite/cover timestamp, and KMK fields `read`, `lastPageRead`, `chapterFlags`, `totalCount`, `readCount`, `bookmarkCount`, `bookmarkReadCount`.
- `history` query: `WHERE readAt > 0`, plus KMK filters:
  - `unfinishedManga`: unfinished (`totalCountCalculated > readCountCalculated`) or finished.
  - `unfinishedChapter`: `read != :unfinishedChapter`.
  - `nonLibraryEntries`: `favorite != :nonLibraryEntries`.
  - title search (`LIKE`) and `ORDER BY readAt DESC`.
- `getLatestHistory`: latest `readAt > 0` entry, used by `GetNextChapters.await()` for the global "resume" action.
- The `historyView` count expressions respect the manga's bookmark chapter filter (`CHAPTER_SHOW_BOOKMARKED`/`CHAPTER_SHOW_NOT_BOOKMARKED`).

UI and domain:

- `HistoryScreenModel` combines search + `HistoryPreferences` filters into `GetHistory.subscribe(...)`.
- `HistoryPreferences` keys: `pref_filter_history_unfinished_manga`, `pref_filter_history_unfinished_chapter`, `pref_filter_history_non_library_manga` (all `TriState`), plus panorama-cover preference.
- `HistoryTab` re-selecting the tab resumes the top entry of the currently filtered list; `getNextChapterForManga` opens the next chapter after the selected entry (`GetNextChapters.await(mangaId, chapterId, onlyUnread = false)`).
- `HistoryWithRelations` adds `read`, `lastPageRead`, calculated counts, `unreadCount`, and custom title/cover data (SY).

### Removing history: reset vs delete

`HistoryRepository` (`domain/src/main/java/tachiyomi/domain/history/repository/HistoryRepository.kt`) and `RemoveHistory`:

| Operation | SQL | Effect |
| --- | --- | --- |
| `RemoveHistory.await(historyIds)` | `resetHistoryByIds` → `UPDATE history SET last_read = 0 WHERE _id IN :historyIds` | Hides selected entries; keeps rows and `time_read` |
| `RemoveHistory.awaitManga(mangaIds)` | `resetHistoryByMangaIds` → same update for all history of those mangas | Hides every entry of the manga; keeps durations |
| `RemoveHistory.awaitAll()` | `removeAllHistory` → `DELETE FROM history` | Deletes everything, including read durations |
| database cleanup | `removeResettedHistory` → `DELETE FROM history WHERE last_read = 0` | Permanently drops reset rows |

Why this matters:

- `historyView` filters `readAt > 0`, so reset rows disappear from the History tab but still contribute to `getReadDuration()`.
- "Remove from history" therefore does **not** reduce the total reading time shown in Stats until a reset row is purged by `ClearDatabaseScreen` (or `removeResettedHistory` is called elsewhere).
- `getHistoryByMangaId` (used by backup) returns reset rows too; a backup can include a history entry with `readAt = 0`.
- Restoring history uses `getHistoryByChapterUrl`, keeps the max `readAt`, and applies `max(backupDuration, dbDuration) - dbDuration` to avoid double-counting durations.

Other history interactions:

- `EHentaiUpdateHelper` uses `removeHistory.await(deleteHistory)` when merging/discarding duplicate chains (rows become reset, not deleted).
- Deleting a manga/chapter removes its history rows by cascade.
- `SetReadStatus` (manual mark read/unread, library bulk actions, updates tab, reader duplicate handling) updates chapters only.

### A practical debug map

| Symptom | Check |
| --- | --- |
| History entry missing | `history.last_read` (0 means reset), `historyView` filters, `readAt > 0`, search/filters |
| History entry shows wrong chapter | `max_last_read` subquery / `maxReadAtChapterId` join |
| Read duration not decreasing after "remove" | Reset semantics; purge via `removeResettedHistory` |
| Unread badge not updating | `chapters.read`, not `history` |
| Progress not saved | `Page.State.Error`, chapter not persisted yet, or a stale chapter row |

## Part 2: incognito mode

### State and resolution

There are two independent switches:

1. **Global**: `BasePreferences.incognitoMode` in `app/src/main/java/eu/kanade/domain/base/BasePreferences.kt`, key `VaultSession.profileKey(Preference.appStateKey("incognito_mode"))` (app-state, not a normal user setting; it gains the `__vault` suffix inside the vault). Shown in More and in the app banner; the app also posts an ongoing notification with a broadcast action to disable it.
2. **Per extension**: `SourcePreferences.incognitoExtensions` in `app/src/main/java/eu/kanade/domain/source/service/SourcePreferences.kt`, key `VaultSession.profileKey("incognito_extensions")`, a `Set<String>` of **APK package names** (profile-scoped).

The per-extension switch is really per extension package, not per source: all sources shipped in one extension share it.

`GetIncognitoState` (`app/src/main/java/eu/kanade/domain/source/interactor/GetIncognitoState.kt`):

```kotlin
fun await(sourceId: Long?): Boolean {
    if (basePreferences.incognitoMode.get()) return true
    if (sourceId == null) return false
    return sourceManager.get(sourceId)?.isIncognitoModeEnabled() == true
}

fun subscribe(sourceId: Long?): Flow<Boolean> =
    if (sourceId == null) {
        basePreferences.incognitoMode.changes()
    } else {
        combine(
            basePreferences.incognitoMode.changes(),
            sourcePreferences.incognitoExtensions.changes(),
        ) { incognito, incognitoExtensions ->
            incognito || sourceManager.get(sourceId)?.isIncognitoModeEnabled(incognitoExtensions) == true
        }.distinctUntilChanged()
    }
```

`await` uses `sourceManager.get` (installed sources only); a removed/stub source resolves to global-only.

`Source.isIncognitoModeEnabled(incognitoExtensions)` (`app/src/main/java/eu/kanade/tachiyomi/source/SourceExtensions.kt`):

```kotlin
val extensionPackage = when {
    isLocal() -> LOCAL_SOURCE_PACKAGE          // "tachiyomi.source.local"
    isEhBasedSource() -> EH_PACKAGE            // "eu.kanade.tachiyomi.extension.all.ehentai"
    else -> Injekt.get<ExtensionManager>().getExtensionPackage(id)
}
return extensionPackage in (incognitoExtensions ?: Injekt.get<SourcePreferences>().incognitoExtensions.get())
```

So built-in LocalSource and EH/EXH have synthetic package names; extension sources resolve through the installed extension map. A source that cannot be resolved returns false.

`ToggleIncognito` (`app/src/main/java/eu/kanade/domain/source/interactor/ToggleIncognito.kt`) adds/removes the package name from the set with `getAndSet`.

### UI entry points

| Location | What it toggles |
| --- | --- |
| More screen switch (`presentation/more/MoreScreen.kt`) | Global `incognitoMode` |
| App banner (`presentation/components/Banners.kt`) | Status only |
| Browse source toolbar / source feed toolbar | Per-extension toggle for that source's APK |
| Extension details screen (`presentation/browse/ExtensionDetailsScreen.kt`) | Per-extension toggle |
| EH settings (`SettingsEhScreen.kt`) | Per-extension toggle for `EH_PACKAGE` |
| Manga info header (`MangaInfoHeader.kt`) | Status icon when the source is incognito |
| Ongoing notification | Disables global mode |

### What incognito changes

Reader (`ReaderViewModel`, `ReaderActivity`):

- `val incognitoMode: Boolean by lazy { getIncognitoState.await(manga?.source) }` — a **snapshot** taken when first accessed (normally after manga init).
- `updateChapterProgress`: **not gated by incognito**. Its per-page decision comes from `ReaderRecordingPolicy` (`saveProgress`, `markRead`, `runCompletionSideEffects`, `triggerSync`). It still updates `last_page_read`, sets `read = true` on completion, and persists the chapter row. Only the completion side effects (trackers, duplicate handling, delete-after-read, EH auto-mark) and sync triggers are skipped in incognito.
- `updateHistory`: returns before `upsertHistory`; no `history` row and no session duration.
- `updateTrackChapterRead`: returns before calling the tracker.
- The read timer itself still runs (`restartReadTimer`); it is simply not persisted when paused.
- Global incognito turned off while reading: `ReaderActivity` listens to `preferences.incognitoMode.changes().drop(1)` and calls `finish()`. Per-extension changes are **not** observed there, so an open reader keeps its snapshot.
- MainActivity resets global incognito to `false` on a fresh launch (`savedInstanceState == null`) and pops BrowseSourceScreen/source-derived MangaScreen when global incognito turns off.

Browsing:

- `BrowseSourceScreenModel` and `SourceFeedScreenModel` subscribe to `GetIncognitoState.subscribe(source.id)` and only persist `sourcePreferences.lastUsedSource` when not incognito.
- The toolbar shows the incognito state for the current source.

Privacy/UI:

- `SecureActivityDelegate` applies `FLAG_SECURE` while the private vault is active, when `SecurityPreferences.secureScreen` is `ALWAYS`, or when it is `INCOGNITO` **and the global** incognito preference is on. Per-extension incognito does not turn on secure screen.
- `App` shows an ongoing notification while global incognito is enabled; its broadcast receiver sets global incognito to false.
- Discord RPC hides manga title, chapter number/title, and thumbnail when the reader session is incognito; `DiscordRPCService.isIncognito` also honors `discordRPCIncognito()` and category-based `discordRPCIncognitoCategories()`.

### What incognito does **not** do

- It does not hide or delete **existing** history. A chapter read before incognito keeps its `history` row, while its chapter progress can still advance.
- It does not delete history when enabled/disabled.
- It does not block browsing, searching, downloading, adding to library, editing metadata, library updates, or extension installs.
- It does not stop chapter read state or page progress from being saved: `chapters.read`/`last_page_read` still change, so library unread counts and resume position track incognito reading. Only the `history` row (and History tab entry) is skipped.
- It does not affect `LibraryUpdateJob`; background chapter/read updates still run.
- It does not encrypt the database or hide covers outside the secure-screen setting.
- Per-extension incognito does not affect other sources/extensions.

### Caveats and common mistakes

1. **Snapshot semantics**: `ReaderViewModel.incognitoMode` is evaluated once. Toggling a per-extension switch while the reader is open does not retroactively change that session. Turning global incognito **off** closes the reader; turning it **on** while reading does not close it, and because the lazy value was normally read before the switch, that session usually continues as non-incognito.
2. **Progress is saved, completion side effects are not**: incognito updates `last_page_read` and the current chapter's `read` flag, but skips trackers, sync triggers, duplicate-chapter marking, delete-after-read, and EH auto-marking. If a change needs one of those to run in incognito, gate it explicitly rather than moving the whole progress block.
3. **Extension package identity**: if an extension is updated/reinstalled with the same package, the set entry still matches. If the user removes it, `getExtensionPackage` cannot resolve; the source falls back to global-only.
4. **One extension, many sources**: enabling incognito for an extension hides history for every source in that APK.
5. **EH/Local special cases**: they are not extension APKs; their synthetic package names are the only way to toggle them. EH's per-extension switch is in EH settings.
6. **Secure screen only follows the global switch** (and `SecurityPreferences`), not per-extension incognito.
7. **Reset rows count toward read time**: removing history does not lower Stats until the reset row is purged.
8. **Do not add writes elsewhere**: if you add a new reading-history write path (e.g. web reader, sync import), it must decide explicitly whether incognito applies. Chapter progress is intentionally not gated; `SetReadStatus` deliberately bypasses incognito for manual/library actions.

### Key files

- History schema/views: `data/src/main/sqldelight/tachiyomi/data/history.sq`, `view/historyView.sq`.
- History data/domain: `data/src/main/java/tachiyomi/data/history/HistoryRepositoryImpl.kt`, `HistoryMapper.kt`, `domain/src/main/java/tachiyomi/domain/history/`, `GetNextChapters.kt`.
- Reader writes: `app/src/main/java/eu/kanade/tachiyomi/ui/reader/ReaderViewModel.kt` (`updateChapterProgress`, `updateHistory`, `updateTrackChapterRead`), `ReaderRecordingPolicy.kt`, `ReaderActivity.kt` (`onPause`, `onResume`).
- History UI: `app/src/main/java/eu/kanade/tachiyomi/ui/history/HistoryScreenModel.kt`, `HistoryTab.kt`, `presentation/history/`, `domain/history/service/HistoryPreferences.kt`.
- Incognito state: `app/src/main/java/eu/kanade/domain/base/BasePreferences.kt`, `app/.../domain/source/service/SourcePreferences.kt`, `app/.../domain/source/interactor/GetIncognitoState.kt`, `ToggleIncognito.kt`, `app/src/main/java/eu/kanade/tachiyomi/source/SourceExtensions.kt`.
- Incognito UI/effects: `MainActivity.kt`, `App.kt`, `presentation/more/MoreScreen.kt`, `presentation/components/Banners.kt`, `presentation/browse/ExtensionDetailsScreen.kt`, `ui/base/delegate/SecureActivityDelegate.kt`, `data/connections/discord/DiscordRPCService.kt`.
- Constants: `source-api/src/commonMain/kotlin/exh/source/SourceIds.kt` (`EH_PACKAGE`, `LOCAL_SOURCE_PACKAGE`, source ids).

### Checklist when changing history/incognito

1. Decide which store you are changing: `history` (last read + duration) or chapter progress (`read`/`last_page_read`).
2. If adding a reading-history write, gate it on `GetIncognitoState`; progress writes intentionally continue in incognito.
3. Preserve reset-vs-delete semantics and `time_read` accumulation.
4. Update `historyView.sq` if displayed fields/filters change, and keep the latest-chapter-per-manga logic.
5. Check backup/restore and sync merging for history duration/readAt.
6. Check the History tab filters and "remove all for manga" vs "clear all history".
7. Do not let a per-extension toggle leak to other extensions or to the global state.
8. Verify `GetIncognitoState.subscribe` consumers update when global/per-extension preferences change.
