package com.example.presets.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.ImportHistoryRecord
import com.example.domain.model.LutCategory
import com.example.domain.model.LutDescriptor
import com.example.ui.theme.NumericReadoutStyle
import com.example.xmp.XmpCompatibilityReport
import com.example.xmp.XmpParameterReportItem
import com.example.xmp.XmpParameterStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun XmpCompatibilityReportDialog(
    report: XmpCompatibilityReport,
    onConfirmImport: (customName: String) -> Unit,
    onDismiss: () -> Unit
) {
    var presetName by remember(report) { mutableStateOf(report.presetName) }
    val allItems = remember(report) {
        report.importedParameters + report.approximatedParameters + report.unsupportedParameters
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.xmp_report_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = presetName,
                    onValueChange = { presetName = it },
                    label = { Text("Nome da predefinição") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                // Compatibility summary card
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Compatibilidade estimada", style = MaterialTheme.typography.labelLarge)
                            Text(
                                text = "${report.compatibilityPercent}%",
                                style = NumericReadoutStyle,
                                color = when {
                                    report.compatibilityPercent >= 80 -> Color(0xFF4ADE80)
                                    report.compatibilityPercent >= 45 -> Color(0xFFFBBF24)
                                    else -> MaterialTheme.colorScheme.error
                                }
                            )
                        }
                        Text(
                            text = "Detectados: ${report.totalDevelopParameters} • Importados: ${report.importedParameters.size} • Aproximados: ${report.approximatedParameters.size} • Não suportados: ${report.unsupportedParameters.size}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (report.ignoredMetadata.isNotEmpty()) {
                            Text(
                                text = "Metadados XMP ignorados: ${report.ignoredMetadata.size}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // Missing dependencies or warnings
                if (report.missingDependencies.isNotEmpty() || report.warnings.isNotEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            report.missingDependencies.forEach { dep ->
                                Text(
                                    text = "• Dependência ausente: $dep",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                            report.warnings.forEach { warn ->
                                Text(
                                    text = "• $warn",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 200.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(allItems) { item ->
                        XmpParameterRow(item)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirmImport(presetName.trim().ifEmpty { report.presetName }) },
                enabled = report.importedParameters.isNotEmpty() || report.approximatedParameters.isNotEmpty(),
                modifier = Modifier.testTag("xmp_confirm_import_button")
            ) {
                Text(stringResource(R.string.xmp_import_confirm))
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
private fun XmpParameterRow(item: XmpParameterReportItem) {
    val (icon, tint) = when (item.status) {
        XmpParameterStatus.IMPORTED -> Icons.Default.CheckCircle to Color(0xFF4ADE80)
        XmpParameterStatus.APPROXIMATED -> Icons.Default.Warning to Color(0xFFFBBF24)
        XmpParameterStatus.UNSUPPORTED -> Icons.Default.ErrorOutline to MaterialTheme.colorScheme.error
        XmpParameterStatus.IGNORED_METADATA -> Icons.Default.Info to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(icon, contentDescription = item.status.labelPt, tint = tint, modifier = Modifier.size(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(item.labelPt, style = MaterialTheme.typography.labelMedium)
                Text(item.rawValue, style = NumericReadoutStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (item.notePt.isNotBlank()) {
                Text(
                    text = item.notePt,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun LutInfoDialog(
    lut: LutDescriptor,
    onChangeCategory: ((LutCategory) -> Unit)?,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.lut_info_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(lut.name, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = if (lut.isBuiltIn) "Origem: Biblioteca nativa PH Studio 1.2" else "Origem: Arquivo .cube importado",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text("Tipo / Dimensões: ${lut.dimensionsLabel}", style = NumericReadoutStyle)
                Text(
                    text = "Domínio: [${lut.domainMin.joinToString(", ")}] → [${lut.domainMax.joinToString(", ")}]",
                    style = NumericReadoutStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "Perfil de entrada: ${lut.inputColorProfile.labelPt}",
                    style = MaterialTheme.typography.bodySmall
                )
                if (!lut.sha256.isNullOrBlank()) {
                    Text(
                        text = "SHA-256: ${lut.sha256.take(16)}…",
                        style = NumericReadoutStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (lut.warnings.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    lut.warnings.forEach { warn ->
                        Text(
                            text = "Aviso: $warn",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                if (onChangeCategory != null) {
                    Spacer(Modifier.height(4.dp))
                    Text("Categoria:", style = MaterialTheme.typography.labelLarge)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(LutCategory.entries) { cat ->
                            FilterChip(
                                selected = lut.category == cat,
                                onClick = { onChangeCategory(cat) },
                                label = { Text(cat.labelPt, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        }
    )
}

@Composable
fun ImportHistoryDialog(
    records: List<ImportHistoryRecord>,
    onClearHistory: () -> Unit,
    onDismiss: () -> Unit
) {
    val fmt = remember { SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.import_history_title)) },
        text = {
            if (records.isEmpty()) {
                Text(
                    text = "Nenhuma importação registrada ainda.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(records, key = { it.id }) { rec ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("${rec.itemType} • ${rec.itemName}", style = MaterialTheme.typography.labelLarge)
                                    Text(fmt.format(Date(rec.importedAt)), style = NumericReadoutStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text(
                                    text = "${rec.status} — ${rec.details}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        },
        dismissButton = {
            if (records.isNotEmpty()) {
                TextButton(onClick = onClearHistory) {
                    Text("Limpar", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    )
}
