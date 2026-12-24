package io.github.saifullah.nurani.example

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.saifullah.nurani.kdor.Kdor
import io.github.saifullah.nurani.kdor.KdorSettings
import io.github.saifullah.nurani.kdor.NotificationTexts
import io.github.saifullah.nurani.kdor.core.Destination
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadStatus
import io.github.saifullah.nurani.kdor.core.NetworkRequirement

private val LightColors = lightColorScheme(
    primary = Color(0xFF00677D),
    primaryContainer = Color(0xFFB3EBFF),
    onPrimaryContainer = Color(0xFF004E5F),
    secondaryContainer = Color(0xFFCFE6F1),
    onSecondaryContainer = Color(0xFF344A53),
    background = Color(0xFFF7FAFC),
    surface = Color(0xFFF7FAFC),
    onSurfaceVariant = Color(0xFF40484C),
    surfaceContainer = Color(0xFFEBEEF0),
    surfaceContainerHighest = Color(0xFFE0E3E5),
    outline = Color(0xFF70787C),
    outlineVariant = Color(0xFFC0C8CC),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF5CD5F6),
    onPrimary = Color(0xFF003642),
    primaryContainer = Color(0xFF004E5F),
    onPrimaryContainer = Color(0xFFB3EBFF),
    secondaryContainer = Color(0xFF344A53),
    onSecondaryContainer = Color(0xFFCFE6F1),
    background = Color(0xFF0F1416),
    surface = Color(0xFF0F1416),
    onSurfaceVariant = Color(0xFFC0C8CC),
    surfaceContainer = Color(0xFF1B2023),
    surfaceContainerHighest = Color(0xFF303638),
    outline = Color(0xFF8A9296),
    outlineVariant = Color(0xFF40484C),
)

/** The notifications and this screen say the same. */
private val texts = NotificationTexts()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App() {
    val kdor = Downloads.kdor
    val downloads by kdor.downloads.collectAsState()
    var isPublic by rememberSaveable { mutableStateOf(false) }

    fun download(url: String) {
        // Not the variable above: right after a change of the engine, the screen still shows the old one, which is closed.
        Downloads.kdor.enqueue(url) {
            destination = if (isPublic) Destination.PublicDownloads("Kdor") else Destination.AppFolder()
        }
    }

    MaterialTheme(if (isSystemInDarkTheme()) DarkColors else LightColors) {
        Scaffold(topBar = { TopAppBar(title = { Text("Kdor") }) }) { padding ->
            LazyColumn(Modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp), contentPadding = padding) {
                item { EnginePicker() }
                item { AddressField(::download) }
                item { Examples(::download) }
                item { Settings(kdor, isPublic, onPublicChange = { isPublic = it }) }
                item { ListHeader(kdor, downloads) }
                items(downloads.asReversed(), key = { it.id }) { download ->
                    DownloadItem(kdor, download, Modifier.animateItem())
                }
            }
        }
    }
}

@Composable
private fun EnginePicker() {
    Column(Modifier.padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            engines.forEachIndexed { index, choice ->
                SegmentedButton(
                    selected = choice.name == Downloads.engine.name,
                    onClick = { Downloads.use(choice) },
                    shape = SegmentedButtonDefaults.itemShape(index, engines.size),
                    icon = {},
                ) {
                    Text(choice.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        Hint(Downloads.engine.description)
    }
}

@Composable
private fun AddressField(onDownload: (String) -> Unit) {
    var address by rememberSaveable { mutableStateOf("") }
    fun submit() {
        if (address.isBlank()) return
        onDownload(address)
        address = ""
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            modifier = Modifier.weight(1f),
            placeholder = { Text("https://") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { submit() }),
        )
        Button(onClick = ::submit, enabled = address.isNotBlank()) { Text("Download") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Examples(onDownload: (String) -> Unit) {
    FlowRow(Modifier.padding(top = 8.dp, bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        examples.forEach { example ->
            SuggestionChip(onClick = { onDownload(example.url) }, label = { Text(example.name) })
        }
    }
}

@Composable
private fun Settings(kdor: Kdor, isPublic: Boolean, onPublicChange: (Boolean) -> Unit) {
    var settings by remember(kdor) { mutableStateOf(kdor.settings) }
    fun change(new: KdorSettings) {
        settings = new
        kdor.settings = new
    }
    Column(Modifier.padding(bottom = 24.dp)) {
        ToggleRow("Save in Downloads", "Otherwise only this app sees the files", isPublic, onPublicChange)
        ToggleRow("Only over Wi-Fi", "Other downloads wait for it", settings.network == NetworkRequirement.Unmetered) {
            change(settings.copy(network = if (it) NetworkRequirement.Unmetered else NetworkRequirement.Any))
        }
        ChipRow("At the same time", listOf(1, 3, 10), settings.maxConcurrentDownloads, { "$it" }) {
            change(settings.copy(maxConcurrentDownloads = it))
        }
        ChipRow("Speed", listOf(null, 1_000_000L, 200_000L), settings.speedLimit, ::speedLabel) {
            change(settings.copy(speedLimit = it))
        }
    }
}

private fun speedLabel(limit: Long?) = when (limit) {
    null -> "No limit"
    1_000_000L -> "1 MB/s"
    else -> "${limit / 1000} kB/s"
}

@Composable
private fun ToggleRow(title: String, hint: String, isOn: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(isOn, role = Role.Switch, onValueChange = onChange).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Hint(hint)
        }
        Switch(checked = isOn, onCheckedChange = null)
    }
}

@Composable
private fun <T> ChipRow(title: String, values: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f))
        values.forEach { value ->
            FilterChip(selected = value == selected, onClick = { onSelect(value) }, label = { Text(label(value)) })
        }
    }
}

@Composable
private fun ListHeader(kdor: Kdor, downloads: List<Download>) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Downloads", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        if (downloads.any { it.status.canPause }) TextButton(onClick = { kdor.pauseAll() }) { Text("Pause all") }
        if (downloads.any { it.status == DownloadStatus.Paused }) TextButton(onClick = { kdor.resumeAll() }) { Text("Resume all") }
    }
    if (downloads.isEmpty()) Hint("Nothing yet. Pick an example or enter an address.")
}

@Composable
private fun DownloadItem(kdor: Kdor, download: Download, modifier: Modifier = Modifier) {
    val status = download.status
    Column(modifier) {
        Text(
            download.displayName, Modifier.padding(top = 12.dp),
            maxLines = 1, overflow = TextOverflow.MiddleEllipsis, style = MaterialTheme.typography.titleMedium,
        )
        if (!status.isFinished) ProgressBar(download)
        Text(
            texts.text(download),
            style = MaterialTheme.typography.bodyMedium,
            color = if (status == DownloadStatus.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
            if (status == DownloadStatus.Completed) TextButton(onClick = { openFile(download) }) { Text("Open") }
            if (status.canPause) TextButton(onClick = { kdor.pause(download.id) }) { Text(texts.pause) }
            if (status.canResume) {
                TextButton(onClick = { kdor.resume(download.id) }) { Text(if (status == DownloadStatus.Paused) texts.resume else texts.retry) }
            }
            if (status.isFinished) {
                TextButton(onClick = { kdor.remove(download.id, deleteFile = true) }) { Text("Delete") }
            } else {
                TextButton(onClick = { kdor.cancel(download.id) }) { Text(texts.cancel) }
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun ProgressBar(download: Download) {
    val modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
    val progress = download.progress
    // It only moves by itself while the size is unknown and something happens.
    if (progress == null && download.status.isRunning) {
        LinearProgressIndicator(modifier)
    } else {
        LinearProgressIndicator(progress = { progress ?: 0f }, modifier)
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
