package com.example.paceviking

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import com.example.paceviking.data.KettlebellGuide
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material.icons.filled.PlayArrow
import com.example.paceviking.data.GuideWithExercises
import android.os.SystemClock
import com.example.paceviking.data.Equipment
import com.example.paceviking.data.ExerciseVariant
import com.example.paceviking.data.GEAR_KETTLEBELL
import com.example.paceviking.data.equipment
import com.example.paceviking.data.GuideRun
import com.example.paceviking.data.parseVariants
import com.example.paceviking.data.GuideSet
import com.example.paceviking.data.RunWithSets
import com.example.paceviking.data.exerciseKey
import com.example.paceviking.ui.theme.CreateFlash
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date
import com.example.paceviking.ui.DragHandle
import com.example.paceviking.ui.theme.DangerRed
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/**
 * Guides are three screens stacked on ViewModel state, same scheme as the rest
 * of the app: editor > viewer > list. Back peels one layer.
 */

// ---------------------------------------------------------------- list

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GuideListScreen(viewModel: WorkoutViewModel, tabs: @Composable () -> Unit) {
    val guides by viewModel.guides.collectAsStateWithLifecycle()
    val userMessage by viewModel.userMessage
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(userMessage) {
        userMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearUserMessage()
        }
    }
    // A tab, not a screen on top: back returns to the first tab, as on any
    // tabbed home, and only from there leaves the app.
    BackHandler { viewModel.selectMainTab(MainTab.TREADMILL) }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(title = { Text(HOME_TITLE) })
                tabs()
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            FloatingActionButton(onClick = { viewModel.openGuideEditorForNew() }) {
                Icon(Icons.Default.Add, contentDescription = "Añadir guía")
            }
        }
    ) { padding ->
        Box(modifier = Modifier.padding(padding).fillMaxSize()) {
            val list = guides
            when {
                list == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                list.isEmpty() -> Column(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text("No hay guías. Pulsa + para crear una.")
                    Spacer(Modifier.height(16.dp))
                    OutlinedButton(onClick = { viewModel.createDefaultGuide() }) {
                        Text("Añadir guía de ejemplo (Kettlebell cuerpo completo)")
                    }
                }
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    contentPadding = PaddingValues(top = 8.dp, bottom = 88.dp)
                ) {
                    items(list, key = { it.id }) { guide ->
                        // Laid out like a session card. The card opens the guide —
                        // it is read before it is done — and play starts it directly.
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp)
                                .clickable(onClickLabel = "Ver guía") { viewModel.openGuide(guide.id) }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = guide.title,
                                    style = MaterialTheme.typography.titleLarge,
                                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                                )
                                FilledIconButton(onClick = { viewModel.startGuideRun(guide.id) }) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = "Iniciar")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- viewer

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GuideViewScreen(viewModel: WorkoutViewModel, guideId: Long) {
    val flow = remember(guideId) { viewModel.observeGuide(guideId) }
    // initial = null is also what a just-deleted guide emits; either way the
    // screen has nothing to show.
    val entry by flow.collectAsStateWithLifecycle(initialValue = null)
    var confirmDelete by remember { mutableStateOf(false) }
    BackHandler { viewModel.closeGuide() }

    val current = entry
    if (confirmDelete && current != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Eliminar guía") },
            text = {
                Text(
                    "¿Eliminar \"${current.guide.title}\"? También se borra todo su historial " +
                        "de entrenamientos. Esta acción no se puede deshacer."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    viewModel.deleteGuide(current.guide)
                }) { Text("ELIMINAR", color = DangerRed, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancelar") } }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(current?.guide?.title.orEmpty(), maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = { viewModel.closeGuide() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver")
                    }
                },
                actions = {
                    if (current != null) {
                        IconButton(onClick = { viewModel.openGuideEditor(guideId) }) {
                            Icon(Icons.Default.Edit, contentDescription = "Editar guía")
                        }
                        IconButton(onClick = { confirmDelete = true }) {
                            Icon(Icons.Default.Delete, contentDescription = "Eliminar guía", tint = DangerRed)
                        }
                    }
                }
            )
        },
        bottomBar = {
            if (current != null && current.exercises.isNotEmpty()) {
                Button(
                    onClick = { viewModel.startGuideRun(guideId) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .height(56.dp)
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("INICIAR", fontWeight = FontWeight.Bold)
                }
            }
        }
    ) { padding ->
        if (current != null) {
            val runsFlow = remember(guideId) { viewModel.observeGuideRuns(guideId) }
            val runs by runsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
            Column(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 16.dp)
            ) {
                if (current.guide.notes.isNotBlank()) {
                    Text(
                        current.guide.notes,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.Gray
                    )
                    Spacer(Modifier.height(20.dp))
                }
                GuideCard(entry = current, onExercise = viewModel::openExerciseProgress)
                if (runs.isNotEmpty()) {
                    Spacer(Modifier.height(32.dp))
                    Text("Historial", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    runs.forEach { entry ->
                        key(entry.run.id) {
                            RunHistoryItem(
                                entry,
                                onEditAll = { e -> viewModel.updateRunEquipment(entry.run.id, e) },
                                onEditSet = { set, e ->
                                    viewModel.updateSetEquipment(entry.run.id, set.orderIndex, e)
                                },
                                onDelete = { viewModel.deleteRun(entry.run.id) },
                                onExercise = viewModel::openExerciseProgress
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RunHistoryItem(
    entry: RunWithSets,
    onEditAll: (Equipment) -> Unit,
    onEditSet: (GuideSet, Equipment) -> Unit,
    onDelete: () -> Unit,
    onExercise: (String) -> Unit
) {
    var confirmDelete by remember { mutableStateOf(false) }
    val date = remember(entry.run.startedAt) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(entry.run.startedAt))
    }
    val run = entry.run
    var editing by remember { mutableStateOf(false) }
    if (editing) {
        val first = entry.sets.minByOrNull { it.orderIndex }
        EquipmentDialog(
            "Equipo de todas las series",
            first?.equipment() ?: run.equipment(),
            lastByGear = emptyMap(),
            onSave = onEditAll,
            onDismiss = { editing = false }
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("¿Eliminar este registro?") },
            text = { Text("Se borrará la sesión del $date con todas sus series. No se puede deshacer.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; onDelete() }) {
                    Text("ELIMINAR", color = DangerRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancelar") } }
        )
    }
    Card(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(date, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (entry.run.finishedAt == null) {
                    Text("incompleta", style = MaterialTheme.typography.labelMedium, color = Color.Gray)
                }
                IconButton(onClick = { confirmDelete = true }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Delete, contentDescription = "Eliminar registro", tint = DangerRed, modifier = Modifier.size(18.dp))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    setsEquipmentLabel(entry.sets, run),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { editing = true }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Edit, contentDescription = "Editar equipo de todas las series", modifier = Modifier.size(18.dp))
                }
            }
            val sets = entry.sets.sortedBy { it.orderIndex }
            // "Sentadilla: 10 · 9 · 8" — one line per exercise, one number per round.
            if (sets.any { it.workSeconds > 0 }) {
                Text(
                    "Series ${clock(sets.sumOf { it.workSeconds })} · Descanso ${clock(sets.sumOf { it.restTakenSeconds })}",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.Gray
                )
            }
            sets.groupBy { it.exerciseName }.forEach { (name, rows) ->
                Text(
                    "$name  ›",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 8.dp).clickable { onExercise(name) }
                )
                rows.forEach { SetDetail(it, onEditSet) }
            }
        }
    }
}

/**
 * The guide as written on paper: each exercise with its bullets, and a brace
 * closing the whole list with the number of rounds beside it.
 */
@Composable
private fun GuideCard(
    entry: GuideWithExercises,
    onExercise: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val exercises = entry.exercises.sortedBy { it.orderIndex }
    val rounds = entry.guide.rounds
    val ink = MaterialTheme.colorScheme.onBackground
    Row(modifier = modifier.height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            exercises.forEach { exercise ->
                // Tapping an exercise opens its progress across every run.
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxWidth().clickable { onExercise(exercise.name) }
                ) {
                    Text("${exercise.name}:", style = MaterialTheme.typography.titleLarge)
                    if (exercise.reps.isNotBlank()) {
                        Bullet(if (exercise.timed) "Aguantar ${exercise.reps}" else exercise.reps)
                    }
                    parseVariants(exercise.variants).takeIf { it.isNotEmpty() }?.let { variants ->
                        Bullet("Variantes: " + variants.joinToString(" · ") { it.name })
                    }
                    if (exercise.restUntilMinute) Bullet("Descanso hasta completar el minuto")
                    else if (exercise.restSeconds > 0) Bullet("Descanso ${exercise.restSeconds} segundos")
                    // Under the bullets, not beside the name: there it either split
                    // itself or squeezed the name onto two lines.
                    Text(
                        "Ver progreso ›",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 12.dp, top = 2.dp)
                    )
                }
            }
        }
        if (rounds > 1) {
            Spacer(Modifier.width(12.dp))
            Brace(color = ink, modifier = Modifier.width(18.dp).fillMaxHeight())
            Spacer(Modifier.width(8.dp))
            Text(
                text = "Repetir ${rounds}x",
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Start,
                modifier = Modifier.widthIn(max = 88.dp)
            )
        }
    }
}

@Composable
private fun Bullet(text: String) {
    Row(modifier = Modifier.padding(start = 12.dp)) {
        Text("•", style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}

/** A "}" stretched to the height it is given. */
@Composable
private fun Brace(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val stroke = 2.5.dp.toPx()
        val w = size.width - stroke
        val h = size.height - stroke
        val mid = h / 2f
        val r = minOf(w / 2f, h / 4f)
        val x1 = w / 2f
        val path = Path().apply {
            moveTo(stroke / 2f, stroke / 2f)
            quadraticTo(x1, stroke / 2f, x1, r)
            lineTo(x1, mid - r)
            quadraticTo(x1, mid, w, mid)
            quadraticTo(x1, mid, x1, mid + r)
            lineTo(x1, h - r)
            quadraticTo(x1, h, stroke / 2f, h)
        }
        drawPath(path, color, style = Stroke(width = stroke, cap = StrokeCap.Round))
    }
}

// ---------------------------------------------------------------- editor

// Title, description and rounds sit above the exercises in the lazy list.
private const val GUIDE_EDITOR_HEADER_ITEMS = 3

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun GuideEditorScreen(viewModel: WorkoutViewModel) {
    val editor = viewModel.guideEditor.value ?: return
    val userMessage by viewModel.userMessage
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(userMessage) {
        userMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearUserMessage()
        }
    }
    BackHandler { viewModel.cancelGuideEditor() }

    val haptics = LocalHapticFeedback.current
    val listState = rememberLazyListState()
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        viewModel.moveGuideExercise(
            from.index - GUIDE_EDITOR_HEADER_ITEMS,
            to.index - GUIDE_EDITOR_HEADER_ITEMS
        )
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(if (editor.guide.id == 0L) "Nueva guía" else "Editar guía") },
                navigationIcon = {
                    IconButton(onClick = { viewModel.cancelGuideEditor() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver")
                    }
                },
                actions = {
                    TextButton(onClick = { viewModel.saveGuideEditor() }) {
                        Text("GUARDAR", fontWeight = FontWeight.Bold)
                    }
                }
            )
        }
    ) { padding ->
        val imeVisible = WindowInsets.isImeVisible
        LazyColumn(
            state = listState,
            modifier = Modifier
                .padding(padding)
                .consumeWindowInsets(padding)
                .padding(horizontal = 16.dp)
                .imePadding(),
            contentPadding = PaddingValues(top = 16.dp, bottom = if (imeVisible) 216.dp else 16.dp)
        ) {
            item(key = "guide-title") {
                OutlinedTextField(
                    value = editor.title,
                    onValueChange = { viewModel.updateGuideTitle(it) },
                    label = { Text("Título de la guía") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
                )
            }
            item(key = "guide-notes") {
                OutlinedTextField(
                    value = editor.notes,
                    onValueChange = { viewModel.updateGuideNotes(it) },
                    label = { Text("Descripción (opcional)") },
                    placeholder = { Text("Opción A - EMOM: haz las repeticiones al empezar cada minuto…") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
                )
            }
            item(key = "guide-rounds") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Repetir toda la lista",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { viewModel.updateGuideRounds(editor.rounds - 1) },
                        enabled = editor.rounds > 1
                    ) { Text("−", fontSize = 22.sp, fontWeight = FontWeight.Bold) }
                    Text(
                        "${editor.rounds}x",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    IconButton(
                        onClick = { viewModel.updateGuideRounds(editor.rounds + 1) },
                        enabled = editor.rounds < 99
                    ) { Text("+", fontSize = 22.sp, fontWeight = FontWeight.Bold) }
                }
            }

            itemsIndexed(editor.exercises, key = { _, e -> e.key }) { index, exercise ->
                ReorderableItem(reorderState, key = exercise.key) { _ ->
                    ExerciseItem(
                        exercise = exercise,
                        onUpdate = { viewModel.updateGuideExercise(index, it) },
                        onRemove = {
                            haptics.performHapticFeedback(HapticFeedbackType.Reject)
                            viewModel.removeGuideExercise(index)
                        },
                        dragHandle = {
                            IconButton(
                                onClick = {},
                                modifier = Modifier.draggableHandle(
                                    onDragStarted = { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
                                )
                            ) {
                                Icon(Icons.Default.DragHandle, contentDescription = "Reordenar", tint = Color.Gray)
                            }
                        }
                    )
                }
            }

            item(key = "guide-add") {
                Button(
                    onClick = { viewModel.addGuideExercise() },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Añadir ejercicio")
                }
            }
        }
    }
}

@Composable
private fun ExerciseItem(
    exercise: EditorExercise,
    onUpdate: (EditorExercise) -> Unit,
    onRemove: () -> Unit,
    dragHandle: @Composable () -> Unit
) {
    // The rest field keeps its raw text so it can be emptied while typing;
    // empty means no rest line.
    var restText by remember(exercise.key) {
        mutableStateOf(if (exercise.restSeconds > 0) exercise.restSeconds.toString() else "")
    }
    Card(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                dragHandle()
                OutlinedTextField(
                    value = exercise.name,
                    onValueChange = { onUpdate(exercise.copy(name = it)) },
                    label = { Text("Ejercicio") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onRemove) {
                    Icon(Icons.Default.Delete, contentDescription = "Eliminar ejercicio", tint = Color.Gray)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = exercise.reps,
                    onValueChange = { onUpdate(exercise.copy(reps = it)) },
                    label = { Text(if (exercise.timed) "Objetivo (segundos)" else "Series / reps") },
                    placeholder = { Text(if (exercise.timed) "20-30 s" else "8-12 reps") },
                    singleLine = true,
                    modifier = Modifier.weight(1.4f)
                )
                OutlinedTextField(
                    value = restText,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }.take(4)
                        restText = digits
                        onUpdate(exercise.copy(restSeconds = digits.toIntOrNull() ?: 0))
                    },
                    label = { Text("Descanso (s)") },
                    singleLine = true,
                    // EMOM replaces the fixed rest, so the field has nothing to say.
                    enabled = !exercise.restUntilMinute,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Descansar hasta completar el minuto (EMOM)",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = exercise.restUntilMinute,
                    onCheckedChange = { onUpdate(exercise.copy(restUntilMinute = it)) }
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Por tiempo (aguantar: plancha, colgarse…)",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = exercise.timed,
                    onCheckedChange = { onUpdate(exercise.copy(timed = it)) }
                )
            }
            // Easier or harder ways of doing the exercise; picked per set during a run.
            Text(
                "Variantes (opcional)",
                style = MaterialTheme.typography.labelLarge,
                color = Color.Gray,
                modifier = Modifier.padding(top = 8.dp)
            )
            exercise.variants.forEachIndexed { i, variant ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = variant.name,
                        onValueChange = { name ->
                            onUpdate(exercise.copy(variants = exercise.variants.mapIndexed { j, v ->
                                if (j == i) v.copy(name = name) else v
                            }))
                        },
                        placeholder = { Text("Desde las rodillas") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = {
                        onUpdate(exercise.copy(variants = exercise.variants.filterIndexed { j, _ -> j != i }))
                    }) {
                        Icon(Icons.Default.Delete, contentDescription = "Quitar variante", tint = Color.Gray)
                    }
                }
                // What it is done with: empty = nothing. Picking the variant in a run puts
                // this equipment in hand (or takes it away).
                OutlinedTextField(
                    value = variant.gear,
                    onValueChange = { gear ->
                        onUpdate(exercise.copy(variants = exercise.variants.mapIndexed { j, v ->
                            if (j == i) v.copy(gear = gear.replace("|", "")) else v
                        }))
                    },
                    label = { Text("Equipo (vacío = sin equipo)") },
                    placeholder = { Text("Mochila con peso, Kettlebell…") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                )
            }
            TextButton(onClick = {
                onUpdate(exercise.copy(variants = exercise.variants + ExerciseVariant("", "")))
            }) { Text("+ Variante") }
        }
    }
}

// ---------------------------------------------------------------- run

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GuideRunScreen(viewModel: WorkoutViewModel) {
    val run = viewModel.guideRun.value ?: return
    var confirmExit by remember { mutableStateOf(false) }

    // A rest is worth nothing if the screen goes dark in the middle of it.
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    // Finished runs have nothing left to lose; leaving needs no question.
    // Nothing has been logged before the first set, so there is nothing to confirm.
    val leaveFreely = run.finished || run.setup
    BackHandler { if (leaveFreely) viewModel.endGuideRun() else confirmExit = true }

    if (confirmExit) {
        AlertDialog(
            onDismissRequest = { confirmExit = false },
            title = { Text("Terminar guía") },
            text = { Text("Se conservan las series que ya confirmaste. ¿Salir?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmExit = false
                    viewModel.endGuideRun()
                }) { Text("SALIR", color = DangerRed, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { confirmExit = false }) { Text("Seguir") } }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(run.title, maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = { if (leaveFreely) viewModel.endGuideRun() else confirmExit = true }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Salir")
                    }
                }
            )
        }
    ) { padding ->
        Box(modifier = Modifier.padding(padding).fillMaxSize().padding(24.dp)) {
            when {
                run.setup -> GuideSetup(
                    run,
                    onChange = viewModel::updateGuideRunEquipment,
                    onStart = viewModel::beginGuideRun
                )
                run.finished -> GuideSummary(
                    run,
                    onEquipment = viewModel::updateFinishedRunEquipment,
                    onClose = { viewModel.endGuideRun() }
                )
                run.resting -> GuideRest(viewModel, run)
                else -> GuideSetPrompt(
                    run,
                    onEquipment = viewModel::updateGuideRunEquipment,
                    onVariant = viewModel::selectGuideVariant,
                    onStartHold = viewModel::startHold,
                    onStopHold = viewModel::stopHold,
                    onConfirm = { viewModel.confirmGuideSet(it) }
                )
            }
        }
    }
}

// ---------------------------------------------------------------- equipment

internal fun kgText(w: Double): String =
    if (w % 1.0 == 0.0) w.toInt().toString() else String.format(java.util.Locale.US, "%.1f", w)

/** "Kettlebell ×2 · 2 × 16 kg", "Mochila con peso · 8 kg", or "Sin equipo". */
internal fun equipmentLabel(e: Equipment): String {
    if (e.none) return "Sin equipo"
    val name = e.gear.ifBlank { "Equipo" } + if (e.count == 2) " ×2" else ""
    val w1 = e.w1
    val w2 = e.w2
    val weights = when {
        e.count == 1 -> w1?.let { "${kgText(it)} kg" }
        w1 != null && w2 != null && w1 == w2 -> "2 × ${kgText(w1)} kg"
        else -> listOfNotNull(w1, w2).takeIf { it.isNotEmpty() }?.joinToString(" + ") { "${kgText(it)} kg" }
    }
    return if (weights == null) name else "$name · $weights"
}

// Suggestions for the equipment field; anything else can be typed.
private val GEAR_PRESETS = listOf(GEAR_KETTLEBELL, "Mochila con peso", "Mancuerna", "Chaleco lastrado")

/** Weight text: digits and at most one dot with one decimal (12, 12.5). */
private fun filterWeight(input: String): String {
    val cleaned = input.filter { it.isDigit() || it == '.' }
    val dot = cleaned.indexOf('.')
    return if (dot == -1) cleaned.take(3)
    else cleaned.take(dot).take(3) + "." + cleaned.drop(dot + 1).filter { it.isDigit() }.take(1)
}

/**
 * What is held — none, or a kind of gear (suggestions or typed), one or two
 * pieces and what each weighs. Shared by the step before a run and by the dialog
 * that corrects a saved one. [lastByGear] gives a kind its last-used weights when
 * it is picked. The raw text of the weight fields stays local so "12." can be typed
 * on the way to "12.5"; a suggestion chip refreshes them through [refresh].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EquipmentFields(
    equipment: Equipment,
    lastByGear: Map<String, Equipment>,
    onChange: (Equipment) -> Unit
) {
    var refresh by remember { mutableIntStateOf(0) }
    var t1 by remember(refresh) { mutableStateOf(equipment.w1?.let(::kgText).orEmpty()) }
    var t2 by remember(refresh) { mutableStateOf(equipment.w2?.let(::kgText).orEmpty()) }
    val count = equipment.count
    val gears = (GEAR_PRESETS + lastByGear.values.map { it.gear }).filter { it.isNotBlank() }
        .distinctBy { it.trim().lowercase() }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = count == 0,
                onClick = { onChange(equipment.copy(count = 0, w1 = null, w2 = null)) },
                label = { Text("Sin equipo") }
            )
            gears.forEach { g ->
                FilterChip(
                    selected = count > 0 && equipment.sameGear(g),
                    onClick = {
                        if (count > 0 && equipment.sameGear(g)) return@FilterChip
                        refresh++
                        onChange(lastByGear[g.trim().lowercase()] ?: Equipment(g, 1))
                    },
                    label = { Text(g) }
                )
            }
        }
        if (count > 0) {
            OutlinedTextField(
                value = equipment.gear,
                onValueChange = { onChange(equipment.copy(gear = it.replace("|", ""))) },
                label = { Text("Equipo") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = count == 1,
                    onClick = { onChange(equipment.copy(count = 1, w1 = t1.toDoubleOrNull(), w2 = null)) },
                    label = { Text("1 pieza") }
                )
                FilterChip(
                    selected = count == 2,
                    onClick = {
                        onChange(equipment.copy(count = 2, w1 = t1.toDoubleOrNull(), w2 = t2.toDoubleOrNull()))
                    },
                    label = { Text("2 piezas") }
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = t1,
                    onValueChange = {
                        t1 = filterWeight(it)
                        onChange(equipment.copy(w1 = t1.toDoubleOrNull(), w2 = t2.toDoubleOrNull()))
                    },
                    label = { Text(if (count == 2) "Peso 1 (kg)" else "Peso (kg)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f)
                )
                if (count == 2) {
                    OutlinedTextField(
                        value = t2,
                        onValueChange = {
                            t2 = filterWeight(it)
                            onChange(equipment.copy(w1 = t1.toDoubleOrNull(), w2 = t2.toDoubleOrNull()))
                        },
                        label = { Text("Peso 2 (kg)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

/** Dialog that edits a draft of the equipment; nothing is saved until GUARDAR. */
@Composable
private fun EquipmentDialog(
    title: String,
    equipment: Equipment,
    lastByGear: Map<String, Equipment>,
    onSave: (Equipment) -> Unit,
    onDismiss: () -> Unit
) {
    var draft by remember { mutableStateOf(equipment.normalized()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                EquipmentFields(draft, lastByGear) { draft = it }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(draft.normalized()); onDismiss() }) {
                Text("GUARDAR", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } }
    )
}

/** What a group of sets was done with: one label, or "varía" when it changed between sets. */
internal fun setsEquipmentLabel(sets: List<GuideSet>, fallback: GuideRun?): String {
    if (sets.isEmpty()) return equipmentLabel(fallback?.equipment() ?: Equipment.NONE)
    val distinct = sets.map { it.equipment().let { e -> if (e.none) Equipment.NONE else e } }.distinct()
    return if (distinct.size == 1) equipmentLabel(distinct[0]) else "Equipo: varía por serie"
}

/** The variant picker of an exercise: one chip per variant, the selected one filled. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VariantChips(
    variants: List<ExerciseVariant>,
    selected: Int,
    onSelect: (Int) -> Unit
) {
    if (variants.isEmpty()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        modifier = Modifier.fillMaxWidth()
    ) {
        variants.forEachIndexed { i, v ->
            FilterChip(selected = i == selected, onClick = { onSelect(i) }, label = { Text(v.name) })
        }
    }
}

/** Tap to change the bells from this set on; the quick edit while a run is going. */
@Composable
private fun EquipmentChip(run: GuideRunState, onSave: (Equipment) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    if (editing) {
        EquipmentDialog(
            "Equipo desde esta serie",
            run.equipment,
            run.lastByGear,
            onSave, onDismiss = { editing = false }
        )
    }
    AssistChip(
        onClick = { editing = true },
        label = { Text(equipmentLabel(run.equipment)) },
        trailingIcon = { Icon(Icons.Default.Edit, contentDescription = "Cambiar equipo", modifier = Modifier.size(16.dp)) }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GuideSetup(
    run: GuideRunState,
    onChange: (Equipment) -> Unit,
    onStart: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize().imePadding()) {
        Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Text("Antes de empezar", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(
                "¿Con qué equipo empiezas? Cambia con cada serie o variante, y puedes corregirlo después en el historial.",
                style = MaterialTheme.typography.bodyMedium,
                color = Color.Gray
            )
            Spacer(Modifier.height(24.dp))
            EquipmentFields(run.equipment, run.lastByGear, onChange)
        }
        Button(onClick = onStart, modifier = Modifier.fillMaxWidth().height(64.dp)) {
            Text("COMENZAR", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
    }
}

/** What a set amounted to: "12 reps" or, for a hold, "45 s". */
internal fun amountText(value: Int, timed: Boolean): String = if (timed) "$value s" else "$value reps"

internal val shortDate: java.text.SimpleDateFormat
    get() = java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault())

/**
 * "Última vez (12 dic): 10 reps · Kettlebell ×2 · 2 × 12 kg · Desde las rodillas" —
 * the bar to beat, from the same round of the last run that did this exercise.
 */
@Composable
private fun LastTime(previous: PreviousExercise?, round: Int) {
    val set = previous?.forRound(round) ?: return
    val date = remember(previous.startedAt) { shortDate.format(Date(previous.startedAt)) }
    val parts = buildList {
        add(amountText(set.repsDone, set.timed))
        add(equipmentLabel(set.equipment()))
        if (set.variant.isNotBlank()) add(set.variant)
    }
    Text(
        "Última vez ($date): " + parts.joinToString(" · "),
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center
    )
}

/** − value + : the reps done or, for a hold, the seconds; [step] per tap. */
@Composable
private fun AmountStepper(value: Int, step: Int, enabled: Boolean = true, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        FilledTonalIconButton(
            onClick = { onChange((value - step).coerceAtLeast(0)) },
            enabled = enabled,
            modifier = Modifier.size(56.dp)
        ) { Text("−", fontSize = 28.sp, fontWeight = FontWeight.Bold) }
        OutlinedTextField(
            value = value.toString(),
            onValueChange = { onChange(it.filter(Char::isDigit).take(3).toIntOrNull() ?: 0) },
            enabled = enabled,
            singleLine = true,
            textStyle = MaterialTheme.typography.headlineMedium.copy(textAlign = TextAlign.Center),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.width(110.dp).padding(horizontal = 12.dp)
        )
        FilledTonalIconButton(
            onClick = { onChange((value + step).coerceAtMost(999)) },
            enabled = enabled,
            modifier = Modifier.size(56.dp)
        ) { Text("+", fontSize = 28.sp, fontWeight = FontWeight.Bold) }
    }
}

/**
 * The hold's stopwatch: counts while running, shows the stopped time after, and
 * turns green once the goal is reached. The only reader of its tick.
 */
@Composable
private fun HoldClock(startedAt: Long?, result: Int?, goal: Int) {
    val seconds by produceState(result ?: 0, startedAt, result) {
        if (startedAt == null) {
            value = result ?: 0
            return@produceState
        }
        while (true) {
            value = ((SystemClock.elapsedRealtime() - startedAt) / 1000).toInt().coerceAtLeast(0)
            delay(100)
        }
    }
    val reached = goal > 0 && seconds >= goal
    Text(
        clock(seconds),
        fontSize = 72.sp,
        fontWeight = FontWeight.Bold,
        color = if (reached) CreateFlash else MaterialTheme.colorScheme.primary
    )
}

/** A column that centres its content when it fits and scrolls when it does not. */
@Composable
private fun CenteredScroll(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(modifier) {
        val minHeight = maxHeight
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = minHeight),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            content = content
        )
    }
}

@Composable
private fun GuideSetPrompt(
    run: GuideRunState,
    onEquipment: (Equipment) -> Unit,
    onVariant: (Int) -> Unit,
    onStartHold: () -> Unit,
    onStopHold: () -> Unit,
    onConfirm: (Int) -> Unit
) {
    val step = run.steps[run.index]
    val previous = run.previous[exerciseKey(step.exerciseName)]
    val goal = targetNumber(step.target)
    // Re-seeded per set — from what this round got last time, else the top of the
    // range — and again when a hold stops. Saveable so a rotation keeps it.
    val seed = previous?.forRound(step.round)?.takeIf { it.timed == step.timed && it.repsDone > 0 }?.repsDone
        ?: goal
    var amount by rememberSaveable(run.index, run.holdResult) { mutableIntStateOf(run.holdResult ?: seed) }
    val holding = run.holdStartedAt != null
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "Ronda ${step.round} de ${step.totalRounds} · Ejercicio ${step.exerciseIndex + 1} de ${step.exerciseCount}",
            style = MaterialTheme.typography.labelLarge,
            color = Color.Gray
        )
        // A hold has its own clock; two running at once would only confuse.
        if (!step.timed || step.restUntilMinute) {
            SetStopwatch(run.setStartedAt, limitSeconds = if (step.restUntilMinute) EMOM_SECONDS else null)
        }
        EquipmentChip(run, onEquipment)
        CenteredScroll(Modifier.weight(1f)) {
            Text(
                step.exerciseName,
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            if (step.variants.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                VariantChips(step.variants, run.variantIdx, onVariant)
            }
            if (step.target.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    if (step.timed) "Objetivo" else "Recomendado",
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.Gray
                )
                Text(
                    step.target,
                    style = MaterialTheme.typography.displaySmall,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center
                )
            }
            if (previous != null) {
                Spacer(Modifier.height(8.dp))
                LastTime(previous, step.round)
            }
            Spacer(Modifier.height(24.dp))
            if (step.timed) {
                HoldClock(run.holdStartedAt, run.holdResult, goal)
                FilledTonalButton(
                    onClick = if (holding) onStopHold else onStartHold,
                    modifier = Modifier.height(56.dp).widthIn(min = 180.dp)
                ) {
                    Text(
                        when {
                            holding -> "PARAR"
                            run.holdResult != null -> "REPETIR"
                            else -> "EMPEZAR"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                // Stays on screen (disabled) while the hold runs: removing it would
                // re-centre the column and move PARAR away from where EMPEZAR was tapped.
                Spacer(Modifier.height(16.dp))
                Text("Segundos aguantados", style = MaterialTheme.typography.labelLarge, color = Color.Gray)
                AmountStepper(amount, step = 5, enabled = !holding) { amount = it }
            } else {
                Text("Repeticiones realizadas", style = MaterialTheme.typography.labelLarge, color = Color.Gray)
                AmountStepper(amount, step = 1) { amount = it }
            }
        }
        val next = when {
            run.index >= run.steps.lastIndex -> null
            step.restUntilMinute -> "Después: descanso hasta completar el minuto"
            step.restSeconds > 0 -> "Después: descanso de ${step.restSeconds} s"
            else -> null
        }
        if (next != null) {
            Text(next, style = MaterialTheme.typography.bodyMedium, color = Color.Gray)
            Spacer(Modifier.height(8.dp))
        }
        // While a hold runs, HECHO stops it and logs the time held.
        Button(
            onClick = { onConfirm(amount) },
            modifier = Modifier.fillMaxWidth().height(64.dp)
        ) { Text("HECHO", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
    }
}

@Composable
private fun GuideRest(viewModel: WorkoutViewModel, run: GuideRunState) {
    val next = run.steps[run.index + 1]
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.weight(1f))
        Text("DESCANSO", style = MaterialTheme.typography.titleLarge, color = Color.Gray)
        RestClock(viewModel)
        Spacer(Modifier.height(24.dp))
        Text("Siguiente", style = MaterialTheme.typography.labelLarge, color = Color.Gray)
        Text(
            next.exerciseName,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        if (next.target.isNotBlank()) {
            Text(next.target, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
        }
        Text(
            "Ronda ${next.round} de ${next.totalRounds}",
            style = MaterialTheme.typography.bodyMedium,
            color = Color.Gray
        )
        LastTime(run.previous[exerciseKey(next.exerciseName)], next.round)
        if (next.variants.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            VariantChips(next.variants, run.variantIdx, viewModel::selectGuideVariant)
        }
        Spacer(Modifier.height(16.dp))
        // Swapping bells usually happens during the rest: applies to the coming set.
        EquipmentChip(run, viewModel::updateGuideRunEquipment)
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { viewModel.extendGuideRest() },
                modifier = Modifier.weight(1f).height(56.dp)
            ) { Text("+15 s") }
            Button(
                onClick = { viewModel.skipGuideRest() },
                modifier = Modifier.weight(2f).height(56.dp)
            ) { Text("SALTAR DESCANSO", fontWeight = FontWeight.Bold) }
        }
    }
}

// The only reader of the countdown: the rest of the screen is not rebuilt per tick.
@Composable
private fun RestClock(viewModel: WorkoutViewModel) {
    val seconds = viewModel.restSecondsLeft.intValue
    Text(
        text = "%d:%02d".format(seconds / 60, seconds % 60),
        fontSize = 96.sp,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary
    )
}

internal fun clock(seconds: Int): String = "%d:%02d".format(seconds / 60, seconds % 60)

// Counts up from the moment the set appeared; the only reader of the tick.
@Composable
private fun SetStopwatch(startedAt: Long, limitSeconds: Int? = null) {
    val seconds by produceState(0, startedAt) {
        while (true) {
            value = ((SystemClock.elapsedRealtime() - startedAt) / 1000).toInt().coerceAtLeast(0)
            delay(250)
        }
    }
    // EMOM shows the minute it has to fit in; past it the set has overrun.
    val over = limitSeconds != null && seconds >= limitSeconds
    Text(
        text = if (limitSeconds != null) "${clock(seconds)} / ${clock(limitSeconds)}" else clock(seconds),
        style = MaterialTheme.typography.titleLarge,
        color = if (over) DangerRed else Color.Gray
    )
}

/**
 * One set and the rest that followed it, each with its own measured time:
 *
 *     Ronda 1 · 12 reps                 Serie 0:11
 *       Descanso 0:13 de 1:00 · saltado
 *
 * Sets logged before timing existed carry no measurement, so they show reps only.
 */
@Composable
private fun SetDetail(
    set: GuideSet,
    onEdit: (GuideSet, Equipment) -> Unit
) {
    val measured = set.workSeconds > 0 || set.restTakenSeconds > 0 || set.restPlannedSeconds > 0
    var editing by remember { mutableStateOf(false) }
    if (editing) {
        EquipmentDialog(
            "Ronda ${set.round} · ${set.exerciseName}",
            set.equipment(),
            lastByGear = emptyMap(),
            onSave = { e -> onEdit(set, e) },
            onDismiss = { editing = false }
        )
    }
    Column(
        modifier = Modifier.fillMaxWidth().clickable { editing = true }.padding(vertical = 2.dp)
    ) {
        Row {
            Text(
                "Ronda ${set.round} · ${amountText(set.repsDone, set.timed)}" +
                    if (set.variant.isNotBlank()) " · ${set.variant}" else "",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            if (measured) {
                Text("Serie ${clock(set.workSeconds)}", style = MaterialTheme.typography.bodyMedium)
            }
        }
        Text(
            equipmentLabel(set.equipment()) + "  ✎",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 16.dp)
        )
        if (set.restPlannedSeconds > 0) {
            val skipped = set.restSkipped
            Text(
                "Descanso ${clock(set.restTakenSeconds)} de ${clock(set.restPlannedSeconds)}" +
                    if (skipped) " · saltado" else "",
                style = MaterialTheme.typography.bodySmall,
                color = if (skipped) MaterialTheme.colorScheme.primary else Color.Gray,
                modifier = Modifier.padding(start = 16.dp)
            )
        }
    }
}

@Composable
internal fun StatBox(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.labelMedium, color = Color.Gray)
    }
}

@Composable
private fun GuideSummary(
    run: GuideRunState,
    onEquipment: (Int?, Equipment) -> Unit,
    onClose: () -> Unit
) {
    val workTotal = run.done.sumOf { it.workSeconds }
    val restTotal = run.done.sumOf { it.restTakenSeconds }
    var editingAll by remember { mutableStateOf(false) }
    if (editingAll) {
        EquipmentDialog(
            "Equipo de todas las series",
            run.done.firstOrNull()?.equipment() ?: run.equipment,
            lastByGear = emptyMap(),
            onSave = { e -> onEquipment(null, e) },
            onDismiss = { editingAll = false }
        )
    }
    Column(modifier = Modifier.fillMaxSize()) {
        Text("¡Guía completada!", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                setsEquipmentLabel(run.done, null),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.Gray,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = { editingAll = true }) { Text("Editar todas") }
        }
        Spacer(Modifier.height(16.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
            StatBox("Total", clock(workTotal + restTotal), Modifier.weight(1f))
            StatBox("En series", clock(workTotal), Modifier.weight(1f))
            StatBox("Descansando", clock(restTotal), Modifier.weight(1f))
        }
        Spacer(Modifier.height(20.dp))
        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            run.done.groupBy { it.exerciseName }.forEach { (name, rows) ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(name, style = MaterialTheme.typography.titleMedium)
                    rows.forEach { s ->
                        SetDetail(s) { set, e -> onEquipment(set.orderIndex, e) }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Button(onClick = onClose, modifier = Modifier.fillMaxWidth().height(56.dp)) {
            Text("LISTO", fontWeight = FontWeight.Bold)
        }
    }
}

