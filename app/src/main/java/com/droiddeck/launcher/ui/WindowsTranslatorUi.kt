package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.core.WindowsTranslator
import com.droiddeck.launcher.session.ArmorManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun WindowsTranslatorRow(
    selected: String?,
    generalTranslator: String = WindowsTranslator.DEFAULT,
    allowInheritance: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onPick: (String?) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    var status by remember { mutableStateOf(ArmorManager.status(context)) }
    var installing by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var error by remember { mutableStateOf<String?>(null) }

    val effective = selected ?: WindowsTranslator.normalize(generalTranslator)
    val hint = when {
        !status.supported -> stringResource(R.string.translator_armor_4k_only)
        allowInheritance && selected == null -> stringResource(
            R.string.translator_inherited_hint,
            stringResource(WindowsTranslator.labelRes(generalTranslator)),
        )
        effective == WindowsTranslator.ARMOR && status.installed ->
            status.version?.let { stringResource(R.string.translator_armor_installed_ver, it) }
                ?: stringResource(R.string.translator_armor_installed)
        effective == WindowsTranslator.ARMOR -> stringResource(R.string.translator_armor_download_hint)
        else -> stringResource(R.string.translator_hint)
    }

    val options: List<Pair<String?, String>> = buildList {
        if (allowInheritance) add(null to stringResource(R.string.comp_game_use_general))
        add(WindowsTranslator.FEX to stringResource(R.string.translator_fex_label))
        add(WindowsTranslator.ARMOR to stringResource(R.string.translator_armor_label))
    }

    fun installArmor(thenSelect: Boolean) {
        if (installing) return
        if (!status.supported) {
            error = context.getString(R.string.translator_armor_4k_only)
            return
        }
        installing = true
        progress = 0f
        error = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                ArmorManager.installLatest(context) { p -> progress = p.coerceIn(0f, 1f) }
            }
            installing = false
            status = ArmorManager.status(context)
            result.onSuccess {
                if (thenSelect) onPick(WindowsTranslator.ARMOR)
            }.onFailure { err ->
                error = err.message ?: context.getString(R.string.translator_armor_download_failed)
            }
        }
    }

    SettingsRow(stringResource(R.string.translator_title), hint, stacked = true) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            SegmentedTabs(
                options = options,
                selected = if (allowInheritance) selected else WindowsTranslator.normalize(selected),
                modifier = modifier,
                enabled = enabled && !installing,
            ) { choice ->
                error = null
                if (choice == WindowsTranslator.ARMOR) {
                    val now = ArmorManager.status(context)
                    status = now
                    when {
                        !now.supported -> error = context.getString(R.string.translator_armor_4k_only)
                        now.installed -> onPick(WindowsTranslator.ARMOR)
                        else -> installArmor(thenSelect = true)
                    }
                } else {
                    onPick(choice)
                }
            }
            if (installing) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        stringResource(R.string.translator_armor_downloading),
                        fontSize = 12.sp,
                        color = colors.onSurfaceVariant,
                    )
                }
            } else if (status.supported && status.installed && effective == WindowsTranslator.ARMOR) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SecondaryButton(
                        stringResource(R.string.translator_armor_update),
                        enabled = enabled,
                    ) { installArmor(thenSelect = false) }
                }
            }
            error?.let { msg ->
                Text(
                    msg,
                    fontSize = 12.sp,
                    color = colors.error,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}
