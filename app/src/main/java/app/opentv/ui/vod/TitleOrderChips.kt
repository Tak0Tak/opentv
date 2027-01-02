/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.opentv.R
import app.opentv.data.repo.TitleOrder
import app.opentv.ui.ChoiceChip

/** What films and shows are sorted by, to see and to change, above a category and in Search. */
@Composable
internal fun TitleOrderChips(
    order: TitleOrder,
    onChoose: (TitleOrder) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
) {
    LazyRow(
        modifier,
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        item(key = "label") {
            Text(
                stringResource(R.string.vod_sort_by),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        items(TitleOrder.entries, key = { it.name }) { ChoiceChip(it == order, { onChoose(it) }, stringResource(it.label)) }
    }
}

private val TitleOrder.label: Int
    get() = when (this) {
        TitleOrder.ADDED -> R.string.vod_recently_added
        TitleOrder.YEAR -> R.string.vod_sort_year
        TitleOrder.RATING -> R.string.vod_sort_rating
        TitleOrder.NAME -> R.string.vod_sort_name
    }
