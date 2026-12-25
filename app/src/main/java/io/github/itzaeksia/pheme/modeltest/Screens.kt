package io.github.itzaeksia.pheme.modeltest

import android.Manifest
import android.media.MediaPlayer
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

private val tabs = listOf("Clips", "Models", "Results")

@Composable
fun Root() {
    val clips by Lab.clips.collectAsState()
    val runs by Lab.runs.collectAsState()
    val models by Lab.models.collectAsState()
    val importing by Lab.importing.collectAsState()
    val message by Lab.message.collectAsState()
    val busy by TestService.busy.collectAsState()
    val context = LocalContext.current

    var tab by rememberSaveable { mutableStateOf(0) }
    var openClip by rememberSaveable { mutableStateOf<String?>(null) }
    var openRun by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(openClip != null || openRun != null) { if (openRun != null) openRun = null else openClip = null }

    // Asks for the microphone the first time, then carries on with whatever was pressed.
    var afterAllowed by remember { mutableStateOf<(() -> Unit)?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) afterAllowed?.invoke()
        else Lab.message.value = "Recording needs the microphone. You can allow it in Android's settings for this app."
        afterAllowed = null
    }
    fun withMicrophone(action: () -> Unit) {
        if (context.microphoneAllowed()) action() else { afterAllowed = action; ask.launch(Manifest.permission.RECORD_AUDIO) }
    }
    val pickSound = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(Lab::openFile) }
    var loadingFor by rememberSaveable { mutableStateOf<String?>(null) }
    val pickModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = loadingFor
        if (uri != null && id != null) Lab.loadModelFile(modelById(id), uri)
    }

    Scaffold { space ->
        Column(Modifier.fillMaxSize().padding(space)) {
            val clip = clips.find { it.id == openClip }
            val run = runs.find { "${it.clipId}/${it.modelId}" == openRun }
            when {
                busy != null -> BusyScreen(busy!!)
                run != null -> RunScreen(run, clips.find { it.id == run.clipId }?.said.orEmpty()) { openRun = null }
                clip != null -> ClipScreen(
                    clip, runs.filter { it.clipId == clip.id },
                    allModels.filter { models[it.id] == Progress.Ready },
                    onBack = { openClip = null },
                    onSaid = { Lab.save(clip.copy(said = it)) },
                    onRename = { Lab.save(clip.copy(name = it)) },
                    onDelete = { openClip = null; Lab.deleteClip(clip.id) },
                    onOpen = { openRun = "${it.clipId}/${it.modelId}" },
                    onTest = { chosen, language ->
                        Lab.send(TestService.TEST) {
                            putExtra("clip", clip.id)
                            putExtra("language", language)
                            putStringArrayListExtra("models", ArrayList(chosen.map { it.id }))
                        }
                    },
                )
                else -> {
                    PrimaryTabRow(tab) {
                        tabs.forEachIndexed { i, name -> Tab(tab == i, { tab = i }, text = { Text(name) }) }
                    }
                    when (tab) {
                        0 -> ClipsTab(
                            clips, runs, importing, liveReady = models["nemotron-en"] == Progress.Ready,
                            onRecord = { withMicrophone { Lab.send(TestService.RECORD) } },
                            onFile = { pickSound.launch(arrayOf("audio/*", "video/*", "application/ogg")) },
                            onLive = { withMicrophone { Lab.send(TestService.LIVE) { putExtra("model", "nemotron-en") } } },
                            onOpen = { openClip = it.id },
                        )
                        1 -> ModelsTab(
                            models, warning = Lab::memoryWarning, onDownload = Lab::download,
                            onCancel = Lab::cancelDownload, onDelete = Lab::deleteModel,
                            onFile = { loadingFor = it.id; pickModel.launch(arrayOf("*/*")) },
                        )
                        else -> ResultsTab(clips, runs, { Lab.share(context) }) { openRun = "${it.clipId}/${it.modelId}" }
                    }
                }
            }
        }
    }
    message?.let { text ->
        AlertDialog(
            onDismissRequest = { Lab.message.value = null },
            confirmButton = { TextButton({ Lab.message.value = null }) { Text("OK") } },
            text = { Text(text) },
        )
    }
}

@Composable
private fun Page(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp), content = content,
)

@Composable
private fun Heading(text: String) = Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)

@Composable
private fun Small(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Problem(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)

/** A button that asks once more before doing something that can't be undone. */
@Composable
private fun DeleteButton(question: String, onDelete: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    TextButton({ asking = true }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        text = { Text(question) },
        confirmButton = { TextButton({ asking = false; onDelete() }) { Text("Delete") } },
        dismissButton = { TextButton({ asking = false }) { Text("Keep") } },
    )
}

@Composable
fun ClipsTab(
    clips: List<Clip>, runs: List<Run>, importing: String?, liveReady: Boolean,
    onRecord: () -> Unit, onFile: () -> Unit, onLive: () -> Unit, onOpen: (Clip) -> Unit,
) = Page {
    Text("Record two short clips of about 30 seconds: one somewhere quiet, one with shop-floor noise.")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onRecord, enabled = importing == null) { Text("Record") }
        OutlinedButton(onFile, enabled = importing == null) { Text("Open a file") }
        OutlinedButton(onLive, enabled = importing == null && liveReady) { Text("Live test") }
    }
    if (!liveReady) Small("Live test shows text while you speak. Download Nemotron Streaming to try it.")
    if (importing != null) {
        Text(importing)
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    for (clip in clips.asReversed()) {
        Card(Modifier.fillMaxWidth().clickable { onOpen(clip) }) {
            Column(Modifier.padding(16.dp)) {
                Text(clip.name, style = MaterialTheme.typography.titleMedium)
                val tested = runs.count { it.clipId == clip.id }
                Small("${clock(clip.seconds)}, $tested tested" + if (clip.said.isBlank()) ", real words not typed in" else "")
            }
        }
    }
}

@Composable
fun ModelsTab(
    progress: Map<String, Progress>, warning: (Model) -> String?, onDownload: (Model) -> Unit,
    onCancel: (Model) -> Unit, onDelete: (Model) -> Unit, onFile: (Model) -> Unit,
) = Page {
    val total = allModels.filter { progress[it.id] == null }.sumOf { it.downloadMb }
    Text("Pick as many as you like. All the ones you don't have yet come to ${gb(total)}.")
    for (tier in Tier.entries) {
        Heading(if (tier == Tier.Live) "Live, for text while you speak" else tier.name)
        for (model in allModels.filter { it.tier == tier }) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(model.name, style = MaterialTheme.typography.titleMedium)
                    Small(
                        "${model.languages}. ${gb(model.downloadMb)} to download, ${gb(model.installedMb)} once installed. " +
                            if (model.wordTimings) "Tap any word to hear it." else "Tap a phrase to hear it.",
                    )
                    val state = progress[model.id]
                    if (state != Progress.Ready) warning(model)?.let { Problem(it) }
                    when (state) {
                        null -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button({ onDownload(model) }) { Text("Download") }
                            TextButton({ onFile(model) }) { Text("Load from a file") }
                        }
                        is Progress.Downloading -> {
                            Text(state.note ?: "Downloading, ${(state.fraction * 100).toInt()}%")
                            LinearProgressIndicator({ state.fraction }, Modifier.fillMaxWidth())
                            TextButton({ onCancel(model) }) { Text("Cancel") }
                        }
                        is Progress.Unpacking -> {
                            Text("Unpacking, ${(state.fraction * 100).toInt()}%. Keep the app open.")
                            LinearProgressIndicator({ state.fraction }, Modifier.fillMaxWidth())
                        }
                        Progress.Ready -> Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Ready", Modifier.weight(1f), color = MaterialTheme.colorScheme.primary)
                            DeleteButton("Delete ${model.name}? Its results stay.") { onDelete(model) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ClipScreen(
    clip: Clip, runs: List<Run>, ready: List<Model>, onBack: () -> Unit, onSaid: (String) -> Unit, onRename: (String) -> Unit,
    onDelete: () -> Unit, onOpen: (Run) -> Unit, onTest: (List<Model>, String) -> Unit,
) {
    var name by remember(clip.id) { mutableStateOf(clip.name) }
    var said by remember(clip.id) { mutableStateOf(clip.said) }
    var language by rememberSaveable(clip.id) { mutableStateOf("en") }
    var skipped by remember(clip.id) { mutableStateOf(emptySet<String>()) }
    val player = rememberPlayer(clip.id)
    Page {
        TextButton(onBack) { Text("Back") }
        OutlinedTextField(name, { name = it; onRename(it) }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(clock(clip.seconds), Modifier.weight(1f))
            TextButton({ player(0f) }) { Text("Play") }
            TextButton({ player(null) }) { Text("Stop") }
            DeleteButton("Delete ${clip.name} and its results?", onDelete)
        }
        OutlinedTextField(
            said, { said = it; onSaid(it) }, Modifier.fillMaxWidth(), label = { Text("What was really said") }, minLines = 3,
            supportingText = { Text("Used to count mistakes. Write numbers the way the models do, or \"5\" and \"five\" count as different.") },
        )

        Heading("Test models on this clip")
        if (ready.isEmpty()) Text("Download a model first, in the Models tab.") else {
            Text("Language")
            FlowRow {
                for ((code, label) in languages) {
                    Row(
                        Modifier.selectable(language == code, role = Role.RadioButton) { language = code }.padding(end = 12.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) { RadioButton(language == code, null); Text(label, Modifier.padding(start = 6.dp)) }
                }
            }
            for (model in ready) {
                val problem = model.problemWith(language)
                val on = problem == null && model.id !in skipped
                Row(
                    Modifier.fillMaxWidth().toggleable(on, enabled = problem == null, role = Role.Checkbox) {
                        skipped = if (it) skipped - model.id else skipped + model.id
                    }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(on, null, enabled = problem == null)
                    Column(Modifier.padding(start = 12.dp)) { Text(model.name); if (problem != null) Small(problem) }
                }
            }
            val chosen = ready.filter { it.problemWith(language) == null && it.id !in skipped }
            Button({ onTest(chosen, language) }, enabled = chosen.isNotEmpty()) {
                Text(if (chosen.size == 1) "Test 1 model" else "Test ${chosen.size} models")
            }
        }
        if (runs.isNotEmpty()) {
            Heading("Results")
            for (model in allModels) runs.find { it.modelId == model.id }?.let { RunCard(it, clip.said) { onOpen(it) } }
        }
    }
}

@Composable
private fun RunCard(run: Run, said: String, onOpen: () -> Unit) = Card(Modifier.fillMaxWidth().clickable(onClick = onOpen)) {
    Column(Modifier.padding(16.dp)) {
        Text(modelById(run.modelId).name, style = MaterialTheme.typography.titleMedium)
        if (run.failure != null) Problem("Failed: ${run.failure}") else {
            countErrors(said, run.text)?.let { Text("${one(it.percent)}% of words wrong") }
            Small("${one(run.speed)}x speed, ${gb(run.peakMb)} memory, ${one(run.endTemp)}°C after")
        }
    }
}

@Composable
fun ResultsTab(clips: List<Clip>, runs: List<Run>, onShare: () -> Unit, onOpen: (Run) -> Unit) = Page {
    if (runs.isEmpty()) Text("Nothing tested yet. Open a clip and choose the models to test.") else {
        Button(onShare) { Text("Share as a text file") }
        Small("Fewest mistakes first. Speed is how many seconds of sound it handles each second.")
    }
    for (clip in clips.asReversed()) {
        val mine = runs.filter { it.clipId == clip.id }
        if (mine.isEmpty()) continue
        Heading(clip.name)
        for (run in mine.sortedWith(compareBy({ it.failure != null }, { countErrors(clip.said, it.text)?.percent ?: 0f }, { -it.speed }))) {
            RunCard(run, clip.said) { onOpen(run) }
        }
    }
}

/** Only builds the part on screen, because an hour of speech is thousands of words. */
@Composable
fun RunScreen(run: Run, said: String, onBack: () -> Unit) {
    val player = rememberPlayer(run.clipId)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(onBack) { Text("Back") }
                Heading(modelById(run.modelId).name)
                if (run.failure != null) Problem("Failed: ${run.failure}") else {
                    countErrors(said, run.text)?.let { Text("${one(it.percent)}% of words wrong (${it.wrong} of ${it.total})") }
                    Small("${one(run.workMs / 1000f)} seconds for ${clock(run.clipSeconds)} of sound (${one(run.speed)}x), plus ${one(run.loadMs / 1000f)} seconds to load")
                    Small("Memory: ${gb(run.peakMb)}. Battery: ${one(run.startTemp)}°C to ${one(run.endTemp)}°C." + if (run.throttled) " The phone slowed itself down." else "")
                    run.lagSeconds?.let { Small("Furthest behind while speaking: ${one(it)} seconds") }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (run.hasWordTimings) "Tap a word to hear it." else "This model doesn't time words. Tap a phrase to hear it.", Modifier.weight(1f))
                        TextButton({ player(null) }) { Text("Stop") }
                    }
                    if (run.phrases.isEmpty()) Text("It heard no words.")
                }
            }
        }
        items(run.phrases) { phrase ->
            Column {
                Small(clock(phrase.start))
                if (phrase.words.isEmpty()) Text(phrase.text, Modifier.fillMaxWidth().clickable { player(phrase.start) }.padding(vertical = 4.dp))
                else FlowRow {
                    for (word in phrase.words) Text(word.text, Modifier.clickable { player(word.start) }.padding(horizontal = 3.dp, vertical = 6.dp))
                }
            }
        }
    }
}

@Composable
fun BusyScreen(busy: Busy) = Page {
    when (busy) {
        is Busy.Recording -> {
            var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(busy) { while (true) { now = System.currentTimeMillis(); delay(500) } }
            Heading(if (busy.since == null) "Wait" else "Speak now")
            Text(clock((now - (busy.since ?: now)).coerceAtLeast(0) / 1000f), style = MaterialTheme.typography.displayMedium)
            Small("It keeps going with the screen off, and is saved as you speak.")
            Button({ Lab.send(TestService.STOP_RECORDING) }) { Text("Stop") }
        }
        is Busy.Testing -> {
            Heading("${busy.number} of ${busy.of}: ${busy.modelName}")
            if (busy.cooling != null) {
                Text(busy.cooling)
                OutlinedButton({ Lab.send(TestService.SKIP_COOLING) }) { Text("Don't wait") }
            } else {
                LinearProgressIndicator({ busy.done }, Modifier.fillMaxWidth())
                Text(if (busy.done == 0f) "Loading the model" else "${(busy.done * 100).toInt()}%")
                Text(busy.latest)
            }
            Small("Leave the app open and the phone alone until it's done, so nothing else affects the timings.")
            OutlinedButton({ Lab.send(TestService.CANCEL) }) { Text("Stop testing") }
        }
        is Busy.Live -> {
            Heading(if (busy.ready) "Speak now" else "Loading the model")
            if (busy.ready) {
                Small("Furthest behind so far: ${one(busy.lagSeconds)} seconds")
                Button({ Lab.send(TestService.STOP_LIVE) }) { Text("Stop") }
                Text(busy.text, style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}

/** Plays a clip from a number of seconds in, or stops for null. */
@Composable
private fun rememberPlayer(clipId: String): (Float?) -> Unit {
    val holder = remember(clipId) { arrayOfNulls<MediaPlayer>(1) }
    DisposableEffect(clipId) { onDispose { holder[0]?.release(); holder[0] = null } }
    return { from ->
        if (from == null) holder[0]?.let { if (it.isPlaying) it.pause() } else runCatching {
            val player = holder[0] ?: MediaPlayer().apply { setDataSource(Lab.store.sound(clipId).path); prepare() }.also { holder[0] = it }
            player.seekTo((from * 1000).toLong(), MediaPlayer.SEEK_CLOSEST)
            player.start()
        }
    }
}
