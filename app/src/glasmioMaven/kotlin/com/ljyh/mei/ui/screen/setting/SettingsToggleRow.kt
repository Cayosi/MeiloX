package com.ljyh.mei.ui.screen.setting

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.neoruaa.glasmio.icons.SfIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.ljyh.mei.ui.component.MeiloXSwitch
import io.github.neoruaa.glasmio.preference.GlasmioPreferenceEntry

@Composable
internal fun SettingsToggleRow(
    title: String,
    symbol: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    description: String? = null,
    enabled: Boolean = true,
    toggleModifier: Modifier = Modifier,
) {
    GlasmioPreferenceEntry(
        title = { Text(title) },
        description = description,
        icon = symbol?.let { { SfIcon(it, contentDescription = null) } },
        isEnabled = enabled,
        trailingContent = {
            MeiloXSwitch(
                checked,
                onCheckedChange,
                modifier = toggleModifier.semantics { contentDescription = title },
                enabled = enabled,
            )
        },
    )
}
