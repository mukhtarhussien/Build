package com.genlauncher.moddl

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.genlauncher.moddl.data.model.CatalogMod
import com.genlauncher.moddl.ui.CatalogViewModel
import com.genlauncher.moddl.ui.ModDetailScreen
import com.genlauncher.moddl.ui.ModListScreen

/**
 * Single-activity prototype (Phase 3 + 4 of the brief): browse the live GenLauncher mod catalog,
 * then download a mod/patch/addon into a user-chosen folder. No game-install integration.
 */
class MainActivity : ComponentActivity() {

    private val viewModel: CatalogViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier) {
                    var selected by remember { mutableStateOf<CatalogMod?>(null) }
                    val current = selected
                    if (current == null) {
                        ModListScreen(viewModel = viewModel, onModSelected = { selected = it })
                    } else {
                        ModDetailScreen(mod = current, viewModel = viewModel, onBack = {
                            viewModel.resetDownloadState()
                            selected = null
                        })
                    }
                }
            }
        }
    }
}
