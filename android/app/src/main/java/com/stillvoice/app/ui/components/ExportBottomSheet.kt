package com.stillvoice.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.stillvoice.app.model.AudioFormat
import com.stillvoice.app.model.ExportTarget
import com.stillvoice.app.model.SaveDestination
import com.stillvoice.app.model.SaveDestinationType
import com.stillvoice.app.ui.theme.StillVoiceTheme

enum class ExportDestinationChoice {
    DEFAULT_PUBLIC,
    SAVED_SAF,
    PICK_NEW_FOLDER,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportBottomSheet(
    title: String,
    hasEnhancedVariant: Boolean,
    defaultFormat: AudioFormat,
    currentDestination: SaveDestination,
    onDismiss: () -> Unit,
    onConfirmExport: (target: ExportTarget, format: AudioFormat, destinationChoice: ExportDestinationChoice) -> Unit,
    onPickNewFolder: () -> Unit,
) {
    val colors = StillVoiceTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var selectedTarget by remember(hasEnhancedVariant) {
        mutableStateOf(if (hasEnhancedVariant) ExportTarget.CLEAN else ExportTarget.ORIGINAL)
    }
    var selectedFormat by remember(defaultFormat) { mutableStateOf(defaultFormat) }
    var selectedDestination by remember(currentDestination) {
        mutableStateOf(
            if (currentDestination.type == SaveDestinationType.SAF_TREE && !currentDestination.treeUriString.isNullOrBlank()) {
                ExportDestinationChoice.SAVED_SAF
            } else {
                ExportDestinationChoice.DEFAULT_PUBLIC
            },
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surfaceCard,
        contentColor = colors.textPrimary,
        dragHandle = { BottomSheetDefaults.DragHandle(color = colors.border) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
        ) {
            Text(
                text = "Save Audio",
                style = MaterialTheme.typography.headlineMedium,
                color = colors.textPrimary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(Modifier.height(20.dp))

            // Version selector
            Text(
                text = "VERSION",
                style = MaterialTheme.typography.labelSmall,
                color = colors.textMuted,
            )
            Spacer(Modifier.height(8.dp))
            val targetOptions = if (hasEnhancedVariant) {
                listOf(
                    SegmentedOption(ExportTarget.ORIGINAL, "Original"),
                    SegmentedOption(ExportTarget.CLEAN, "Clean"),
                    SegmentedOption(ExportTarget.BOTH, "Both"),
                )
            } else {
                listOf(SegmentedOption(ExportTarget.ORIGINAL, "Original"))
            }
            SegmentedPillRow(
                options = targetOptions,
                selected = selectedTarget,
                onSelect = { selectedTarget = it },
                useTealAccent = selectedTarget == ExportTarget.CLEAN,
            )

            Spacer(Modifier.height(18.dp))

            // Format selector
            Text(
                text = "FORMAT",
                style = MaterialTheme.typography.labelSmall,
                color = colors.textMuted,
            )
            Spacer(Modifier.height(8.dp))
            SegmentedPillRow(
                options = listOf(
                    SegmentedOption(AudioFormat.WAV, "WAV · Lossless"),
                    SegmentedOption(AudioFormat.M4A, "M4A · Compact"),
                ),
                selected = selectedFormat,
                onSelect = { selectedFormat = it },
            )

            Spacer(Modifier.height(18.dp))

            // Destination choices
            Text(
                text = "DESTINATION",
                style = MaterialTheme.typography.labelSmall,
                color = colors.textMuted,
            )
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.surfaceElevated,
                border = BorderStroke(1.dp, colors.border),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    DestinationOptionRow(
                        label = "Default · ${SaveDestination.DEFAULT_PUBLIC_DISPLAY_PATH}",
                        selected = selectedDestination == ExportDestinationChoice.DEFAULT_PUBLIC,
                        onClick = { selectedDestination = ExportDestinationChoice.DEFAULT_PUBLIC },
                    )
                    if (currentDestination.type == SaveDestinationType.SAF_TREE && !currentDestination.treeUriString.isNullOrBlank()) {
                        HairlineDivider()
                        DestinationOptionRow(
                            label = "Saved · ${currentDestination.displayPath}",
                            selected = selectedDestination == ExportDestinationChoice.SAVED_SAF,
                            onClick = { selectedDestination = ExportDestinationChoice.SAVED_SAF },
                        )
                    }
                    HairlineDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPickNewFolder() }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.FolderOpen,
                            contentDescription = null,
                            tint = colors.brass,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "Choose another folder…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.brass,
                        )
                    }
                }
            }

            Spacer(Modifier.height(24.dp))

            Button(
                onClick = {
                    onConfirmExport(selectedTarget, selectedFormat, selectedDestination)
                    onDismiss()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.brass,
                    contentColor = colors.onBrass,
                ),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Folder,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Save to Folder",
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
private fun DestinationOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = StillVoiceTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = selected,
                onClick = onClick,
                colors = RadioButtonDefaults.colors(
                    selectedColor = colors.brass,
                    unselectedColor = colors.textMuted,
                ),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (selected) colors.textPrimary else colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = colors.brass,
                modifier = Modifier
                    .padding(end = 8.dp)
                    .size(18.dp),
            )
        }
    }
}
