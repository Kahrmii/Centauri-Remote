package de.kahrmii.centauriremote

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kahrmii.centauriremote.ui.AppTheme
import de.kahrmii.centauriremote.ui.HomeScreen
import de.kahrmii.centauriremote.ui.SetupScreen

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AppTheme {
                val settings by viewModel.settings.collectAsStateWithLifecycle()
                var editing by remember { mutableStateOf(false) }
                val current = settings
                when {
                    current == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                    !current.isComplete || editing -> SetupScreen(
                        initial = current,
                        canCancel = current.isComplete,
                        onSave = { url, token ->
                            val error = viewModel.testAndSave(url, token)
                            if (error == null) editing = false
                            error
                        },
                        onCancel = { editing = false },
                    )
                    else -> HomeScreen(viewModel = viewModel, onOpenSettings = { editing = true })
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.setForeground(true)
    }

    override fun onStop() {
        viewModel.setForeground(false)
        super.onStop()
    }
}
