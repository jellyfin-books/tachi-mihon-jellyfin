package eu.kanade.tachiyomi.extension.all.jellyfinbooks

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory

@Suppress("unused")
class JellyfinBooksFactory : SourceFactory {
    override fun createSources(): List<Source> {
        val first = JellyfinBooks("1")
        val sourceCount = first.preferences
            .getString(JellyfinBooks.EXTRA_SOURCES_COUNT_KEY, JellyfinBooks.EXTRA_SOURCES_COUNT_DEFAULT)!!
            .toInt()

        return buildList(sourceCount) {
            add(first)
            for (i in 2..sourceCount) {
                add(JellyfinBooks(i.toString()))
            }
        }
    }
}
