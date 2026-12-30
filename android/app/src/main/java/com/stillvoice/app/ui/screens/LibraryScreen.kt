package com.stillvoice.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.stillvoice.app.model.Folder
import com.stillvoice.app.model.LibraryFilter
import com.stillvoice.app.model.Recording
import com.stillvoice.app.model.RecordingSource
import com.stillvoice.app.model.SortOrder
import com.stillvoice.app.ui.components.AcousticBackdrop
import com.stillvoice.app.ui.components.BackdropMode
import com.stillvoice.app.ui.components.EmptyStateCard
import com.stillvoice.app.ui.components.HairlineDivider
import com.stillvoice.app.ui.theme.MonoMicro
import com.stillvoice.app.ui.theme.StillVoiceTheme
import com.stillvoice.app.ui.util.formatDurationShort
import com.stillvoice.app.ui.util.formatRelativeDate

/**
 * Calm, uncluttered Library screen with expandable search, multi-select batch delete,
 * single filter strip, Folders sheet, Recycle Bin sheet (with batch Delete Forever),
 * and clean aligned recording rows.
 */
@Composable
fun LibraryScreen(
    recordings: List<Recording>,
    trashedRecordings: List<Recording>,
    folders: List<Folder>,
    activeFilter: LibraryFilter,
    activeFolderId: String?,
    sortOrder: SortOrder,
    searchQuery: String,
    onFilterChange: (LibraryFilter) -> Unit,
    onFolderSelect: (String?) -> Unit,
    onCreateFolder: (String) -> Unit,
    onSortChange: (SortOrder) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onOpenRecording: (Recording) -> Unit,
    onRenameRecording: (Recording, String) -> Unit,
    onExportRecording: (Recording) -> Unit,
    onMoveToFolder: (Recording, String?) -> Unit,
    onToggleStar: (Recording) -> Unit,
    onShareRecording: (Recording) -> Unit,
    onShareMany: (Set<String>) -> Unit = {},
    onDeleteRecording: (Recording) -> Unit,
    onDeleteMany: (Set<String>) -> Unit = {},
    onRestoreRecording: (Recording) -> Unit,
    onDeleteForever: (Recording) -> Unit,
    onDeleteManyForever: (Set<String>) -> Unit = {},
    onEmptyTrash: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = StillVoiceTheme.colors
    var searchExpanded by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showFoldersSheet by remember { mutableStateOf(false) }
    var showTrashSheet by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<Recording?>(null) }
    var moveTarget by remember { mutableStateOf<Recording?>(null) }

    var isMultiSelect by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }

    AcousticBackdrop(
        mode = BackdropMode.IDLE,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            if (isMultiSelect) {
                // Multi-select top bar: Cancel | "N selected" | Select All
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TextButton(
                        onClick = {
                            isMultiSelect = false
                            selectedIds = emptySet()
                        },
                    ) {
                        Text("Cancel", color = colors.textMuted)
                    }
                    Text(
                        text = "${selectedIds.size} selected",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary,
                    )
                    val allSelected = recordings.isNotEmpty() && selectedIds.size == recordings.size
                    TextButton(
                        onClick = {
                            selectedIds = if (allSelected) emptySet() else recordings.map { it.id }.toSet()
                        },
                    ) {
                        Text(
                            text = if (allSelected) "None" else "Select All",
                            color = colors.brass,
                        )
                    }
                }
            } else {
                // Clean normal header with Select, Search, Sort, and Recycle Bin icons
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, end = 8.dp, top = 12.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Library",
                        style = MaterialTheme.typography.headlineLarge,
                        color = colors.textPrimary,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (recordings.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    isMultiSelect = true
                                    selectedIds = emptySet()
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Checklist,
                                    contentDescription = "Select multiple",
                                    tint = colors.textMuted,
                                )
                            }
                        }
                        IconButton(
                            onClick = {
                                searchExpanded = !searchExpanded
                                if (!searchExpanded) onSearchQueryChange("")
                            },
                        ) {
                            Icon(
                                imageVector = if (searchExpanded) Icons.Outlined.Close else Icons.Outlined.Search,
                                contentDescription = "Search",
                                tint = if (searchExpanded || searchQuery.isNotBlank()) colors.brass else colors.textMuted,
                            )
                        }
                        Box {
                            IconButton(onClick = { showSortMenu = true }) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.Sort,
                                    contentDescription = "Sort",
                                    tint = colors.textMuted,
                                )
                            }
                            DropdownMenu(
                                expanded = showSortMenu,
                                onDismissRequest = { showSortMenu = false },
                                containerColor = colors.surfaceElevated,
                            ) {
                                SortOrder.entries.forEach { order ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = order.displayName,
                                                color = if (order == sortOrder) colors.brass else colors.textPrimary,
                                            )
                                        },
                                        trailingIcon = if (order == sortOrder) {
                                            { Icon(Icons.Rounded.Check, null, tint = colors.brass, modifier = Modifier.size(16.dp)) }
                                        } else null,
                                        onClick = {
                                            onSortChange(order)
                                            showSortMenu = false
                                        },
                                    )
                                }
                            }
                        }
                        IconButton(onClick = { showTrashSheet = true }) {
                            BadgedBox(
                                badge = {
                                    if (trashedRecordings.isNotEmpty()) {
                                        Badge(
                                            containerColor = colors.ember,
                                            contentColor = colors.onEmber,
                                        ) {
                                            Text("${trashedRecordings.size}")
                                        }
                                    }
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteOutline,
                                    contentDescription = "Recycle bin",
                                    tint = colors.textMuted,
                                )
                            }
                        }
                    }
                }
            }

            // Expandable search bar
            AnimatedVisibility(visible = searchExpanded && !isMultiSelect) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    placeholder = { Text("Search recordings…", color = colors.textMuted) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.brass,
                        unfocusedBorderColor = colors.border,
                        focusedContainerColor = colors.surfaceCard,
                        unfocusedContainerColor = colors.surfaceCard,
                        focusedTextColor = colors.textPrimary,
                        unfocusedTextColor = colors.textPrimary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 6.dp),
                )
            }

            // Single clean horizontal filter strip + Folders pill
            if (!isMultiSelect) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LibraryFilter.entries.forEach { filter ->
                        val selected = activeFilter == filter && activeFolderId == null
                        FilterPill(
                            label = filter.displayName,
                            selected = selected,
                            onClick = {
                                onFolderSelect(null)
                                onFilterChange(filter)
                            },
                        )
                    }
                    val activeFolderName = folders.firstOrNull { it.id == activeFolderId }?.name
                    FilterPill(
                        label = activeFolderName ?: "Folders",
                        selected = activeFolderId != null,
                        leadingFolderIcon = true,
                        onClick = { showFoldersSheet = true },
                    )
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.borderSubtle)

            if (recordings.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    EmptyStateCard(
                        icon = Icons.Outlined.GraphicEq,
                        title = if (searchQuery.isNotBlank()) "No matches" else "Nothing here yet",
                        description = if (searchQuery.isNotBlank()) {
                            "Try a different keyword or filter."
                        } else {
                            "Record a voice memo or import an audio file to see it here."
                        },
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 8.dp),
                ) {
                    items(recordings, key = { it.id }) { recording ->
                        val checked = recording.id in selectedIds
                        RecordingRowItem(
                            recording = recording,
                            folderName = folders.firstOrNull { it.id == recording.folderId }?.name,
                            isMultiSelect = isMultiSelect,
                            isSelected = checked,
                            onClick = {
                                if (isMultiSelect) {
                                    selectedIds = if (checked) selectedIds - recording.id else selectedIds + recording.id
                                } else {
                                    onOpenRecording(recording)
                                }
                            },
                            onRename = { renameTarget = recording },
                            onExport = { onExportRecording(recording) },
                            onMoveToFolder = { moveTarget = recording },
                            onToggleStar = { onToggleStar(recording) },
                            onShare = { onShareRecording(recording) },
                            onDelete = { onDeleteRecording(recording) },
                        )
                        HairlineDivider(modifier = Modifier.padding(horizontal = 8.dp))
                    }
                }
            }

            // Sleek bottom batch action bar in multi-select mode
            AnimatedVisibility(
                visible = isMultiSelect,
                enter = slideInVertically { it },
                exit = slideOutVertically { it },
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = colors.surfaceCard,
                    tonalElevation = 4.dp,
                ) {
                    Column {
                        HorizontalDivider(thickness = 1.dp, color = colors.border)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Button(
                                enabled = selectedIds.isNotEmpty(),
                                onClick = {
                                    onShareMany(selectedIds)
                                    isMultiSelect = false
                                    selectedIds = emptySet()
                                },
                                modifier = Modifier.weight(1f).height(48.dp),
                                shape = RoundedCornerShape(999.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.brass,
                                    contentColor = colors.onBrass,
                                ),
                            ) {
                                Icon(Icons.Outlined.Share, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Share (${selectedIds.size})")
                            }
                            Button(
                                enabled = selectedIds.isNotEmpty(),
                                onClick = {
                                    onDeleteMany(selectedIds)
                                    isMultiSelect = false
                                    selectedIds = emptySet()
                                },
                                modifier = Modifier.weight(1f).height(48.dp),
                                shape = RoundedCornerShape(999.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.ember,
                                    contentColor = colors.onEmber,
                                ),
                            ) {
                                Icon(Icons.Outlined.DeleteOutline, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Delete (${selectedIds.size})")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showFoldersSheet) {
        FoldersSheet(
            folders = folders,
            activeFolderId = activeFolderId,
            onSelectFolder = {
                onFolderSelect(it)
                showFoldersSheet = false
            },
            onCreateFolder = onCreateFolder,
            onDismiss = { showFoldersSheet = false },
        )
    }

    if (showTrashSheet) {
        RecycleBinSheet(
            trashed = trashedRecordings,
            onRestore = onRestoreRecording,
            onDeleteForever = onDeleteForever,
            onDeleteManyForever = onDeleteManyForever,
            onEmptyTrash = onEmptyTrash,
            onDismiss = { showTrashSheet = false },
        )
    }

    renameTarget?.let { target ->
        RenameDialog(
            currentTitle = target.title,
            onConfirm = {
                onRenameRecording(target, it)
                renameTarget = null
            },
            onDismiss = { renameTarget = null },
        )
    }

    moveTarget?.let { target ->
        MoveToFolderSheet(
            folders = folders,
            currentFolderId = target.folderId,
            onSelect = { folderId ->
                onMoveToFolder(target, folderId)
                moveTarget = null
            },
            onDismiss = { moveTarget = null },
        )
    }
}

@Composable
private fun FilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    leadingFolderIcon: Boolean = false,
) {
    val colors = StillVoiceTheme.colors
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier = Modifier
            .heightIn(min = 36.dp)
            .clip(shape)
            .background(if (selected) colors.brass else colors.surfaceCard)
            .border(1.dp, if (selected) colors.brass else colors.border, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingFolderIcon) {
            Icon(
                imageVector = Icons.Outlined.Folder,
                contentDescription = null,
                tint = if (selected) colors.onBrass else colors.textMuted,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.width(5.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) colors.onBrass else colors.textMuted,
            maxLines = 1,
        )
    }
}

@Composable
private fun RecordingRowItem(
    recording: Recording,
    folderName: String?,
    isMultiSelect: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onExport: () -> Unit,
    onMoveToFolder: () -> Unit,
    onToggleStar: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = StillVoiceTheme.colors
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (isSelected) colors.brassContainer.copy(alpha = 0.25f) else colors.background.copy(alpha = 0f))
            .clickable(onClick = onClick)
            .padding(start = 24.dp, end = if (isMultiSelect) 20.dp else 8.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isMultiSelect) {
            Icon(
                imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                contentDescription = if (isSelected) "Selected" else "Not selected",
                tint = if (isSelected) colors.brass else colors.textMuted,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(12.dp))
        }

        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = recording.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (recording.isStarred) {
                    Icon(
                        imageVector = Icons.Rounded.Star,
                        contentDescription = "Starred",
                        tint = colors.brass,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val srcLabel = if (recording.source == RecordingSource.IMPORTED) "Imported · " else ""
                val meta = "$srcLabel${formatRelativeDate(recording.createdAtMs)} · ${formatDurationShort(recording.durationMs)} · ${recording.format.name}"
                Text(
                    text = meta,
                    style = MonoMicro,
                    color = colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (!folderName.isNullOrBlank()) {
                    Text(
                        text = "· $folderName",
                        style = MonoMicro,
                        color = colors.textMuted.copy(alpha = 0.75f),
                        maxLines = 1,
                    )
                }
            }
        }

        if (recording.hasEnhancedVariant) {
            Spacer(Modifier.width(8.dp))
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(colors.tealContainer)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(colors.teal),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = "Clean",
                    style = MonoMicro,
                    color = colors.onTealContainer,
                )
            }
        }

        if (!isMultiSelect) {
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(
                        imageVector = Icons.Outlined.MoreVert,
                        contentDescription = "More actions",
                        tint = colors.textMuted,
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = colors.surfaceElevated,
                ) {
                    DropdownMenuItem(
                        text = { Text("Rename", color = colors.textPrimary) },
                        leadingIcon = { Icon(Icons.Outlined.DriveFileRenameOutline, null, tint = colors.textMuted) },
                        onClick = { menuExpanded = false; onRename() },
                    )
                    DropdownMenuItem(
                        text = { Text("Save to Folder", color = colors.textPrimary) },
                        leadingIcon = { Icon(Icons.Outlined.Folder, null, tint = colors.textMuted) },
                        onClick = { menuExpanded = false; onExport() },
                    )
                    DropdownMenuItem(
                        text = { Text("Move to Folder", color = colors.textPrimary) },
                        leadingIcon = { Icon(Icons.Outlined.FolderOpen, null, tint = colors.textMuted) },
                        onClick = { menuExpanded = false; onMoveToFolder() },
                    )
                    DropdownMenuItem(
                        text = { Text(if (recording.isStarred) "Unstar" else "Star", color = colors.textPrimary) },
                        leadingIcon = {
                            Icon(
                                if (recording.isStarred) Icons.Rounded.Star else Icons.Outlined.StarBorder,
                                null,
                                tint = colors.brass,
                            )
                        },
                        onClick = { menuExpanded = false; onToggleStar() },
                    )
                    DropdownMenuItem(
                        text = { Text("Share", color = colors.textPrimary) },
                        leadingIcon = { Icon(Icons.Outlined.Share, null, tint = colors.textMuted) },
                        onClick = { menuExpanded = false; onShare() },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete", color = colors.ember) },
                        leadingIcon = { Icon(Icons.Outlined.DeleteOutline, null, tint = colors.ember) },
                        onClick = { menuExpanded = false; onDelete() },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FoldersSheet(
    folders: List<Folder>,
    activeFolderId: String?,
    onSelectFolder: (String?) -> Unit,
    onCreateFolder: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = StillVoiceTheme.colors
    var newName by remember { mutableStateOf("") }
    var showCreate by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surfaceCard,
        dragHandle = { BottomSheetDefaults.DragHandle(color = colors.border) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Folders", style = MaterialTheme.typography.headlineMedium, color = colors.textPrimary)
                TextButton(onClick = { showCreate = !showCreate }) {
                    Icon(Icons.Outlined.CreateNewFolder, null, tint = colors.brass, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("New", color = colors.brass)
                }
            }

            AnimatedVisibility(visible = showCreate) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        placeholder = { Text("Folder name", color = colors.textMuted) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                    )
                    TextButton(
                        enabled = newName.isNotBlank(),
                        onClick = {
                            onCreateFolder(newName.trim())
                            newName = ""
                            showCreate = false
                        },
                    ) {
                        Text("Create", color = colors.brass)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            FolderSheetRow(
                label = "All recordings",
                selected = activeFolderId == null,
                onClick = { onSelectFolder(null) },
            )
            folders.forEach { folder ->
                HairlineDivider()
                FolderSheetRow(
                    label = folder.name,
                    selected = folder.id == activeFolderId,
                    onClick = { onSelectFolder(folder.id) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoveToFolderSheet(
    folders: List<Folder>,
    currentFolderId: String?,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = StillVoiceTheme.colors
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surfaceCard,
        dragHandle = { BottomSheetDefaults.DragHandle(color = colors.border) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
        ) {
            Text("Move to Folder", style = MaterialTheme.typography.headlineMedium, color = colors.textPrimary)
            Spacer(Modifier.height(12.dp))
            FolderSheetRow("No folder", currentFolderId == null) { onSelect(null) }
            folders.forEach { folder ->
                HairlineDivider()
                FolderSheetRow(folder.name, folder.id == currentFolderId) { onSelect(folder.id) }
            }
        }
    }
}

@Composable
private fun FolderSheetRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = StillVoiceTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Folder, null, tint = if (selected) colors.brass else colors.textMuted, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Text(label, style = MaterialTheme.typography.bodyLarge, color = if (selected) colors.brass else colors.textPrimary)
        }
        if (selected) {
            Icon(Icons.Rounded.Check, null, tint = colors.brass, modifier = Modifier.size(18.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecycleBinSheet(
    trashed: List<Recording>,
    onRestore: (Recording) -> Unit,
    onDeleteForever: (Recording) -> Unit,
    onDeleteManyForever: (Set<String>) -> Unit,
    onEmptyTrash: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = StillVoiceTheme.colors
    var selectMode by remember { mutableStateOf(false) }
    var pickedIds by remember { mutableStateOf(setOf<String>()) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surfaceCard,
        dragHandle = { BottomSheetDefaults.DragHandle(color = colors.border) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Recycle Bin", style = MaterialTheme.typography.headlineMedium, color = colors.textPrimary)
                if (trashed.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = {
                                selectMode = !selectMode
                                pickedIds = emptySet()
                            },
                        ) {
                            Text(if (selectMode) "Done" else "Select", color = colors.brass)
                        }
                        if (!selectMode) {
                            TextButton(onClick = onEmptyTrash) {
                                Icon(Icons.Outlined.DeleteSweep, null, tint = colors.ember, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Empty", color = colors.ember)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            if (trashed.isEmpty()) {
                Text(
                    text = "Bin is empty. Deleted recordings stay recoverable here before permanent removal.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textMuted,
                    modifier = Modifier.padding(vertical = 20.dp),
                )
            } else {
                trashed.forEachIndexed { idx, rec ->
                    val checked = rec.id in pickedIds
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = selectMode) {
                                pickedIds = if (checked) pickedIds - rec.id else pickedIds + rec.id
                            }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (selectMode) {
                            Icon(
                                imageVector = if (checked) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                                contentDescription = null,
                                tint = if (checked) colors.ember else colors.textMuted,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = rec.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = formatDurationShort(rec.durationMs),
                                style = MonoMicro,
                                color = colors.textMuted,
                            )
                        }
                        if (!selectMode) {
                            IconButton(onClick = { onRestore(rec) }) {
                                Icon(Icons.Outlined.RestoreFromTrash, "Restore", tint = colors.teal)
                            }
                            IconButton(onClick = { onDeleteForever(rec) }) {
                                Icon(Icons.Outlined.DeleteOutline, "Delete forever", tint = colors.ember)
                            }
                        }
                    }
                    if (idx < trashed.lastIndex) HairlineDivider()
                }
                if (selectMode && pickedIds.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = {
                            onDeleteManyForever(pickedIds)
                            pickedIds = emptySet()
                            selectMode = false
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.ember, contentColor = colors.onEmber),
                    ) {
                        Text("Delete Forever (${pickedIds.size})")
                    }
                }
            }
        }
    }
}

@Composable
private fun RenameDialog(
    currentTitle: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = StillVoiceTheme.colors
    var text by remember(currentTitle) { mutableStateOf(currentTitle) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceCard,
        title = { Text("Rename Recording", color = colors.textPrimary) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                enabled = text.isNotBlank(),
                onClick = { onConfirm(text.trim()) },
            ) {
                Text("Save", color = colors.brass)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = colors.textMuted)
            }
        },
    )
}
