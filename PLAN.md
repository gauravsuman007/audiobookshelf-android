# Audiobookshelf for Android: Clean Rewrite Plan

> Status: proposal · 2026-12-05
> Baseline audited: `advplyr/audiobookshelf-app` **v0.14.2-beta** (Nuxt 2 + Capacitor web UI, native Kotlin/ExoPlayer 2 player) and `advplyr/audiobookshelf` server/web client **v2.38.0**.

---

## 1. Why rewrite, and what "done" means

The current app is a Nuxt 2 / Vue 2 SPA in a Capacitor WebView. It is bridged to a hand-written Kotlin layer (ExoPlayer 2, the legacy `MediaBrowserServiceCompat`, PaperDB, Jackson, Glide). That split causes most of its long-standing problems:

- Every screen is a WebView, so scrolling is janky on big libraries and memory use is high (`largeHeap=true`).
- State is duplicated across a JS store and a native DB, with progress sync living on both sides of the bridge.
- ExoPlayer 2 and the legacy media APIs are deprecated, and Nuxt 2 / Vue 2 are end-of-life.
- Android Auto, Cast, the widget and the in-app player each keep their own copy of player state.

**Done means:**
1. **Full parity** with every feature of the current Android app (inventory in §5.A).
2. **All end-user features of the web UI** that the app lacks (§5.B).
3. **All admin / server-management features of the web UI**, gated by user type and permissions (§5.C).
4. Existing users can migrate (servers, downloads, local progress, settings) with no re-download (§8).

---

## 2. Recommended stack

**Decision: 100% native Kotlin + Jetpack Compose, Android-first, with a KMP-ready core.**

Playback (background service, Android Auto, Cast, Wear/Bluetooth controls, widgets, downloads) is the heart of this app and is native-only work. Flutter or React Native would put us back into the same bridge split we are leaving. The network, model and DB layers are written in pure Kotlin with KMP-compatible libraries. That keeps an iOS port (Compose Multiplatform or SwiftUI on a shared core) open later without making it a goal now.

| Concern | Choice | Notes |
|---|---|---|
| Language / build | Kotlin 2.2+ (K2), AGP 9, Gradle version catalog, **convention plugins** in `build-logic/` | KSP only, no kapt |
| min / target SDK | **minSdk 26**, target/compile 36 | Old app is minSdk 24. Dropping 24–25 removes legacy storage and notification-channel code paths |
| UI | **Jetpack Compose + Material 3 (Expressive)**, `material3-adaptive` (`NavigationSuiteScaffold`, `ListDetailPaneScaffold`) | Phone, tablet, foldable, Chromebook and landscape from one codebase |
| Navigation | **Navigation 3** (type-safe, back-stack-as-state) | Deep links: `audiobookshelf://` |
| Architecture | Unidirectional data flow: `ViewModel` → immutable `UiState` (`StateFlow`), events as sealed intents; repositories as the single source of truth | Offline-first (Room is truth, network refreshes it) |
| DI | **Hilt** | Core modules use plain constructor injection so they stay KMP-portable |
| Concurrency | Coroutines + Flow | |
| HTTP | **Ktor client 3 (OkHttp engine)** + **kotlinx.serialization** | One shared OkHttp client for API, images, media and downloads (custom headers, token refresh interceptor, user CA certs) |
| Realtime | **socket.io-client-java 2.x** | Server uses Socket.IO 4 |
| Database | **Room (KMP) + KSP**, FTS4 for offline search | Replaces PaperDB |
| Preferences | **DataStore** (typed/proto) | Device settings, per-user UI prefs |
| Secrets | DataStore encrypted with **Tink** (Android Keystore-backed AEAD) | `EncryptedSharedPreferences` is deprecated |
| Images | **Coil 3** (OkHttp fetcher shares auth), **androidx.palette** for cover-tinted backgrounds | Replaces Glide and `coverAverageColor.js` |
| Paging | **Paging 3** with `RemoteMediator` | Library grids with 10k+ items |
| Playback | **Media3 1.8+**: `ExoPlayer`, `MediaLibraryService` / `MediaLibrarySession`, `media3-exoplayer-hls`, `media3-datasource-okhttp`, **`media3-cast`** | One player and one session serve the app, notification, lock screen, Android Auto, Wear, Assistant and the widget |
| Downloads | **WorkManager** (expedited + `setForeground`, `dataSync` FGS; user-initiated data-transfer jobs on 14+) + OkHttp resumable range downloads | Files saved as plain files (app-specific external storage by default, or a user-picked SAF folder) so they survive reinstall/migration |
| Ebook reader | **Readium Kotlin Toolkit 3.x** for EPUB, PDF and CBZ; **junrar** for CBR → Readium image publication; **foliate-js in a sandboxed local WebView** for MOBI/AZW3 only | Readium has no MOBI support; foliate-js is the smallest sound bridge for those formats |
| Charts | **Vico** (Compose) | Daily listening, stats, year-in-review |
| Widgets | **Jetpack Glance** (+ Samsung cover-screen metadata) | |
| Auth (OIDC) | **Custom Tabs + hand-rolled PKCE** against `/auth/openid` with `audiobookshelf://oauth` | Matches the server's mobile flow, so AppAuth isn't needed |
| i18n | Android string resources generated from the existing 43 JSON locale files (Gradle task); **per-app language** via `AppCompatDelegate.setApplicationLocales` | Keeps Weblate/translator workflow |
| Logging | **Kermit** → Room ring buffer + in-app log viewer/export | Replaces `AbsLogger` |
| Crash / analytics | None by default (privacy-first, matching current app). Optional ACRA to email/HTTP, opt-in | |
| Quality | detekt, ktlint (Spotless), Android Lint (warnings as errors), **R8 full mode** | Old app ships unminified |
| Tests | JUnit, **Turbine**, MockK, **MockWebServer**, Media3 `test-utils` (`TestExoPlayerBuilder`), Compose UI tests, **Roborazzi** screenshots, contract tests against a real ABS server in Docker | |
| Perf | **Baseline Profiles + Macrobenchmark** (startup, library scroll, open-player) | |
| CI/CD | GitHub Actions: build, lint, unit, screenshot, emulator tests (Gradle Managed Devices), signed release, Fastlane metadata (existing `fastlane/` texts reused) | |
| Flavors | `play` (Google Cast via Play Services) and `foss` (no GMS, Cast stubbed) | Lets the app go on F-Droid / IzzyOnDroid |

### Rejected alternatives (short)
- **Flutter / RN / Capacitor again:** playback, Auto, Cast and widgets still need native code, so the bridge problem comes back.
- **Full KMP + Compose Multiplatform now:** media, downloads and readers are platform-specific anyway. Ship Android first and keep the core portable.
- **Retrofit:** fine, but Ktor keeps the network layer KMP-portable at no real cost.

---

## 3. Architecture

### 3.1 Module graph

```
:app                          – Application, MainActivity, nav host, Hilt root, flavors
:build-logic                  – convention plugins

:core:model                   – pure Kotlin domain models (LibraryItem, Book, Podcast, Episode, Author, Series,
                                Collection, Playlist, MediaProgress, PlaybackSession, Bookmark, User, Permissions…)
:core:network                 – Ktor ABS API client (one interface per server router), DTOs, auth interceptor,
                                token refresh, server-version capability flags, socket client
:core:database                – Room DB, DAOs, FTS, migrations
:core:datastore               – DeviceSettings, ServerConnections (encrypted), per-user UI prefs
:core:data                    – repositories, offline-first sync engine, progress-sync queue, connectivity/metering
:core:designsystem            – theme (light/dark/black + dynamic color), typography, icons, cover components
:core:ui                      – shared composables (cards, shelves, filters, dialogs, chapter list, empty/error states)
:core:common                  – dispatchers, Result, time/duration formatting, haptics
:core:testing                 – fakes, fixtures (real JSON captured from ABS 2.38), test rules

:playback                     – Media3 MediaLibraryService, player assembly, session sync, sleep timer,
                                shake detector, Android Auto browse tree, Cast, custom commands
:downloads                    – download workers, storage abstraction (app dir / SAF), local-folder scanner
:reader                       – Readium integration, foliate WebView, comic adapter, reader settings
:widget                       – Glance widgets

:feature:onboarding           – server list, connect, login (password / OIDC), custom headers
:feature:home                 – personalized shelves
:feature:library              – library grid/list, filters, sort, collapse series
:feature:item                 – item & episode detail
:feature:player               – mini player + full player UI, chapters, bookmarks, queue, speed, sleep timer
:feature:search
:feature:series  :feature:authors  :feature:narrators
:feature:collections  :feature:playlists
:feature:podcasts             – search/add, feed episodes, latest, download queue, OPML
:feature:stats                – user stats, year in review, listening history
:feature:localmedia           – downloads, local folders, local item management
:feature:settings  :feature:account  :feature:logs
:feature:edit                 – item edit (details/cover/match/chapters/files/tools/episodes/schedule), batch edit
:feature:admin                – server settings, libraries, users, sessions, backups, logs, notifications,
                                email/e-readers, RSS feeds, API keys, auth, metadata utils, server stats, upload
:baselineprofile
```

Rule: `feature:*` modules depend only on `core:*` (+ `:playback` API interfaces), never on each other. Cross-feature navigation goes through typed routes declared in `:core:ui`.

### 3.2 Data flow
- **Room is the single source of truth** for everything shown in lists. Network responses are written to Room and the UI observes Room. That gives instant cold-start, offline browsing of the last-synced library, and socket events that simply upsert rows.
- Cache keys are scoped by `(serverConnectionId, userId)`, so several servers/users never mix data.
- **Socket.IO** connects after auth (`auth` event with token) and maps server events to repository upserts/deletes:
  `item_added/updated/removed`, `items_added/updated`, `library_added/updated/removed`, `series_removed`, `collection_*`, `playlist_*`, `user_updated`, `user_item_progress_updated` / `user_media_progress_updated`, `user_session_closed`, `custom_metadata_provider_*`, `task_started/progress/finished`, `metadata_embed_queue_update`, `episode_download_*`, `batch_quickmatch_complete`, `backup_applied`, `admin_message`, `user_online/offline`, `auth_failed`, `stream_*` (transcode).
- **Connectivity** via `ConnectivityManager` callbacks also reports whether the network is metered. That powers the "ask / always / never on cellular" rules for streaming and downloading.

### 3.3 Server compatibility layer
- `GET /status` and `/ping` before login; read `serverVersion`, `authMethods`, `authFormData`.
- A `ServerCapabilities` object built from the version gates features. Examples: JWT refresh tokens (≥ 2.26), API keys, share links, custom metadata providers, ebook status, narrators rename.
- **Minimum supported server:** 2.26.0 (new auth). Older servers get a clear "please update the server" screen. This mirrors the current app's `MessageOldServer*` warnings, but stricter.
- **Auth:** `POST /login` with header `x-return-tokens: true` returns access and refresh tokens. The refresh token is stored encrypted; an OkHttp `Authenticator` calls `POST /auth/refresh` once on 401 (mutex-guarded) and logs out on failure. Legacy-token users are migrated through the server's re-login flow.
- **OIDC:** `GET /auth/openid?client_id=…&redirect_uri=audiobookshelf://oauth&code_challenge=…&code_challenge_method=S256&response_type=code&state=…` in a Custom Tab. On the deep-link return, exchange at `/auth/openid/callback` with `code_verifier`. Honor the server's auto-launch / button-text settings.
- **Custom headers** per server, for reverse-proxy auth such as Cloudflare Access. They are applied to API, socket, image, stream, Cast (where possible) and download requests.
- **Network security:** HTTP is allowed (LAN servers). User-installed CAs are trusted, for self-signed certs, via `network_security_config`.

### 3.4 Playback design (the critical path)

```
UI (player screen / mini player / widget / Auto / Wear / BT / Assistant)
        │  MediaController (Media3)
        ▼
PlaybackService : MediaLibraryService
  ├─ MediaLibrarySession  ── custom commands: jump ±N, next/prev chapter, speed, sleep timer
  ├─ Player = ForwardingPlayer( ExoPlayer | CastPlayer )  ← switched by CastContext session
  ├─ SessionCoordinator  – opens/closes ABS playback sessions, builds MediaItems per track
  ├─ ProgressSyncer      – periodic server sync + local persistence + offline queue
  ├─ SleepTimer          – time / end-of-chapter / auto window, fade, chime, shake reset
  ├─ BrowseTree          – Android Auto / Automotive library tree
  └─ AudioFocus, becoming-noisy, wake/wifi locks (Media3 handles)
```

- **Opening a session:** `POST /items/:id/play[/:episodeId]` with `deviceInfo` (deviceId, manufacturer, model, sdk, clientName/version), `mediaPlayer: "exo-player" | "cast"`, `supportedMimeTypes` (from `MediaCodecList`), `forceDirectPlay`/`forceTranscode`. The server answers with `audioTracks` (direct-play URLs or an HLS transcode playlist), chapters, `startTime`, `playMethod` (DIRECTPLAY / DIRECTSTREAM / TRANSCODE).
- **Multi-file books:** one `MediaItem` per track, built into a playlist; a "virtual timeline" maps book time ⇄ (track index, offset) for chapters, progress and the seek bar. All UI shows book time (or chapter time when "chapter track" is on).
- **Local playback:** downloaded items play from file/SAF URIs with `playMethod = LOCAL`. The local session is stored, then reported later via `POST /session/local` or `/session/local-all`.
- **Sync:** every 15 s while playing, plus on pause/seek/stop. `POST /session/:id/sync` sends `{currentTime, timeListened, duration}`; `POST /session/:id/close` on stop. Offline or failed syncs are queued in Room and flushed when the network returns. Progress conflicts resolve by `lastUpdate`: the newest wins, the user gets a toast when the server copy is newer, and the old "progress sync failed" banner returns as a non-blocking indicator.
- **Auto-rewind on resume:** scaled by how long playback was paused, unless disabled.
- **Mark finished:** the server marks it on reaching the end. Also handled locally for offline items and synced later.
- **MP3 index seeking:** `Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING` behind the existing setting.
- **Cast:** media3-cast `CastPlayer`, with the server streaming URLs plus the token as a query param (what the current app does). Seamless hand-off ExoPlayer ⇄ Cast at the current position. A local-only item cannot cast; the app switches to the server copy if one exists.

---

## 4. Cross-cutting requirements
- **Accessibility:** TalkBack labels on all controls, 48 dp targets, font scaling up to 200%, no information conveyed by color alone, reduced-motion support.
- **Themes:** Light / Dark / **Black (AMOLED)** / follow system; optional Material You dynamic color; cover-tinted player background.
- **Orientation lock** setting (none/portrait/landscape) plus full adaptive layouts.
- **Haptic feedback** setting (off/light/medium/heavy) on player controls.
- **Edge-to-edge**, predictive back, splash screen API.
- **Privacy:** no trackers; server address masking toggle on the account screen (exists today).
- **Performance budgets:** cold start < 800 ms to cached home on a mid-range device; 60/120 fps library scroll with 5k items; player opens < 300 ms.

---

## 5. Feature inventory → implementation

Legend: **P0** = parity with today's app (must ship in 1.0). **P1** = web-UI end-user features. **P2** = admin / power-user web features. The phase number refers to §7.

### 5.A Current Android app: full parity (P0)

#### A1. Connection & accounts
| Feature | Implementation |
|---|---|
| Multiple saved server connections (address, user, token, name), add/edit/delete, switch server/user from drawer | `ServerConnection` in encrypted DataStore; `feature:onboarding` list + form |
| Username/password login | `POST /login` + `x-return-tokens` |
| OpenID Connect login (browser + `audiobookshelf://oauth` callback, PKCE) | §3.3 |
| Custom HTTP headers per server (modal) | Stored per connection; global OkHttp interceptor |
| Old-server / legacy-token warnings & forced re-login | `ServerCapabilities` |
| Token refresh, "failed to refresh token" handling | OkHttp `Authenticator` |
| No-network detection on connect screen | Connectivity flow |
| Connection status indicator (online / offline / socket) in app bar | `ConnectionState` flow from `:core:data` |
| Account page: host, username, **mask/unmask server address**, switch user, disconnect | `feature:account` |
| "Go to web client" (opens server in browser) | Custom Tab |
| Offline mode: open straight to downloads when the server is unreachable | Start destination decided by connection state + cached data |

#### A2. Navigation & shell
| Feature | Implementation |
|---|---|
| Side drawer: Home, Library, Series, Collections, Authors, Playlists, Latest (podcasts), Add podcast, Local media, Downloads/Downloading, Stats, Settings, Logs, Account, Web client, Disconnect | Adaptive nav: bottom bar (phone) / rail (tablet) for primary tabs plus a drawer for the rest |
| Library switcher modal (icon + name per library, books/podcasts) | Bottom sheet; remembers `lastLibraryId` per user |
| Bookshelf nav bar per media type (books: Home/Library/Series/Collections/Authors/Playlists; podcasts: Home/Latest/Library/Add/Playlists) | Top tabs derived from the library's `mediaType` |
| Toggle bookshelf (wooden-shelf "alt view") vs. modern view | `enableAltView` setting; both styles in the design system |
| Grid ⇄ list view toggle (`bookshelfListView`) | Per-user UI pref |
| Download-progress indicator in app bar | Observes WorkManager |
| Year-in-review banner on home | `feature:stats` |

#### A3. Home (personalized shelves)
`GET /libraries/:id/personalized`: Continue Listening, Continue Reading, Continue Series, Recently Added, Recent Series, Discover, Listen Again, Read Again, Newest Authors, Newest Episodes, Continue Episodes. Local-only shelves: **Local Books** and **Local Podcasts** (downloaded). Long-press "remove from Continue Listening" (`/me/progress/:id/remove-from-continue-listening`). All shelves are cached for offline use.

#### A4. Library browsing
| Feature | Implementation |
|---|---|
| Lazy infinite grid of books/podcasts | Paging 3 + `GET /libraries/:id/items?limit&page&sort&desc&filter&collapseseries&minified=1&include=rssfeed,numEpisodesIncomplete` |
| Sort (title, author first-last / last-first, publish year, added at, size, duration, file birthtime/modified, progress: last updated/started/finished, random; podcasts: # episodes) + asc/desc | `OrderSheet` |
| Filters: progress (finished / in progress / not started / not finished), genre, tag, series (incl. "no series"), author, narrator, language, publisher*, explicit, ebooks (has ebook / supplementary), abridged*, RSS feed open, **issues** | `GET /libraries/:id/filterdata`, base64 filter encoding as the web does (*web-only filter values added for parity with P1) |
| Collapse series toggle | Query param + `CollapsedSeries` card |
| Card badges: progress bar, finished, explicit, abridged, ebook, downloaded, # incomplete episodes, RSS open, series sequence | `BookCard` composable |
| Jump-label fast scroller (A–Z / year) | `jumpLabel` mixin → Compose scrollbar with section index |
| Series list & series detail (books in sequence order, series progress) | `/libraries/:id/series`, `/series/:id` |
| Authors grid (image, # books) → author detail | `/libraries/:id/authors`, `/authors/:id?include=items,series` |
| Collections list & detail (books table, play all) | `/libraries/:id/collections`, `/collections/:id` |
| Playlists list & detail (items/episodes table, play all) | `/libraries/:id/playlists`, `/playlists/:id` |
| Podcast "Latest" episodes | `/libraries/:id/recent-episodes` |

#### A5. Search
Global library search (`/libraries/:id/search`) with sectioned results: books, podcasts, episodes, series, authors, narrators, tags. Each section has a matching card type (`ItemSearchCard`, `EpisodeSearchCard`, `SeriesSearchCard`, `AuthorSearchCard`, `NarratorSearchCard`, `TagSearchCard`). Offline fallback: Room FTS over cached and local items.

#### A6. Item detail (book / podcast / episode)
| Feature | Implementation |
|---|---|
| Cover (tap → fullscreen cover), title, subtitle, authors, narrators, series (with sequence), genres, tags, publish year, duration, size, type, description (read more/less) | `feature:item` |
| Your progress (%, time remaining, finished date), **Play / Pause / Stream / Read / Next episode** buttons | |
| Download (whole item or episode) with cellular check; open local copy | `:downloads` |
| "Missing" / "linked to a different user" warnings | |
| Tracks table, chapters table, ebook files table (set primary/supplementary) | `TracksTable`, `ChaptersTable`, `EbookFilesTable` (`PATCH /items/:id/ebook/:fileid/status`) |
| Podcast episodes table: filter/sort, per-episode play/download/progress/finished, **episode detail page** | `/items/:id`, `EpisodeRow` |
| Podcast "find episodes" (feed modal) & download selected episodes (admin/upload perm) | `POST /podcasts/feed`, `/podcasts/:id/download-episodes` |
| More menu: History, Mark finished / not finished, Discard progress, Add to playlist / Remove from playlist, **Send ebook to device**, Open/view RSS feed, Manage local files, Delete local item/episode, Go to web client, More info (details modal) | Bottom sheet |
| Media history (per-item event log: play/pause/seek/sync/finish with timestamps) | Local Room table `media_item_history` + page |
| RSS feed modal (open/close feed, slug, owner name/email, prevent indexing, copy URL) | `/feeds/item/:id/open`, `/feeds/:id/close` |

#### A7. Player
| Feature | Implementation |
|---|---|
| Mini player + expandable full player (swipe up/down), "alt" fullscreen layout | `feature:player` |
| Play/pause, jump back/forward (configurable 5–60 s), previous/next chapter | Media3 custom commands |
| Seek bar with **chapter track** mode vs. total track; **scale elapsed time by speed** toggle | Virtual timeline |
| Playback speed modal (0.5–3.0×, fine steps, presets) | `setPlaybackParameters` |
| Chapters modal (jump to chapter, current highlight) | |
| Bookmarks modal (create at current time, rename, delete, jump) | `/me/item/:id/bookmark` (POST/PATCH/DELETE) |
| Sleep timer modal: preset lengths, custom time, **end of chapter**, cancel, +/- adjust, remaining shown | `SleepTimer` |
| Lock player (prevents accidental touches) | UI state |
| Playback method indicator (Direct / Transcode / Local) | From session |
| Progress-sync-failed indicator | ProgressSyncer state |
| Close player (stops session) | |
| Cover-tinted background | Palette |

#### A8. Sleep timer engine (all current settings)
- Manual timer by time or end-of-chapter; +/- adjustments; works across chapter boundaries and speed changes (remaining time scaled by speed).
- **Auto sleep timer** between start/end times (default 22:00–06:00), with its own length.
- **Auto-sleep auto-rewind** (default 5 min) when resuming after an auto sleep.
- **Fade-out** in the last seconds (can be disabled).
- **"Almost done" chime** (bell sound).
- **Shake to reset** (accelerometer, sensitivity very low → very high, can be disabled) with **vibration feedback** (can be disabled).
- Resetting on play event within the grace window.

#### A9. Media controls, Auto, Cast, widget
| Feature | Implementation |
|---|---|
| Notification + lock-screen controls (jump back/forward, play/pause, optional seeking, speed) | Media3 `MediaSession` + custom layout `CommandButton`s; "allow seeking on media controls" setting |
| Bluetooth/headset buttons, **multi-click** (double = jump forward, triple = jump back) on PLAY_PAUSE/HEADSETHOOK | `MediaSession.Callback.onMediaButtonEvent` with click-count debounce |
| Google Assistant "play X on Audiobookshelf" (`MEDIA_PLAY_FROM_SEARCH`) | `onSearch` / `onSetMediaItems` resolving queries against Room FTS → server search |
| **Android Auto / Automotive** browse tree: Continue (in progress), Recently added, Downloads, Libraries → (Authors / Series / Collections / Books A–Z grouped when > *N* items, podcasts → episodes) | `MediaLibrarySession.Callback.onGetChildren`; settings: **browse grouping limit**, **series sequence order (asc/desc)**; search in Auto |
| Wear OS / other controllers | Comes with MediaSession |
| **Chromecast** (cast button in player, device picker) | media3-cast, `play` flavor |
| **Home-screen widget** (cover, title, play/pause, jump) + **Samsung cover-screen widget** | Glance, with state from the session |

#### A10. Downloads & local media
| Feature | Implementation |
|---|---|
| Download whole book (audio + ebook + cover) or individual podcast episodes | WorkManager chain per item; per-file parts with progress |
| Choose download location: internal app storage or a **local folder** (SAF folder picker), per media type | Storage abstraction |
| "Downloading" page: queue, per-part progress, cancel | |
| "Downloads" page: local items grouped books / podcasts episodes, total size, # tracks | |
| Local folders management (list, scan a folder, add/remove) | `FolderScanner` port, MediaStore/SAF scan |
| Local item page: files list, **reorder tracks & save order**, delete file, delete item, play episode | |
| Link local copy ⇄ server item; detect "missing" files; clean up incomplete downloads on startup | |
| Offline local progress, merged with server progress when online (`/session/local-all`, `/me/progress/batch/update`) | ProgressSyncer |
| Cellular policies: **download using cellular** and **streaming using cellular** (ask / always / never), with an "allow?" dialog | Connectivity + dialog |

#### A11. Ebook reader (all current formats)
EPUB, PDF, **MOBI/AZW3**, **CBZ/CBR** (comics). Supplementary ebooks open from the item page.
Reader settings: theme (light/dark/black), font scale, line spacing, font family (serif/sans), font boldness, layout (auto/single page), **keep screen awake**, **navigate with volume keys** (normal/mirrored, plus an option while audio is playing), table of contents, progress saved to server ebook progress (`ebookLocation`, `ebookProgress`) and locally for downloads.

#### A12. Collections & playlists
Add to / remove from playlist from any item or episode; create a new playlist inline (`AddCreateModal`); play a whole playlist or collection (queue); view collection books table.

#### A13. Podcasts (user-side)
Add podcast: iTunes search (`/search/podcast`) → feed preview (`/podcasts/feed`) → `NewPodcastForm` (folder, auto-download toggle) → `POST /podcasts` (needs upload permission). Feed episodes modal to pick episodes to download on the server.

#### A14. Stats
User stats page: total minutes listening, days listened, items finished, **daily-listening chart (7 days)**, best day, daily average, streak (in a row), week listening, recent sessions list (`/me/listening-stats`, `/me/listening-sessions`). **Year in Review** (user, short and server variants, shareable images; hide/show banner).

#### A15. Settings (every current setting)
- **User interface:** use bookshelf (alt) view, theme (light/dark/black), language (43 locales), lock orientation, haptic feedback.
- **Playback:** disable auto-rewind, jump backwards time, jump forwards time, enable MP3 index seeking, allow seeking on media controls.
- **Sleep timer:** default length, disable fade-out, disable vibrate on reset, disable shake to reset, shake sensitivity, almost-done chime, auto sleep timer (+start/end time), auto-sleep auto-rewind (+length).
- **Data:** download using cellular, streaming using cellular.
- **Android Auto:** browse limit for grouping, series sequence order.
- **Player prefs** persisted: playback speed (per item optionally), chapter-track toggle, scale-by-speed toggle, locked state.

#### A16. Logs & diagnostics
In-app log viewer (filter by level), clear logs, share/export logs (masked tokens). Device info and app/server versions.

### 5.B Web UI end-user features to add (P1)

| Feature (web) | Mobile adaptation | API |
|---|---|---|
| **Play queue** ("add to queue", queue modal, next item in queue, auto-play next in series/podcast) | Queue panel in player; Media3 playlist of *items* above the per-track playlist | client-side + `/items/batch/get` |
| Player settings modal: **volume**, **playback-rate increment step**, jump amounts, use chapter track | Player settings sheet | — |
| Mark **series** finished / not finished; **re-add series to Continue Listening** / remove series from it | Series screen menu | `/me/progress/batch/update`, `/me/series/:id/remove-from-continue-listening`, `/readd-to-continue-listening` |
| **Narrators** list page & narrator filter | Narrators tab | `/libraries/:id/narrators` |
| Author detail: bio, image, books, series | `feature:authors` | `/authors/:id` |
| Collapse/expand **sub-series**, show/hide subtitles on cards | Library toolbar menu | params |
| Additional sort options: updated at, total duration, # books, last book added/updated (series/authors sorts) | Sort sheets per tab | |
| **Item Files** table (all library files, ffprobe info modal, download single file) | Item → Files tab | `/items/:id/file/:fileid[/download]`, `/items/:id/ffprobe/:fileid` |
| **Download item as ZIP** to device storage (permission `canDownload`) | Item menu "Download zip" via DownloadManager/WorkManager | `/items/:id/download` |
| **Share link** for media item (slug, expiration, downloadable) + copy/share URL | Share sheet → Android share intent | `/share/mediaitem` |
| Per-item **listening sessions** history (server-side) | Item → History tab (merged with local history) | `/me/item/listening-sessions/:id/:episodeId?` |
| Account: **change password**, language, **e-reader devices** (add/edit/delete own devices), **active sessions / devices list with logout one / logout all devices** | `feature:account` | `/me/password`, `/me/ereader-devices`, `/me/sessions` (DELETE) |
| Library stats page (top authors/genres, largest items, longest, total size/duration/tracks) | `feature:stats` | `/libraries/:id/stats` |
| Changelog / "what's new" modal | Shown after update | static |
| **Collections CRUD** (create, edit name/desc, add/remove books, batch add, reorder) – needs update perm | `feature:collections` | `/collections*` |
| **Playlists CRUD** (rename, description, reorder items, delete, create playlist from collection) | `feature:playlists` | `/playlists*` |
| **Batch selection** on library grid (multi-select → mark finished/not finished, add to collection/playlist, download, + P2 actions) | Long-press to enter selection mode | `/items/batch/*`, `/me/progress/batch/update` |
| Ebook progress / read status filters, "Continue Reading" shelf | Already covered by the personalized API; add filter values | |
| Podcast **download queue** page (server) & clear queue | Podcast tab | `/libraries/:id/episode-downloads`, `/podcasts/:id/clear-queue` |
| **OPML export** of podcast library; **OPML import** (bulk add podcasts) | Podcast menu; SAF file picker | `/libraries/:id/opml`, `/podcasts/opml/parse`, `/podcasts/opml/create` |
| Podcast: **check & download new episodes**, search episode in feed, episode view modal (show notes as HTML) | Podcast item | `/podcasts/:id/checknew`, `/search-episode` |
| **Admin message** toast via socket | Snackbar | `admin_message` |
| Online-users indicator (admin) | Admin dashboard | `user_online/offline`, `/users/online` |

### 5.C Web admin / power-user features to add (P2)

All screens are hidden unless `user.type in {root, admin}` or the specific permission (`canUpdate`, `canDelete`, `canUpload`, `canDownload`, `canCreateEReader`, `accessAllLibraries`, `accessAllTags`, `accessExplicitContent`) allows them. Everything lives in `feature:edit` and `feature:admin`, behind a "Server administration" entry.

#### C1. Item editing (`canUpdate`)
- **Details tab:** title, subtitle, authors (multi-select with create), narrators, series + sequence (series input widget), genres, tags, publish year, publisher, description, ISBN, ASIN, language, explicit, abridged; podcast: feed URL, iTunes ID, release date, type (episodic/serial), auto-download. Save, Save & close, "click to use current value".
- **Cover tab:** current cover, upload from device (SAF/photo picker), from URL, **search covers** by provider (`/search/covers`), preview raw cover, remove cover.
- **Match tab:** provider select (`/search/providers`, incl. custom), search title/author or ASIN/ISBN, results list, field-by-field apply, **Quick Match**.
- **Chapters tab** + full **chapter editor:** add/insert/remove, ±1 s nudges, shift all times, lock/unlock chapters, set chapters from tracks, **bulk chapter add with pattern detection**, **lookup chapters by ASIN/region** (`/search/chapters`), map titles, remove Audible branding, play-from-chapter preview, validation errors (`POST /items/:id/chapters`).
- **Files tab:** library files table, ffprobe data, delete file (`canDelete`), track order editing (`PATCH /items/:id/tracks`).
- **Tools tab:** **Quick embed metadata**, **Make M4B** (encoder options: codec/bitrate/channels, backup option) with progress via task socket events, cancel encode, open manager.
- **Episodes tab** (podcasts): edit/remove episodes, batch delete, match episodes.
- **Schedule tab** (podcasts): auto-download cron (cron expression builder), max episodes to keep, max new episodes per check, look for new episodes after date.
- **Rescan item**, **delete item** (with "delete from filesystem" checkbox, `canDelete`).
- **Author edit:** name, ASIN, description, image upload/remove, **match author**; **match all authors**.
- **Series edit**, **narrator rename / delete**.
- **Batch edit page:** selected items edited in one screen (`/items/batch/update`), batch quick match (`BatchQuickMatchModal`), batch rescan, batch delete, batch embed metadata, batch add to collection/playlist.

#### C2. Upload (`canUpload`)
Pick library + folder, drop/pick files or a whole folder via SAF, auto-parse title/author/series from path, fetch metadata, multi-item upload queue with progress (`POST /upload`, multipart via WorkManager, resumable on failure).

#### C3. Server administration (root/admin)
| Area | Contents | API |
|---|---|---|
| **Settings** | General (store covers/metadata with item, sorting prefixes + ignore, chromecast support, date/time format, default server language, allow iframe, CORS allowed origins), Scanner (parse subtitles, find covers, cover provider, prefer matched metadata, watcher), Display (home/library bookshelf view), purge all cache / items cache | `PATCH /settings`, `PATCH /sorting-prefixes`, `/cache/*` |
| **Libraries** | List + **reorder**, create/edit (name, icon, media type, folders via **server filesystem browser** `/filesystem`, metadata precedence order, provider, podcast search region, settings: cover aspect square, audiobooks only, skip matching w/ ASIN/ISBN, hide single-book series, only later books in Continue Series, mark-as-finished rule (% or time remaining), epub scripted content, enable watcher), **schedule scans (cron)**, **scan / force rescan**, **match all**, remove `.abs`/`.json` metadata files, remove items with issues, delete library | `/libraries*` |
| **Users** | List (online status, last seen), create/edit (type, password, enabled, permissions, library access, tag access with invert, explicit content), unlink OpenID, delete; per-user **listening stats & sessions** and saved media progress | `/users*` |
| **Listening sessions** | All sessions table (filter by user, paging), session detail modal, delete / batch delete, **open sessions** | `/sessions*` |
| **Backups** | List, create now, download (to device), **restore/apply**, upload a backup, delete, backup path, **schedule (cron) & retention** (number to keep, max size) | `/backups*`, `PATCH /settings` |
| **Server log** | Live log stream (socket `log` events), level filter, daily logs download | `/logger-data`, socket |
| **Notifications (Apprise)** | Apprise URL, max failed attempts, queue size, list/create/edit/delete/test per event, global test | `/notifications*`, `/notificationdata` |
| **Email / e-reader devices** | SMTP settings, send test email, global e-reader devices with per-user availability | `/emails/*` |
| **RSS feeds** | All open feeds, view details, close | `/feeds` |
| **API keys** | Create (name, user, expiry), shown-once modal, enable/disable, delete | `/api-keys*` |
| **Authentication** | Password auth toggle, custom login message, **OpenID Connect config** (issuer discovery, client id/secret, button text, auto-launch, auto-register, match existing users by, **mobile redirect URIs**, web redirect, group/advanced-perms claims) | `/auth-settings` |
| **Item metadata utils** | Tags manager (rename, delete), genres manager, **custom metadata providers** (add/remove) | `/tags*`, `/genres*`, `/custom-metadata-providers*` |
| **Server stats** | Totals, top items, server year in review | `/stats/server`, `/stats/year/:year` |
| **Tasks / activity** | Running tasks list with progress (scans, encodes, embeds, downloads) | `/tasks`, `task_*` events |
| **Watcher / validate cron helpers** | cron expression builder shared component | `/validate-cron` |

> A few web flows (server filesystem folder picking, M4B encoding, backups restore) are fully supported but placed behind a confirmation step on mobile because they are long-running or destructive.

---

## 6. Data model (Room) – key tables

`server_connection` (DataStore, not Room) · `user` · `library` · `library_item` (+ `book`, `podcast` JSON-embedded media blobs and denormalized sort/filter columns) · `episode` · `author` · `series` · `series_item` · `collection` / `collection_item` · `playlist` / `playlist_item` · `media_progress` (server) · `local_item` · `local_file` · `local_folder` · `local_progress` · `download_task` / `download_part` · `bookmark` · `playback_session_pending` (offline sync queue) · `media_item_history` · `personalized_shelf` (cached JSON per library) · `filter_data` · `search_fts` · `log_entry` · `stats_cache`.

All server-scoped tables carry `connectionId`. Migrations get exported schemas and tests from day one.

---

## 7. Delivery phases

Estimates assume **2 experienced Android engineers** (×1.8 for a solo dev). Each phase ends with an internal build on a Play internal-testing track.

| # | Phase | Scope | Exit criteria | Est. |
|---|---|---|---|---|
| 0 | **Foundations** | Repo, `build-logic`, modules, CI (lint/detekt/tests), design system (themes incl. black, typography, cover components), string-resource generator from JSON locales, Hilt, Kermit logging, DataStore/Room skeleton, fixtures captured from ABS 2.38 Docker | Empty app builds in CI; screenshot tests run | 2 wk |
| 1 | **Connect & browse** | A1, A2, A3, A4, A5 (online), socket layer, Room caching, Paging, filters/sort, series/authors/collections/playlists read-only, item detail (A6 minus downloads/menus), account page | Browse any library on a 10k-item server smoothly; works offline from cache | 4 wk |
| 2 | **Playback core** | A7, A8, `PlaybackService` (Media3), session open/sync/close, virtual multi-track timeline, transcode HLS, chapters, bookmarks, speed, mini/full player, notification/lock screen, BT multi-click, auto-rewind, MP3 index seeking, progress conflict handling | 8-hour listening soak test without drift; sync verified against the web client | 4 wk |
| 3 | **Offline** | A10 downloads, storage locations, local folders scan, local item management, local sessions & sync queue, cellular policies, A16 logs | Airplane-mode listening; progress reconciles after reconnect | 3 wk |
| 4 | **Car, cast, widgets** | A9: Android Auto/Automotive tree + search, Assistant, Cast (play flavor), Glance widget + Samsung cover, Wear check | Passes Android Auto Desktop Head Unit QA checklist; cast hand-off works | 3 wk |
| 5 | **Reader & stats** | A11 (Readium + foliate + comics), A14 stats + year in review, A12, A13, remaining A6 menus (RSS, send to e-reader, history), A15 full settings | Feature-parity checklist §5.A 100% green | 3 wk |
| 6 | **Migration & 1.0** | §8 migration, baseline profiles, accessibility audit, perf budgets, beta, store listing (Fastlane), F-Droid `foss` flavor | Parity release ships | 2 wk |
| 7 | **Web user features** | All of §5.B (queue, CRUD collections/playlists, batch select, share, files, account devices/sessions, OPML, library stats…) | §5.B checklist green | 3 wk |
| 8 | **Editing & upload** | §5.C1, C2 | Edit/match/chapter-edit/M4B against a test server | 4 wk |
| 9 | **Server admin** | §5.C3 | Every web `config/*` page has a mobile equivalent | 4 wk |

**Total:** ~22 weeks to parity 1.0 (phases 0–6), ~33 weeks to full web parity.

---

## 8. Migration from the current app

Two cases:

- **Shipped as an update to `com.audiobookshelf.app` (maintainer path).** A one-shot `LegacyMigrator` (removed two releases later) runs on first launch:
  1. Reads the Paper books `device` (server configs, device settings, `deviceId`), `localLibraryItems`, `localFolders`, `localMediaProgress`, `downloadItems`, `mediaItemHistory`, `playbackSession`, using PaperDB plus Jackson in a migration-only module.
  2. Reads the Capacitor `Preferences`/WebView `localStorage` keys: `theme`, `lang`, `lastLibraryId`, `bookshelfListView`, `playerSettings`, `userSettings`, `serverSettings`.
  3. Moves tokens from `SecureStorage` into the Tink store. Legacy tokens are flagged for re-login.
  4. Imports local items and files **in place**, without copying audio, verifying `contentUrl` / SAF permissions are still held.
  5. Pushes any un-synced local progress before the first server refresh.
  Migration is covered by instrumented tests built on fixture Paper DBs from real v0.14 installs.
- **Shipped as a new app ID (fork/side-by-side path).** Offer "Import downloads" by pointing to the old download folder through SAF. A rescan rebuilds the local items; server progress covers the rest.

Also keep `deviceId` stable so the server's session/device history stays continuous.

---

## 9. Testing strategy
- **Unit:** repositories, sync conflict resolution, virtual timeline math, sleep-timer state machine (fake clock), filter encoding, cron builder, chapter-editor validation.
- **Contract:** a Docker `advplyr/audiobookshelf:2.26`, `:latest` and `:edge` matrix in CI, seeded with a fixture library (multi-file book, single m4b, podcast, epub/pdf/cbz, users with restricted permissions). API DTO decoding is tested against live responses so server changes are caught early.
- **Playback:** Media3 `TestExoPlayerBuilder` + `FakeClock` for track transitions, seek across tracks, speed and auto-rewind; instrumented MediaController tests for custom commands.
- **UI:** Roborazzi screenshots for every screen in light/dark/black, phone/tablet, RTL, 200% font. Compose UI tests for critical flows (login, play, download, sleep timer).
- **Android Auto:** DHU manual checklist + `MediaBrowser` instrumented tests of the browse tree.
- **Perf:** Macrobenchmark startup/scroll/player-open gates in CI on GMD.
- **Permissions matrix:** each admin screen tested with root/admin/user/guest and each permission flag.

---

## 10. Risks & mitigations
| Risk | Mitigation |
|---|---|
| MOBI/AZW3 rendering has no native library | foliate-js in an isolated, offline, no-network WebView. Only that reader uses it |
| Cast needs Google Play Services | `play` / `foss` flavors |
| Android Auto app review rules (no custom UI, driver distraction) | Pure MediaLibraryService browse; follow the media-app quality checklist early (phase 4) |
| Server API drift (ABS releases often) | Capability flags + nightly contract tests against `:edge` |
| Progress conflicts between devices | `lastUpdate`-based merge, server always notified, user-visible resolution toast |
| Multi-track timeline bugs (seek/chapter/sleep across files) | Single `BookTimeline` class with exhaustive unit tests; property-based tests on random track layouts |
| Admin scope is large (P2) | Ships after 1.0, behind permission gating; can ship incrementally per admin area |
| Migration data loss | Migrator is read-only on old data, stays dormant until it succeeds, and has a rollback path; tested on fixture DBs |
| Foreground-service restrictions (Android 14+/15+ dataSync time limits) | Use user-initiated data-transfer jobs for downloads where available; `mediaPlayback` FGS only while playing |

---

## 11. Small improvements worth taking during the rewrite (non-blocking)
- Per-book remembered playback speed.
- Skip-silence (ExoPlayer `setSkipSilenceEnabled`) and volume boost/normalization toggles.
- Per-podcast default jump times, plus intro/outro skip.
- Material You dynamic color option.
- Opt-in "Download next N episodes / next book in series" automation.
- App shortcuts (resume last book) and Quick Settings tile for sleep timer.

These are optional and are not counted in the phase estimates.

---

## 12. Immediate next steps
1. Approve the stack (§2) and minSdk 26.
2. Decide the migration path (same app ID vs. new) (§8).
3. Spin up the ABS Docker fixture server and capture JSON fixtures for every endpoint used in §5.A.
4. Start Phase 0.
