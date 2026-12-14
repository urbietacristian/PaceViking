package com.example.paceviking

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.paceviking.data.ExerciseHistorySet
import com.example.paceviking.data.GuideSet
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/**
 * One exercise across every run of every guide: a line of how it went, session by
 * session, over the list of those sessions. Sets are matched by name (case and
 * spaces aside), so renaming an exercise starts a new history.
 */

/** One run's sets of the exercise, with what the chart can plot of them. */
@Immutable
private data class ProgressSession(
    val runId: Long,
    val startedAt: Long,
    val guideTitle: String,
    val sets: List<GuideSet>,
    val timed: Boolean,
    val best: Int,
    val total: Int,
    // Σ reps × kg in hand; 0 when nothing weighed was held (bodyweight, holds).
    val volume: Double
)

private enum class Metric(val label: String) {
    BEST("Mejor serie"), TOTAL("Total"), VOLUME("Volumen")
}

/** The kg moved per rep: both pieces when two are held; null when unweighed. */
private fun setLoad(s: GuideSet): Double? {
    if (s.timed || s.bellCount <= 0) return null
    val w1 = s.weight1Kg ?: return null
    return if (s.bellCount >= 2) w1 + (s.weight2Kg ?: w1) else w1
}

private fun sessionsOf(rows: List<ExerciseHistorySet>): List<ProgressSession> =
    rows.groupBy { it.set.runId }.map { (runId, group) ->
        val sets = group.map { it.set }.sortedBy { it.orderIndex }
        ProgressSession(
            runId = runId,
            startedAt = group.first().startedAt,
            guideTitle = group.first().guideTitle,
            sets = sets,
            timed = sets.count { it.timed } * 2 >= sets.size,
            best = sets.maxOf { it.repsDone },
            total = sets.sumOf { it.repsDone },
            volume = sets.sumOf { s -> setLoad(s)?.let { it * s.repsDone } ?: 0.0 }
        )
    }.sortedBy { it.startedAt }

private fun ProgressSession.value(metric: Metric): Double = when (metric) {
    Metric.BEST -> best.toDouble()
    Metric.TOTAL -> total.toDouble()
    Metric.VOLUME -> volume
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ExerciseProgressScreen(viewModel: WorkoutViewModel, name: String) {
    BackHandler { viewModel.closeExerciseProgress() }
    val flow = remember(name) { viewModel.observeExerciseHistory(name) }
    val rows by flow.collectAsStateWithLifecycle(initialValue = null)
    // null = every variant together.
    var variant by rememberSaveable(name) { mutableStateOf<String?>(null) }
    var metric by rememberSaveable(name) { mutableStateOf(Metric.BEST) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(name, maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = { viewModel.closeExerciseProgress() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver")
                    }
                }
            )
        }
    ) { padding ->
        val all = rows
        when {
            all == null -> Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            all.isEmpty() -> Box(
                Modifier.padding(padding).fillMaxSize().padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "Todavía no hay series registradas de este ejercicio. Haz la guía y aparecerán aquí.",
                    color = Color.Gray
                )
            }
            else -> {
                val variants = remember(all) { all.map { it.set.variant }.distinct() }
                val chosen = variant?.takeIf { it in variants }
                val sessions = remember(all, chosen) {
                    sessionsOf(if (chosen == null) all else all.filter { it.set.variant == chosen })
                }
                val hasVolume = sessions.any { it.volume > 0 }
                val shown = if (metric == Metric.VOLUME && !hasVolume) Metric.BEST else metric
                // Volume leaves out sessions with nothing weighed: a 0 there is not a drop.
                val plotted = sessions.filter { shown != Metric.VOLUME || it.volume > 0 }
                val timed = sessions.lastOrNull()?.timed == true
                val format: (Double) -> String = { v ->
                    if (shown == Metric.VOLUME) "${kgText(Math.round(v * 10) / 10.0)} kg"
                    else amountText(v.toInt(), timed)
                }

                LazyColumn(
                    modifier = Modifier.padding(padding).fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Filters, in one row above the chart.
                    item(key = "filters") { Column {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Metric.entries.filter { it != Metric.VOLUME || hasVolume }.forEach { m ->
                                FilterChip(
                                    selected = shown == m,
                                    onClick = { metric = m },
                                    label = { Text(m.label) }
                                )
                            }
                        }
                        if (variants.size >= 2) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = chosen == null,
                                    onClick = { variant = null },
                                    label = { Text("Todas las variantes") }
                                )
                                variants.forEach { v ->
                                    FilterChip(
                                        selected = chosen == v,
                                        onClick = { variant = v },
                                        label = { Text(v.ifBlank { "Sin variante" }) }
                                    )
                                }
                            }
                        }
                    } }
                    item(key = "stats") {
                        if (plotted.isNotEmpty()) {
                            Row(Modifier.fillMaxWidth()) {
                                StatBox("Última", format(plotted.last().value(shown)), Modifier.weight(1f))
                                StatBox("Récord", format(plotted.maxOf { it.value(shown) }), Modifier.weight(1f))
                                StatBox("Sesiones", plotted.size.toString(), Modifier.weight(1f))
                            }
                        }
                    }
                    item(key = "chart") {
                        if (plotted.size >= 2) {
                            ProgressChart(
                                dates = plotted.map { it.startedAt },
                                values = plotted.map { it.value(shown) },
                                whole = shown != Metric.VOLUME,
                                format = format
                            )
                        } else {
                            Text(
                                "Con una sesión más verás la evolución en un gráfico.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.Gray
                            )
                        }
                    }
                    item(key = "sessions-header") {
                        Text("Sesiones", style = MaterialTheme.typography.titleMedium)
                    }
                    items(sessions.asReversed(), key = { it.runId }) { session ->
                        ProgressSessionCard(session)
                    }
                }
            }
        }
    }
}

/**
 * The value of each session as a line, oldest left. Tapping picks the nearest
 * session, whose date and value the readout above shows (the newest by default).
 */
@Composable
private fun ProgressChart(
    dates: List<Long>,
    values: List<Double>,
    whole: Boolean,
    format: (Double) -> String
) {
    val lineColor = MaterialTheme.colorScheme.primary
    val surface = MaterialTheme.colorScheme.background
    val ink = MaterialTheme.colorScheme.onBackground
    val muted = ink.copy(alpha = 0.55f)
    val grid = ink.copy(alpha = 0.12f)
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = muted)
    var selected by remember(values) { mutableStateOf(values.lastIndex) }
    val sel = selected.coerceIn(0, values.lastIndex)
    val longDate = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    val axisDate = shortDate

    Column {
        Text(
            "${longDate.format(Date(dates[sel]))} · ${format(values[sel])}",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(8.dp))
        val (top, step) = remember(values, whole) { niceScale(values.max(), whole) }
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(200.dp)
                .pointerInput(values) {
                    detectTapGestures { tap ->
                        val left = 44.dp.toPx()
                        val right = size.width - 12.dp.toPx()
                        val n = values.size
                        val x = { i: Int -> left + (right - left) * i / (n - 1) }
                        selected = (0 until n).minBy { abs(x(it) - tap.x) }
                    }
                }
        ) {
            val left = 44.dp.toPx()
            val right = size.width - 12.dp.toPx()
            val topY = 8.dp.toPx()
            val bottom = size.height - 22.dp.toPx()
            val n = values.size
            fun x(i: Int) = left + (right - left) * i / (n - 1)
            fun y(v: Double) = bottom - ((bottom - topY) * (v / top)).toFloat()

            // Recessive grid with its values on the left; the scale starts at 0.
            var tick = 0.0
            while (tick <= top + 1e-9) {
                val ty = y(tick)
                drawLine(grid, Offset(left, ty), Offset(right, ty), strokeWidth = 1.dp.toPx())
                val label = measurer.measure(compactNumber(tick), labelStyle)
                drawText(
                    label,
                    topLeft = Offset(left - 6.dp.toPx() - label.size.width, ty - label.size.height / 2f)
                )
                tick += step
            }
            // First and last dates under the axis.
            val first = measurer.measure(axisDate.format(Date(dates.first())), labelStyle)
            drawText(first, topLeft = Offset(left - first.size.width / 2f, bottom + 4.dp.toPx()))
            val last = measurer.measure(axisDate.format(Date(dates.last())), labelStyle)
            drawText(last, topLeft = Offset(right - last.size.width, bottom + 4.dp.toPx()))

            // The selected session's guide line.
            drawLine(muted, Offset(x(sel), topY), Offset(x(sel), bottom), strokeWidth = 1.dp.toPx())

            val path = Path().apply {
                values.forEachIndexed { i, v -> if (i == 0) moveTo(x(i), y(v)) else lineTo(x(i), y(v)) }
            }
            drawPath(
                path, lineColor,
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
            // Markers with a ring of the surface so they stand off the line.
            values.forEachIndexed { i, v ->
                val c = Offset(x(i), y(v))
                val r = if (i == sel) 6.dp.toPx() else 4.dp.toPx()
                drawCircle(surface, radius = r + 2.dp.toPx(), center = c)
                drawCircle(lineColor, radius = r, center = c)
            }
        }
    }
}

/**
 * A top for the axis and a tick step of 1, 2, 2.5 or 5 × 10ⁿ: about three ticks.
 * Counts ([whole]) never get a fractional tick — "7.5 reps" means nothing.
 */
private fun niceScale(max: Double, whole: Boolean): Pair<Double, Double> {
    if (max <= 0) return 1.0 to 1.0
    val raw = max / 3
    val magnitude = 10.0.pow(floor(log10(raw)))
    val factors = if (whole) listOf(1.0, 2.0, 5.0, 10.0) else listOf(1.0, 2.0, 2.5, 5.0, 10.0)
    var step = factors.map { it * magnitude }.first { it >= raw }
    if (whole) step = maxOf(step, 1.0)
    return ceil(max / step) * step to step
}

private fun compactNumber(v: Double): String = when {
    v >= 10_000 -> "${kgText(Math.round(v / 100) / 10.0)}k"
    v % 1.0 == 0.0 -> v.toLong().toString()
    else -> kgText(v)
}

@Composable
private fun ProgressSessionCard(session: ProgressSession) {
    val date = remember(session.startedAt) {
        DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(session.startedAt))
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(date, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(session.guideTitle, style = MaterialTheme.typography.labelMedium, color = Color.Gray)
            }
            // "10 · 9 · 8 reps": one number per set, in the order they were done.
            Text(
                session.sets.joinToString(" · ") { it.repsDone.toString() } +
                    if (session.timed) " s" else " reps",
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                setsEquipmentLabel(session.sets, null),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary
            )
            val variants = session.sets.map { it.variant }.filter { it.isNotBlank() }.distinct()
            if (variants.isNotEmpty()) {
                Text(variants.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
            }
            Text(
                buildList {
                    add("Total ${amountText(session.total, session.timed)}")
                    if (session.volume > 0) add("Volumen ${kgText(Math.round(session.volume * 10) / 10.0)} kg")
                }.joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = Color.Gray
            )
        }
    }
}
