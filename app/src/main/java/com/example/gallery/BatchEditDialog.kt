package com.example.gallery

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.Album
import com.example.domain.model.Preset
import com.example.domain.model.SyncCategory

@Composable
fun BatchEditDialog(
    selectedCount: Int,
    presets: List<Preset>,
    hasCopiedAdjustments: Boolean,
    onApplyPreset: (Preset, Set<SyncCategory>) -> Unit,
    onSyncCopied: (Set<SyncCategory>) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedCategories by remember {
        mutableStateOf(
            setOf(
                SyncCategory.LIGHT,
                SyncCategory.COLOR,
                SyncCategory.CURVES,
                SyncCategory.HSL,
                SyncCategory.COLOR_GRADING,
                SyncCategory.EFFECTS,
                SyncCategory.DETAIL
            )
        )
    }
    var selectedPreset by remember { mutableStateOf(presets.firstOrNull()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edição em lote ($selectedCount fotos)") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
            ) {
                Text(
                    text = "Categorias a sincronizar:",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                SyncCategory.entries.chunked(2).forEach { pair ->
                    Row(modifier = Modifier.fillMaxWidth()) {
                        pair.forEach { cat ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable {
                                        selectedCategories = if (cat in selectedCategories) {
                                            selectedCategories - cat
                                        } else {
                                            selectedCategories + cat
                                        }
                                    }
                            ) {
                                Checkbox(
                                    checked = cat in selectedCategories,
                                    onCheckedChange = { checked ->
                                        selectedCategories = if (checked) selectedCategories + cat else selectedCategories - cat
                                    }
                                )
                                Text(cat.labelPt, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }

                if (hasCopiedAdjustments) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { onSyncCopied(selectedCategories) },
                        enabled = selectedCategories.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Colar ajustes copiados nas $selectedCount fotos")
                    }
                }

                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Ou aplicar predefinição:",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 180.dp)
                ) {
                    items(presets, key = { it.id }) { preset ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedPreset = preset }
                                .padding(vertical = 4.dp)
                        ) {
                            RadioButton(
                                selected = selectedPreset?.id == preset.id,
                                onClick = { selectedPreset = preset }
                            )
                            Column {
                                Text(preset.name, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    preset.category.labelPt,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { selectedPreset?.let { onApplyPreset(it, selectedCategories) } },
                enabled = selectedPreset != null && selectedCategories.isNotEmpty()
            ) {
                Text(stringResource(R.string.action_apply))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
fun AddToAlbumDialog(
    albums: List<Album>,
    onSelectAlbum: (String) -> Unit,
    onCreateAlbum: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var newAlbumName by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.action_add_to_album)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (albums.isEmpty()) {
                    Text(
                        text = "Nenhum álbum criado ainda. Crie um abaixo:",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 200.dp)) {
                        items(albums, key = { it.id }) { album ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectAlbum(album.id) }
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(album.name, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    "${album.photoCount}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = newAlbumName,
                        onValueChange = { newAlbumName = it },
                        label = { Text("Novo álbum") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            onCreateAlbum(newAlbumName)
                            newAlbumName = ""
                        },
                        enabled = newAlbumName.isNotBlank()
                    ) {
                        Text("Criar")
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        }
    )
}
