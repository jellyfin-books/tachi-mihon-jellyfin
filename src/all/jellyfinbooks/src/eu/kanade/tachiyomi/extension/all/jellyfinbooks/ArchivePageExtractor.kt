package eu.kanade.tachiyomi.extension.all.jellyfinbooks

import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipFile

interface ArchivePageExtractor {
    fun supports(format: String): Boolean
    fun listPages(file: File): List<String>
    fun readPage(file: File, entryName: String): ByteArray
}

class CbzPageExtractor : ArchivePageExtractor {
    override fun supports(format: String): Boolean = format.lowercase(Locale.ROOT) in SUPPORTED_FORMATS

    override fun listPages(file: File): List<String> {
        ZipFile(file).use { zip ->
            return zip.entries()
                .asSequence()
                .filterNot { it.isDirectory }
                .map { it.name }
                .filter(::isImageEntry)
                .sortedBy(::naturalSortKey)
                .toList()
        }
    }

    override fun readPage(file: File, entryName: String): ByteArray {
        ZipFile(file).use { zip ->
            val entry = zip.getEntry(entryName)
                ?: throw IOException("Archive entry is no longer available: $entryName")

            return zip.getInputStream(entry).use { it.readBytes() }
        }
    }

    companion object {
        private val SUPPORTED_FORMATS = setOf("cbz", "zip")
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")

        fun isImageEntry(entryName: String): Boolean {
            val normalized = entryName.replace('\\', '/')
            if (normalized.startsWith("__MACOSX/", ignoreCase = true)) return false

            val fileName = normalized.substringAfterLast('/')
            if (fileName.equals("ComicInfo.xml", ignoreCase = true)) return false

            return fileName
                .substringAfterLast('.', "")
                .lowercase(Locale.ROOT) in IMAGE_EXTENSIONS
        }
    }
}

class UnsupportedArchiveExtractor : ArchivePageExtractor {
    override fun supports(format: String): Boolean = true

    override fun listPages(file: File): List<String> {
        throw unsupported(file.extension)
    }

    override fun readPage(file: File, entryName: String): ByteArray {
        throw unsupported(file.extension)
    }

    private fun unsupported(format: String): IOException {
        return IOException(
            "This Jellyfin book format is detected but page extraction is not implemented yet: $format. " +
                "The extension is structured so a CBR/CB7/CBT/PDF/EPUB extractor can be added in ArchivePageExtractor without changing the Jellyfin API layer.",
        )
    }
}

fun contentTypeForEntry(entryName: String): String {
    return when (entryName.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "bmp" -> "image/bmp"
        else -> "application/octet-stream"
    }
}
