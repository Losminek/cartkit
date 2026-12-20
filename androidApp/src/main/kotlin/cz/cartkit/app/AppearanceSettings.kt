package cz.cartkit.app

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelProvider
import cz.cartkit.app.ui.theme.NakupyTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cz.cartkit.app.backup.BackupSettings
import cz.cartkit.app.flyers.FlyerSettings
import cz.cartkit.app.reminders.ReminderSettings
import cz.cartkit.app.ui.components.CartSnackbarHost
import cz.cartkit.app.ui.theme.CartShapes
import cz.cartkit.app.ui.theme.CartSpacing
import cz.cartkit.app.ui.theme.fixedScheme
import cz.cartkit.app.update.UpdateSettings

internal fun ComponentActivity.setAppearanceContent(content: @Composable (Appearance, Boolean, AppearanceViewModel) -> Unit) {
    val settings = ViewModelProvider(this)[AppearanceViewModel::class.java]
    lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) = settings.retryFailedRead()
    })
    setContent {
        val appearance = settings.appearance.collectAsState().value ?: return@setContent
        val dark = when (appearance.mode) {
            Mode.SYSTEM -> isSystemInDarkTheme()
            Mode.DARK -> true
            Mode.LIGHT -> false
        }
        NakupyTheme(appearance, dark) { content(appearance, dark, settings) }
    }
}

@Composable
internal fun AppearanceSettings(appearance: Appearance, settings: AppearanceViewModel, openLicenses: () -> Unit,
                               openFlyers: (String) -> Unit, expandFlyers: Boolean, consumed: () -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    Box(Modifier.fillMaxSize()) {
        SettingsList(appearance, settings, snackbar, openLicenses, openFlyers, expandFlyers, consumed)
        CartSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun SettingsList(appearance: Appearance, settings: AppearanceViewModel, snackbar: SnackbarHostState, openLicenses: () -> Unit,
                         openFlyers: (String) -> Unit, expandFlyers: Boolean, consumed: () -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(CartSpacing.section)) {
        if (appearance.ioError) Text(stringResource(R.string.settings_io_error), color = MaterialTheme.colorScheme.error)
        SettingGroup(R.string.settings_appearance) {
            SettingRow(R.drawable.ic_moon) {
                Column(Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.theme_mode), style = MaterialTheme.typography.titleMedium)
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        Mode.entries.forEachIndexed { index, mode ->
                            SegmentedButton(selected = appearance.mode == mode, onClick = { settings.setMode(mode) },
                                shape = SegmentedButtonDefaults.itemShape(index, Mode.entries.size),
                                modifier = Modifier.heightIn(min = 48.dp), icon = {}, contentPadding = PaddingValues(2.dp)) {
                                Text(stringResource(mode.label), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
            SettingRow(R.drawable.ic_palette) {
                Column {
                    Text(stringResource(R.string.color_scheme), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(appearance.palette.label), style = MaterialTheme.typography.labelMedium)
                    PaletteOptions(appearance.palette, settings::setPalette)
                }
            }
            SettingSwitch(R.string.pure_black, R.drawable.ic_pure_black, appearance.pureBlack, settings::setPureBlack,
                enabled = appearance.mode != Mode.LIGHT, subtitle = if (appearance.mode == Mode.LIGHT) R.string.pure_black_dark_only else null)
        }
        SettingGroup(R.string.cards) {
            SettingSwitch(R.string.card_brightness, R.drawable.ic_brightness, appearance.cardBrightness, settings::setCardBrightness)
            SettingSwitch(R.string.web_logos, R.drawable.ic_cards, appearance.logos, settings::setLogos)
        }
        SettingGroup(R.string.flyers) { FlyerSettings(openFlyers, expandFlyers, consumed) }
        SettingGroup(R.string.lists) {
            var confirm by rememberSaveable { mutableStateOf(false) }
            if (settings.aisleResetFailed.collectAsState().value) {
                SettingRow(R.drawable.ic_lists) {
                    Text(stringResource(R.string.list_aisle_failed), color = MaterialTheme.colorScheme.error)
                }
            }
            SettingAction(R.string.list_aisle_reset_all, R.drawable.ic_lists, { confirm = true })
            if (confirm) cz.cartkit.app.lists.AisleResetDialog(stringResource(R.string.list_aisle_confirm_all),
                dismiss = { confirm = false }, confirm = { confirm = false; settings.resetAllAisleOrders() })
        }
        SettingGroup(R.string.section_reminders) { ReminderSettings(snackbar) }
        SettingGroup(R.string.backups) { BackupSettings() }
        SettingGroup(R.string.settings_about) {
            UpdateSettings()
            SettingAction(R.string.licenses_title, R.drawable.ic_document, openLicenses)
        }
    }
}

@Composable
private fun SettingGroup(title: Int, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(CartSpacing.afterHeading)) {
        Text(stringResource(title), Modifier.padding(start = 4.dp).semantics { heading() },
            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
        Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large),
            verticalArrangement = Arrangement.spacedBy(CartSpacing.settingsGap), content = content)
    }
}

@Composable
internal fun SettingRow(icon: Int, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(CartShapes.innerRow).background(colors.surfaceContainer)
        .then(modifier).heightIn(min = 64.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(40.dp).background(colors.primaryContainer, MaterialTheme.shapes.small),
            contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), null, Modifier.size(22.dp), tint = colors.onPrimaryContainer)
        }
        content()
    }
}

@Composable
internal fun SettingSwitch(label: Int, icon: Int, checked: Boolean, onChange: (Boolean) -> Unit,
                           enabled: Boolean = true, modifier: Modifier = Modifier, subtitle: Int? = null) {
    SettingRow(icon, modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(label), style = MaterialTheme.typography.titleMedium)
            if (subtitle != null) Text(stringResource(subtitle), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun SettingAction(label: Int, icon: Int, click: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
                           trailing: Int? = null) {
    SettingRow(icon, modifier.clickable(enabled = enabled, role = Role.Button, onClick = click)) {
        Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        if (trailing != null) Icon(painterResource(trailing), null)
    }
}

@Composable
private fun PaletteOptions(selected: Palette, select: (Palette) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup()) {
        for (palette in Palette.entries) {
            val scheme = if (palette == Palette.DYNAMIC) {
                if (Build.VERSION.SDK_INT >= 31) dynamicLightColorScheme(LocalContext.current) else continue
            } else fixedScheme(palette, dark = false)
            val label = stringResource(palette.label)
            val active = palette == selected
            Box(Modifier.size(48.dp).clip(CircleShape).selectable(active, role = Role.RadioButton, onClick = { select(palette) })
                .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                val ring = if (active) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier
                Box(Modifier.size(44.dp).then(ring).padding(4.dp).background(scheme.primary, CircleShape),
                    contentAlignment = Alignment.Center) {
                    if (active) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(22.dp), tint = scheme.onPrimary)
                }
            }
        }
    }
}
