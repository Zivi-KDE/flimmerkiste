package de.zivi.flimmerkiste.ui

import android.content.ActivityNotFoundException
import android.net.Uri
import android.provider.DocumentsContract
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.zivi.flimmerkiste.AppContainer
import de.zivi.flimmerkiste.R
import de.zivi.flimmerkiste.data.DeleteRules
import de.zivi.flimmerkiste.data.VideoFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Fragt vor dem endgültigen Löschen nach. Fehlt die Erlaubnis von Android, holt der Dialog sie vorher ein. */
@Composable
fun DeleteDialog(
    container: AppContainer,
    files: List<VideoFile>,
    /** Was gelöscht wird, zum Beispiel „S1 F1, S1 F2“ oder der Filmtitel. */
    names: String,
    onClose: () -> Unit,
    onDeleted: (List<VideoFile>) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var missing by remember(files) { mutableStateOf(DeleteRules.missingAccess(files, container::canDeleteIn)) }
    var isBusy by remember { mutableStateOf(false) }
    val size = Formatter.formatFileSize(context, DeleteRules.totalSize(files))

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val wanted = missing.firstOrNull()
        if (uri != null && wanted != null) {
            scope.launch {
                // Nur derselbe Ordner hilft weiter. Ein anderer wird nicht nebenbei hinzugefügt.
                if (uri.toString() != wanted || !container.allowDeleting(uri)) {
                    Toast.makeText(context, R.string.delete_wrong_folder, Toast.LENGTH_LONG).show()
                }
                missing = DeleteRules.missingAccess(files, container::canDeleteIn)
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!isBusy) onClose() },
        title = { Text(pluralStringResource(R.plurals.delete_question, files.size, files.size)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(names)
                Text(stringResource(R.string.delete_explanation, size))
                missing.firstOrNull()?.let { tree ->
                    Text(
                        stringResource(R.string.delete_needs_access, container.folderLabel(tree)),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        confirmButton = {
            if (missing.isNotEmpty()) {
                Button(
                    onClick = {
                        try {
                            launcher.launch(startFolder(missing.first()))
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(context, R.string.folder_no_picker, Toast.LENGTH_LONG).show()
                        }
                    },
                ) { Text(stringResource(R.string.delete_allow)) }
            } else {
                Button(
                    enabled = !isBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    onClick = {
                        isBusy = true
                        // Mit der letzten Datei verschwindet auch dieser Dialog. Der Rest muss trotzdem zu Ende laufen.
                        container.scope.launch(Dispatchers.Main) {
                            val gone = container.deleteFiles(files)
                            val text = if (gone.size == files.size) {
                                context.resources.getQuantityString(
                                    R.plurals.delete_done,
                                    gone.size,
                                    gone.size,
                                    Formatter.formatFileSize(context, DeleteRules.totalSize(gone)),
                                )
                            } else {
                                context.getString(R.string.delete_failed, files.size - gone.size, files.size)
                            }
                            Toast.makeText(context, text, Toast.LENGTH_LONG).show()
                            onDeleted(gone)
                        }
                    },
                ) { Text(stringResource(R.string.delete_now)) }
            }
        },
        dismissButton = {
            TextButton(enabled = !isBusy, onClick = onClose) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** Die Auswahl von Android öffnet sich damit gleich im richtigen Ordner. */
private fun startFolder(tree: String): Uri {
    val uri = Uri.parse(tree)
    return DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
}
