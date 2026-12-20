// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun AsteriskContentHeader(
    modifier: Modifier = Modifier,
    status: String? = null,
    controls: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        content()
        AsteriskStatusRow(status, controls)
    }
}

@Composable
internal fun AsteriskStatusRow(
    status: String?,
    controls: (@Composable RowScope.() -> Unit)?,
    modifier: Modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
    alignment: Alignment.Vertical = Alignment.CenterVertically,
) {
    if (status == null && controls == null) return
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = alignment,
    ) {
        if (status == null) {
            Spacer(Modifier.weight(1f))
        } else {
            Text(
                text = status,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        controls?.invoke(this)
    }
}
