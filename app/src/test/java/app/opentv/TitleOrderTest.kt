/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.repo.TitleOrder
import app.opentv.data.repo.inTitleOrder
import app.opentv.data.repo.releaseYear
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** What films and shows are sorted by. */
class TitleOrderTest {
    private data class Title(val name: String, val added: Long = 0, val year: Int? = null, val rating: Double? = null)

    private fun List<Title>.by(order: TitleOrder) = inTitleOrder(order, { it.name }, { it.added }, { it.year }, { it.rating }).map { it.name }

    @Test
    fun `the year is the provider's, or else the last one in the name`() {
        assertThat(releaseYear("FR - Dune (2021)", 1984, 2027)).isEqualTo(1984)
        assertThat(releaseYear("FR - Dune (2021)", null, 2027)).isEqualTo(2021)
        assertThat(releaseYear("FR - Dune (2021)", 0, 2027)).isEqualTo(2021)
        assertThat(releaseYear("1917 (2019)", null, 2027)).isEqualTo(2019)
        assertThat(releaseYear("Blade Runner 2049", null, 2027)).isNull()
        assertThat(releaseYear("Blade Runner 2049 (2017) 1080p", null, 2027)).isEqualTo(2017)
        assertThat(releaseYear("Movie 20211", null, 2027)).isNull()
    }

    @Test
    fun `each order puts the best first and what isn't known last`() {
        val titles = listOf(
            Title("FR - Zoo", added = 1, year = 2024, rating = 5.0),
            Title("EN - Été (2025)", added = 2),
            Title("Barge", added = 3, year = 1990, rating = 9.0),
        )
        assertThat(titles.by(TitleOrder.ADDED)).containsExactly("Barge", "EN - Été (2025)", "FR - Zoo").inOrder()
        assertThat(titles.by(TitleOrder.YEAR)).containsExactly("EN - Été (2025)", "FR - Zoo", "Barge").inOrder()
        assertThat(titles.by(TitleOrder.RATING)).containsExactly("Barge", "FR - Zoo", "EN - Été (2025)").inOrder()
        assertThat(titles.by(TitleOrder.NAME)).containsExactly("Barge", "EN - Été (2025)", "FR - Zoo").inOrder()
    }

    @Test
    fun `a name is sorted without the country in front of it`() {
        val titles = listOf(Title("FR┃ Barge"), Title("EN┃ Zoo"), Title("FR - Abri"))
        assertThat(titles.by(TitleOrder.NAME)).containsExactly("FR - Abri", "FR┃ Barge", "EN┃ Zoo").inOrder()
    }

    @Test
    fun `of one year the newest comes first`() {
        val titles = listOf(Title("a", added = 1, year = 2020), Title("b", added = 5, year = 2020))
        assertThat(titles.by(TitleOrder.YEAR)).containsExactly("b", "a").inOrder()
    }
}
