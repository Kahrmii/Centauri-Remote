package de.kahrmii.centauriremote.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Print
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kahrmii.centauriremote.MainViewModel
import de.kahrmii.centauriremote.data.PrinterApi
import de.kahrmii.centauriremote.data.ServerSettings

/** Two tabs at the bottom: Printer (status, camera, controls) and Files (upload, print start). */
@Composable
fun HomeScreen(viewModel: MainViewModel, onOpenSettings: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(0) }
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val api: PrinterApi? = remember(settings) { settings?.takeIf(ServerSettings::isComplete)?.let(::PrinterApi) }
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.messages.collect { snackbar.showSnackbar(it) }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Icon(Icons.Filled.Print, contentDescription = null) },
                    label = { Text("Printer") },
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    icon = { Icon(Icons.Filled.Folder, contentDescription = null) },
                    label = { Text("Files") },
                )
            }
        },
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(bottom = padding.calculateBottomPadding())
                // Consume only the bottom inset: the top status-bar inset must stay for the
                // TopAppBar of each tab, otherwise it slides under the status bar.
                .consumeWindowInsets(PaddingValues(bottom = padding.calculateBottomPadding())),
        ) {
            when (tab) {
                0 -> DashboardScreen(viewModel = viewModel, onOpenSettings = onOpenSettings)
                else -> FilesScreen(viewModel = viewModel, api = api)
            }
        }
    }
}
