package com.stillvoice.app.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.stillvoice.app.model.Recording
import com.stillvoice.app.ui.components.ExportBottomSheet
import com.stillvoice.app.ui.screens.ImportEnhanceScreen
import com.stillvoice.app.ui.screens.LibraryScreen
import com.stillvoice.app.ui.screens.PlayerEditorScreen
import com.stillvoice.app.ui.screens.RecordScreen
import com.stillvoice.app.ui.screens.SettingsScreen
import com.stillvoice.app.ui.theme.StillVoiceTheme
import com.stillvoice.app.ui.viewmodel.MainViewModel
import com.stillvoice.app.ui.viewmodel.UiEvent

private enum class StillVoiceTab(
    val route: String,
    val label: String,
    val icon: ImageVector,
    val selectedIcon: ImageVector,
) {
    RECORD("record", "Record", Icons.Outlined.Mic, Icons.Rounded.Mic),
    ENHANCE("enhance", "Enhance", Icons.Outlined.AutoAwesome, Icons.Rounded.AutoAwesome),
    LIBRARY("library", "Library", Icons.Outlined.LibraryMusic, Icons.Rounded.LibraryMusic),
    SETTINGS("settings", "Settings", Icons.Outlined.Settings, Icons.Rounded.Settings),
}

private const val ROUTE_EDITOR = "editor/{recordingId}"

@Composable
fun StillVoiceNavHost(
    viewModel: MainViewModel,
    onRequestRecordWithPermission: () -> Unit,
    onPickAudioFile: () -> Unit,
    onPickFolderTree: () -> Unit,
    onShareIntent: (android.content.Intent) -> Unit,
) {
    val colors = StillVoiceTheme.colors
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route
    val showBottomBar = currentRoute != ROUTE_EDITOR

    val snackbarHostState = remember { SnackbarHostState() }
    var exportTarget by remember { mutableStateOf<Recording?>(null) }

    val recorderState by viewModel.recorderState.collectAsState()
    val playbackState by viewModel.playbackState.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val filteredRecordings by viewModel.filteredRecordings.collectAsState()
    val trashedRecordings by viewModel.trashedRecordings.collectAsState()
    val allRecordings by viewModel.allRecordings.collectAsState()
    val folders by viewModel.folders.collectAsState()
    val activeFilter by viewModel.libraryFilter.collectAsState()
    val activeFolderId by viewModel.activeFolderId.collectAsState()
    val sortOrder by viewModel.sortOrder.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val importedRecording by viewModel.importedRecording.collectAsState()
    val isImporting by viewModel.isImporting.collectAsState()
    val enhanceProgress by viewModel.enhanceProgress.collectAsState()
    val models by viewModel.models.collectAsState()
    val isAiRuntimeAvailable by viewModel.isAiRuntimeAvailable.collectAsState()
    val enhanceHistoryFlags by viewModel.enhanceHistoryFlags.collectAsState()
    val cloudHealth by viewModel.cloudHealthResult.collectAsState()
    val isTestingCloud by viewModel.isTestingCloud.collectAsState()

    val cloudConfigured = settings.cloudConfig.isConfigured && settings.cloudConfig.privacyConsentGranted

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is UiEvent.Message -> {
                    val result = snackbarHostState.showSnackbar(
                        message = event.text,
                        actionLabel = event.actionLabel,
                    )
                    if (result == SnackbarResult.ActionPerformed) {
                        when {
                            event.undoRecordingIds.isNotEmpty() -> viewModel.restoreMany(event.undoRecordingIds)
                            event.undoRecordingId != null -> viewModel.restoreRecording(event.undoRecordingId)
                        }
                    }
                }
                is UiEvent.ShareIntent -> onShareIntent(event.intent)
                is UiEvent.RequestRecordPermission -> onRequestRecordWithPermission()
                is UiEvent.OpenImportTab -> {
                    navController.navigate(StillVoiceTab.ENHANCE.route) {
                        launchSingleTop = true
                        popUpTo(StillVoiceTab.RECORD.route) { saveState = true }
                        restoreState = true
                    }
                }
                is UiEvent.OpenEditor -> {
                    navController.navigate("editor/${event.recordingId}") {
                        launchSingleTop = true
                    }
                }
            }
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = colors.background,
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = if (currentRoute == ROUTE_EDITOR) {
                    Modifier.navigationBarsPadding().padding(bottom = 78.dp)
                } else {
                    Modifier
                },
            )
        },
        bottomBar = {
            if (showBottomBar) {
                MinimalBottomBar(
                    currentRoute = currentRoute ?: StillVoiceTab.RECORD.route,
                    onSelectTab = { tab ->
                        navController.navigate(tab.route) {
                            launchSingleTop = true
                            popUpTo(StillVoiceTab.RECORD.route) { saveState = true }
                            restoreState = true
                        }
                    },
                )
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = StillVoiceTab.RECORD.route,
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = innerPadding.calculateBottomPadding()),
        ) {
            composable(StillVoiceTab.RECORD.route) {
                RecordScreen(
                    recorderState = recorderState,
                    settings = settings,
                    models = models,
                    onStartRecord = onRequestRecordWithPermission,
                    onPauseRecord = viewModel::pauseRecording,
                    onResumeRecord = viewModel::resumeRecording,
                    onStopAndSave = viewModel::stopAndSaveRecording,
                    onAddMarker = viewModel::addRecorderMarker,
                    onMicGainChange = viewModel::setMicGainDb,
                    onToggleLiveMonitor = viewModel::setLiveMonitorEnabled,
                    onToggleAutoDenoise = viewModel::setAutoDenoiseEnabled,
                    onToggleLiveDenoise = viewModel::setLiveDenoiseEnabled,
                    onPickSaveLocation = onPickFolderTree,
                    onOpenLastSaved = viewModel::openRecordingById,
                    onShareLastSaved = viewModel::shareRecordingById,
                    onOpenEngineSettings = {
                        navController.navigate(StillVoiceTab.SETTINGS.route) {
                            launchSingleTop = true
                            popUpTo(StillVoiceTab.RECORD.route) { saveState = true }
                            restoreState = true
                        }
                    },
                )
            }

            composable(StillVoiceTab.ENHANCE.route) {
                val impFlags = importedRecording?.let { enhanceHistoryFlags[it.id] } ?: (false to false)
                ImportEnhanceScreen(
                    importedRecording = importedRecording,
                    isImporting = isImporting,
                    enhanceProgress = enhanceProgress,
                    playbackState = playbackState,
                    cloudConfigured = cloudConfigured,
                    activeDenoiserId = settings.activeDenoiserId,
                    defaultIsolationLevel = settings.defaultIsolationLevel,
                    canUndoEnhance = impFlags.first,
                    canRedoEnhance = impFlags.second,
                    onPickFile = onPickAudioFile,
                    onEnhanceOptions = { rec, opts, srcPreset -> viewModel.enhanceWithOptions(rec, opts, srcPreset) },
                    onUndoEnhance = { importedRecording?.let(viewModel::undoEnhance) },
                    onRedoEnhance = { importedRecording?.let(viewModel::redoEnhance) },
                    onCancelEnhance = viewModel::cancelEnhance,
                    onTogglePlay = { rec, preset -> viewModel.togglePlay(rec, preset) },
                    onSwitchPreviewPreset = { rec, preset -> viewModel.switchPlaybackPreset(rec, preset) },
                    onSaveToFolder = { exportTarget = it },
                    onOpenInEditor = { rec ->
                        viewModel.loadForPlayback(rec, rec.latestVariant?.preset, autoPlay = false)
                        navController.navigate("editor/${rec.id}")
                    },
                )
            }

            composable(StillVoiceTab.LIBRARY.route) {
                LibraryScreen(
                    recordings = filteredRecordings,
                    trashedRecordings = trashedRecordings,
                    folders = folders,
                    activeFilter = activeFilter,
                    activeFolderId = activeFolderId,
                    sortOrder = sortOrder,
                    searchQuery = searchQuery,
                    onFilterChange = viewModel::setLibraryFilter,
                    onFolderSelect = viewModel::setActiveFolder,
                    onCreateFolder = viewModel::createFolder,
                    onSortChange = viewModel::setSortOrder,
                    onSearchQueryChange = viewModel::setSearchQuery,
                    onOpenRecording = { rec ->
                        viewModel.loadForPlayback(rec, rec.latestVariant?.preset, autoPlay = false)
                        navController.navigate("editor/${rec.id}")
                    },
                    onRenameRecording = viewModel::renameRecording,
                    onExportRecording = { exportTarget = it },
                    onMoveToFolder = viewModel::moveToFolder,
                    onToggleStar = viewModel::toggleStar,
                    onShareRecording = { viewModel.shareRecording(it) },
                    onShareMany = viewModel::shareMany,
                    onDeleteRecording = viewModel::deleteRecording,
                    onDeleteMany = viewModel::deleteMany,
                    onRestoreRecording = { viewModel.restoreRecording(it.id) },
                    onDeleteForever = viewModel::deleteForever,
                    onDeleteManyForever = viewModel::deleteManyForever,
                    onEmptyTrash = viewModel::emptyTrash,
                )
            }

            composable(StillVoiceTab.SETTINGS.route) {
                SettingsScreen(
                    settings = settings,
                    models = models,
                    isAiRuntimeAvailable = isAiRuntimeAvailable,
                    cloudHealthResult = cloudHealth,
                    isTestingCloud = isTestingCloud,
                    onPickDefaultFolder = onPickFolderTree,
                    onResetDefaultFolder = viewModel::resetDefaultFolder,
                    onUpdateAudioDefaults = viewModel::updateAudioDefaults,
                    onToggleAutoDenoise = viewModel::setAutoDenoiseEnabled,
                    onToggleLiveDenoiseOnRecord = viewModel::setLiveDenoiseEnabled,
                    onDefaultIsolationChange = viewModel::setDefaultIsolationLevel,
                    onToggleAutoEmptyTrash = viewModel::setAutoEmptyTrash,
                    onThemeModeChange = viewModel::setThemeMode,
                    onActiveDenoiserChange = viewModel::setActiveDenoiserId,
                    onLiveDenoiserChange = viewModel::setLiveDenoiserId,
                    onNaturalModelChange = viewModel::setNaturalModelId,
                    onStrongModelChange = viewModel::setStrongModelId,
                    onIsolationBackendChange = viewModel::setIsolationBackend,
                    onResetToBestDefaults = viewModel::resetToBestDefaults,
                    onDownloadModel = viewModel::downloadModel,
                    onDeleteModel = viewModel::deleteModel,
                    onSaveCloudConfig = viewModel::saveCloudConfig,
                    onTestCloudConnection = viewModel::testCloudConnection,
                )
            }

            composable(
                route = ROUTE_EDITOR,
                arguments = listOf(navArgument("recordingId") { type = NavType.StringType }),
            ) { entry ->
                val recId = entry.arguments?.getString("recordingId")
                val rec = allRecordings.firstOrNull { it.id == recId }
                if (rec != null) {
                    val recFlags = enhanceHistoryFlags[rec.id] ?: (false to false)
                    PlayerEditorScreen(
                        recording = rec,
                        playbackState = playbackState,
                        enhanceProgress = enhanceProgress,
                        cloudConfigured = cloudConfigured,
                        activeDenoiserId = settings.activeDenoiserId,
                        defaultIsolationLevel = settings.defaultIsolationLevel,
                        canUndoEnhance = recFlags.first,
                        canRedoEnhance = recFlags.second,
                        onBack = { navController.popBackStack() },
                        onShare = { viewModel.shareRecording(rec, playbackState.activePreset) },
                        onExport = { exportTarget = rec },
                        onRenameAndNotes = { title, notes -> viewModel.renameAndUpdateNotes(rec, title, notes) },
                        onTogglePlay = { viewModel.togglePlay(rec) },
                        onSeekMs = viewModel::seekToMs,
                        onSkipByMs = viewModel::skipByMs,
                        onSwitchPreset = { preset -> viewModel.switchPlaybackPreset(rec, preset) },
                        onRunEnhanceOptions = { opts, srcPreset -> viewModel.enhanceWithOptions(rec, opts, srcPreset) },
                        onUndoEnhance = { viewModel.undoEnhance(rec) },
                        onRedoEnhance = { viewModel.redoEnhance(rec) },
                        onCancelEnhance = viewModel::cancelEnhance,
                        onPreviewTrimRange = { s, e -> viewModel.previewTrimRange(rec, s, e) },
                        onStopTrimPreview = viewModel::stopTrimPreview,
                        onExportTrimmed = { s, e, fade, rmPauses ->
                            viewModel.exportTrimmedCopy(rec, s, e, fade, rmPauses)
                        },
                        onExportEdited = { kept, fade, rmPauses, label ->
                            viewModel.exportEditedCopy(rec, kept, fade, rmPauses, label)
                        },
                        onToggleSkipSilence = viewModel::setSkipSilence,
                        onSpeedChange = viewModel::setPlaybackSpeed,
                        onAddMarker = { label -> viewModel.addMarker(rec.id, label) },
                        onDeleteMarker = viewModel::deleteMarker,
                    )
                } else {
                    LaunchedEffect(Unit) { navController.popBackStack() }
                }
            }
        }
    }

    exportTarget?.let { targetRec ->
        ExportBottomSheet(
            title = targetRec.title,
            hasEnhancedVariant = targetRec.hasEnhancedVariant,
            defaultFormat = settings.exportFormat,
            currentDestination = settings.saveDestination,
            onDismiss = { exportTarget = null },
            onConfirmExport = { target, format, choice ->
                viewModel.exportRecording(targetRec, target, format, choice)
            },
            onPickNewFolder = onPickFolderTree,
        )
    }
}

@Composable
private fun MinimalBottomBar(
    currentRoute: String,
    onSelectTab: (StillVoiceTab) -> Unit,
) {
    val colors = StillVoiceTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surfaceCard)
            .navigationBarsPadding(),
    ) {
        HorizontalDivider(thickness = 1.dp, color = colors.borderSubtle)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            StillVoiceTab.entries.forEach { tab ->
                val selected = currentRoute == tab.route
                val tint = if (selected) colors.brass else colors.textMuted
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onSelectTab(tab) }
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = if (selected) tab.selectedIcon else tab.icon,
                        contentDescription = tab.label,
                        tint = tint,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = tint,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
