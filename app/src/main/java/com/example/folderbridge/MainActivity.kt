package com.example.folderbridge

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import com.example.folderbridge.data.QueuedFolder
import com.example.folderbridge.data.SyncStore
import com.example.folderbridge.media.AlbumScanner
import com.example.folderbridge.share.OneDriveShareLauncher
import com.example.folderbridge.worker.AlbumWatchWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val autoTrigger = intent?.getBooleanExtra("auto_trigger_upload", false) ?: false
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    FolderBridgeScreen(autoTriggerFromNotification = autoTrigger)
                }
            }
        }
    }
}

@Composable
fun FolderBridgeScreen(autoTriggerFromNotification: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { SyncStore(context) }
    val scanner = remember { AlbumScanner(context) }

    var targetFolder by remember { mutableStateOf(store.targetOneDriveNote) }
    var includeVideos by remember { mutableStateOf(store.includeVideos) }
    var autoSyncEnabled by remember { mutableStateOf(store.autoSyncEnabled) }
    var selectedFolders by remember { mutableStateOf<List<QueuedFolder>>(store.getSelectedFolders()) }
    var newAlbumCount by remember { mutableStateOf(0) }
    var detectedAlbumNames by remember { mutableStateOf<List<String>>(emptyList()) }
    var statusText by remember { mutableStateOf(store.lastStatusSummary) }
    var hasPermission by remember { mutableStateOf(false) }

    val oneDriveInstalled = remember { OneDriveShareLauncher.isOneDriveInstalled(context) }

    fun refreshAlbumScan(triggerUploadAfter: Boolean = false) {
        scope.launch {
            val pending = withContext(Dispatchers.IO) {
                scanner.scanAlbumFolders(includeVideos).filterNot { store.isSynced(it.uniqueKey) }
            }
            newAlbumCount = pending.size
            detectedAlbumNames = pending.map { it.albumFolderName }.distinct()

            if (triggerUploadAfter && pending.isNotEmpty()) {
                OneDriveShareLauncher.sendToOneDrive(context, pending, targetFolder)
                    .onSuccess { (sent, total) ->
                        store.markAllSynced(pending.take(sent).map { it.uniqueKey })
                        statusText = if (total > sent) {
                            "Sent $sent of $total album files to OneDrive (tap again for remaining)"
                        } else {
                            "Sent $sent album file(s) to OneDrive"
                        }
                        store.lastStatusSummary = statusText
                        refreshAlbumScan(false)
                    }
                    .onFailure { err ->
                        statusText = "Share failed: ${err.message ?: "Unknown error"}"
                    }
            }
        }
    }

    val requiredPermissions = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                add(Manifest.permission.READ_MEDIA_VIDEO)
                add(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }.toTypedArray()
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = grants.values.any { it }
        hasPermission = granted
        if (granted) {
            if (autoSyncEnabled) {
                AlbumWatchWorker.schedule(context)
            }
            refreshAlbumScan(triggerUploadAfter = autoTriggerFromNotification)
        } else {
            statusText = "Storage/Photos permission denied — allow in App Settings to scan albums."
        }
    }

    // Safe folder picker launcher
    val addFolderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri == null) {
            statusText = "Folder selection cancelled."
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val (pickedName, count) = withContext(Dispatchers.IO) {
                val doc = runCatching { DocumentFile.fromTreeUri(context, treeUri) }.getOrNull()
                val name = doc?.name ?: treeUri.lastPathSegment ?: "SelectedFolder"
                val filesFound = scanner.scanPickedFolderTree(treeUri).size
                Pair(name, filesFound)
            }
            store.addSelectedFolder(treeUri.toString(), pickedName, count)
            selectedFolders = store.getSelectedFolders()
            statusText = "Added '$pickedName' ($count file(s)) • ${selectedFolders.size} folder(s) queued"
        }
    }

    LaunchedEffect(Unit) {
        permissionLauncher.launch(requiredPermissions)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("FolderBridge • OneDrive Sync", style = MaterialTheme.typography.headlineSmall)

        // Status & Detected Albums Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (oneDriveInstalled)
                        "OneDrive App: Connected & Ready"
                    else
                        "OneDrive App: Will open Share Chooser",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = if (detectedAlbumNames.isEmpty())
                        "Album Scanner: No new album folders pending"
                    else
                        "Detected Albums: ${detectedAlbumNames.joinToString(", ")} ($newAlbumCount files)",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        // Target OneDrive Folder Path
        OutlinedTextField(
            value = targetFolder,
            onValueChange = {
                targetFolder = it
                store.targetOneDriveNote = it
            },
            label = { Text("OneDrive Destination Folder Path") },
            placeholder = { Text("e.g. Work/SitePhotos") },
            modifier = Modifier.fillMaxWidth()
        )

        // Include Videos Switch
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Include Videos")
            Switch(
                checked = includeVideos,
                onCheckedChange = {
                    includeVideos = it
                    store.includeVideos = it
                    if (hasPermission) refreshAlbumScan()
                }
            )
        }

        // Auto-Sync Toggle Switch
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Auto-Sync New Album Folders")
                Text(
                    text = "Checks every 15 min & alerts when new albums appear",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Switch(
                checked = autoSyncEnabled,
                onCheckedChange = {
                    autoSyncEnabled = it
                    store.autoSyncEnabled = it
                    if (it) {
                        AlbumWatchWorker.schedule(context)
                        AlbumWatchWorker.runNow(context)
                        statusText = "Auto-Sync enabled for /${targetFolder.trim('/')}"
                    } else {
                        AlbumWatchWorker.cancel(context)
                        statusText = "Auto-Sync paused"
                    }
                }
            )
        }

        // Save & Auto-Sync Now Button
        Button(
            onClick = {
                store.targetOneDriveNote = targetFolder
                store.autoSyncEnabled = true
                autoSyncEnabled = true
                AlbumWatchWorker.schedule(context)
                AlbumWatchWorker.runNow(context)
                refreshAlbumScan(triggerUploadAfter = true)
                statusText = "Auto-Sync saved & scanning album folders..."
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Save & Auto-Sync Now")
        }

        // Upload New Album Folders Button
        FilledTonalButton(
            onClick = {
                scope.launch {
                    val pending = withContext(Dispatchers.IO) {
                        scanner.scanAlbumFolders(includeVideos).filterNot { store.isSynced(it.uniqueKey) }
                    }
                    if (pending.isEmpty()) {
                        statusText = "No new album folders found. Tap 'Rescan Albums' or use '+ Add Folder'."
                    } else {
                        OneDriveShareLauncher.sendToOneDrive(context, pending, targetFolder)
                            .onSuccess { (sent, total) ->
                                store.markAllSynced(pending.take(sent).map { it.uniqueKey })
                                statusText = if (total > sent) {
                                    "Sent $sent of $total album files to OneDrive (tap again for next batch)"
                                } else {
                                    "Sent $sent album file(s) to OneDrive"
                                }
                                store.lastStatusSummary = statusText
                                refreshAlbumScan()
                            }
                            .onFailure { err ->
                                statusText = "Could not open OneDrive share: ${err.message}"
                            }
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Upload New Album Folders ($newAlbumCount)")
        }

        // Manual Multi-Folder Picker + Upload Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = {
                    runCatching {
                        addFolderLauncher.launch(null)
                    }.onFailure { err ->
                        statusText = "Folder picker unavailable on this device: ${err.message}"
                    }
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("+ Add Folder")
            }

            Button(
                onClick = {
                    scope.launch {
                        val uris = selectedFolders.mapNotNull {
                            runCatching { Uri.parse(it.uriString) }.getOrNull()
                        }
                        val items = withContext(Dispatchers.IO) {
                            scanner.scanMultiplePickedFolders(uris)
                        }
                        if (items.isEmpty()) {
                            statusText = "Selected folders contain 0 readable files."
                        } else {
                            OneDriveShareLauncher.sendToOneDrive(context, items, targetFolder)
                                .onSuccess { (sent, total) ->
                                    statusText = if (total > sent) {
                                        "Sent $sent of $total file(s) from ${uris.size} folder(s) to OneDrive"
                                    } else {
                                        "Sent $sent file(s) from ${uris.size} folder(s) to OneDrive"
                                    }
                                    store.lastStatusSummary = statusText
                                }
                                .onFailure { err ->
                                    statusText = "Could not open OneDrive share: ${err.message}"
                                }
                        }
                    }
                },
                enabled = selectedFolders.isNotEmpty(),
                modifier = Modifier.weight(1f)
            ) {
                Text("Upload (${selectedFolders.size})")
            }
        }

        // Queued Folders List
        if (selectedFolders.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Selected Folders:", style = MaterialTheme.typography.labelLarge)
                TextButton(onClick = {
                    store.clearSelectedFolders()
                    selectedFolders = emptyList()
                }) {
                    Text("Clear All")
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                selectedFolders.forEach { folder ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${folder.displayName} (${folder.fileCount} files) → OneDrive/${targetFolder.trim('/')}",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = {
                                store.removeSelectedFolder(folder.uriString)
                                selectedFolders = store.getSelectedFolders()
                            }) {
                                Text("Remove")
                            }
                        }
                    }
                }
            }
        }

        Text(text = statusText, style = MaterialTheme.typography.bodySmall)
    }
}
