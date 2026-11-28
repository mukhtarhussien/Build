package com.genlauncher.moddl.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.genlauncher.moddl.data.model.CatalogMod
import com.genlauncher.moddl.data.model.GameEdition

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModListScreen(
    viewModel: CatalogViewModel,
    onModSelected: (CatalogMod) -> Unit,
) {
    val state by viewModel.state.collectAsState()

    Scaffold(
        topBar = { TopAppBar(title = { Text("GenLauncher Mods (unofficial)") }) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(12.dp)) {
                SegmentedButton(
                    selected = state.edition == GameEdition.ZERO_HOUR,
                    onClick = { viewModel.load(GameEdition.ZERO_HOUR) },
                    shape = MaterialTheme.shapes.small,
                ) { Text("Zero Hour") }
                SegmentedButton(
                    selected = state.edition == GameEdition.GENERALS,
                    onClick = { viewModel.load(GameEdition.GENERALS) },
                    shape = MaterialTheme.shapes.small,
                ) { Text("Generals") }
            }

            OutlinedTextField(
                value = state.query,
                onValueChange = viewModel::onQueryChange,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                label = { Text("Search mods") },
                singleLine = true,
            )

            when {
                state.isLoading -> Row(
                    Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Column(Modifier.padding(32.dp)) {
                        CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                        Text("Fetching catalog from GenLauncherModsData...", Modifier.padding(top = 8.dp))
                    }
                }

                state.error != null -> Text(
                    "Could not load catalog: ${state.error}",
                    Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.error,
                )

                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(state.filtered, key = { it.index.modName }) { mod ->
                        ListItem(
                            headlineContent = { Text(mod.displayName) },
                            supportingContent = {
                                Text(
                                    buildString {
                                        mod.displayVersion?.let { append("v$it") }
                                        if (mod.isDeprecated) append("  • deprecated")
                                        if (mod.patches.isNotEmpty()) append("  • ${mod.patches.size} patch(es)")
                                        if (mod.addons.isNotEmpty()) append("  • ${mod.addons.size} addon(s)")
                                    },
                                )
                            },
                            leadingContent = {
                                AsyncImage(
                                    model = mod.imageUrl,
                                    contentDescription = null,
                                    modifier = Modifier.size(48.dp),
                                )
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onModSelected(mod) },
                        )
                        androidx.compose.material3.Divider()
                    }
                }
            }
        }
    }
}
