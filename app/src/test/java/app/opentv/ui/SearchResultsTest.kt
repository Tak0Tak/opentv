/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Movie
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.data.repo.TitleOrder
import app.opentv.testing.ComposeScreen
import app.opentv.trakt.forgetOtherTests
import app.opentv.ui.channels.SearchScreen
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Finding the right one of several copies of a film, each dubbed in another language (#255): Search tells the
 * language, lets the viewer choose one, and is as it was when they come back from a copy that was no good.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class SearchResultsTest {

    @get:Rule
    val screen = ComposeScreen()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val graph get() = ServiceLocator.get(app)
    private var isAway by mutableStateOf(false)
    private val opened = mutableListOf<String>()

    @Before
    fun setUp() = runBlocking<Unit> {
        forgetOtherTests()
        // With a remote buttons take the highlight, as they don't on a touch screen.
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val db = graph.database
        val source = db.sources().insert(Source(name = "Quay", kind = SourceKind.XTREAM, url = "http://quay.example"))
        db.categories().upsertAll(listOf(Category(id = "1", sourceId = source, name = "FILMY POLSKIE", kind = StreamKind.MOVIE)))
        db.movies().upsertAll(
            listOf("EN - Port of Zeal", "FR - Port of Zeal", "FR - Port Royal", "Port of Coal").mapIndexed { i, name ->
                Movie(
                    sourceId = source, streamId = "m$i", name = name, streamUrl = "http://quay.example/$i.mkv", categoryId = "1".takeIf { i == 3 }, posterUrl = null,
                    rating = null, year = 2001 + i, plot = null, durationSeconds = null, containerExtension = "mkv",
                )
            },
        )
        db.series().upsertAll(
            listOf(
                Series(
                    sourceId = source, seriesId = "s1", name = "FR - Port de nuit", categoryId = null, posterUrl = null, rating = null, year = 2011,
                    plot = null,
                ),
            ),
        )
    }

    @After
    fun tearDown() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        ServiceLocator.resetForTests()
    }

    /** Search, as the app's navigation keeps it while something else is on top. */
    private fun open() = screen.show {
        val pages = rememberSaveableStateHolder()
        if (isAway) {
            Text("Elsewhere")
        } else {
            pages.SaveableStateProvider("search") {
                SearchScreen(onPlayChannel = {}, onOpenMovie = { opened += it.name; isAway = true }, onOpenSeries = {}, onBack = {})
            }
        }
    }

    private fun comeBack() {
        screen.settle()
        assertThat(screen.texts()).containsExactly("Elsewhere")
        isAway = false
        screen.settle()
    }

    private fun lookForPort() {
        for (letter in "PORT") screen.press("$letter")
        screen.until("what is found") { "2001" in screen.texts() }
    }

    @Test
    fun `every film says its language`() {
        open()
        lookForPort()
        assertThat(screen.texts()).containsAtLeast("EN", "FR")
        // This one goes by its category.
        screen.press("Polish")
        assertThat(screen.texts()).containsAtLeast("2004", "PL")
    }

    /** There are no keys to draw then, and half the screen would stay empty. */
    @Test
    fun `with the TV's own keyboard what is found has the whole width`() {
        graph.settings.setSystemKeyboard(true)
        try {
            screen.show { SearchScreen(onPlayChannel = {}, onOpenMovie = {}, onOpenSeries = {}, onBack = {}, initialQuery = "port") }
            screen.until("what is found") { "2001" in screen.texts() }
            assertThat(screen.texts()).doesNotContain("Q")
            // All on one line, and the choices in two.
            assertThat(screen.bounds("2001").top).isEqualTo(screen.bounds("2004").top)
            assertThat(screen.bounds("2001").left).isLessThan(200f)
            assertThat(screen.bounds("Sort by").center.y).isWithin(8f).of(screen.bounds("Polish").center.y)
            assertThat(screen.texts()).containsAtLeast("All · 5", "Movies · 4", "Shows · 1")
        } finally {
            graph.settings.setSystemKeyboard(false)
        }
    }

    @Test
    fun `one language can be chosen`() {
        open()
        lookForPort()
        screen.press("French")
        assertThat(screen.texts()).containsAtLeast("2002", "2003")
        assertThat(screen.texts()).containsNoneOf("2001", "2004")
        screen.press("Polish")
        assertThat(screen.texts()).contains("2004")
        assertThat(screen.texts()).containsNoneOf("2002", "2011")
        screen.press("All")
        assertThat(screen.texts()).containsAtLeast("2001", "2002")
    }

    @Test
    fun `only films or only shows can be looked at, and all of it again`() {
        open()
        lookForPort()
        screen.press("Shows · 1")
        assertThat(screen.texts()).contains("2011")
        assertThat(screen.texts()).containsNoneOf("2001", "2002")
        screen.press("Shows · 1")
        assertThat(screen.texts()).contains("2001")
        screen.press("Movies · 4")
        screen.press("All · 5")
        assertThat(screen.texts()).contains("2001")
    }

    @Test
    fun `films can be sorted, and it is remembered`() {
        open()
        lookForPort()
        screen.press("Movies · 4")
        fun years() = screen.texts().filter { it.matches(Regex("""\d{4}""")) }
        try {
            screen.press("Year")
            screen.until("the latest first") { years().take(3) == listOf("2004", "2003", "2002") }
            assertThat(graph.settings.titleOrder.value).isEqualTo(TitleOrder.YEAR)
        } finally {
            graph.settings.setTitleOrder(TitleOrder.ADDED)
        }
    }

    @Test
    fun `it stays chosen for the next search, where there is something in it`() {
        open()
        lookForPort()
        screen.press("French")
        for (key in listOf("Space", "O", "F")) screen.press(key)
        screen.until("the next search") { "2003" !in screen.texts() && "2002" in screen.texts() }
        assertThat(screen.texts()).doesNotContain("2001")
        for (key in listOf("Space", "C", "O")) screen.press(key)
        screen.until("one more") { "2004" in screen.texts() }
    }

    /** Else films would be missing without a word, and with nothing to press for them. */
    @Test
    fun `a chosen language can be seen and undone, also where it is the only one`() {
        val source = runBlocking { graph.database.sources().observeAll().first() }.single()
        runBlocking {
            graph.database.movies().upsertAll(
                listOf("FR - Quai", "Quai").mapIndexed { i, name ->
                    Movie(
                        sourceId = source.id, streamId = "q$i", name = name, streamUrl = "http://quay.example/q$i.mkv", categoryId = null, posterUrl = null,
                        rating = null, year = 1990 + i, plot = null, durationSeconds = null, containerExtension = "mkv",
                    )
                },
            )
        }
        open()
        lookForPort()
        screen.press("French")
        screen.press("Clear")
        for (letter in "QUAI") screen.press("$letter")
        screen.until("the other films") { "1990" in screen.texts() }
        assertThat(screen.texts()).doesNotContain("1991")
        screen.press("All")
        assertThat(screen.texts()).containsAtLeast("1990", "1991")
        // With nothing chosen there is nothing to choose from here.
        assertThat(screen.hasButton("All")).isFalse()
    }

    @Test
    fun `after Back everything is as it was, and the remote is on the film that was opened`() {
        open()
        assertThat(screen.highlighted()).containsExactly("1")
        lookForPort()
        screen.press("French")
        screen.press("Port Royal")
        comeBack()
        assertThat(opened).containsExactly("FR - Port Royal")
        assertThat(screen.texts()).containsAtLeast("PORT", "2002", "2003")
        assertThat(screen.texts()).doesNotContain("2001")
        assertThat(screen.highlighted()).contains("Port Royal")
    }

    /** On a phone the keyboard would be over what was found. */
    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun `on a phone it doesn't open the keyboard again`() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        open()
        assertThat(screen.isTyping()).isTrue()
        screen.type("port")
        screen.until("what is found") { "2001 · English" in screen.texts() }
        screen.press("Port of Zeal")
        comeBack()
        assertThat(screen.written()).containsExactly("port")
        assertThat(screen.texts()).contains("2001 · English")
        assertThat(screen.isTyping()).isFalse()
    }
}
