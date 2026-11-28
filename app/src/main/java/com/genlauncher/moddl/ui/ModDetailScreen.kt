package com.genlauncher.moddl.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.genlauncher.moddl.data.model.CatalogMod
import com.genlauncher.moddl.data.model.ModManifest

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModDetailScreen(
    mod: CatalogMod,
    viewModel: CatalogViewModel,
    onBack: () -> Unit,
) {
    val downloadState by viewModel.downloadState.collectAsState()
    var pendingDownload by remember { mutableStateOf<ModManifest?>(null) }

    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? ->
        val manifest = pendingDownload
        if (uri != null && manifest != null) {
            viewModel.startDownload(manifest, mod.displayName, uri)
        }
        pendingDownload = null
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(mod.displayName) },
                navigationIcon = { Button(onClick = onBack) { Text("<") } },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
            item {
                mod.main?.let { manifest ->
                    InfoSection(title = "Main modification", manifest = manifest) {
                        pendingDownload = manifest
                        folderPicker.launch(null)
                    }
                }
            }
            items(mod.patches) { patch ->
                InfoSection(title = "Patch", manifest = patch) {
                    pendingDownload = patch
                    folderPicker.launch(null)
                }
            }
            items(mod.addons) { addon ->
                InfoSection(title = "Addon", manifest = addon) {
                    pendingDownload = addon
                    folderPicker.launch(null)
                }
            }

            item {
                when (val s = downloadState) {
                    is DownloadUiState.Running -> Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
                        Text("Downloading: ${s.fileName} (${s.filesDone}/${s.filesTotal} files)")
                        val fraction = if (s.total != null && s.total > 0) {
                            (s.bytes.toFloat() / s.total.toFloat()).coerceIn(0f, 1f)
                        } else 0f
                        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                        Text("${s.bytes / 1024 / 1024} MB / ${(s.total ?: 0) / 1024 / 1024} MB")
                    }
                    is DownloadUiState.Finished -> Text(
                        "Done — saved under \"${s.folder}\" in the folder you selected.",
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                    is DownloadUiState.Error -> Text(
                        "Download failed: ${s.message}",
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                    DownloadUiState.Idle -> {}
                }
            }
        }
    }
}

@Composable
private fun InfoSection(title: String, manifest: ModManifest, onDownload: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge)
        Text(manifest.name, style = MaterialTheme.typography.titleMedium)
        manifest.version?.let { Text("Version $it") }
        manifest.networkInfo?.let { Text(it) }
        Text(
            if (manifest.usesS3Backend) "Source: self-hosted S3 bucket (${manifest.s3BucketName})"
            else "Source: direct link",
            style = MaterialTheme.typography.bodySmall,
        )
        Button(onClick = onDownload, modifier = Modifier.padding(top = 8.dp)) {
            Text("Download")
        }
    }
}
