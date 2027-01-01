package org.androidaudioplugin.soundpack.host.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import org.androidaudioplugin.soundpack.SoundpackKind
import org.androidaudioplugin.soundpack.host.FolderRegistry
import org.androidaudioplugin.soundpack.ui.SoundpackTheme

/** The folders this app links: the list, adding one, and the settings of each.
 *
 * With [initialKind], adding a folder opens the system picker at once; otherwise the user says what
 * the folder contains first. Set [manageTypes] to false when the app shows [TypesScreen] elsewhere. */
@Composable
fun SoundpackFoldersScreen(
    registry: FolderRegistry,
    modifier: Modifier = Modifier,
    initialKind: SoundpackKind? = null,
    onDone: (() -> Unit)? = null,
    manageTypes: Boolean = true,
) {
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var linked by rememberSaveable { mutableStateOf<String?>(null) }
    val launch = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        error = it.data?.getStringExtra(FolderRegistry.EXTRA_ERROR)
        linked = it.data?.getStringExtra(FolderRegistry.EXTRA_FOLDER_ID) ?: linked
    }
    FolderPanel(registry, initialKind, onDone, modifier, manageTypes, linked, error) {
        error = null
        launch.launch(it)
    }
}

open class SoundpackFoldersActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val registry = FolderRegistry.get(this)
        val kind = intent.getStringArrayExtra(FolderRegistry.EXTRA_KINDS)?.firstNotNullOfOrNull { registry.kind(it) }
        setContent {
            SoundpackTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    SoundpackFoldersScreen(registry, Modifier.safeDrawingPadding(), initialKind = kind, onDone = { finish() })
                }
            }
        }
    }
}

class ManagementActivity : SoundpackFoldersActivity()
