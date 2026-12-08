package com.ljyh.mei.ui.screen.setting

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.preference.GlasmioSwitchPreference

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
    GlasmioSwitchPreference(
        title = { Text(title) },
        description = description,
        icon = symbol?.let { { SfIcon(it, contentDescription = null) } },
        checked = checked,
        onCheckedChange = onCheckedChange,
        isEnabled = enabled,
        rowClickable = false,
        switchContentDescription = title,
        switchModifier = toggleModifier,
        switchOnTintColor = LocalGlassColors.current.accent,
    )
}
