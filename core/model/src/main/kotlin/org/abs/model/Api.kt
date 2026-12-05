package org.abs.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable data class ServerStatus(val serverVersion: String = "", val isInit: Boolean = true, val authMethods: List<String> = listOf("local"), val authFormData: AuthFormData? = null)
@Serializable data class AuthFormData(val authLoginCustomMessage: String? = null, val authOpenIDButtonText: String? = null, val authOpenIDAutoLaunch: Boolean = false)

@Serializable data class Permissions(
    val download: Boolean = false, val update: Boolean = false, val delete: Boolean = false, val upload: Boolean = false,
    val accessExplicitContent: Boolean = false, val createEreader: Boolean = false,
)
@Serializable data class Bookmark(val libraryItemId: String = "", val title: String = "", val time: Double = 0.0, val createdAt: Long = 0)
@Serializable data class MediaProgress(
    val id: String = "", val libraryItemId: String = "", val episodeId: String? = null, val duration: Double = 0.0,
    val progress: Double = 0.0, val currentTime: Double = 0.0, val isFinished: Boolean = false, val ebookLocation: String? = null,
    val ebookProgress: Double? = null, val lastUpdate: Long = 0, val startedAt: Long = 0, val finishedAt: Long? = null,
)
@Serializable data class User(
    val id: String, val username: String = "", val type: String = "user", val token: String? = null,
    val accessToken: String? = null, val refreshToken: String? = null, val permissions: Permissions = Permissions(),
    val mediaProgress: List<MediaProgress> = emptyList(), val bookmarks: List<Bookmark> = emptyList(),
)
@Serializable data class LoginResponse(val user: User, val userDefaultLibraryId: String? = null)

@Serializable data class Library(val id: String, val name: String = "", val mediaType: String = "book", val icon: String = "", val settings: LibrarySettings = LibrarySettings())
/** The server stores 1 for square covers and 0 for the taller book shape. */
@Serializable data class LibrarySettings(val coverAspectRatio: Int = 1) { val coverWidthPerHeight get() = if (coverAspectRatio == 0) 1f / 1.6f else 1f }
@Serializable data class LibrariesResponse(val libraries: List<Library> = emptyList())

@Serializable data class NamedRef(val id: String = "", val name: String = "", val sequence: String? = null)
@Serializable data class Metadata(
    val title: String? = null, val subtitle: String? = null, val authorName: String? = null, val author: String? = null,
    val narratorName: String? = null, val seriesName: String? = null, val authors: List<NamedRef> = emptyList(),
    val narrators: List<String> = emptyList(), val genres: List<String> = emptyList(), val publishedYear: String? = null,
    val publisher: String? = null, val description: String? = null, val language: String? = null,
    val explicit: Boolean = false, val abridged: Boolean = false, val feedUrl: String? = null,
    /** An array on expanded items, a single object on some collapsed ones. */
    val series: JsonElement? = null,
) { val displayAuthor: String get() = authorName ?: author ?: authors.joinToString { it.name } }

@Serializable data class FileMetadata(val filename: String = "", val ext: String = "", val size: Long = 0, val relPath: String = "")
@Serializable data class AudioTrack(
    val index: Int = 0, val ino: String = "", val duration: Double = 0.0, val startOffset: Double = 0.0, val title: String = "",
    val contentUrl: String = "", val mimeType: String = "", val metadata: FileMetadata? = null,
)
@Serializable data class EbookFile(val ino: String = "", val ebookFormat: String = "", val metadata: FileMetadata? = null)
@Serializable data class LibraryFile(val ino: String = "", val fileType: String = "", val isSupplementary: Boolean? = null, val metadata: FileMetadata? = null)
@Serializable data class Episode(
    val id: String, val libraryItemId: String = "", val title: String = "", val subtitle: String? = null, val description: String? = null,
    val season: String? = null, val episode: String? = null, val publishedAt: Long? = null, val duration: Double = 0.0,
    val size: Long = 0, val audioTrack: AudioTrack? = null, val chapters: List<Chapter> = emptyList(),
)
@Serializable data class Media(
    val metadata: Metadata = Metadata(), val coverPath: String? = null, val tags: List<String> = emptyList(),
    val numTracks: Int = 0, val numChapters: Int = 0, val numEpisodes: Int = 0, val duration: Double = 0.0, val size: Long = 0,
    val tracks: List<AudioTrack> = emptyList(), val chapters: List<Chapter> = emptyList(), val episodes: List<Episode> = emptyList(),
    val ebookFile: EbookFile? = null, val ebookFormat: String? = null,
)
@Serializable data class LibraryItem(
    val id: String, val libraryId: String = "", val mediaType: String = "book", val addedAt: Long = 0, val updatedAt: Long = 0,
    val isMissing: Boolean = false, val isInvalid: Boolean = false, val media: Media = Media(), val size: Long = 0,
    val libraryFiles: List<LibraryFile> = emptyList(), val userMediaProgress: MediaProgress? = null,
    val recentEpisode: Episode? = null, val numEpisodesIncomplete: Int? = null,
) {
    val title: String get() = media.metadata.title.orEmpty()
    val author: String get() = media.metadata.displayAuthor
    val hasAudio: Boolean get() = media.numTracks > 0 || media.tracks.isNotEmpty() || mediaType == "podcast"
    val hasEbook: Boolean get() = media.ebookFile != null || media.ebookFormat != null
}
@Serializable data class ItemsPage(val results: List<LibraryItem> = emptyList(), val total: Int = 0, val limit: Int = 0, val page: Int = 0)

@Serializable data class Shelf(val id: String, val label: String = "", val type: String = "book", val entities: List<JsonElement> = emptyList())

@Serializable data class Series(val id: String, val name: String = "", val description: String? = null, val books: List<LibraryItem> = emptyList())
@Serializable data class SeriesPage(val results: List<Series> = emptyList(), val total: Int = 0)
@Serializable data class Author(val id: String, val name: String = "", val description: String? = null, val imagePath: String? = null, val numBooks: Int = 0, val libraryItems: List<LibraryItem> = emptyList())
@Serializable data class AuthorsResponse(val authors: List<Author> = emptyList())
@Serializable data class BookCollection(val id: String, val name: String = "", val description: String? = null, val books: List<LibraryItem> = emptyList())
@Serializable data class CollectionsPage(val results: List<BookCollection> = emptyList(), val total: Int = 0)
@Serializable data class PlaylistEntry(val libraryItemId: String, val episodeId: String? = null, val libraryItem: LibraryItem? = null, val episode: Episode? = null)
@Serializable data class Playlist(val id: String, val libraryId: String = "", val name: String = "", val description: String? = null, val items: List<PlaylistEntry> = emptyList())
@Serializable data class PlaylistsPage(val results: List<Playlist> = emptyList(), val total: Int = 0)
@Serializable data class RecentEpisode(val id: String, val libraryItemId: String, val title: String = "", val publishedAt: Long? = null, val duration: Double = 0.0, val podcast: Media? = null)
@Serializable data class RecentEpisodes(val episodes: List<RecentEpisode> = emptyList(), val total: Int = 0)

@Serializable data class FilterData(
    val authors: List<NamedRef> = emptyList(), val genres: List<String> = emptyList(), val tags: List<String> = emptyList(),
    val series: List<NamedRef> = emptyList(), val narrators: List<String> = emptyList(), val languages: List<String> = emptyList(),
    val publishers: List<String> = emptyList(),
)

@Serializable data class SearchItem(val libraryItem: LibraryItem, val matchKey: String? = null)
@Serializable data class SearchSeries(val series: NamedRef, val books: List<LibraryItem> = emptyList())
@Serializable data class SearchName(val id: String = "", val name: String = "", val numBooks: Int = 0, val numItems: Int = 0)
@Serializable data class SearchResults(
    val book: List<SearchItem> = emptyList(), val podcast: List<SearchItem> = emptyList(), val episodes: List<SearchItem> = emptyList(),
    val series: List<SearchSeries> = emptyList(), val authors: List<SearchName> = emptyList(), val narrators: List<SearchName> = emptyList(),
    val tags: List<SearchName> = emptyList(),
)

@Serializable data class DeviceInfo(val deviceId: String, val manufacturer: String = "", val model: String = "", val sdkVersion: Int = 0, val clientName: String = "Abs Android", val clientVersion: String = "")
@Serializable data class PlayRequest(
    val deviceInfo: DeviceInfo, val supportedMimeTypes: List<String>, val mediaPlayer: String = "exo-player",
    val forceDirectPlay: Boolean = false, val forceTranscode: Boolean = false,
)
@Serializable data class PlaybackSession(
    val id: String, val libraryItemId: String = "", val episodeId: String? = null, val mediaType: String = "book",
    val displayTitle: String = "", val displayAuthor: String = "", val duration: Double = 0.0, val playMethod: Int = 0,
    val startTime: Double = 0.0, val currentTime: Double = 0.0, val startedAt: Long = 0, val updatedAt: Long = 0,
    val timeListening: Double = 0.0, val chapters: List<Chapter> = emptyList(), val audioTracks: List<AudioTrack> = emptyList(),
)
@Serializable data class SyncPayload(val currentTime: Double, val timeListened: Double, val duration: Double)
@Serializable data class LocalSession(
    val id: String, val libraryItemId: String, val episodeId: String? = null, val mediaType: String = "book",
    val displayTitle: String = "", val displayAuthor: String = "", val duration: Double, val playMethod: Int = 3,
    val startTime: Double, val currentTime: Double, val timeListening: Double, val startedAt: Long, val updatedAt: Long,
    val deviceInfo: DeviceInfo? = null,
)
@Serializable data class ProgressUpdate(
    val isFinished: Boolean? = null, val currentTime: Double? = null, val progress: Double? = null, val duration: Double? = null,
    val ebookLocation: String? = null, val ebookProgress: Double? = null, val lastUpdate: Long? = null,
)
@Serializable data class ListeningStats(
    val totalTime: Double = 0.0, val today: Double = 0.0, val days: Map<String, Double> = emptyMap(),
    val items: Map<String, JsonElement> = emptyMap(), val recentSessions: List<PlaybackSession> = emptyList(),
)
@Serializable data class YearStats(
    val totalListeningSessions: Int = 0, val totalListeningTime: Double = 0.0, val totalBookListeningTime: Double = 0.0,
    val numBooksFinished: Int = 0, val numBooksListened: Int = 0, val topAuthors: List<TimedName> = emptyList(),
    val topGenres: List<TimedGenre> = emptyList(),
)
@Serializable data class TimedName(val name: String = "", val time: Double = 0.0)
@Serializable data class TimedGenre(val genre: String = "", val time: Double = 0.0)
@Serializable data class PodcastSearchResult(val title: String = "", val artistName: String = "", val feedUrl: String? = null, val cover: String? = null, val id: Long = 0, val description: String? = null)
@Serializable data class RssFeedRequest(val serverAddress: String, val slug: String, val metadataDetails: RssDetails)
@Serializable data class RssDetails(val ownerName: String? = null, val ownerEmail: String? = null, val preventIndexing: Boolean = true)
