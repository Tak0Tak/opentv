/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Movie
import app.opentv.data.remote.TmdbClient
import app.opentv.data.repo.MissingYears
import app.opentv.data.repo.lacksYear
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Collections

/** The years that a provider's list leaves out, looked up at TMDB. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class MissingYearsTest {

    private lateinit var db: OpenTvDatabase
    private lateinit var settings: AppSettings
    private lateinit var years: MissingYears

    /** What TMDB finds, by what was searched for. */
    private val known = mutableMapOf<String, String>()
    private val asked: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private var code = 200

    private val http = OkHttpClient.Builder().addInterceptor(
        Interceptor { chain ->
            val url = chain.request().url
            val what = url.queryParameter("query") ?: url.pathSegments.last()
            asked += what
            val body = known[what] ?: """{"results":[]}"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("-")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        },
    ).build()

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(app, OpenTvDatabase::class.java).allowMainThreadQueries().build()
        settings = AppSettings.get(app)
        settings.setTmdbApiKey("key")
        years = MissingYears(TmdbClient(http, settings), db.movies(), db.series())
    }

    @After
    fun tearDown() {
        // The settings object outlives the test.
        settings.setTmdbApiKey("")
        db.close()
    }

    private suspend fun store(vararg films: Movie): List<Movie> {
        db.movies().upsertAll(films.toList())
        return db.movies().all()
    }

    private fun film(name: String, year: Int? = null, rating: Double? = null, tmdbId: String? = null) = Movie(
        sourceId = 7, streamId = name, name = name, categoryId = "c1", posterUrl = null, rating = rating, year = year, plot = null,
        durationSeconds = null, containerExtension = "mkv", streamUrl = "http://panel/$name", tmdbId = tmdbId,
    )

    private suspend fun yearsByName() = db.movies().all().associate { it.name to it.year }

    @Test
    fun `a film without a year gets the one of the film of that name`() = runBlocking<Unit> {
        known["November 1963"] = """{"results":[
            {"title":"November","release_date":"2017-02-03"},
            {"title":"November 1963","release_date":"2026-05-01","vote_average":6.8}]}"""
        known["Exodus : Gods and Kings"] = """{"results":[{"title":"Exodus: Gods and Kings","release_date":"2014-12-03","vote_average":5.9}]}"""
        years.ofMovies(store(film("EN┃ November 1963"), film("FR┃ Exodus : Gods and Kings", rating = 7.0)))

        assertThat(yearsByName()).containsExactly("EN┃ November 1963", 2026, "FR┃ Exodus : Gods and Kings", 2014)
        assertThat(db.movies().all().map { it.rating }).containsExactly(6.8, 7.0)
    }

    @Test
    fun `its number is better than its name, and copies are asked for once`() = runBlocking<Unit> {
        known["438631"] = """{"id":438631,"title":"Dune","release_date":"2021-09-15"}"""
        known["Alien"] = """{"results":[{"title":"Alien","release_date":"1979-05-25"}]}"""
        years.ofMovies(store(film("FR┃ Dune", tmdbId = "438631"), film("FR┃ Alien"), film("EN┃ Alien")))

        assertThat(yearsByName().values).containsExactly(2021, 1979, 1979)
        assertThat(asked).containsExactly("438631", "Alien")
    }

    @Test
    fun `another film's year is not taken, and it isn't asked for again`() = runBlocking<Unit> {
        known["Up"] = """{"results":[{"title":"Upgrade","release_date":"2018-06-01"}]}"""
        val films = store(film("FR┃ Up"))
        years.ofMovies(films)
        years.ofMovies(films)

        assertThat(yearsByName()).containsExactly("FR┃ Up", null)
        assertThat(asked).containsExactly("Up")
    }

    @Test
    fun `without a key nothing is asked`() = runBlocking<Unit> {
        settings.setTmdbApiKey("")
        years.ofMovies(store(film("FR┃ Dune")))
        assertThat(asked).isEmpty()
    }

    @Test
    fun `a year that is known already is left alone`() {
        assertThat(lacksYear("FR - Dune", 2021)).isFalse()
        assertThat(lacksYear("FR - Dune (2021)", null)).isFalse()
        assertThat(lacksYear("FR - Dune", 0)).isTrue()
        assertThat(lacksYear("EN┃ November 1963", null)).isTrue()
    }
}
