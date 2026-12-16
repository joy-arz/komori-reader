package app.komori

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.komori.ui.ReaderViewModel
import app.komori.ui.rememberComicExporter

/** Hosts the production composable and ViewModel, replacing only the external picker. */
class ExportPickerTestActivity : ComponentActivity() {
    internal data class Launch(val requestCode: Int, val intent: Intent)
    internal val launches = mutableListOf<Launch>()
    internal val picker = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            launches += Launch(requestCode, contract.createIntent(this@ExportPickerTestActivity, input))
        }
    }
    private val pickerOwner = object : ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry = picker
    }
    internal lateinit var vm: ReaderViewModel
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        picker.onRestoreInstanceState(savedStateRegistry.consumeRestoredStateForKey("fixture.picker"))
        savedStateRegistry.registerSavedStateProvider("fixture.picker") {
            Bundle().also(picker::onSaveInstanceState)
        }
        val mangaId = requireNotNull(intent.getStringExtra("fixture.mangaId"))
        vm = ViewModelProvider(this)[ReaderViewModel::class.java]
        setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides pickerOwner) {
                val export = rememberComicExporter(vm)
                val downloads by vm.downloads.collectAsStateWithLifecycle()
                MaterialTheme {
                    Column(Modifier.safeDrawingPadding()) {
                        downloads.filter { it.mangaId == mangaId }.forEach { download ->
                            Button(onClick = { export(download) }, modifier = Modifier.testTag(download.releaseId)) {
                                Text(download.label)
                            }
                        }
                    }
                }
            }
        }
    }
}
