package de.zivi.flimmerkiste.ui

import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import de.zivi.flimmerkiste.AppContainer
import de.zivi.flimmerkiste.R
import de.zivi.flimmerkiste.data.MetadataStatus
import de.zivi.flimmerkiste.data.Settings
import de.zivi.flimmerkiste.data.TmdbException
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(container: AppContainer, onBack: () -> Unit) {
    val settings by container.settings.collectAsState()
    val current = settings ?: return

    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        ScreenHeader(stringResource(R.string.settings), onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = screenPadding())
                .padding(bottom = 32.dp)
                .widthIn(max = 640.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            FolderSection(container, current)
            PlaybackSection(container, current)
            TmdbSection(container, current)
            val context = LocalContext.current
            val version = remember(context) { appVersion(context) }
            Text(
                text = stringResource(R.string.app_version, stringResource(R.string.app_name), version),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle(title)
        content()
    }
}

@Composable
private fun FolderSection(container: AppContainer, settings: Settings) {
    val library by container.library.library.collectAsState()
    val scan by container.library.scan.collectAsState()
    val pickFolder = rememberFolderPicker(container)

    Section(stringResource(R.string.settings_folders)) {
        if (settings.folders.isEmpty()) {
            Text(stringResource(R.string.folders_none), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        settings.folders.forEach { folder ->
            val removeLabel = stringResource(R.string.folder_remove, folder.name)
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painterResource(R.drawable.ic_folder), contentDescription = null)
                Column(Modifier.weight(1f)) {
                    Text(folder.name)
                    if (folder.uri in library?.unavailableTrees.orEmpty()) {
                        Text(
                            text = stringResource(R.string.folder_unavailable),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                IconButton(onClick = { container.scope.launch { container.removeFolder(folder) } }) {
                    Icon(painterResource(R.drawable.ic_close), contentDescription = removeLabel)
                }
            }
        }
        if (scan.running) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(
                text = pluralStringResource(R.plurals.scan_found, scan.found, scan.found),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Button(onClick = pickFolder) { Text(stringResource(R.string.folder_add)) }
        OutlinedButton(
            onClick = { container.library.rescan() },
            enabled = !scan.running && settings.folders.isNotEmpty(),
        ) {
            Text(stringResource(R.string.rescan))
        }
    }
}

@Composable
private fun PlaybackSection(container: AppContainer, settings: Settings) {
    val context = LocalContext.current
    val hasPip = remember(context) {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }
    Section(stringResource(R.string.settings_playback)) {
        SwitchRow(stringResource(R.string.autoplay), settings.autoplayNext) { enabled ->
            container.scope.launch { container.setAutoplayNext(enabled) }
        }
        if (hasPip) {
            SwitchRow(stringResource(R.string.pip_on_leave), settings.pipOnLeave) { enabled ->
                container.scope.launch { container.setPipOnLeave(enabled) }
            }
        }
        SwitchRow(stringResource(R.string.pause_on_recording), settings.pauseOnRecording) { enabled ->
            container.scope.launch { container.setPauseOnRecording(enabled) }
        }
        SwitchRow(stringResource(R.string.skip_buttons), settings.skipButtons) { enabled ->
            container.scope.launch { container.setSkipButtons(enabled) }
        }
        if (settings.skipButtons) {
            SwitchRow(stringResource(R.string.skip_alone), settings.skipAlone) { enabled ->
                container.scope.launch { container.setSkipAlone(enabled) }
            }
        }
        Text(
            text = stringResource(R.string.skip_explanation),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun TmdbSection(container: AppContainer, settings: Settings) {
    val status by container.metadata.status.collectAsState()
    // Bewusst nicht rememberSaveable: Der Schlüssel soll nicht in den Zustand der Activity wandern.
    var key by remember { mutableStateOf(settings.tmdbKey) }
    var message by remember { mutableStateOf<Int?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun save(value: String, success: Int) {
        isBusy = true
        message = null
        scope.launch {
            message = try {
                container.saveTmdbKey(value)
                success
            } catch (e: TmdbException) {
                problemText(e.problem)
            } finally {
                isBusy = false
            }
        }
    }

    Section(stringResource(R.string.settings_tmdb)) {
        Text(stringResource(R.string.tmdb_explanation), color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(
            value = key,
            onValueChange = { key = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.tmdb_key)) },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            singleLine = true,
            shape = CardShape,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { save(key, R.string.tmdb_saved) },
                enabled = !isBusy && key.isNotBlank(),
            ) {
                Text(stringResource(R.string.tmdb_save))
            }
            if (settings.tmdbKey.isNotEmpty()) {
                TextButton(
                    onClick = {
                        key = ""
                        save("", R.string.tmdb_removed)
                    },
                    enabled = !isBusy,
                ) {
                    Text(stringResource(R.string.tmdb_remove))
                }
            }
        }
        message?.let {
            Text(stringResource(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        when (val shown = status) {
            is MetadataStatus.Running -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(
                    text = stringResource(R.string.tmdb_running, shown.done, shown.total),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            is MetadataStatus.Failed -> Text(
                text = stringResource(problemText(shown.problem)),
                color = MaterialTheme.colorScheme.error,
            )
            MetadataStatus.Idle -> Unit
        }
        if (settings.tmdbKey.isNotEmpty()) {
            OutlinedButton(
                onClick = { container.scope.launch { container.retryMetadata() } },
                enabled = status !is MetadataStatus.Running,
            ) {
                Text(stringResource(R.string.tmdb_retry))
            }
        }
        Text(
            text = stringResource(R.string.tmdb_notice),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
