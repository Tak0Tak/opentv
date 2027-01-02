/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import android.util.Log
import app.opentv.data.db.FoundRelease
import app.opentv.data.db.MovieDao
import app.opentv.data.db.SeriesDao
import app.opentv.data.model.Movie
import app.opentv.data.model.Series
import app.opentv.data.parser.VodTitleCleaner
import app.opentv.data.remote.TmdbClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Collections

/**
 * Many providers give the year of a film only on its own page, and not in their list. Sorted by year, such a
 * film would come last until it has been opened. So the years that are missing from a list on screen are
 * looked up at TMDB, with the viewer's own key, and kept.
 */
internal class MissingYears(private val tmdb: TmdbClient, private val movieDao: MovieDao, private val seriesDao: SeriesDao) {

    private data class Title(val id: Long, val name: String, val tmdbId: String?)

    /** What has been asked already and TMDB doesn't know. Not asked again until the app is started anew. */
    private val unknown: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val atOnce = Semaphore(4)

    suspend fun ofMovies(movies: List<Movie>) {
        if (!tmdb.isConfigured()) return
        find(true, movies.filter { lacksYear(it.name, it.year) }.map { Title(it.id, it.name, it.tmdbId) }, movieDao::setReleases)
    }

    suspend fun ofSeries(series: List<Series>) {
        if (!tmdb.isConfigured()) return
        find(false, series.filter { lacksYear(it.name, it.year) }.map { Title(it.id, it.name, it.tmdbId) }, seriesDao::setReleases)
    }

    private suspend fun find(isMovie: Boolean, titles: List<Title>, store: suspend (List<FoundRelease>) -> Unit) = withContext(Dispatchers.IO) {
        // One question for all the copies of a film, in the order they are listed.
        val wanted = titles.groupBy { title ->
            title.tmdbId?.takeIf { it.isNotBlank() && it != "0" } ?: VodTitleCleaner.bareTitle(title.name).lowercase()
        }.mapKeys { (what, _) -> "$isMovie $what" }.filterKeys { it !in unknown }

        for (part in wanted.entries.chunked(PART)) {
            val answers = coroutineScope {
                part.map { (key, copies) -> async { atOnce.withPermit { ask(isMovie, key, copies) } } }.awaitAll()
            }
            store(answers.mapNotNull { it.getOrNull() })
            // No network, a wrong key, or too many questions. The rest is for when the list is opened or changes again.
            val failure = answers.firstNotNullOfOrNull { it.exceptionOrNull() }
            if (failure != null) {
                Log.w("OpenTV", "Looking up years stopped: ${failure.javaClass.simpleName}")
                delay(10_000)
                return@withContext
            }
        }
    }

    private fun ask(isMovie: Boolean, key: String, copies: List<Title>): Result<FoundRelease?> = try {
        val one = copies.first()
        val found = tmdb.release(isMovie, VodTitleCleaner.bareTitle(one.name), one.tmdbId)
        if (found == null) unknown += key
        Result.success(found?.let { FoundRelease(copies.map { it.id }, it.year, it.rating) })
    } catch (e: IOException) {
        Result.failure(e)
    }

    private companion object {
        /** After how many titles the list on screen is sorted anew. */
        const val PART = 60
    }
}

/** A year in brackets is one. `November 1963` is from 2026. */
private val YEAR_IN_BRACKETS = Regex("""[(\[](?:19|20)\d{2}[)\]]""")

internal fun lacksYear(name: String, year: Int?): Boolean = (year ?: 0) <= 0 && !YEAR_IN_BRACKETS.containsMatchIn(name)

/**
 * This list, and for as long as it is looked at [work] on it. What changes in the list while that goes on is
 * seen to afterwards, so that [work] can be what changes it.
 */
internal fun <T> Flow<List<T>>.meanwhile(work: suspend (List<T>) -> Unit): Flow<List<T>> = channelFlow {
    val latest = MutableStateFlow<List<T>?>(null)
    val worker = launch {
        // Not for a list that is only passed by, or for every letter that is typed.
        delay(700)
        latest.filterNotNull().collect { work(it) }
    }
    collect {
        send(it)
        latest.value = it
    }
    worker.cancel()
}
