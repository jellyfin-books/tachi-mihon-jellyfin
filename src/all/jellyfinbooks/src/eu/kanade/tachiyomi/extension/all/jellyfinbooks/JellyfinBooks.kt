package eu.kanade.tachiyomi.extension.all.jellyfinbooks

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.widget.Toast
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import eu.kanade.tachiyomi.extension.BuildConfig
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.UnmeteredSource
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.Filter.TriState.Companion.STATE_EXCLUDE
import eu.kanade.tachiyomi.source.model.Filter.TriState.Companion.STATE_IGNORE
import eu.kanade.tachiyomi.source.model.Filter.TriState.Companion.STATE_INCLUDE
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Dns
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import rx.Observable
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import kotlin.random.Random

@Suppress("OVERRIDE_DEPRECATION")
class JellyfinBooks(private val suffix: String = "1") : ConfigurableSource, UnmeteredSource, HttpSource() {
    private val app: Application by lazy { Injekt.get() }
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val deviceInfo by lazy { buildDeviceInfo() }
    private val archiveCache by lazy { ArchiveCache(app) }
    private val cbzExtractor = CbzPageExtractor()
    private val unsupportedExtractor = UnsupportedArchiveExtractor()
    private val extractors = listOf<ArchivePageExtractor>(cbzExtractor, unsupportedExtractor)

    val preferences: SharedPreferences by lazy {
        app.getSharedPreferences("source_$id", 0x0000)
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    override val id by lazy {
        val key = "jellyfin_books_$suffix/all/$versionId"
        val bytes = MessageDigest.getInstance("MD5").digest(key.toByteArray())
        (0..7).map { bytes[it].toLong() and 0xff shl 8 * (7 - it) }.reduce(Long::or) and Long.MAX_VALUE
    }

    override val name by lazy { preferences.displayName.ifBlank { defaultSourceName() } }
    override val lang = "all"
    override val supportsLatest = true
    override val baseUrl by lazy { preferences.hostUrl }

    override val client = network.client.newBuilder()
        .dns(Dns.SYSTEM)
        .addInterceptor { chain ->
            val requestWithAccept = chain.request().newBuilder()
                .addHeader("Accept", "application/json, application/octet-stream;q=0.9, image/*;q=0.8, */*;q=0.5")
                .build()

            if (requestWithAccept.url.encodedPath.endsWith("AuthenticateByName")) {
                return@addInterceptor chain.proceed(requestWithAccept)
            }

            val apiKey = preferences.apiKey
            if (apiKey.isBlank()) {
                throw IOException("Log in and select a Jellyfin book library in extension settings")
            }

            val authorizedRequest = requestWithAccept.newBuilder()
                .addHeader("Authorization", getAuthHeader(deviceInfo, apiKey))
                .build()

            if (authorizedRequest.url.queryParameter(PAGE_QUERY) != null) {
                return@addInterceptor interceptArchivePage(chain, authorizedRequest)
            }

            chain.proceed(authorizedRequest)
        }
        .build()

    private data class CacheEntry<T>(
        val data: T,
        val timestamp: Long = System.currentTimeMillis(),
    ) {
        fun valid(ttlMs: Long): Boolean = System.currentTimeMillis() - timestamp < ttlMs
    }

    private var bookCache: CacheEntry<List<ItemDto>>? = null
    private var folderCache: CacheEntry<List<ItemDto>>? = null
    private val folderBookCache = mutableMapOf<String, CacheEntry<List<ItemDto>>>()
    private var filterMeta = FilterMeta()

    // =============================== Feeds ===============================

    override suspend fun getPopularManga(page: Int): MangasPage = withContext(Dispatchers.IO) {
        checkPreferences()
        val folders = loadFolderEntries()
            .sortedBy { naturalSortKey(it.name) }

        folders.toMangasPage(page)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage = withContext(Dispatchers.IO) {
        checkPreferences()
        val folders = loadFolderEntries()
            .sortedByDescending { folder -> folderLatestDate(folder) }

        folders.toMangasPage(page)
    }

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage = withContext(Dispatchers.IO) {
        checkPreferences()
        val activeFilters = if (filters.isEmpty()) getFilterList() else filters
        val folders = applyFolderFilters(loadFolderEntries(), query, activeFilters)
        val sorted = sortFolders(folders, activeFilters)

        sorted.toMangasPage(page)
    }

    override fun fetchPopularManga(page: Int): Observable<MangasPage> =
        Observable.fromCallable { runBlocking { getPopularManga(page) } }

    override fun fetchLatestUpdates(page: Int): Observable<MangasPage> =
        Observable.fromCallable { runBlocking { getLatestUpdates(page) } }

    override fun fetchSearchManga(page: Int, query: String, filters: FilterList): Observable<MangasPage> =
        Observable.fromCallable { runBlocking { getSearchManga(page, query, filters) } }

    private fun List<ItemDto>.toMangasPage(page: Int): MangasPage {
        val start = (page - 1) * PAGE_SIZE
        val paged = drop(start).take(PAGE_SIZE).map { item ->
            folderToManga(item, books = item.booksForMetadata())
        }
        return MangasPage(paged, start + PAGE_SIZE < size)
    }

    // =============================== Details =============================

    override suspend fun getMangaDetails(manga: SManga): SManga = withContext(Dispatchers.IO) {
        checkPreferences()
        val itemId = manga.folderEntryId()
        val item = folderCache?.data?.firstOrNull { it.id == itemId } ?: loadItem(itemId)
        val books = if (item.isBook()) listOf(item) else loadFolderBooks(itemId)

        folderToManga(item, details = true, books = books)
    }

    override fun getMangaUrl(manga: SManga): String {
        val itemId = manga.folderEntryId()
        return when {
            itemId.isBlank() || baseUrl.isBlank() -> manga.url
            manga.url.startsWith(BOOK_ENTRY_URL_PREFIX) -> "$baseUrl/web/index.html#!/details?id=$itemId"
            else -> "$baseUrl/web/index.html#!/list?parentId=$itemId"
        }
    }

    override fun fetchMangaDetails(manga: SManga): Observable<SManga> =
        Observable.fromCallable { runBlocking { getMangaDetails(manga) } }

    private fun folderToManga(folder: ItemDto, details: Boolean = false, books: List<ItemDto> = emptyList()): SManga {
        val sortedBooks = books.sortedForChapters(folder.name)
        val metadataItems = (listOf(folder) + sortedBooks).distinctBy { it.id }
        val volumeCover = if (preferences.firstVolumeCover) {
            firstVolumeBook(folder.name, sortedBooks)?.primaryImageUrl(baseUrl)
        } else {
            null
        }
        val fallbackBookCover = sortedBooks.firstOrNull { it.primaryImageUrl(baseUrl) != null }?.primaryImageUrl(baseUrl)
        val firstBook = sortedBooks.firstOrNull()
        val people = metadataItems.flatMap { it.people }.distinctBy { "${it.type}:${it.name}".lowercase(Locale.ROOT) }
        val authors = metadataItems.joinToString(", ") { it.authors() }
            .split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .joinToString(", ")
            .ifBlank {
                people.filter { it.type.equals("Author", true) || it.type.equals("Writer", true) }
                    .joinToString(", ") { it.name }
            }
        val artists = metadataItems.joinToString(", ") { it.artists() }
            .split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .joinToString(", ")
            .ifBlank { authors }
        val genres = buildGenreString(metadataItems)

        return SManga.create().apply {
            url = if (folder.isBook()) {
                "$BOOK_ENTRY_URL_PREFIX${folder.id}"
            } else {
                "$FOLDER_URL_PREFIX${folder.id}"
            }
            title = folder.name
            thumbnail_url = volumeCover ?: folder.primaryImageUrl(baseUrl) ?: fallbackBookCover
            author = authors
            artist = artists
            genre = genres
            status = SManga.UNKNOWN

            if (details) {
                description = buildFolderDescription(folder, sortedBooks)
            } else {
                description = htmlToText(folder.overview)
                    ?: sortedBooks.firstNotNullOfOrNull { htmlToText(it.overview) }
                    ?: firstBook?.name
            }
        }
    }

    private fun buildFolderDescription(folder: ItemDto, books: List<ItemDto>): String {
        return htmlToText(folder.overview)
            ?: books.firstNotNullOfOrNull { htmlToText(it.overview) }
            ?: ""
    }

    // =============================== Chapters ============================

    override suspend fun getChapterList(manga: SManga): List<SChapter> = withContext(Dispatchers.IO) {
        checkPreferences()
        val itemId = manga.folderEntryId()
        val item = folderCache?.data?.firstOrNull { it.id == itemId } ?: loadItem(itemId)
        val books = if (item.isBook()) listOf(item) else loadFolderBooks(itemId)
        if (books.isEmpty()) {
            throw IOException("No Jellyfin book files were found inside folder '${manga.title}'")
        }

        books
            .sortedForChapters(manga.title)
            .mapIndexed { index, book -> bookToChapter(book, manga.title, index) }
    }

    override fun fetchChapterList(manga: SManga): Observable<List<SChapter>> =
        Observable.fromCallable { runBlocking { getChapterList(manga) } }

    override fun getChapterUrl(chapter: SChapter): String {
        val itemId = chapter.itemId()
        return if (itemId.isNotBlank() && baseUrl.isNotBlank()) {
            "$baseUrl/web/index.html#!/details?id=$itemId"
        } else {
            chapter.url
        }
    }

    private fun bookToChapter(book: ItemDto, folderTitle: String, sortIndex: Int): SChapter {
        val folderSortKey = folderChapterSortKey(book, folderTitle)
        val sourceTitle = book.name.ifBlank { book.fileBaseName() }
        val displayTitle = folderSortKey.displayTitle(sourceTitle)

        return SChapter.create().apply {
            name = displayTitle
            url = "/book/${book.id}"
            chapter_number = (sortIndex + 1).toFloat()
            date_upload = if (preferences.useReleaseDate) {
                parseDateSafe(book.premiereDate)
            } else {
                parseDateSafe(book.dateCreated)
            }
        }
    }

    private fun List<ItemDto>.sortedForChapters(): List<ItemDto> {
        return sortedForChapters("")
    }

    private fun List<ItemDto>.sortedForChapters(folderTitle: String): List<ItemDto> {
        return sortedWith(
            compareBy<ItemDto> { folderChapterSortKey(it, folderTitle).orderGroup(preferences.volumesBeforeChapters) }
                .thenByDescending { folderChapterSortKey(it, folderTitle).numberSortKey }
                .thenBy { folderChapterSortKey(it, folderTitle).naturalName }
                .thenByDescending { parseDateSafe(it.premiereDate ?: it.dateCreated) },
        )
    }

    private fun FolderChapterSortKey.orderGroup(volumesBeforeChapters: Boolean): Int {
        return when (displayPrefix) {
            "Chapter" -> if (volumesBeforeChapters) 2 else 0
            "Volume" -> if (volumesBeforeChapters) 0 else 2
            else -> 1
        }
    }

    private fun firstVolumeBook(folderTitle: String, books: List<ItemDto>): ItemDto? {
        return books
            .map { book -> book to folderChapterSortKey(book, folderTitle) }
            .filter { (_, sortKey) -> sortKey.displayPrefix == "Volume" && sortKey.numberSortKey.isNotBlank() }
            .minWithOrNull(
                compareBy<Pair<ItemDto, FolderChapterSortKey>> { (_, sortKey) -> sortKey.numberSortKey }
                    .thenBy { (_, sortKey) -> sortKey.naturalName },
            )
            ?.first
    }

    private fun clearDataCaches() {
        bookCache = null
        folderCache = null
        folderBookCache.clear()
    }

    // =============================== Pages ===============================

    override suspend fun getPageList(chapter: SChapter): List<Page> = withContext(Dispatchers.IO) {
        checkPreferences()
        val itemId = chapter.itemId()
        val book = loadBook(itemId)
        val format = book.readerFormat()

        if (!preferences.showUnsupportedFormats && format !in SUPPORTED_PAGE_FORMATS) {
            throw IOException("Unsupported format hidden by setting: $format")
        }

        val extractor = extractors.first { it.supports(format) }
        if (extractor !is CbzPageExtractor) {
            throw IOException(
                "Jellyfin exposes $format as a downloadable book file, but not as individual reader pages. " +
                    "CBZ/ZIP works now; CBR/CB7/CBT/PDF/EPUB have extractor hooks in ArchivePageExtractor for future support.",
            )
        }

        if (!archiveCache.isCached(itemId)) {
            toast(app, "Downloading Jellyfin archive before pages can load")
        }

        val archive = archiveCache.getOrDownload(itemId) {
            client.newCall(fileRequest(itemId)).execute()
        }
        val entries = runCatching { extractor.listPages(archive) }.getOrElse { error ->
            throw IOException(
                "Unable to read Jellyfin book '${book.name}' as ${format.uppercase(Locale.ROOT)}. " +
                    "Blank or missing Jellyfin format metadata is tried as CBZ/ZIP; if this file is CBR, PDF, EPUB, CBT, or CB7 it needs a future extractor. " +
                    error.message.orEmpty(),
                error,
            )
        }

        if (entries.isEmpty()) {
            throw IOException("No image pages were found inside this Jellyfin book archive")
        }

        entries.mapIndexed { index, entryName ->
            Page(index, imageUrl = pageImageUrl(itemId, entryName))
        }
    }

    override fun fetchPageList(chapter: SChapter): Observable<List<Page>> =
        Observable.fromCallable { runBlocking { getPageList(chapter) } }

    override fun imageUrlParse(response: Response): String = ""

    private fun interceptArchivePage(chain: okhttp3.Interceptor.Chain, request: Request): Response {
        val itemId = request.url.itemIdFromFileUrl()
        val entryName = Uri.decode(request.url.fragment ?: "")
        if (itemId.isBlank() || entryName.isBlank()) {
            throw IOException("Invalid Jellyfin archive page URL")
        }

        val fileUrl = request.url.newBuilder()
            .removeAllQueryParameters(PAGE_QUERY)
            .fragment(null)
            .build()
        val fileRequest = request.newBuilder().url(fileUrl).build()
        val archive = archiveCache.getOrDownload(itemId) { chain.proceed(fileRequest) }
        val data = cbzExtractor.readPage(archive, entryName)

        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(data.toResponseBody(contentTypeForEntry(entryName).toMediaTypeOrNull()))
            .build()
    }

    private fun fileRequest(itemId: String): Request {
        return GET(
            baseUrl.toHttpUrl().newBuilder().apply {
                addPathSegment("Items")
                addPathSegment(itemId)
                addPathSegment("File")
            }.build().toString(),
        )
    }

    private fun pageImageUrl(itemId: String, entryName: String): String {
        return baseUrl.toHttpUrl().newBuilder().apply {
            addPathSegment("Items")
            addPathSegment(itemId)
            addPathSegment("File")
            addQueryParameter(PAGE_QUERY, "1")
            fragment(Uri.encode(entryName))
        }.build().toString()
    }

    // =============================== Search Filters ======================

    private interface BookFilter {
        fun matches(book: ItemDto): Boolean
    }

    private class CheckboxFilter<T>(
        name: String,
        val id: T,
        state: Boolean = false,
    ) : Filter.CheckBox(name, state)

    private open class CheckboxListFilter<T>(
        name: String,
        values: List<CheckboxFilter<T>>,
        private val valueOf: (ItemDto) -> Collection<T>,
    ) : Filter.Group<CheckboxFilter<T>>(name, values), BookFilter {
        override fun matches(book: ItemDto): Boolean {
            val selected = state.filter { it.state }.map { it.id }
            if (selected.isEmpty()) return true

            val values = valueOf(book)
            return selected.any { selectedValue ->
                values.any { it.toString().equals(selectedValue.toString(), ignoreCase = true) }
            }
        }
    }

    private class GenreFilter(values: List<String>) : CheckboxListFilter<String>(
        "Genres",
        values.map { CheckboxFilter(it, it) },
        { it.genres },
    )

    private class TagFilter(values: List<String>) : CheckboxListFilter<String>(
        "Tags",
        values.map { CheckboxFilter(it, it) },
        { it.tags },
    )

    private class RatingFilter(values: List<String>) : CheckboxListFilter<String>(
        "Age ratings",
        values.map { CheckboxFilter(it, it) },
        { listOfNotNull(it.officialRating) },
    )

    private class YearFilter(values: List<Int>) : CheckboxListFilter<Int>(
        "Years",
        values.map { CheckboxFilter(it.toString(), it) },
        { listOfNotNull(it.productionYear) },
    )

    private class PublisherFilter(values: List<String>) : CheckboxListFilter<String>(
        "Publishers",
        values.map { CheckboxFilter(it, it) },
        { book -> book.studios.map { it.name } },
    )

    private class PeopleFilter(values: List<String>) : CheckboxListFilter<String>(
        "People",
        values.map { CheckboxFilter(it, it) },
        { book -> book.people.map { it.name } },
    )

    private class StateFilter(name: String) : Filter.TriState(name)

    private class ReadStateFilter :
        Filter.Group<Filter.TriState>(
            "Library state",
            listOf(
                StateFilter("Favorites"),
                StateFilter("Played"),
                StateFilter("Unplayed"),
                StateFilter("Resumable"),
            ),
        ),
        BookFilter {
        override fun matches(book: ItemDto): Boolean {
            val userData = book.userData ?: UserDataDto()
            val checks = listOf(
                userData.isFavorite,
                userData.played,
                !userData.played,
                userData.playbackPositionTicks > 0L && !userData.played,
            )

            return state.zip(checks).all { (filter, value) ->
                when (filter.state) {
                    STATE_INCLUDE -> value
                    STATE_EXCLUDE -> !value
                    STATE_IGNORE -> true
                    else -> true
                }
            }
        }
    }

    private class SortFilter : Filter.Sort(
        "Sort by",
        SORT_OPTIONS.map { it.label }.toTypedArray(),
        Selection(0, true),
    ) {
        data class Option(val label: String, val key: String)

        companion object {
            val SORT_OPTIONS = listOf(
                Option("Folder name", "name"),
                Option("Latest added", "added"),
                Option("Release date", "release"),
                Option("First volume/chapter", "issue"),
                Option("Community rating", "rating"),
                Option("Random", "random"),
            )
        }
    }

    override fun getFilterList(): FilterList {
        scope.launch {
            runCatching { loadAllBooks() }
                .onFailure { Log.w(LOG_TAG, "Unable to refresh Jellyfin book filter metadata", it) }
        }

        return FilterList(
            Filter.Header("Browse uses Jellyfin folder view. Folder metadata falls back to child books when Jellyfin leaves folder metadata empty."),
            SortFilter(),
            ReadStateFilter(),
            Filter.Separator(),
            Filter.Header("Server-side smart filters, Want-to-Read, and reading lists do not have Jellyfin book API equivalents yet."),
            Filter.Separator(),
            GenreFilter(filterMeta.genres),
            TagFilter(filterMeta.tags),
            RatingFilter(filterMeta.officialRatings),
            YearFilter(filterMeta.years),
            PublisherFilter(filterMeta.publishers),
            PeopleFilter(filterMeta.people),
        )
    }

    private fun applyFolderFilters(folders: List<ItemDto>, query: String, filters: FilterList): List<ItemDto> {
        val queryText = query.trim().lowercase(Locale.ROOT)
        val bookFilters = filters.filterIsInstance<BookFilter>()

        return folders
            .asSequence()
            .filter { folder ->
                val books = folder.booksForMetadata()
                val searchableItems = (listOf(folder) + books).distinctBy { it.id }

                queryText.isBlank() || searchableItems.any { item ->
                    listOf(
                        item.name,
                        item.fileBaseName(),
                        item.seriesName.orEmpty(),
                        item.originalTitle.orEmpty(),
                        item.sortName.orEmpty(),
                        item.genres.joinToString(" "),
                        item.tags.joinToString(" "),
                        item.people.joinToString(" ") { it.name },
                    ).any { it.lowercase(Locale.ROOT).contains(queryText) }
                }
            }
            .filter { folder ->
                if (bookFilters.isEmpty()) return@filter true
                val books = folder.booksForMetadata()
                books.any { book -> bookFilters.all { it.matches(book) } }
            }
            .toList()
    }

    private fun sortFolders(folders: List<ItemDto>, filters: FilterList): List<ItemDto> {
        val sort = filters.filterIsInstance<SortFilter>().firstOrNull()?.state
        val sorted = when (SortFilter.SORT_OPTIONS.getOrNull(sort?.index ?: 0)?.key) {
            "added" -> folders.sortedByDescending(::folderLatestDate)
            "release" -> folders.sortedByDescending { folder -> folder.booksForMetadata().maxOfOrNull { parseDateSafe(it.premiereDate) } ?: 0L }
            "issue" -> folders.sortedWith(
                compareBy<ItemDto> { folder -> firstFolderChapterSortKey(folder).orderGroup(preferences.volumesBeforeChapters) }
                    .thenByDescending { folder -> firstFolderChapterSortKey(folder).numberSortKey }
                    .thenBy { folder -> firstFolderChapterSortKey(folder).naturalName },
            )
            "rating" -> folders.sortedByDescending { folder -> folder.booksForMetadata().mapNotNull { it.communityRating }.maxOrNull() ?: folder.communityRating ?: 0f }
            "random" -> folders.shuffled(Random(0))
            else -> folders.sortedBy { naturalSortKey(it.name) }
        }

        return if (sort?.ascending == false) sorted.asReversed() else sorted
    }

    // =============================== Jellyfin API ========================

    private fun loadFolderEntries(force: Boolean = false): List<ItemDto> {
        val cached = folderCache
        if (!force && cached != null && cached.valid(CACHE_TTL)) {
            return cached.data
        }

        checkPreferences()

        val folders = mutableListOf<ItemDto>()
        var startIndex = 0
        var total = Int.MAX_VALUE
        while (startIndex < total) {
            val page = client.newCall(GET(folderEntriesUrl(startIndex, FETCH_LIMIT).toString()))
                .execute()
                .parseAs<ItemListDto>()

            folders += page.items.filter { it.isFolder || it.isBook() }
            total = page.totalRecordCount
            startIndex += FETCH_LIMIT

            if (page.items.isEmpty()) break
        }

        val visibleFolders = folders
            .filter { item ->
                item.isFolder || preferences.showUnsupportedFormats || item.readerFormat() in SUPPORTED_PAGE_FORMATS
            }
            .filter { item ->
                item.isFolder || item.isBook()
            }

        folderCache = CacheEntry(visibleFolders)
        return visibleFolders
    }

    private fun ItemDto.booksForMetadata(): List<ItemDto> {
        return if (isBook()) {
            listOf(this)
        } else {
            loadFolderBooks(id)
        }
    }

    private fun loadFolderBooks(folderId: String, force: Boolean = false): List<ItemDto> {
        val cached = folderBookCache[folderId]
        if (!force && cached != null && cached.valid(CACHE_TTL)) {
            return cached.data
        }

        checkPreferences()

        val books = mutableListOf<ItemDto>()
        var startIndex = 0
        var total = Int.MAX_VALUE
        while (startIndex < total) {
            val page = client.newCall(GET(folderBooksUrl(folderId, startIndex, FETCH_LIMIT).toString()))
                .execute()
                .parseAs<ItemListDto>()

            books += page.items.filter { it.isBook() }
            total = page.totalRecordCount
            startIndex += FETCH_LIMIT

            if (page.items.isEmpty()) break
        }

        val visibleBooks = if (preferences.showUnsupportedFormats) {
            books
        } else {
            books.filter { it.readerFormat() in SUPPORTED_PAGE_FORMATS }
        }

        folderBookCache[folderId] = CacheEntry(visibleBooks)
        return visibleBooks
    }

    private suspend fun loadAllBooks(force: Boolean = false): List<ItemDto> = withContext(Dispatchers.IO) {
        val cached = bookCache
        if (!force && cached != null && cached.valid(CACHE_TTL)) {
            return@withContext cached.data
        }

        checkPreferences()

        val books = mutableListOf<ItemDto>()
        var startIndex = 0
        var total = Int.MAX_VALUE
        while (startIndex < total) {
            val page = client.newCall(GET(folderBooksUrl(preferences.selectedLibrary, startIndex, FETCH_LIMIT).toString()))
                .execute()
                .parseAs<ItemListDto>()

            books += page.items.filter { it.type.equals("Book", ignoreCase = true) }
            total = page.totalRecordCount
            startIndex += FETCH_LIMIT

            if (page.items.isEmpty()) break
        }

        val visibleBooks = if (preferences.showUnsupportedFormats) {
            books
        } else {
            books.filter { it.readerFormat() in SUPPORTED_PAGE_FORMATS }
        }

        bookCache = CacheEntry(visibleBooks)
        filterMeta = visibleBooks.toFilterMeta()
        visibleBooks
    }

    private fun loadBook(itemId: String): ItemDto {
        bookCache?.data?.firstOrNull { it.id == itemId }?.let { return it }
        folderBookCache.values.firstNotNullOfOrNull { cache -> cache.data.firstOrNull { it.id == itemId } }?.let { return it }

        return loadItem(itemId)
    }

    private fun loadItem(itemId: String): ItemDto {
        return client.newCall(GET(itemDetailsUrl(itemId).toString()))
            .execute()
            .parseAs()
    }

    private fun folderEntriesUrl(startIndex: Int, limit: Int): HttpUrl {
        return baseUrl.toHttpUrl().newBuilder().apply {
            addPathSegment("Users")
            addPathSegment(preferences.userId)
            addPathSegment("Items")
            addQueryParameter("ParentId", preferences.selectedLibrary)
            addQueryParameter("Recursive", "false")
            addQueryParameter("StartIndex", startIndex.toString())
            addQueryParameter("Limit", limit.toString())
            addQueryParameter("Fields", ITEM_FIELDS)
            addQueryParameter("EnableUserData", "true")
            addQueryParameter("ImageTypeLimit", "1")
            addQueryParameter("EnableImageTypes", "Primary")
            addQueryParameter("SortBy", "SortName")
            addQueryParameter("SortOrder", "Ascending")
        }.build()
    }

    private fun folderBooksUrl(parentId: String, startIndex: Int, limit: Int): HttpUrl {
        return baseUrl.toHttpUrl().newBuilder().apply {
            addPathSegment("Users")
            addPathSegment(preferences.userId)
            addPathSegment("Items")
            addQueryParameter("ParentId", parentId)
            addQueryParameter("Recursive", "true")
            addQueryParameter("IncludeItemTypes", "Book")
            addQueryParameter("StartIndex", startIndex.toString())
            addQueryParameter("Limit", limit.toString())
            addQueryParameter("Fields", ITEM_FIELDS)
            addQueryParameter("EnableUserData", "true")
            addQueryParameter("ImageTypeLimit", "1")
            addQueryParameter("EnableImageTypes", "Primary")
            addQueryParameter("SortBy", "SortName")
            addQueryParameter("SortOrder", "Ascending")
        }.build()
    }

    private fun itemDetailsUrl(itemId: String): HttpUrl {
        return baseUrl.toHttpUrl().newBuilder().apply {
            addPathSegment("Users")
            addPathSegment(preferences.userId)
            addPathSegment("Items")
            addPathSegment(itemId)
            addQueryParameter("Fields", ITEM_FIELDS)
            addQueryParameter("EnableUserData", "true")
            addQueryParameter("ImageTypeLimit", "1")
            addQueryParameter("EnableImageTypes", "Primary")
        }.build()
    }

    private fun folderLatestDate(folder: ItemDto): Long {
        return folder.booksForMetadata().maxOfOrNull {
            parseDateSafe(it.dateCreated)
        } ?: parseDateSafe(folder.dateCreated)
    }

    private fun firstFolderChapterSortKey(folder: ItemDto): FolderChapterSortKey {
        return folder.booksForMetadata()
            .sortedForChapters(folder.name)
            .firstOrNull()
            ?.let { folderChapterSortKey(it, folder.name) }
            ?: FolderChapterSortKey.other(folder.name)
    }

    private fun ItemDto.isBook(): Boolean = type.equals("Book", ignoreCase = true)

    private fun SManga.folderEntryId(): String {
        return when {
            url.startsWith(FOLDER_URL_PREFIX) -> url.removePrefix(FOLDER_URL_PREFIX)
            url.startsWith(BOOK_ENTRY_URL_PREFIX) -> url.removePrefix(BOOK_ENTRY_URL_PREFIX)
            else -> url.substringAfterLast("/")
        }.substringBefore("?")
    }

    private fun buildSeries(books: List<ItemDto>): List<BookSeries> {
        return books
            .groupBy { it.seriesKey() }
            .map { (key, group) ->
                val title = group.firstNotNullOfOrNull { it.seriesName?.takeIf(String::isNotBlank) }
                    ?: group.first().name

                BookSeries(key, title, group.sortedForChapters())
            }
    }

    private suspend fun findSeries(url: String): BookSeries {
        val key = url.substringAfter("/series/").let(Uri::decode)
        return buildSeries(loadAllBooks()).firstOrNull { it.key == key }
            ?: throw IOException("Jellyfin series is not in the selected library anymore")
    }

    private fun ItemDto.seriesKey(): String {
        return seriesName
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.lowercase(Locale.ROOT)
            ?.let { "series:$it" }
            ?: "book:$id"
    }

    private fun SChapter.itemId(): String = url.substringAfter("/book/").substringBefore("?")
    private fun SManga.seriesKey(): String = url.substringAfter("/series/").let(Uri::decode)

    private inline fun <reified T> Response.parseAs(): T =
        use {
            val body = it.body.string()
            val requestLabel = "${it.request.method} ${it.request.url}"
            if (!it.isSuccessful) {
                throw IOException(
                    "Jellyfin HTTP ${it.code} ${it.message} for $requestLabel" +
                        body.toDebugBodySuffix(),
                )
            }

            if (body.isBlank()) {
                throw IOException("Jellyfin returned an empty response for $requestLabel")
            }

            runCatching { json.decodeFromString<T>(body) }
                .getOrElse { error ->
                    throw IOException(
                        "Jellyfin returned JSON this extension could not parse for $requestLabel" +
                            body.toDebugBodySuffix(),
                        error,
                    )
                }
        }

    private fun String.toDebugBodySuffix(maxLength: Int = 500): String {
        val compact = replace(Regex("""\s+"""), " ").trim()
        if (compact.isBlank()) return ""

        val snippet = if (compact.length <= maxLength) compact else compact.take(maxLength) + "..."
        return ". Response body: $snippet"
    }

    private fun List<ItemDto>.toFilterMeta(): FilterMeta {
        fun List<String>.cleanValues(limit: Int = 200): List<String> = map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .sortedBy { it.lowercase(Locale.ROOT) }
            .take(limit)

        return FilterMeta(
            genres = flatMap { it.genres }.cleanValues(),
            tags = flatMap { it.tags }.cleanValues(),
            officialRatings = mapNotNull { it.officialRating }.cleanValues(),
            years = mapNotNull { it.productionYear }.distinct().sortedDescending().take(150),
            publishers = flatMap { it.studios.map(NameGuidPairDto::name) }.cleanValues(),
            people = flatMap { it.people.map(PersonDto::name) }.cleanValues(),
        )
    }

    // =============================== Login / Preferences =================

    private fun authenticate(username: String, password: String): LoginDto {
        val headers = Headers.headersOf("Authorization", getAuthHeader(deviceInfo))
        val body = buildJsonObject {
            put("Username", username)
            put("Pw", password)
        }.toString().toRequestBody(JSON_MEDIA_TYPE)

        return client.newCall(POST("${preferences.hostUrl}/Users/AuthenticateByName", headers, body))
            .execute()
            .parseAs()
    }

    private fun refreshLibraries(loginDto: LoginDto): List<LibraryDto> {
        val url = preferences.hostUrl.toHttpUrl().newBuilder().apply {
            addPathSegment("Users")
            addPathSegment(loginDto.sessionInfo.userId)
            addPathSegment("Items")
        }.build().toString()

        return client.newCall(GET(url))
            .execute()
            .parseAs<ItemListDto>()
            .items
            .filter { it.collectionType.equals("books", ignoreCase = true) }
            .map { LibraryDto(it.id, it.name) }
    }

    private fun logIn(context: Context, libraryPref: ListPreference) {
        if (preferences.hostUrl.isBlank() || preferences.username.isBlank() || preferences.password.isBlank()) {
            toast(context, "Enter address, username, and password first")
            return
        }

        libraryPref.setEnabled(false)
        libraryPref.summary = "Logging in..."

        scope.launch {
            runCatching {
                val login = runCatching {
                    authenticate(preferences.username, preferences.password)
                }.getOrElse { error ->
                    throw IOException("Authentication failed: ${error.message}", error)
                }

                if (login.accessToken.isBlank()) {
                    throw IOException("Authentication failed: Jellyfin did not return an access token")
                }
                if (login.sessionInfo.userId.isBlank()) {
                    throw IOException("Authentication failed: Jellyfin did not return a user id")
                }

                preferences.userId = login.sessionInfo.userId
                preferences.apiKey = login.accessToken

                val libraries = runCatching {
                    refreshLibraries(login)
                }.getOrElse { error ->
                    throw IOException("Library discovery failed after authentication: ${error.message}", error)
                }
                if (libraries.isEmpty()) {
                    throw IOException("Library discovery failed: no Jellyfin libraries with CollectionType=books were found for this user")
                }

                preferences.libraryList = json.encodeToString(libraries)
                clearDataCaches()

                postToMain {
                    updateLibraryPreference(libraryPref, libraries)
                    toast(context, "Jellyfin login successful")
                }
            }.onFailure { error ->
                Log.e(LOG_TAG, "Jellyfin login failed", error)
                clearLogin()
                postToMain {
                    libraryPref.setEnabled(false)
                    libraryPref.summary = "Login failed: ${error.message}"
                    toast(context, "Jellyfin login failed: ${error.message}")
                }
            }
        }
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        if (preferences.getString(CUSTOM_SOURCE_NAME_PREF, null) == suffix) {
            preferences.edit().remove(CUSTOM_SOURCE_NAME_PREF).apply()
        }

        if (suffix == "1") {
            ListPreference(screen.context).apply {
                key = EXTRA_SOURCES_COUNT_KEY
                title = "Number of Jellyfin Books sources"
                summary = "Create separate sources for different Jellyfin servers, users, or libraries. Restart Mihon after changing."
                entries = EXTRA_SOURCES_ENTRIES.toTypedArray()
                entryValues = EXTRA_SOURCES_ENTRIES.toTypedArray()
                setDefaultValue(EXTRA_SOURCES_COUNT_DEFAULT)
            }.also(screen::addPreference)
        }

        editTextPreference(
            screen = screen,
            key = CUSTOM_SOURCE_NAME_PREF,
            title = "Source display name",
            summary = "Shown in Mihon after restart",
            default = defaultSourceName(),
            restartToast = true,
        )

        editTextPreference(
            screen = screen,
            key = HOST_URL_PREF,
            title = "Jellyfin address",
            summary = "Example: https://jellyfin.example.com",
            default = "",
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            validator = { value -> value.toHttpUrlOrNull() != null && !value.endsWith("/") },
            onChanged = { clearLogin() },
        )

        editTextPreference(
            screen = screen,
            key = USERNAME_PREF,
            title = "Username",
            summary = "Jellyfin account username",
            default = "",
            onChanged = { clearLogin() },
        )

        editTextPreference(
            screen = screen,
            key = PASSWORD_PREF,
            title = "Password",
            summary = "Jellyfin account password",
            default = "",
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            onChanged = { clearLogin() },
        )

        val libraries = preferences.libraryListDecoded()
        val libraryPref = ListPreference(screen.context).apply {
            key = LIBRARY_PREF
            title = "Book library"
            setDefaultValue("")
            setEnabled(preferences.apiKey.isNotBlank() && libraries.isNotEmpty())
            setOnPreferenceChangeListener { _, newValue ->
                preferences.selectedLibrary = newValue.toString()
                preferences.libraryName = libraries.firstOrNull { it.id == newValue }?.name.orEmpty()
                clearDataCaches()
                true
            }
        }
        updateLibraryPreference(libraryPref, libraries)

        SwitchPreferenceCompat(screen.context).apply {
            key = "login_refresh"
            title = "Log in / refresh libraries"
            summary = "Authenticate and reload Jellyfin book libraries"
            setOnPreferenceClickListener {
                logIn(screen.context, libraryPref)
                true
            }
        }.also(screen::addPreference)

        screen.addPreference(libraryPref)

        SwitchPreferenceCompat(screen.context).apply {
            key = VOLUMES_BEFORE_CHAPTERS_PREF
            title = "Show volumes before chapters"
            summaryOn = "Folder chapters are ordered as volumes, other books, chapters"
            summaryOff = "Folder chapters are ordered as chapters, other books, volumes"
            setDefaultValue(VOLUMES_BEFORE_CHAPTERS_DEFAULT)
        }.also(screen::addPreference)

        SwitchPreferenceCompat(screen.context).apply {
            key = FIRST_VOLUME_COVER_PREF
            title = "Use first volume as cover"
            summaryOn = "If a folder has a recognized volume title, use the lowest volume number as the cover"
            summaryOff = "Use the Jellyfin folder image when available"
            setDefaultValue(FIRST_VOLUME_COVER_DEFAULT)
            setOnPreferenceChangeListener { _, _ ->
                clearDataCaches()
                true
            }
        }.also(screen::addPreference)

        SwitchPreferenceCompat(screen.context).apply {
            key = RELEASE_DATE_PREF
            title = "Use release date for chapters"
            summaryOn = "Chapter date uses ComicInfo/OPF release date when available"
            summaryOff = "Chapter date uses Jellyfin date added"
            setDefaultValue(RELEASE_DATE_DEFAULT)
        }.also(screen::addPreference)

        SwitchPreferenceCompat(screen.context).apply {
            key = SHOW_UNSUPPORTED_PREF
            title = "Show future/unsupported formats"
            summaryOn = "Show CBR, CB7, CBT, PDF, EPUB items; opening them explains current extractor status"
            summaryOff = "Only show CBZ/ZIP archives that the extension can read today"
            setDefaultValue(SHOW_UNSUPPORTED_DEFAULT)
            setOnPreferenceChangeListener { _, _ ->
                clearDataCaches()
                true
            }
        }.also(screen::addPreference)
    }

    private fun editTextPreference(
        screen: PreferenceScreen,
        key: String,
        title: String,
        summary: String,
        default: String,
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        restartToast: Boolean = false,
        validator: (String) -> Boolean = { true },
        onChanged: () -> Unit = {},
    ) {
        EditTextPreference(screen.context).apply {
            this.key = key
            this.title = title
            this.summary = preferences.getString(key, default)?.ifBlank { summary }
            setDefaultValue(default)
            dialogTitle = title
            setOnBindEditTextListener { editText ->
                editText.inputType = inputType
            }
            setOnPreferenceChangeListener { _, newValue ->
                val value = newValue.toString().trim().removeSuffix("/")
                if (!validator(value)) {
                    toast(screen.context, "Invalid value")
                    return@setOnPreferenceChangeListener false
                }

                val result = preferences.edit().putString(key, value).commit()
                onChanged()
                if (restartToast) {
                    toast(screen.context, "Restart Mihon to apply this source name")
                }
                result
            }
        }.also(screen::addPreference)
    }

    private fun updateLibraryPreference(pref: ListPreference, libraries: List<LibraryDto>) {
        pref.entries = libraries.map { it.name }.toTypedArray()
        pref.entryValues = libraries.map { it.id }.toTypedArray()
        pref.setEnabled(preferences.apiKey.isNotBlank() && libraries.isNotEmpty())
        pref.summary = when {
            preferences.apiKey.isBlank() -> "Log in first"
            libraries.isEmpty() -> "No book libraries loaded"
            preferences.selectedLibrary.isBlank() -> "Select a Jellyfin book library"
            else -> "Selected: ${libraries.firstOrNull { it.id == preferences.selectedLibrary }?.name ?: preferences.selectedLibrary}"
        }
    }

    private fun clearLogin() {
        preferences.apiKey = ""
        preferences.userId = ""
        preferences.selectedLibrary = ""
        preferences.libraryName = ""
        preferences.libraryList = "[]"
        clearDataCaches()
    }

    private fun toast(context: Context, message: String) {
        postToMain {
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun postToMain(block: () -> Unit) {
        try {
            Handler(Looper.getMainLooper()).post(block)
        } catch (error: RuntimeException) {
            Log.w(LOG_TAG, "Unable to post Android UI work", error)
        }
    }

    private fun checkPreferences() {
        when {
            baseUrl.isBlank() -> throw IOException("Set Jellyfin address in extension settings")
            preferences.apiKey.isBlank() -> throw IOException("Log in in extension settings")
            preferences.selectedLibrary.isBlank() -> throw IOException("Select a Jellyfin book library in extension settings")
        }
    }

    private fun buildGenreString(books: List<ItemDto>): String {
        return books
            .flatMap { it.genres }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .sorted()
            .joinToString(", ")
    }

    private fun defaultSourceName(): String {
        return if (suffix == "1") {
            SOURCE_DISPLAY_NAME
        } else {
            "$SOURCE_DISPLAY_NAME $suffix"
        }
    }

    private fun HttpUrl.itemIdFromFileUrl(): String {
        val segments = pathSegments
        val itemsIndex = segments.indexOf("Items")
        return segments.getOrNull(itemsIndex + 1).orEmpty()
    }

    private fun buildDeviceInfo(): DeviceInfo {
        val id = preferences.getString(DEVICE_ID_PREF, "")!!.ifEmpty {
            randomString().also {
                preferences.edit().putString(DEVICE_ID_PREF, it).apply()
            }
        }

        return DeviceInfo(
            clientName = "tachi-mihon-jellyfin",
            version = BuildConfig.VERSION_NAME,
            id = id,
            name = app.deviceName(),
        )
    }

    private fun Application.deviceName(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
            val name = Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME)
            if (!name.isNullOrBlank()) return name
        }

        val manufacturer = Build.MANUFACTURER
        val model = Build.MODEL
        return if (model.startsWith(manufacturer, ignoreCase = true) || manufacturer.isBlank()) {
            model
        } else {
            "$manufacturer $model"
        }
    }

    private fun randomString(length: Int = 16): String {
        val chars = ('a'..'z') + ('0'..'9')
        return buildString(length) {
            repeat(length) { append(chars.random()) }
        }
    }

    // The Rx/suspend entry points above do the real work because folder entries need
    // additional child metadata before they can be mapped into Mihon models.
    override fun popularMangaRequest(page: Int): Request = throw IOException(LEGACY_PATH_ERROR)
    override fun latestUpdatesRequest(page: Int): Request = throw IOException(LEGACY_PATH_ERROR)
    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request = throw IOException(LEGACY_PATH_ERROR)
    override fun mangaDetailsRequest(manga: SManga): Request = throw IOException(LEGACY_PATH_ERROR)
    override fun chapterListRequest(manga: SManga): Request = throw IOException(LEGACY_PATH_ERROR)
    override fun pageListRequest(chapter: SChapter): Request = throw IOException(LEGACY_PATH_ERROR)
    override fun popularMangaParse(response: Response): MangasPage = throw IOException(LEGACY_PATH_ERROR)
    override fun latestUpdatesParse(response: Response): MangasPage = throw IOException(LEGACY_PATH_ERROR)
    override fun searchMangaParse(response: Response): MangasPage = throw IOException(LEGACY_PATH_ERROR)
    override fun mangaDetailsParse(response: Response): SManga = throw IOException(LEGACY_PATH_ERROR)
    override fun chapterListParse(response: Response): List<SChapter> = throw IOException(LEGACY_PATH_ERROR)
    override fun pageListParse(response: Response): List<Page> = throw IOException(LEGACY_PATH_ERROR)

    companion object {
        private const val LOG_TAG = "JellyfinBooks"
        private const val SOURCE_DISPLAY_NAME = "Jellyfin Books"
        private const val PAGE_SIZE = 20
        private const val FETCH_LIMIT = 200
        private const val CACHE_TTL = 10L * 60L * 1000L
        private const val PAGE_QUERY = "jellyfinBookPage"
        private const val LEGACY_PATH_ERROR = "Unexpected Mihon legacy request/parse path. The extension uses direct folder-aware fetch methods."
        private const val FOLDER_URL_PREFIX = "/folder/"
        private const val BOOK_ENTRY_URL_PREFIX = "/book-entry/"
        private const val ITEM_FIELDS = "Overview,Genres,People,Studios,ProviderIds,Path,MediaSources,DateCreated,SortName,PrimaryImageAspectRatio,Tags,ParentId"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaTypeOrNull()
        private val SUPPORTED_PAGE_FORMATS = setOf("cbz", "zip")

        const val EXTRA_SOURCES_COUNT_KEY = "extraSourcesCount"
        const val EXTRA_SOURCES_COUNT_DEFAULT = "3"
        private val EXTRA_SOURCES_ENTRIES = (1..10).map { it.toString() }

        private const val CUSTOM_SOURCE_NAME_PREF = "customSourceName"
        private const val HOST_URL_PREF = "hostUrl"
        private const val USERNAME_PREF = "username"
        private const val PASSWORD_PREF = "password"
        private const val API_KEY_PREF = "apiKey"
        private const val USER_ID_PREF = "userId"
        private const val LIBRARY_PREF = "libraryId"
        private const val LIBRARY_NAME_PREF = "libraryName"
        private const val LIBRARY_LIST_PREF = "libraryList"
        private const val DEVICE_ID_PREF = "deviceId"

        private const val VOLUMES_BEFORE_CHAPTERS_PREF = "volumesBeforeChapters"
        private const val VOLUMES_BEFORE_CHAPTERS_DEFAULT = false
        private const val FIRST_VOLUME_COVER_PREF = "firstVolumeCover"
        private const val FIRST_VOLUME_COVER_DEFAULT = false
        private const val RELEASE_DATE_PREF = "releaseDate"
        private const val RELEASE_DATE_DEFAULT = false
        private const val SHOW_UNSUPPORTED_PREF = "showUnsupportedFormats"
        private const val SHOW_UNSUPPORTED_DEFAULT = true
    }

    private val SharedPreferences.displayName: String
        get() = getString(CUSTOM_SOURCE_NAME_PREF, null)
            ?.takeUnless { it.isBlank() || it == suffix }
            ?: defaultSourceName()
    private val SharedPreferences.hostUrl: String
        get() = getString(HOST_URL_PREF, "") ?: ""
    private val SharedPreferences.username: String
        get() = getString(USERNAME_PREF, "") ?: ""
    private val SharedPreferences.password: String
        get() = getString(PASSWORD_PREF, "") ?: ""
    private var SharedPreferences.apiKey: String
        get() = getString(API_KEY_PREF, "") ?: ""
        set(value) = edit().putString(API_KEY_PREF, value).apply()
    private var SharedPreferences.userId: String
        get() = getString(USER_ID_PREF, "") ?: ""
        set(value) = edit().putString(USER_ID_PREF, value).apply()
    private var SharedPreferences.selectedLibrary: String
        get() = getString(LIBRARY_PREF, "") ?: ""
        set(value) = edit().putString(LIBRARY_PREF, value).apply()
    private var SharedPreferences.libraryName: String
        get() = getString(LIBRARY_NAME_PREF, "") ?: ""
        set(value) = edit().putString(LIBRARY_NAME_PREF, value).apply()
    private var SharedPreferences.libraryList: String
        get() = getString(LIBRARY_LIST_PREF, "[]") ?: "[]"
        set(value) = edit().putString(LIBRARY_LIST_PREF, value).apply()
    private val SharedPreferences.volumesBeforeChapters: Boolean
        get() = getBoolean(VOLUMES_BEFORE_CHAPTERS_PREF, VOLUMES_BEFORE_CHAPTERS_DEFAULT)
    private val SharedPreferences.firstVolumeCover: Boolean
        get() = getBoolean(FIRST_VOLUME_COVER_PREF, FIRST_VOLUME_COVER_DEFAULT)
    private val SharedPreferences.useReleaseDate: Boolean
        get() = getBoolean(RELEASE_DATE_PREF, RELEASE_DATE_DEFAULT)
    private val SharedPreferences.showUnsupportedFormats: Boolean
        get() = getBoolean(SHOW_UNSUPPORTED_PREF, SHOW_UNSUPPORTED_DEFAULT)

    private fun SharedPreferences.libraryListDecoded(): List<LibraryDto> {
        return runCatching { json.decodeFromString<List<LibraryDto>>(libraryList) }.getOrDefault(emptyList())
    }
}
