/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import app.opentv.core.SearchFold
import app.opentv.data.model.Movie
import app.opentv.data.model.Series
import app.opentv.data.parser.VodTitleCleaner
import java.util.Calendar

/** What films and shows are sorted by, in a category and in Search. What isn't known comes last. */
enum class TitleOrder {
    /** When the provider added it, the newest first. For a show that is when something in it last changed. */
    ADDED,

    /** The year it came out, the latest first. */
    YEAR,
    RATING,
    NAME,
}

private val YEAR_IN_NAME = Regex("""(?<!\d)(?:19|20)\d{2}(?!\d)""")

/**
 * The year a title came out. Many providers only write it in the name, at its end: `FR - Dune (2021)`.
 * `Blade Runner 2049` is from no such year, as it is still to come.
 */
internal fun releaseYear(name: String, year: Int?, thisYear: Int = Calendar.getInstance().get(Calendar.YEAR)): Int? =
    year?.takeIf { it > 0 } ?: YEAR_IN_NAME.findAll(name).map { it.value.toInt() }.lastOrNull { it <= thisYear + 1 }

/** These titles by [order]. Those that are equal in it stay as they are. */
internal fun <T> List<T>.inTitleOrder(
    order: TitleOrder,
    name: (T) -> String,
    added: (T) -> Long,
    year: (T) -> Int?,
    rating: (T) -> Double?,
): List<T> = when (order) {
    TitleOrder.ADDED -> sortedByDescending(added)
    TitleOrder.YEAR -> {
        val thisYear = Calendar.getInstance().get(Calendar.YEAR)
        // Worked out once for each, and not each time that two are compared.
        map { it to (releaseYear(name(it), year(it), thisYear) ?: 0) }
            .sortedWith(compareByDescending<Pair<T, Int>> { it.second }.thenByDescending { added(it.first) })
            .map { it.first }
    }
    TitleOrder.RATING -> sortedWith(compareByDescending<T> { rating(it) ?: 0.0 }.thenByDescending(added))
    // As it is shown, without the `FR - ` in front.
    TitleOrder.NAME -> map { it to SearchFold.fold(VodTitleCleaner.clean(name(it))) }.sortedBy { it.second }.map { it.first }
}

internal fun List<Movie>.moviesInOrder(order: TitleOrder) =
    inTitleOrder(order, { it.name }, { it.addedMillis }, { it.year }, { it.rating })

internal fun List<Series>.seriesInOrder(order: TitleOrder) =
    inTitleOrder(order, { it.name }, { it.addedMillis }, { it.year }, { it.rating })
