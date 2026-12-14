package com.example.paceviking

import android.app.Application
import android.content.Intent
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import android.os.SystemClock
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.paceviking.data.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * [isBlock] is UI-only: blocks created with "Añadir bloque" keep their block
 * frame even with one phase and one repetition; on reopening the editor it is
 * re-derived from the persisted shape.
 *
 * [key] is a client-side stable identity for drag-to-reorder; it is not
 * persisted (order comes from list position at save time). Phases reuse their
 * [WorkoutPhase.id] as the reorder key — new phases get a unique negative temp
 * id since the DAO re-zeroes ids on save.
 */
@Immutable
data class EditorBlock(
    val key: Long,
    val repetitions: Int,
    val phases: List<WorkoutPhase>,
    val isBlock: Boolean
)

@Immutable
data class EditorState(
    val session: WorkoutSession,
    val title: String,
    val blocks: List<EditorBlock>
)

/** [key] is a transient identity for reordering; it is never persisted. */
@Immutable
data class EditorExercise(
    val key: Long,
    val name: String,
    val reps: String,
    val restSeconds: Int,
    val restUntilMinute: Boolean = false,
    val variants: List<ExerciseVariant> = emptyList(),
    val timed: Boolean = false
)

@Immutable
data class GuideEditorState(
    val guide: KettlebellGuide,
    val title: String,
    val rounds: Int,
    val exercises: List<EditorExercise>,
    val notes: String = ""
)

/** The two halves of the home screen, equal in rank: treadmill sessions and strength guides ("Rutinas"). */
enum class MainTab(val label: String) { TREADMILL("Cinta"), GUIDES("Rutinas") }

/** An EMOM set owns the minute it starts in. */
const val EMOM_SECONDS = 60

// Equipment a guide run starts with until one has been recorded; after that the
// last logged set's equipment is the default.
val DEFAULT_EQUIPMENT = Equipment(GEAR_KETTLEBELL, 2, 6.0, 6.0)

/** One set the guide asks for: [round] is 1-based, [restSeconds] is the rest that follows it. */
@Immutable
data class GuideStep(
    val exerciseName: String,
    val target: String,
    val round: Int,
    val totalRounds: Int,
    val exerciseIndex: Int,
    val exerciseCount: Int,
    val restSeconds: Int,
    val restUntilMinute: Boolean = false,
    val variants: List<ExerciseVariant> = emptyList(),
    // A hold: done against a stopwatch, logged in seconds.
    val timed: Boolean = false
)

/** Last number in a prescription ("8-12 reps" -> 12, "20-30 s" -> 30); 0 when there is none. */
fun targetNumber(target: String): Int =
    Regex("\\d+").findAll(target).lastOrNull()?.value?.toIntOrNull() ?: 0

/**
 * What an exercise got the last time it was done ([startedAt] is that run's
 * start, epoch millis), to show beside the set and seed its counter.
 */
@Immutable
data class PreviousExercise(val startedAt: Long, val sets: List<GuideSet>) {
    /** The set of the same round if that run reached it, else its last one. */
    fun forRound(round: Int): GuideSet? = sets.firstOrNull { it.round == round } ?: sets.lastOrNull()
}

/**
 * A guide being performed. [index] is the current set; while [resting] the rest
 * *after* that set is counting down and the next set is index + 1. [done] is
 * what has been confirmed so far (the same rows that went to the database).
 */
@Immutable
data class GuideRunState(
    val guideId: Long,
    val title: String,
    val steps: List<GuideStep>,
    val index: Int,
    val resting: Boolean,
    val done: List<GuideSet>,
    val finished: Boolean,
    // elapsedRealtime at which the current set appeared; drives its stopwatch
    // and, at HECHO, the set's measured duration.
    val setStartedAt: Long,
    // Equipment is asked for before the first set ([setup]); it is copied into the
    // run row when that row is created.
    val setup: Boolean = false,
    // The equipment in hand for the current set (the next one while [resting]).
    // Each logged set keeps its own.
    val equipment: Equipment = DEFAULT_EQUIPMENT,
    // What was last held of each kind of gear (key: lowercase name, never "none"), so a
    // variant that uses one after a bodyweight set puts the same one back in hand.
    val lastByGear: Map<String, Equipment> = mapOf(GEAR_KETTLEBELL.lowercase() to DEFAULT_EQUIPMENT),
    // Which of the step's variants is selected (0 when it has none).
    val variantIdx: Int = 0,
    // Last time each exercise was done, keyed by [exerciseKey]; loaded once per run.
    val previous: Map<String, PreviousExercise> = emptyMap(),
    // Hold stopwatch of the current (timed) set: elapsedRealtime it started at while
    // running, and the seconds it stopped at. Both are cleared when the set changes.
    val holdStartedAt: Long? = null,
    val holdResult: Int? = null
)

class WorkoutViewModel(application: Application) : AndroidViewModel(application) {

    private val db = WorkoutDatabase.getDatabase(application)
    private val dao = db.workoutDao()
    private val guideDao = db.guideDao()
    private val engine = (application as PaceVikingApplication).workoutEngine

    // Sessions from Database. Null until the first database emission so the UI
    // can distinguish "loading" from "no sessions".
    val sessions: StateFlow<List<WorkoutSession>?> = dao.getAllSessions()
        .map<List<WorkoutSession>, List<WorkoutSession>?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    // Kettlebell guides. Which guide screen shows is plain state here, like the
    // session editor: editor > viewer > list, and none of them while a workout
    // is on screen. Null guides = first emission still pending.
    val guides: StateFlow<List<KettlebellGuide>?> = guideDao.getAllGuides()
        .map<List<KettlebellGuide>, List<KettlebellGuide>?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    // Which half of the home screen is up. Kept here, not in the composable, so
    // coming back from a guide, a run or a workout lands on the tab it left.
    private val _mainTab = mutableStateOf(MainTab.TREADMILL)
    val mainTab: State<MainTab> = _mainTab
    private val _viewingGuideId = mutableStateOf<Long?>(null)
    val viewingGuideId: State<Long?> = _viewingGuideId
    private val _guideEditor = mutableStateOf<GuideEditorState?>(null)
    val guideEditor: State<GuideEditorState?> = _guideEditor

    fun observeGuide(id: Long): Flow<GuideWithExercises?> = guideDao.observeGuide(id)

    fun observeGuideRuns(guideId: Long): Flow<List<RunWithSets>> = guideDao.observeRecentRuns(guideId)

    // Guide run. The rest countdown is its own State so that only the clock
    // composable reads it; the rest of the screen sits on _guideRun.
    private val _guideRun = mutableStateOf<GuideRunState?>(null)
    val guideRun: State<GuideRunState?> = _guideRun
    private val _restSecondsLeft = mutableIntStateOf(0)
    val restSecondsLeft: androidx.compose.runtime.IntState = _restSecondsLeft
    private var restJob: Job? = null
    private var restDeadline = 0L
    private var restStartedAt = 0L
    private var runId: Long? = null
    private var runStartedAt = 0L
    private val logMutex = Mutex()
    private var holdJob: Job? = null

    // Progress of one exercise across every run and guide, opened from the viewer.
    private val _viewingExercise = mutableStateOf<String?>(null)
    val viewingExercise: State<String?> = _viewingExercise

    fun openExerciseProgress(name: String) { _viewingExercise.value = name.trim() }

    fun closeExerciseProgress() { _viewingExercise.value = null }

    fun observeExerciseHistory(name: String): Flow<List<ExerciseHistorySet>> =
        guideDao.observeExerciseHistory(name)

    // Workout state is owned by the process-level WorkoutEngine; re-exposed for the UI.
    val workoutStatus: StateFlow<WorkoutStatus> = engine.status
    val currentPhases: StateFlow<List<TimelinePhase>> = engine.phases
    val currentPhaseIndex: StateFlow<Int> = engine.phaseIndex
    val currentPhase: StateFlow<TimelinePhase?> = engine.currentPhase
    val timeLeftSeconds: StateFlow<Int> = engine.timeLeftSeconds
    val isPaused: StateFlow<Boolean> = engine.isPaused

    // Editor state lives here (not in the composable) so in-progress edits
    // survive configuration changes like rotation.
    private val _editorState = mutableStateOf<EditorState?>(null)
    val editorState: State<EditorState?> = _editorState

    // Id of a just-created phase the editor should scroll into view; cleared
    // once it has been centred.
    private val _pendingScrollPhaseId = mutableStateOf<Long?>(null)
    val pendingScrollPhaseId: State<Long?> = _pendingScrollPhaseId

    // Just-created phase to flash green; cleared by the editor once the flash
    // has played.
    private val _highlightPhaseId = mutableStateOf<Long?>(null)
    val highlightPhaseId: State<Long?> = _highlightPhaseId

    // Deletions are deferred so the card can flash red first: the editor waits
    // out the animation and then calls the matching commit.
    private val _deletingPhaseId = mutableStateOf<Long?>(null)
    val deletingPhaseId: State<Long?> = _deletingPhaseId
    private val _deletingBlockKey = mutableStateOf<Long?>(null)
    val deletingBlockKey: State<Long?> = _deletingBlockKey

    // One-shot message shown as a snackbar.
    private val _userMessage = mutableStateOf<String?>(null)
    val userMessage: State<String?> = _userMessage

    // Monotonic sources of stable editor identities (main-thread only). Block
    // keys are transient; phase temp ids are negative so they never collide
    // with real (positive) DB ids and are discarded by the DAO on save.
    private var nextBlockKeyValue = 0L
    private fun nextBlockKey(): Long = nextBlockKeyValue++
    private var nextTempPhaseIdValue = -1L
    private fun nextTempPhaseId(): Long = nextTempPhaseIdValue--

    init {
        viewModelScope.launch {
            engine.completed.collect { completed ->
                if (completed) {
                    _userMessage.value = "¡Entrenamiento completado!"
                    engine.acknowledgeCompletion()
                }
            }
        }
    }

    fun clearUserMessage() {
        _userMessage.value = null
    }

    // Session Management
    fun saveSession(session: WorkoutSession, blocks: List<EditorBlock>) {
        viewModelScope.launch {
            // Re-number block and phase orderIndex from list position:
            // deletes/adds in the editor can leave duplicate indices, making
            // the persisted order unstable.
            val ordered = blocks.mapIndexed { blockIdx, block ->
                BlockWithPhases(
                    block = WorkoutBlock(
                        sessionId = session.id,
                        repetitions = block.repetitions,
                        orderIndex = blockIdx
                    ),
                    phases = block.phases.mapIndexed { phaseIdx, p -> p.copy(orderIndex = phaseIdx) }
                )
            }
            // A brand-new session goes after everything already in the list; an
            // existing one keeps the position it was dragged to.
            val toSave =
                if (session.id == 0L) session.copy(orderIndex = dao.maxSessionOrderIndex() + 1) else session
            dao.updateSessionWithBlocks(toSave, ordered)
        }
    }

    fun deleteSession(session: WorkoutSession) {
        viewModelScope.launch {
            dao.deleteSession(session)
        }
    }

    /**
     * Persists the order the list was dragged into: position becomes
     * orderIndex. Called once the finger lifts, not on every move, so a drag
     * across the list is one write.
     */
    fun reorderSessions(orderedIds: List<Long>) {
        viewModelScope.launch {
            dao.reorderSessions(orderedIds)
        }
    }

    fun createDefaultSession() {
        fun phase(type: PhaseType, seconds: Int, zone: HrZone) =
            WorkoutPhase(blockId = 0, type = type, durationSeconds = seconds, targetHrZone = zone, orderIndex = 0)

        val defaultSession = WorkoutSession(title = "Protocolo Nórdico (4x4)")
        // 4 work intervals with 3 recoveries between them: a 3× block plus the
        // final standalone work phase keeps the protocol exact.
        val defaultBlocks = listOf(
            EditorBlock(nextBlockKey(), 1, listOf(phase(PhaseType.WARM_UP, 600, HrZone.ZONE_2)), isBlock = false),
            EditorBlock(
                nextBlockKey(),
                3,
                listOf(
                    phase(PhaseType.WORK, 240, HrZone.ZONE_4),
                    phase(PhaseType.RECOVERY, 180, HrZone.ZONE_2)
                ),
                isBlock = true
            ),
            EditorBlock(nextBlockKey(), 1, listOf(phase(PhaseType.WORK, 240, HrZone.ZONE_4)), isBlock = false),
            EditorBlock(nextBlockKey(), 1, listOf(phase(PhaseType.COOL_DOWN, 300, HrZone.ZONE_1)), isBlock = false)
        )
        saveSession(defaultSession, defaultBlocks)
    }

    // Editor
    private fun resetEditorFeedback() {
        _pendingScrollPhaseId.value = null
        _highlightPhaseId.value = null
        _deletingPhaseId.value = null
        _deletingBlockKey.value = null
    }

    fun openEditor(session: WorkoutSession) {
        viewModelScope.launch {
            val blocks = dao.getBlocksWithPhasesForSession(session.id).map { entry ->
                EditorBlock(
                    key = nextBlockKey(),
                    repetitions = entry.block.repetitions,
                    phases = entry.phases.sortedBy { it.orderIndex },
                    isBlock = entry.block.repetitions > 1 || entry.phases.size > 1
                )
            }
            resetEditorFeedback()
            _editorState.value = EditorState(session, session.title, blocks)
        }
    }

    fun openEditorForNew() {
        val session = WorkoutSession(title = "Nueva Sesión")
        resetEditorFeedback()
        _editorState.value = EditorState(session, session.title, emptyList())
    }

    fun updateEditorTitle(title: String) {
        _editorState.value = _editorState.value?.copy(title = title)
    }

    private fun newDefaultPhase() = WorkoutPhase(
        id = nextTempPhaseId(),
        blockId = 0,
        type = PhaseType.WORK,
        durationSeconds = 60,
        targetHrZone = HrZone.NONE,
        orderIndex = 0
    )

    // Every creation announces the new phase so the editor can scroll it into
    // view and flash it.
    private fun announceCreated(phase: WorkoutPhase) {
        _pendingScrollPhaseId.value = phase.id
        _highlightPhaseId.value = phase.id
    }

    fun addEditorPhase() {
        val editor = _editorState.value ?: return
        val phase = newDefaultPhase()
        _editorState.value = editor.copy(
            blocks = editor.blocks + EditorBlock(nextBlockKey(), 1, listOf(phase), isBlock = false)
        )
        announceCreated(phase)
    }

    fun addEditorBlock() {
        val editor = _editorState.value ?: return
        val phase = newDefaultPhase()
        _editorState.value = editor.copy(
            blocks = editor.blocks + EditorBlock(nextBlockKey(), 2, listOf(phase), isBlock = true)
        )
        announceCreated(phase)
    }

    /** Moves a top-level block/phase from one position to another (drag reorder). */
    fun moveBlock(fromIndex: Int, toIndex: Int) {
        val editor = _editorState.value ?: return
        val blocks = editor.blocks
        if (fromIndex !in blocks.indices || toIndex !in blocks.indices) return
        _editorState.value = editor.copy(
            blocks = blocks.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
        )
    }

    /** Moves a phase within a block from one position to another (drag reorder). */
    fun movePhaseInBlock(blockIndex: Int, fromIndex: Int, toIndex: Int) {
        val editor = _editorState.value ?: return
        _editorState.value = editor.copy(blocks = editor.blocks.mapIndexed { i, block ->
            if (i != blockIndex) block
            else {
                if (fromIndex !in block.phases.indices || toIndex !in block.phases.indices) block
                else block.copy(phases = block.phases.toMutableList().apply { add(toIndex, removeAt(fromIndex)) })
            }
        })
    }

    fun updateBlockRepetitions(blockIndex: Int, repetitions: Int) {
        val editor = _editorState.value ?: return
        _editorState.value = editor.copy(blocks = editor.blocks.mapIndexed { i, block ->
            if (i == blockIndex) block.copy(repetitions = repetitions.coerceIn(1, 99)) else block
        })
    }

    fun addPhaseToBlock(blockIndex: Int) {
        val editor = _editorState.value ?: return
        val phase = newDefaultPhase()
        _editorState.value = editor.copy(blocks = editor.blocks.mapIndexed { i, block ->
            if (i == blockIndex) block.copy(phases = block.phases + phase) else block
        })
        announceCreated(phase)
    }

    /**
     * Inserts an identical copy right after the given phase. A standalone phase
     * is duplicated as another standalone phase (its own block); a phase inside
     * a block is duplicated within that block. The copy's temp id is published
     * as [pendingScrollPhaseId] so the editor can scroll it into view.
     */
    fun duplicateEditorPhase(blockIndex: Int, phaseIndex: Int) {
        val editor = _editorState.value ?: return
        val block = editor.blocks.getOrNull(blockIndex) ?: return
        val original = block.phases.getOrNull(phaseIndex) ?: return
        val copy = original.copy(id = nextTempPhaseId())
        val blocks = if (!block.isBlock) {
            editor.blocks.toMutableList().apply {
                add(blockIndex + 1, EditorBlock(nextBlockKey(), 1, listOf(copy), isBlock = false))
            }
        } else {
            editor.blocks.mapIndexed { i, b ->
                if (i != blockIndex) b
                else b.copy(phases = b.phases.toMutableList().apply { add(phaseIndex + 1, copy) })
            }
        }
        _editorState.value = editor.copy(blocks = blocks)
        announceCreated(copy)
    }

    /** Cleared by the editor once the new phase has been scrolled to. */
    fun clearPendingScroll() {
        _pendingScrollPhaseId.value = null
    }

    /** Cleared by the editor once the creation flash has played. */
    fun clearHighlight() {
        _highlightPhaseId.value = null
    }

    /** Marks a phase as deleting; [commitPhaseDeletion] removes it for good. */
    fun requestRemoveEditorPhase(blockIndex: Int, phaseIndex: Int) {
        // A deletion still playing is committed now, so its card can't be left
        // tinted red forever by a second delete tap.
        commitPhaseDeletion()
        val editor = _editorState.value ?: return
        val phase = editor.blocks.getOrNull(blockIndex)?.phases?.getOrNull(phaseIndex) ?: return
        _deletingPhaseId.value = phase.id
    }

    fun commitPhaseDeletion() {
        val id = _deletingPhaseId.value ?: return
        _deletingPhaseId.value = null
        val editor = _editorState.value ?: return
        // Matched by id, not index: the list may have been reordered while the
        // deletion animation played. Removing a block's last phase removes the
        // block itself.
        _editorState.value = editor.copy(blocks = editor.blocks.mapNotNull { block ->
            if (block.phases.none { it.id == id }) block
            else {
                val remaining = block.phases.filter { it.id != id }
                if (remaining.isEmpty()) null else block.copy(phases = remaining)
            }
        })
    }

    /** Marks a block as deleting; [commitBlockDeletion] removes it for good. */
    fun requestRemoveEditorBlock(blockIndex: Int) {
        commitBlockDeletion()
        val editor = _editorState.value ?: return
        _deletingBlockKey.value = editor.blocks.getOrNull(blockIndex)?.key ?: return
    }

    fun commitBlockDeletion() {
        val key = _deletingBlockKey.value ?: return
        _deletingBlockKey.value = null
        val editor = _editorState.value ?: return
        _editorState.value = editor.copy(blocks = editor.blocks.filter { it.key != key })
    }

    fun updateEditorPhase(blockIndex: Int, phaseIndex: Int, phase: WorkoutPhase) {
        val editor = _editorState.value ?: return
        _editorState.value = editor.copy(blocks = editor.blocks.mapIndexed { i, block ->
            if (i != blockIndex) block
            else block.copy(phases = block.phases.mapIndexed { j, p -> if (j == phaseIndex) phase else p })
        })
    }


    fun saveEditor() {
        // Saving mid-animation must not resurrect a phase already deleted.
        commitPhaseDeletion()
        commitBlockDeletion()
        val editor = _editorState.value ?: return
        val allPhases = editor.blocks.flatMap { it.phases }
        if (allPhases.any { it.durationSeconds <= 0 }) {
            _userMessage.value = "Cada fase debe durar al menos 1 segundo."
            return
        }
        if (allPhases.any { (it.speedKmh ?: 0.0) !in 0.0..25.0 }) {
            _userMessage.value = "La velocidad debe estar entre 0.0 y 25.0 km/h."
            return
        }
        saveSession(editor.session.copy(title = editor.title), editor.blocks)
        _editorState.value = null
    }

    fun cancelEditor() {
        _editorState.value = null
    }

    // Guides

    fun selectMainTab(tab: MainTab) { _mainTab.value = tab }

    fun openGuide(id: Long) { _viewingGuideId.value = id }

    fun closeGuide() { _viewingGuideId.value = null }

    fun openGuideEditor(id: Long) {
        viewModelScope.launch {
            val entry = guideDao.getGuide(id) ?: return@launch
            _guideEditor.value = GuideEditorState(
                guide = entry.guide,
                title = entry.guide.title,
                rounds = entry.guide.rounds,
                exercises = entry.exercises.sortedBy { it.orderIndex }.map {
                    EditorExercise(
                        nextBlockKey(), it.name, it.reps, it.restSeconds, it.restUntilMinute,
                        parseVariants(it.variants), it.timed
                    )
                },
                notes = entry.guide.notes
            )
        }
    }

    fun openGuideEditorForNew() {
        _guideEditor.value = GuideEditorState(
            guide = KettlebellGuide(title = ""),
            title = "",
            rounds = 3,
            exercises = listOf(EditorExercise(nextBlockKey(), "", "", 60))
        )
    }

    private fun updateGuideEditor(transform: (GuideEditorState) -> GuideEditorState) {
        _guideEditor.value = _guideEditor.value?.let(transform)
    }

    fun updateGuideTitle(title: String) = updateGuideEditor { it.copy(title = title) }

    fun updateGuideNotes(notes: String) = updateGuideEditor { it.copy(notes = notes) }

    fun updateGuideRounds(rounds: Int) = updateGuideEditor { it.copy(rounds = rounds.coerceIn(1, 99)) }

    fun addGuideExercise() = updateGuideEditor {
        it.copy(exercises = it.exercises + EditorExercise(nextBlockKey(), "", "", 60))
    }

    fun updateGuideExercise(index: Int, exercise: EditorExercise) = updateGuideEditor { editor ->
        editor.copy(exercises = editor.exercises.mapIndexed { i, e -> if (i == index) exercise else e })
    }

    fun removeGuideExercise(index: Int) = updateGuideEditor { editor ->
        editor.copy(exercises = editor.exercises.filterIndexed { i, _ -> i != index })
    }

    fun moveGuideExercise(fromIndex: Int, toIndex: Int) = updateGuideEditor { editor ->
        if (fromIndex !in editor.exercises.indices || toIndex !in editor.exercises.indices) editor
        else editor.copy(exercises = editor.exercises.toMutableList().apply { add(toIndex, removeAt(fromIndex)) })
    }

    fun saveGuideEditor() {
        val editor = _guideEditor.value ?: return
        if (editor.exercises.isEmpty()) {
            _userMessage.value = "Añade al menos un ejercicio."
            return
        }
        if (editor.exercises.any { it.name.isBlank() }) {
            _userMessage.value = "Cada ejercicio necesita un nombre."
            return
        }
        persistGuide(
            editor.guide.copy(
                title = editor.title.trim().ifEmpty { "Nueva guía" },
                rounds = editor.rounds,
                notes = editor.notes.trim()
            ),
            editor.exercises
        )
        _guideEditor.value = null
    }

    fun cancelGuideEditor() {
        _guideEditor.value = null
    }

    private fun persistGuide(guide: KettlebellGuide, exercises: List<EditorExercise>) {
        viewModelScope.launch {
            val toSave =
                if (guide.id == 0L) guide.copy(orderIndex = guideDao.maxGuideOrderIndex() + 1) else guide
            guideDao.saveGuide(
                toSave,
                exercises.mapIndexed { index, e ->
                    GuideExercise(
                        guideId = toSave.id,
                        name = e.name.trim(),
                        reps = e.reps.trim(),
                        restSeconds = e.restSeconds,
                        orderIndex = index,
                        restUntilMinute = e.restUntilMinute,
                        variants = encodeVariants(e.variants),
                        timed = e.timed
                    )
                }
            )
        }
    }

    fun deleteGuide(guide: KettlebellGuide) {
        _viewingGuideId.value = null
        viewModelScope.launch { guideDao.deleteGuideWithHistory(guide) }
    }

    // Guide run

    fun startGuideRun(guideId: Long) {
        viewModelScope.launch {
            val entry = guideDao.getGuide(guideId) ?: return@launch
            val exercises = entry.exercises.sortedBy { it.orderIndex }
            if (exercises.isEmpty()) {
                _userMessage.value = "La guía no tiene ejercicios."
                return@launch
            }
            val rounds = entry.guide.rounds
            val steps = (1..rounds).flatMap { round ->
                exercises.mapIndexed { i, e ->
                    GuideStep(
                        e.name, e.reps, round, rounds, i, exercises.size, e.restSeconds, e.restUntilMinute,
                        parseVariants(e.variants), e.timed
                    )
                }
            }
            restJob?.cancel()
            holdJob?.cancel()
            runId = null
            // What each exercise got last time: shown beside the set, the bar to beat.
            val previous = exercises.map { it.name }.distinctBy(::exerciseKey).mapNotNull { name ->
                val lastRun = guideDao.lastRunWithExercise(name, guideId) ?: return@mapNotNull null
                val run = guideDao.getRun(lastRun) ?: return@mapNotNull null
                val sets = guideDao.setsOfExerciseInRun(lastRun, name)
                if (sets.isEmpty()) null else exerciseKey(name) to PreviousExercise(run.startedAt, sets)
            }.toMap()
            // Start from what the guide's last set was done with — bells or none:
            // the same equipment is the usual case, so the setup is normally one tap.
            val last = guideDao.lastSetOfGuide(guideId)
            // The gear each variant uses, plus the one last held: all remember their weights.
            val gears = (steps.flatMap { s -> s.variants.map { it.gear } } + listOfNotNull(last?.gear) + GEAR_KETTLEBELL)
                .filter { it.isNotBlank() }.distinctBy { it.trim().lowercase() }
            val lastByGear = gears.associate { g ->
                g.trim().lowercase() to
                    (guideDao.lastSetWithGear(guideId, g)?.equipment()
                        ?: if (g.equals(GEAR_KETTLEBELL, true)) DEFAULT_EQUIPMENT else Equipment(g.trim(), 1))
            }
            _guideRun.value = GuideRunState(
                guideId, entry.guide.title, steps, 0, false, emptyList(), false,
                setStartedAt = SystemClock.elapsedRealtime(),
                setup = true,
                equipment = last?.equipment() ?: DEFAULT_EQUIPMENT,
                lastByGear = lastByGear,
                previous = previous
            )
        }
    }

    /**
     * The equipment in hand from the current set on (the next one while resting):
     * before the run, or mid-run from the set screen or the rest. A count of 0 is
     * "no equipment". Sets already logged keep what they were logged with.
     */
    fun updateGuideRunEquipment(equipment: Equipment) {
        val run = _guideRun.value ?: return
        if (run.finished) return
        val e = equipment.normalized()
        _guideRun.value = run.copy(
            equipment = e,
            lastByGear = if (e.none) run.lastByGear else run.lastByGear + (e.gear.trim().lowercase() to e)
        )
    }

    /** Picks which variant of the step is being done; the variant decides bells or none. */
    fun selectGuideVariant(index: Int) {
        val run = _guideRun.value ?: return
        if (run.finished) return
        val target = if (run.resting) run.index + 1 else run.index
        val variants = run.steps.getOrNull(target)?.variants ?: return
        val variant = variants.getOrNull(index) ?: return
        _guideRun.value = run.copy(variantIdx = index).withVariantEquipment(variant)
    }

    /**
     * Equipment follows the variant: none for one done bare, otherwise its own gear —
     * kept if already in hand, else what was last held of it, else a single piece.
     */
    private fun GuideRunState.withVariantEquipment(variant: ExerciseVariant): GuideRunState = when {
        variant.gear.isBlank() -> copy(equipment = Equipment.NONE)
        !equipment.none && equipment.sameGear(variant.gear) -> this
        else -> copy(
            equipment = lastByGear[variant.gear.trim().lowercase()] ?: Equipment(variant.gear.trim(), 1)
        )
    }

    private fun GuideRunState.matches(variant: ExerciseVariant): Boolean =
        if (variant.gear.isBlank()) equipment.none else !equipment.none && equipment.sameGear(variant.gear)

    /**
     * Gets the equipment and variant ready for step [target]. With variants it picks
     * the one done last time in this run, else the first that matches what is in
     * hand, else the first — and the variant then decides the equipment. Without
     * variants nothing changes: the equipment stays as it was.
     */
    private fun GuideRunState.prepareFor(target: Int, done: List<GuideSet>): GuideRunState {
        val step = steps.getOrNull(target) ?: return this
        if (step.variants.isEmpty()) return copy(variantIdx = 0)
        val remembered = done.lastOrNull { it.exerciseName == step.exerciseName }?.variant
            ?.let { name -> step.variants.indexOfFirst { it.name == name } }
            ?.takeIf { it >= 0 }
        val idx = remembered
            ?: step.variants.indexOfFirst { matches(it) }.takeIf { it >= 0 }
            ?: 0
        return copy(variantIdx = idx).withVariantEquipment(step.variants[idx])
    }

    /** Leaves the equipment step: the run, and its clock, start now. */
    fun beginGuideRun() {
        val run = _guideRun.value ?: return
        if (!run.setup) return
        runStartedAt = System.currentTimeMillis()
        _guideRun.value = run.copy(setup = false, setStartedAt = SystemClock.elapsedRealtime())
            .prepareFor(0, emptyList())
    }

    /** Removes a saved run and its sets from the history. */
    fun deleteRun(runId: Long) {
        viewModelScope.launch { guideDao.deleteRun(runId) }
    }

    /** Corrects the equipment of every set of a saved run (history). */
    fun updateRunEquipment(runId: Long, equipment: Equipment) {
        viewModelScope.launch { guideDao.setRunEquipment(runId, equipment.normalized()) }
    }

    /** Corrects one saved set (history). */
    fun updateSetEquipment(runId: Long, orderIndex: Int, equipment: Equipment) {
        viewModelScope.launch { guideDao.setSetEquipment(runId, orderIndex, equipment.normalized()) }
    }

    /** Summary screen: one set of the run just finished, or all of them. [orderIndex] null = all. */
    fun updateFinishedRunEquipment(orderIndex: Int?, equipment: Equipment) {
        val run = _guideRun.value ?: return
        val e = equipment.normalized()
        _guideRun.value = run.copy(
            done = run.done.map {
                if (orderIndex == null || it.orderIndex == orderIndex)
                    it.copy(gear = e.gear, bellCount = e.count, weight1Kg = e.w1, weight2Kg = e.w2)
                else it
            }
        )
        viewModelScope.launch {
            logMutex.withLock {
                val id = runId ?: return@withLock
                if (orderIndex == null) guideDao.setRunEquipment(id, e)
                else guideDao.setSetEquipment(id, orderIndex, e)
            }
        }
    }

    /**
     * Logs the current set and moves on: into the rest that follows it, straight
     * to the next set when there is no rest, or to the summary after the last
     * one (which has no rest — nothing comes after it).
     */
    fun confirmGuideSet(repsDone: Int) {
        val current = _guideRun.value ?: return
        if (current.resting || current.finished || current.setup) return
        holdJob?.cancel()
        val now = SystemClock.elapsedRealtime()
        // HECHO while the hold is still running stops it there.
        val held = current.holdStartedAt?.let { secondsBetween(it, now) }
        val run = current.copy(holdStartedAt = null, holdResult = null)
        val step = run.steps[run.index]
        val isLast = run.index == run.steps.lastIndex
        val workSeconds = secondsBetween(run.setStartedAt, now)
        // EMOM: the rest is what the minute has left, so a slow set rests less
        // and one that overran the minute doesn't rest at all.
        val restPlanned =
            if (step.restUntilMinute) (EMOM_SECONDS - workSeconds).coerceAtLeast(0) else step.restSeconds
        val hasRest = !isLast && restPlanned > 0
        val set = GuideSet(
            runId = 0,
            exerciseName = step.exerciseName,
            round = step.round,
            target = step.target,
            repsDone = (held ?: repsDone).coerceAtLeast(0),
            timed = step.timed,
            orderIndex = run.done.size,
            workSeconds = workSeconds,
            restPlannedSeconds = if (hasRest) restPlanned else 0,
            gear = run.equipment.gear,
            bellCount = run.equipment.count,
            weight1Kg = run.equipment.w1,
            weight2Kg = run.equipment.w2,
            variant =step.variants.getOrNull(run.variantIdx)?.name.orEmpty()
        )
        persistGuideSet(run, set, isLast)
        val done = run.done + set
        when {
            isLast -> {
                _guideRun.value = run.copy(done = done, finished = true)
                engine.alertPhaseChange()
            }
            hasRest -> {
                // While resting, variant and equipment already belong to the next set.
                _guideRun.value = run.copy(done = done, resting = true).prepareFor(run.index + 1, done)
                // The minute's own end is the deadline, not "now + what's left":
                // both agree to the second, but only this one can't drift.
                startRest(
                    restPlanned,
                    if (step.restUntilMinute) run.setStartedAt + EMOM_SECONDS * 1000L else now + restPlanned * 1000L
                )
            }
            else -> _guideRun.value =
                run.copy(done = done, index = run.index + 1, setStartedAt = now).prepareFor(run.index + 1, done)
        }
    }

    /** Starts (or restarts) the stopwatch of a timed set; it beeps once the goal is reached. */
    fun startHold() {
        val run = _guideRun.value ?: return
        if (run.resting || run.finished || run.setup) return
        val step = run.steps[run.index]
        if (!step.timed) return
        val startedAt = SystemClock.elapsedRealtime()
        _guideRun.value = run.copy(holdStartedAt = startedAt, holdResult = null)
        holdJob?.cancel()
        val goal = targetNumber(step.target)
        if (goal > 0) {
            holdJob = viewModelScope.launch {
                delay(startedAt + goal * 1000L - SystemClock.elapsedRealtime())
                engine.alertPhaseChange()
            }
        }
    }

    /** Stops the hold; the seconds become the set's value, still adjustable before HECHO. */
    fun stopHold() {
        val run = _guideRun.value ?: return
        val startedAt = run.holdStartedAt ?: return
        holdJob?.cancel()
        _guideRun.value = run.copy(
            holdStartedAt = null,
            holdResult = secondsBetween(startedAt, SystemClock.elapsedRealtime())
        )
    }

    private fun secondsBetween(startMs: Long, endMs: Long): Int =
        ((endMs - startMs + 500) / 1000).toInt().coerceAtLeast(0)

    // The run row is created with the first confirmed set, so a guide opened
    // and abandoned leaves no empty entry in the history.
    private fun persistGuideSet(run: GuideRunState, set: GuideSet, finish: Boolean) {
        viewModelScope.launch {
            logMutex.withLock {
                val id = runId ?: guideDao.insertRun(
                    GuideRun(
                        guideId = run.guideId,
                        guideTitle = run.title,
                        startedAt = runStartedAt,
                        gear = run.equipment.gear,
                        bellCount = run.equipment.count,
                        weight1Kg = run.equipment.w1,
                        weight2Kg = run.equipment.w2
                    )
                ).also { runId = it }
                guideDao.insertSet(set.copy(runId = id))
                if (finish) guideDao.finishRun(id, System.currentTimeMillis())
            }
        }
    }

    // Queued behind the set's own insert by the mutex, so the row exists.
    private fun persistRestResult(orderIndex: Int, taken: Int, skipped: Boolean) {
        viewModelScope.launch {
            logMutex.withLock {
                val id = runId ?: return@withLock
                guideDao.setRestResult(id, orderIndex, taken, skipped)
            }
        }
    }

    private fun startRest(seconds: Int, deadline: Long) {
        restStartedAt = SystemClock.elapsedRealtime()
        restDeadline = deadline
        _restSecondsLeft.intValue = seconds
        restJob?.cancel()
        restJob = viewModelScope.launch {
            // Remaining time comes from the deadline, never from counting ticks.
            while (true) {
                val left = restDeadline - SystemClock.elapsedRealtime()
                if (left <= 0) break
                _restSecondsLeft.intValue = ((left + 999) / 1000).toInt()
                delay(minOf(left, 200L))
            }
            engine.alertPhaseChange()
            endRest(skipped = false)
        }
    }

    /**
     * Closes the rest in progress: records how long it really lasted on the set
     * it followed, then moves to the next set. [advance] is false when the run
     * is being abandoned mid-rest — the time is still worth keeping.
     */
    private fun endRest(skipped: Boolean, advance: Boolean = true) {
        val run = _guideRun.value ?: return
        if (!run.resting) return
        // A rest that ran out ended at its deadline, even if the tick that noticed
        // came late (screen off, CPU asleep): the next set — and an EMOM's minute —
        // starts there, and the rest is not credited with the delay.
        val now = if (skipped) SystemClock.elapsedRealtime() else restDeadline
        val taken = secondsBetween(restStartedAt, now)
        val last = run.done.lastIndex
        val done = run.done.mapIndexed { i, s ->
            if (i == last) s.copy(restTakenSeconds = taken, restSkipped = skipped) else s
        }
        persistRestResult(run.done[last].orderIndex, taken, skipped)
        _guideRun.value =
            if (advance) run.copy(resting = false, index = run.index + 1, done = done, setStartedAt = now)
            else run.copy(done = done)
    }

    fun skipGuideRest() {
        restJob?.cancel()
        endRest(skipped = true)
    }

    fun extendGuideRest(seconds: Int = 15) {
        if (_guideRun.value?.resting == true) restDeadline += seconds * 1000L
    }

    fun endGuideRun() {
        restJob?.cancel()
        holdJob?.cancel()
        // Leaving mid-rest counts as cutting it short.
        endRest(skipped = true, advance = false)
        _guideRun.value = null
    }

    /** The guide the app was designed around: squat, clean and press, rows — 3 rounds. */
    fun createDefaultGuide() {
        fun exercise(name: String, reps: String, rest: Int) = EditorExercise(nextBlockKey(), name, reps, rest)
        persistGuide(
            KettlebellGuide(title = "Kettlebell: cuerpo completo", rounds = 3),
            listOf(
                exercise("Sentadilla", "8-12 reps", 60),
                exercise("Cargada y press", "6-12 reps", 60),
                exercise("Remo con kettlebell", "10-15 reps", 90)
            )
        )
    }

    // Workout Logic

    /** Loads the session into the engine and shows the READY screen. */
    fun startWorkout(session: WorkoutSession) {
        if (!engine.beginLoading()) return
        viewModelScope.launch {
            val timeline = flattenToTimeline(dao.getBlocksWithPhasesForSession(session.id))
            if (timeline.isEmpty()) {
                engine.abortLoading()
                _userMessage.value = "La sesión no tiene fases. Edítala y añade fases antes de empezar."
                return@launch
            }
            engine.load(session.title, timeline)
        }
    }

    /** Starts the countdown (INICIAR button) and the foreground service. */
    fun beginWorkout() {
        engine.begin()
        val app = getApplication<Application>()
        ContextCompat.startForegroundService(app, Intent(app, WorkoutService::class.java))
    }

    fun skipToNextPhase() = engine.skipToNextPhase()

    fun pauseWorkout() = engine.pause()

    fun resumeWorkout() = engine.resume()

    fun resetWorkout() = engine.reset()
}
