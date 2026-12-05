# Status (5 December 2026)

Early preview. **Not yet at feature parity** with the official app.

## Checked end to end on an Android 17 virtual device, against a 2.38.0 test server
Password sign-in; home shelves; library grid; item detail; streaming a single-file M4B and a three-file MP3 book;
next-chapter across files; full player; progress reaching the server; marking finished at the end; media session
with custom buttons; live-update connection.

Also checked on the device: downloading a book; offline browsing and playback with progress reaching the server after
reconnecting; reading EPUB, PDF and CBZ; series, collections, playlists, author and search screens; settings, stats,
logs and account screens; system dark mode and the theme override; accent color; creating a bookmark; starting a sleep
timer; opening the sound panel and changing options during playback without errors.

## Checked only by unit tests (JVM / Robolectric)
Timeline maths, sleep timer expiry and reset rules, auto rewind, equalizer and enhancer signal processing, API decoding,
token refresh, offline queue and conflict rules, resumable downloads, encrypted server storage (with a test cipher),
folder-scan and matching rules, accent contrast.

## Web-client features (PLAN 5.B and 5.C)
Built: play queue and auto-play, player volume and speed step, series actions, narrators, sorting, item files and ffprobe,
ZIP download, share links, listening sessions, password, e-reader devices and signed-in devices, library statistics,
what's new, collection and playlist editing, multi-select and batch edit, podcast queue, OPML, episode management,
metadata, cover, match, chapter, track and tool editors, upload, and server administration.

The screens were opened against the 2.38.0 test server at a 1060x2376 phone size and checked for overflow and crashes.
**Their save, delete, restore, encode, upload and import actions have mostly not been exercised**, and no podcast or
non-admin account was tried. Chapter, JSON-edit, cron, queue and upload-path rules have unit tests.

## Built but never exercised
Folder import, CBR and MOBI, shake to reset, podcasts, filters, year in review sharing, RSS, send to e-reader, most
individual settings, widget, sleep tile, notification buttons and download cancel, headset multi-click, Android Auto,
Assistant, Chromecast, OpenID.

## Compared with the official app
Browsed side by side with 0.14.2-beta against a real server (read-only): home, library, series, authors, drawer and
book page. Cover shape, series cards, author cards and the book page now follow it. The menu now opens from the right and the player shows chapter and book progress together.
Still different: player options are icons instead of one menu. The player and progress carry-over between the two apps were
compared on one book. Downloading a book (audio and ebook) and the settings list match; the official app asks for
confirmation before a download, this one does not.

Also checked on a virtual device: landscape, tablet size, light theme, Arabic (right to left), hidden tabs in a podcast
library, and playing a downloaded episode with the server stopped, with its position synced afterwards.

## Translations
Phrases that the official projects translate are reused (about 250 of 730 for well covered languages);
`tools/translations.py` rebuilds the tables. `tools/extra-phrases.tsv` adds the most visible other phrases in Spanish,
Chinese, Hindi, French, German, Portuguese, Russian and Japanese; those have not been reviewed by native speakers.
Many administration and editing screens, and sentences with numbers in them, remain English. Only German was checked
on a device.

## Missing or partial compared with PLAN.md
- Legacy data migrator: none (side-by-side app ID; "Import folder" only).
- Chromecast: switching a downloaded book to the server stream while casting is not handled.
- Samsung cover-screen widget; Wear check.
- Collapsing sub-series is not offered separately from collapsing series.
- Uploads run while the app is open; they are not resumed after it is killed.
- Predictive back and accessibility audit; per-part download progress.
- No baseline profiles, macrobenchmarks, screenshot tests, instrumented tests, detekt/ktlint, R8, release signing,
  Fastlane or F-Droid metadata.

## Deviations from PLAN.md
- Modules: `core:model`, `core:network`, `app` (packages instead of the other modules); no `build-logic`.
- Manual DI instead of Hilt; SharedPreferences + Android Keystore instead of DataStore + Tink.
- Room used as a JSON cache with progress/queue/download tables; no FTS; manual paging instead of Paging 3.
- navigation-compose instead of Navigation 3; no ViewModel layer.
- foliate-js for every ebook format instead of Readium (junrar repacks CBR).
- Platform logging table instead of Kermit; bar chart drawn directly instead of Vico.

## Added on request

- Settings > Appearance > Visible tabs: hide any of the main tabs (all shown by default).
- Rounded, more spacious look: pill tab bar, floating mini player, larger headings.
Selectable accent color. Audiobook equalizer presets and custom bands. An audio enhancer with two methods: **Smooth**
(default; continuous harmonic generator) and **Spectral** (band replication), with upsampling of low-rate files,
de-essing and dither. It is this project's own processing, not Sony DSEE HX, and cannot recover lost detail. It was tuned
against measurements of synthetic narration and the owner's listening.
