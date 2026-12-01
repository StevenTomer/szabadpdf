package org.szabadpdf

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.szabadpdf.feature.scan.ScanScreen
import org.szabadpdf.feature.scan.ScanViewModel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Gives a PDF to another app that asks for one (Intent.ACTION_GET_CONTENT for application/pdf:
 * a web page's "choose a PDF" button, a document manager's "add from…"): scan a new one, or
 * pick a recent or other PDF. It goes back as a content:// URI from our FileProvider, readable
 * by the asking app only (FLAG_GRANT_READ_URI_PERMISSION), named so that app can title it.
 *
 * Its own activity, not MainActivity: that one is singleTask, and so can't reliably hand a
 * result back to the app that started it.
 */
class ProvidePdfActivity : ComponentActivity() {

    private val scanner: ScanViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        val recents = RecentFiles(applicationContext)
        setContent {
            SzabadTheme {
                ProvideScreen(scanner, recents, onChosen = ::giveBack, onCancel = ::finish)
            }
        }
    }

    /** Copies [source] (a file, or something we can read) to the shared folder as [name], and returns it. */
    private suspend fun giveBack(source: Uri, name: String) {
        val file = withContext(Dispatchers.IO) {
            val dir = File(cacheDir, "share/provided").apply {
                deleteRecursively()  // (only the latest is kept: the asking app has read it by then)
                mkdirs()
            }
            val safe = name.replace(Regex("""[\\/:*?"<>|]"""), "_").removeSuffix(".pdf").removeSuffix(".PDF").ifBlank { "Document" }
            val out = File(dir, "$safe.pdf")
            contentResolver.openInputStream(source).use { input ->
                requireNotNull(input) { "Couldn't read it" }
                out.outputStream().use { input.copyTo(it) }
            }
            out
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        val result = Intent()
            .setDataAndType(uri, "application/pdf")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        result.clipData = ClipData.newRawUri(file.name, uri)  // (how apps asking for several read it)
        setResult(RESULT_OK, result)
        finish()
    }
}

private fun scanName() = "Scan " + SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.getDefault()).format(Date())

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProvideScreen(
    scanner: ScanViewModel,
    recents: RecentFiles,
    onChosen: suspend (Uri, String) -> Unit,
    onCancel: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var scanning by rememberSaveable { mutableStateOf(false) }
    var failed by rememberSaveable { mutableStateOf<String?>(null) }
    val recentItems by recents.items.collectAsState()

    fun choose(uri: Uri, name: String) = scope.launch {
        runCatching { onChosen(uri, name) }.onFailure { failed = "Couldn't read $name: ${it.message ?: it.javaClass.simpleName}" }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) choose(uri, recents.displayName(uri) ?: "Document")
    }

    if (scanning) {
        ScanScreen(
            viewModel = scanner,
            onSaved = {},
            onClose = { scanning = false },
            onPages = { pdf -> choose(Uri.fromFile(pdf), scanName()) },
            doneLabel = "Use this scan",
        )
        return
    }
    BackHandler(onBack = onCancel)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Give a PDF") },
                navigationIcon = {
                    IconButton(onClick = onCancel) { Icon(Icons.Filled.Close, contentDescription = "Cancel") }
                },
            )
        },
    ) { padding ->
        LazyColumn(contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 16.dp)) {
            item {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { scanning = true }, Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.DocumentScanner, contentDescription = null)
                        Text("Scan a new PDF", Modifier.padding(start = 8.dp))
                    }
                    OutlinedButton(onClick = { picker.launch(arrayOf("application/pdf")) }, Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.FolderOpen, contentDescription = null)
                        Text("Choose a PDF", Modifier.padding(start = 8.dp))
                    }
                    failed?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                }
            }
            if (recentItems.isNotEmpty()) {
                item {
                    Text(
                        "Recent",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                items(recentItems, key = { it.uri.toString() }) { file ->
                    ListItem(
                        headlineContent = { Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingContent = { Icon(Icons.Filled.Description, contentDescription = null) },
                        modifier = Modifier.clickable { choose(file.uri, file.name) },
                    )
                }
            }
        }
    }
}
