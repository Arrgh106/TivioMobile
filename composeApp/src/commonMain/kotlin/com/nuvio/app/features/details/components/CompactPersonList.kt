package com.nuvio.app.features.details.components

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.details_people_and_more
import nuvio.composeapp.generated.resources.details_people_collapse
import nuvio.composeapp.generated.resources.details_people_expand
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** Names shown before a credit list collapses into "and N more". */
internal const val COMPACT_PERSON_LIST_MAX_VISIBLE = 3

internal data class CompactPersonList(
    /** All cleaned names (trimmed, blanks dropped, duplicates removed, original order kept). */
    val allNames: List<String>,
    /** The names shown while collapsed. */
    val visibleNames: List<String>,
    /** How many names the collapsed form hides. */
    val hiddenCount: Int,
) {
    val isTruncated: Boolean get() = hiddenCount > 0
}

/**
 * Splits a credit list (directors, creators, writers, ...) into the names shown up front and the
 * number hidden behind an "and N more" suffix. Pure, so the details screens share one rule.
 */
internal fun compactPersonList(
    names: List<String>,
    maxVisible: Int = COMPACT_PERSON_LIST_MAX_VISIBLE,
): CompactPersonList {
    val seen = HashSet<String>()
    val cleaned = names.mapNotNull { raw ->
        raw.trim().takeIf { it.isNotEmpty() && seen.add(it.lowercase()) }
    }
    val limit = maxVisible.coerceAtLeast(1)
    // Never hide a single name: "and 1 more" takes as much room as the name itself.
    val visible = if (cleaned.size <= limit + 1) cleaned else cleaned.take(limit)
    return CompactPersonList(
        allNames = cleaned,
        visibleNames = visible,
        hiddenCount = cleaned.size - visible.size,
    )
}

/**
 * A "Label:  A, B, C and N more" credit row. Tapping a truncated row expands it to every name and
 * tapping again collapses it. Renders nothing when [names] holds no usable name.
 */
@Composable
internal fun CompactPersonListRow(
    label: String,
    names: List<String>,
    modifier: Modifier = Modifier,
) {
    val compact = remember(names) { compactPersonList(names) }
    if (compact.allNames.isEmpty()) return

    var expanded by rememberSaveable(compact.allNames) { mutableStateOf(false) }
    val value = if (expanded || !compact.isTruncated) {
        compact.allNames.joinToString(", ")
    } else {
        compact.visibleNames.joinToString(", ") + " " +
            pluralStringResource(Res.plurals.details_people_and_more, compact.hiddenCount, compact.hiddenCount)
    }
    val clickLabel = if (expanded) {
        stringResource(Res.string.details_people_collapse)
    } else {
        stringResource(Res.string.details_people_expand)
    }

    Row(
        modifier = modifier
            .animateContentSize()
            .then(
                if (compact.isTruncated) {
                    Modifier.clickable(onClickLabel = clickLabel, role = Role.Button) { expanded = !expanded }
                } else {
                    Modifier
                },
            ),
    ) {
        Text(
            text = "$label:  ",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
