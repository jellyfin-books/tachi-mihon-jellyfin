package eu.kanade.tachiyomi.extension.all.jellyfinbooks

import okhttp3.HttpUrl.Companion.toHttpUrl
import java.net.URLEncoder
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale

private val newlineRegex = Regex("""\n""")
private val htmlBreakRegex = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
private val htmlTagRegex = Regex("""<[^>]*>""", RegexOption.IGNORE_CASE)
private val numberRegex = Regex("""\d+""")
private val chapterNumberPartRegex = Regex("""\d+""")

fun getAuthHeader(deviceInfo: DeviceInfo, token: String? = null): String {
    val params = arrayOf(
        "Client" to deviceInfo.clientName,
        "Version" to deviceInfo.version,
        "DeviceId" to deviceInfo.id,
        "Device" to deviceInfo.name,
        "Token" to token,
    )

    return params
        .filterNot { (_, value) -> value == null }
        .joinToString(
            separator = ", ",
            prefix = "MediaBrowser ",
        ) { (key, value) ->
            val encodedValue = value!!
                .trim()
                .replace(newlineRegex, " ")
                .let { URLEncoder.encode(it, "UTF-8") }

            """$key="$encodedValue""""
        }
}

fun String.getImageUrl(baseUrl: String, id: String, name: String = "Primary", index: Int? = null): String {
    return baseUrl.toHttpUrl().newBuilder().apply {
        addPathSegment("Items")
        addPathSegment(id)
        addPathSegment("Images")
        addPathSegment(name)
        index?.let { addPathSegment(it.toString()) }
        addQueryParameter("tag", this@getImageUrl)
    }.build().toString()
}

fun ItemDto.primaryImageUrl(baseUrl: String): String? {
    return imageTags["Primary"]?.getImageUrl(baseUrl, id)
        ?: parentPrimaryImageTag?.let { tag ->
            parentPrimaryImageItemId?.let { itemId -> tag.getImageUrl(baseUrl, itemId) }
        }
}

fun ItemDto.fileExtension(): String {
    val fromPath = path
        ?.substringAfterLast('\\', "")
        ?.substringAfterLast('/', "")
        ?.substringAfterLast('.', "")
        ?.takeIf { it.isNotBlank() && it.length <= 8 }

    val fromMediaSource = mediaSources
        .asSequence()
        .mapNotNull { it.path }
        .mapNotNull {
            it.substringAfterLast('\\', "")
                .substringAfterLast('/', "")
                .substringAfterLast('.', "")
                .takeIf { ext -> ext.isNotBlank() && ext.length <= 8 }
        }
        .firstOrNull()

    return (fromPath ?: fromMediaSource ?: container ?: "")
        .trimStart('.')
        .lowercase(Locale.ROOT)
}

fun ItemDto.readerFormat(): String = fileExtension().ifBlank { "cbz" }

fun ItemDto.fileBaseName(): String {
    val pathName = path
        ?.substringAfterLast('\\', "")
        ?.substringAfterLast('/', "")
        ?.substringBeforeLast('.', "")
        ?.takeIf { it.isNotBlank() }

    val mediaSourceName = mediaSources
        .asSequence()
        .mapNotNull { it.path }
        .map {
            it.substringAfterLast('\\', "")
                .substringAfterLast('/', "")
                .substringBeforeLast('.', "")
        }
        .firstOrNull { it.isNotBlank() }

    return pathName ?: mediaSourceName ?: name
}

fun ItemDto.authors(): String {
    return people
        .filter { it.type.equals("Author", ignoreCase = true) || it.type.equals("Writer", ignoreCase = true) }
        .map { it.name }
        .distinctBy { it.lowercase(Locale.ROOT) }
        .joinToString(", ")
}

fun ItemDto.artists(): String {
    val artistTypes = setOf("penciller", "inker", "letterer", "coverartist", "colorist", "colourist")
    return people
        .filter { it.type.lowercase(Locale.ROOT).replace(" ", "") in artistTypes }
        .map { it.name }
        .distinctBy { it.lowercase(Locale.ROOT) }
        .joinToString(", ")
}

fun htmlToText(input: String?): String? {
    return input
        ?.replace(htmlBreakRegex, "\n")
        ?.replace(htmlTagRegex, "")
        ?.trim()
        ?.takeIf { it.isNotBlank() }
}

fun parseDateSafe(date: String?): Long {
    if (date.isNullOrBlank()) return 0L

    val normalized = date.removeSuffix("Z")
    for (formatter in dateFormatters) {
        try {
            return formatter.parse(normalized)?.time ?: 0L
        } catch (_: ParseException) {
            continue
        }
    }

    return 0L
}

fun naturalSortKey(input: String): String {
    return numberRegex.replace(input.lowercase(Locale.ROOT)) { match ->
        match.value.padStart(12, '0')
    }
}

fun folderChapterSortKey(book: ItemDto): FolderChapterSortKey {
    return folderChapterSortKey(book, "")
}

fun folderChapterSortKey(book: ItemDto, folderTitle: String): FolderChapterSortKey {
    val title = book.name.trim()
    val folder = folderTitle.trim()
    if (folder.isNotBlank()) {
        val regex = Regex(
            """^\s*${Regex.escape(folder)}\s+([cv])([0-9]+(?:[.-][0-9]+)*)\s*$""",
            RegexOption.IGNORE_CASE,
        )
        val match = regex.matchEntire(title)
        if (match != null) {
            val type = match.groupValues[1].lowercase(Locale.ROOT)
            val numberText = match.groupValues[2]
            return when (type) {
                "c" -> FolderChapterSortKey(
                    numberText = numberText,
                    numberSortKey = chapterNumberSortKey(numberText),
                    naturalName = naturalSortKey(title),
                    displayPrefix = "Chapter",
                )
                "v" -> FolderChapterSortKey(
                    numberText = numberText,
                    numberSortKey = chapterNumberSortKey(numberText),
                    naturalName = naturalSortKey(title),
                    displayPrefix = "Volume",
                )
                else -> FolderChapterSortKey.other(title)
            }
        }
    }

    return FolderChapterSortKey.other(title)
}

private fun chapterNumberSortKey(numberText: String): String {
    return chapterNumberPartRegex.findAll(numberText)
        .joinToString(".") { it.value.padStart(12, '0') }
}

data class FolderChapterSortKey(
    val numberText: String,
    val numberSortKey: String,
    val naturalName: String,
    val displayPrefix: String? = null,
) {
    fun displayTitle(fallbackTitle: String): String {
        return if (displayPrefix == null) fallbackTitle else "$displayPrefix $numberText"
    }

    companion object {
        fun other(title: String): FolderChapterSortKey {
            return FolderChapterSortKey(
                numberText = "",
                numberSortKey = "",
                naturalName = naturalSortKey(title),
            )
        }
    }
}

private val dateFormatters = listOf(
    SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSSSSS", Locale.US),
    SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US),
    SimpleDateFormat("yyyy-MM-dd", Locale.US),
)
