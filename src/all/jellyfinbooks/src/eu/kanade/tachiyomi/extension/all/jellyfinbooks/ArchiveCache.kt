package eu.kanade.tachiyomi.extension.all.jellyfinbooks

import android.app.Application
import okhttp3.Response
import java.io.File
import java.io.IOException

class ArchiveCache(private val context: Application) {
    private val cacheDir by lazy {
        File(context.cacheDir, "jellyfin-books-archives").also { it.mkdirs() }
    }

    fun isCached(itemId: String): Boolean {
        val file = File(cacheDir, "$itemId.archive")
        return file.exists() && file.length() > 0L && System.currentTimeMillis() - file.lastModified() < MAX_AGE
    }

    fun getOrDownload(itemId: String, fetch: () -> Response): File {
        val file = File(cacheDir, "$itemId.archive")

        if (isCached(itemId)) {
            return file
        }

        val tmp = File(cacheDir, "$itemId.archive.tmp")
        fetch().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Failed to download Jellyfin book archive: HTTP ${response.code}")
            }

            val body = response.body
            tmp.outputStream().use { output ->
                body.byteStream().use { input ->
                    input.copyTo(output)
                }
            }
        }

        if (file.exists()) {
            file.delete()
        }
        if (!tmp.renameTo(file)) {
            throw IOException("Failed to move archive into cache")
        }

        return file
    }

    companion object {
        private const val MAX_AGE = 12L * 60L * 60L * 1000L
    }
}
