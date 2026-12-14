package com.example.paceviking.data

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface WorkoutDao {
    // id breaks ties so the order stays stable if two sessions ever share an
    // index (they shouldn't: reorderSessions re-numbers from list position).
    @Query("SELECT * FROM sessions ORDER BY orderIndex ASC, id ASC")
    fun getAllSessions(): Flow<List<WorkoutSession>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSession(session: WorkoutSession): Long

    @Delete
    suspend fun deleteSession(session: WorkoutSession)

    /** -1 when there are no sessions, so "+ 1" is the first index. */
    @Query("SELECT COALESCE(MAX(orderIndex), -1) FROM sessions")
    suspend fun maxSessionOrderIndex(): Int

    @Query("UPDATE sessions SET orderIndex = :orderIndex WHERE id = :id")
    suspend fun setSessionOrderIndex(id: Long, orderIndex: Int)

    /** Re-numbers every session from its position in [sessionIds]. */
    @Transaction
    suspend fun reorderSessions(sessionIds: List<Long>) {
        sessionIds.forEachIndexed { index, id -> setSessionOrderIndex(id, index) }
    }

    @Transaction
    @Query("SELECT * FROM blocks WHERE sessionId = :sessionId ORDER BY orderIndex ASC")
    suspend fun getBlocksWithPhasesForSession(sessionId: Long): List<BlockWithPhases>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBlock(block: WorkoutBlock): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPhases(phases: List<WorkoutPhase>)

    @Query("DELETE FROM blocks WHERE sessionId = :sessionId")
    suspend fun deleteBlocksForSession(sessionId: Long)

    @Transaction
    suspend fun updateSessionWithBlocks(session: WorkoutSession, blocks: List<BlockWithPhases>) {
        val sessionId = insertSession(session)
        // Deleting the blocks cascades to their phases.
        deleteBlocksForSession(sessionId)
        blocks.forEach { entry ->
            val blockId = insertBlock(entry.block.copy(id = 0, sessionId = sessionId))
            insertPhases(entry.phases.map { it.copy(id = 0, blockId = blockId) })
        }
    }
}

@Dao
interface GuideDao {
    @Query("SELECT * FROM guides ORDER BY orderIndex ASC, id ASC")
    fun getAllGuides(): Flow<List<KettlebellGuide>>

    @Transaction
    @Query("SELECT * FROM guides WHERE id = :id")
    fun observeGuide(id: Long): Flow<GuideWithExercises?>

    @Transaction
    @Query("SELECT * FROM guides WHERE id = :id")
    suspend fun getGuide(id: Long): GuideWithExercises?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGuide(guide: KettlebellGuide): Long

    @Insert
    suspend fun insertExercises(exercises: List<GuideExercise>)

    @Query("DELETE FROM guide_exercises WHERE guideId = :guideId")
    suspend fun deleteExercisesForGuide(guideId: Long)

    @Delete
    suspend fun deleteGuide(guide: KettlebellGuide)

    @Query("DELETE FROM guide_runs WHERE guideId = :guideId")
    suspend fun deleteRunsForGuide(guideId: Long)

    // Runs have no foreign key to their guide (see GuideRun), so they go with it by hand.
    @Transaction
    suspend fun deleteGuideWithHistory(guide: KettlebellGuide) {
        deleteRunsForGuide(guide.id)
        deleteGuide(guide)
    }

    @Insert
    suspend fun insertRun(run: GuideRun): Long

    @Insert
    suspend fun insertSet(set: GuideSet)

    // The rest is only known once it ends, after the set row is already saved.
    @Query(
        "UPDATE guide_sets SET restTakenSeconds = :taken, restSkipped = :skipped " +
            "WHERE runId = :runId AND orderIndex = :orderIndex"
    )
    suspend fun setRestResult(runId: Long, orderIndex: Int, taken: Int, skipped: Boolean)

    /** Sets go with it (foreign key cascade). */
    @Query("DELETE FROM guide_runs WHERE id = :runId")
    suspend fun deleteRun(runId: Long)

    @Query("UPDATE guide_runs SET gear = :gear, bellCount = :count, weight1Kg = :w1, weight2Kg = :w2 WHERE id = :runId")
    suspend fun updateRunEquipmentRow(runId: Long, gear: String, count: Int, w1: Double?, w2: Double?)

    @Query("UPDATE guide_sets SET gear = :gear, bellCount = :count, weight1Kg = :w1, weight2Kg = :w2 WHERE runId = :runId")
    suspend fun updateAllSetsEquipment(runId: Long, gear: String, count: Int, w1: Double?, w2: Double?)

    /** Every set of the run (and the run's own default) gets the same equipment. */
    @Transaction
    suspend fun setRunEquipment(runId: Long, e: Equipment) {
        updateRunEquipmentRow(runId, e.gear, e.count, e.w1, e.w2)
        updateAllSetsEquipment(runId, e.gear, e.count, e.w1, e.w2)
    }

    @Query(
        "UPDATE guide_sets SET gear = :gear, bellCount = :count, weight1Kg = :w1, weight2Kg = :w2 " +
            "WHERE runId = :runId AND orderIndex = :orderIndex"
    )
    suspend fun updateSetEquipmentRow(runId: Long, orderIndex: Int, gear: String, count: Int, w1: Double?, w2: Double?)

    suspend fun setSetEquipment(runId: Long, orderIndex: Int, e: Equipment) =
        updateSetEquipmentRow(runId, orderIndex, e.gear, e.count, e.w1, e.w2)

    /** The last time this guide used [gear] (case-insensitive), to remember its weights. */
    @Query(
        "SELECT s.* FROM guide_sets s JOIN guide_runs r ON r.id = s.runId " +
            "WHERE r.guideId = :guideId AND s.bellCount > 0 AND LOWER(s.gear) = LOWER(:gear) " +
            "ORDER BY r.startedAt DESC, s.orderIndex DESC LIMIT 1"
    )
    suspend fun lastSetWithGear(guideId: Long, gear: String): GuideSet?

    /** The bells used in this guide's most recent set, to pre-fill the next run. */
    @Query(
        "SELECT s.* FROM guide_sets s JOIN guide_runs r ON r.id = s.runId " +
            "WHERE r.guideId = :guideId AND s.bellCount > 0 " +
            "ORDER BY r.startedAt DESC, s.orderIndex DESC LIMIT 1"
    )
    suspend fun lastSetWithEquipment(guideId: Long): GuideSet?

    /** This guide's most recent set of any kind (with or without bells). */
    @Query(
        "SELECT s.* FROM guide_sets s JOIN guide_runs r ON r.id = s.runId " +
            "WHERE r.guideId = :guideId ORDER BY r.startedAt DESC, s.orderIndex DESC LIMIT 1"
    )
    suspend fun lastSetOfGuide(guideId: Long): GuideSet?

    /**
     * The most recent run (other than [excludeRunId]) in which [name] was done,
     * preferring a run of [guideId]: the same exercise in another guide is
     * usually prescribed differently, so it is only the fallback.
     */
    @Query(
        "SELECT r.id FROM guide_runs r JOIN guide_sets s ON s.runId = r.id " +
            "WHERE LOWER(TRIM(s.exerciseName)) = LOWER(TRIM(:name)) AND r.id != :excludeRunId " +
            "ORDER BY (r.guideId = :guideId) DESC, r.startedAt DESC LIMIT 1"
    )
    suspend fun lastRunWithExercise(name: String, guideId: Long, excludeRunId: Long = -1): Long?

    @Query("SELECT * FROM guide_runs WHERE id = :runId")
    suspend fun getRun(runId: Long): GuideRun?

    @Query(
        "SELECT * FROM guide_sets WHERE runId = :runId " +
            "AND LOWER(TRIM(exerciseName)) = LOWER(TRIM(:name)) ORDER BY orderIndex"
    )
    suspend fun setsOfExerciseInRun(runId: Long, name: String): List<GuideSet>

    /** Every set ever logged of [name], across all guides, oldest run first. */
    @Query(
        "SELECT s.*, r.startedAt AS startedAt, r.guideTitle AS guideTitle " +
            "FROM guide_sets s JOIN guide_runs r ON r.id = s.runId " +
            "WHERE LOWER(TRIM(s.exerciseName)) = LOWER(TRIM(:name)) " +
            "ORDER BY r.startedAt ASC, s.orderIndex ASC"
    )
    fun observeExerciseHistory(name: String): Flow<List<ExerciseHistorySet>>

    @Query("UPDATE guide_runs SET finishedAt = :finishedAt WHERE id = :runId")
    suspend fun finishRun(runId: Long, finishedAt: Long)

    @Transaction
    @Query("SELECT * FROM guide_runs WHERE guideId = :guideId ORDER BY startedAt DESC LIMIT 10")
    fun observeRecentRuns(guideId: Long): Flow<List<RunWithSets>>

    /** -1 when there are no guides, so "+ 1" is the first index. */
    @Query("SELECT COALESCE(MAX(orderIndex), -1) FROM guides")
    suspend fun maxGuideOrderIndex(): Int

    /** Exercise ids change on every save, same as blocks and phases. */
    @Transaction
    suspend fun saveGuide(guide: KettlebellGuide, exercises: List<GuideExercise>): Long {
        val guideId = insertGuide(guide)
        deleteExercisesForGuide(guideId)
        insertExercises(exercises.map { it.copy(id = 0, guideId = guideId) })
        return guideId
    }
}

@Database(
    entities = [
        WorkoutSession::class, WorkoutBlock::class, WorkoutPhase::class,
        KettlebellGuide::class, GuideExercise::class, GuideRun::class, GuideSet::class
    ],
    version = 14
)
abstract class WorkoutDatabase : RoomDatabase() {
    abstract fun workoutDao(): WorkoutDao
    abstract fun guideDao(): GuideDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE phases ADD COLUMN speedKmh REAL")
            }
        }

        // Introduces blocks: every existing phase becomes its own block with
        // repetitions = 1, and phases are re-parented from sessionId to blockId.
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `blocks` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`sessionId` INTEGER NOT NULL, " +
                        "`repetitions` INTEGER NOT NULL, " +
                        "`orderIndex` INTEGER NOT NULL, " +
                        "FOREIGN KEY(`sessionId`) REFERENCES `sessions`(`id`) " +
                        "ON UPDATE NO ACTION ON DELETE CASCADE)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_blocks_sessionId` ON `blocks` (`sessionId`)")
                db.execSQL(
                    "INSERT INTO blocks (sessionId, repetitions, orderIndex) " +
                        "SELECT sessionId, 1, orderIndex FROM phases"
                )
                // SQLite can't alter foreign keys, so rebuild the phases table.
                // The join on (sessionId, orderIndex) is unambiguous: saveSession
                // always persisted contiguous, unique orderIndex per session.
                db.execSQL(
                    "CREATE TABLE `phases_new` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`blockId` INTEGER NOT NULL, " +
                        "`type` TEXT NOT NULL, " +
                        "`durationSeconds` INTEGER NOT NULL, " +
                        "`targetHrZone` TEXT NOT NULL, " +
                        "`orderIndex` INTEGER NOT NULL, " +
                        "`speedKmh` REAL, " +
                        "FOREIGN KEY(`blockId`) REFERENCES `blocks`(`id`) " +
                        "ON UPDATE NO ACTION ON DELETE CASCADE)"
                )
                db.execSQL(
                    "INSERT INTO phases_new (id, blockId, type, durationSeconds, targetHrZone, orderIndex, speedKmh) " +
                        "SELECT p.id, b.id, p.type, p.durationSeconds, p.targetHrZone, 0, p.speedKmh " +
                        "FROM phases p JOIN blocks b ON b.sessionId = p.sessionId AND b.orderIndex = p.orderIndex"
                )
                db.execSQL("DROP TABLE phases")
                db.execSQL("ALTER TABLE phases_new RENAME TO phases")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_phases_blockId` ON `phases` (`blockId`)")
            }
        }

        // User-defined session order. The list used to be sorted by id, so
        // seeding the new column with it keeps every existing library in the
        // order its owner already knows.
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sessions ADD COLUMN orderIndex INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE sessions SET orderIndex = id")
            }
        }

        // Kettlebell guides: purely additive, existing tables are untouched.
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `guides` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`title` TEXT NOT NULL, " +
                        "`rounds` INTEGER NOT NULL, " +
                        "`orderIndex` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `guide_exercises` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`guideId` INTEGER NOT NULL, " +
                        "`name` TEXT NOT NULL, " +
                        "`reps` TEXT NOT NULL, " +
                        "`restSeconds` INTEGER NOT NULL, " +
                        "`orderIndex` INTEGER NOT NULL, " +
                        "FOREIGN KEY(`guideId`) REFERENCES `guides`(`id`) " +
                        "ON UPDATE NO ACTION ON DELETE CASCADE)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_guide_exercises_guideId` ON `guide_exercises` (`guideId`)")
            }
        }

        // Run history for guides: additive.
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `guide_runs` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`guideId` INTEGER NOT NULL, " +
                        "`guideTitle` TEXT NOT NULL, " +
                        "`startedAt` INTEGER NOT NULL, " +
                        "`finishedAt` INTEGER)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `guide_sets` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`runId` INTEGER NOT NULL, " +
                        "`exerciseName` TEXT NOT NULL, " +
                        "`round` INTEGER NOT NULL, " +
                        "`target` TEXT NOT NULL, " +
                        "`repsDone` INTEGER NOT NULL, " +
                        "`orderIndex` INTEGER NOT NULL, " +
                        "FOREIGN KEY(`runId`) REFERENCES `guide_runs`(`id`) " +
                        "ON UPDATE NO ACTION ON DELETE CASCADE)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_guide_sets_runId` ON `guide_sets` (`runId`)")
            }
        }

        // Timing of each set and its rest. Sets logged before this existed have no
        // measurement, which 0 represents honestly.
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE guide_sets ADD COLUMN workSeconds INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE guide_sets ADD COLUMN restPlannedSeconds INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE guide_sets ADD COLUMN restTakenSeconds INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE guide_sets ADD COLUMN restSkipped INTEGER NOT NULL DEFAULT 0")
            }
        }

        // EMOM variant: a guide note and "rest until the minute ends" per exercise.
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE guides ADD COLUMN notes TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE guide_exercises ADD COLUMN restUntilMinute INTEGER NOT NULL DEFAULT 0")
            }
        }

        // Kettlebell count and weights per run. Old runs keep bellCount 0 ("not recorded").
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE guide_runs ADD COLUMN bellCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE guide_runs ADD COLUMN weight1Kg REAL")
                db.execSQL("ALTER TABLE guide_runs ADD COLUMN weight2Kg REAL")
            }
        }

        // Equipment per set; existing sets inherit their run's.
        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE guide_sets ADD COLUMN bellCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE guide_sets ADD COLUMN weight1Kg REAL")
                db.execSQL("ALTER TABLE guide_sets ADD COLUMN weight2Kg REAL")
                db.execSQL(
                    "UPDATE guide_sets SET " +
                        "bellCount = (SELECT bellCount FROM guide_runs WHERE guide_runs.id = guide_sets.runId), " +
                        "weight1Kg = (SELECT weight1Kg FROM guide_runs WHERE guide_runs.id = guide_sets.runId), " +
                        "weight2Kg = (SELECT weight2Kg FROM guide_runs WHERE guide_runs.id = guide_sets.runId)"
                )
            }
        }

        // Existing guides were all kettlebell guides.
        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE guides ADD COLUMN usesEquipment INTEGER NOT NULL DEFAULT 1")
            }
        }

        // Exercise variants and the variant done in each set.
        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE guide_exercises ADD COLUMN variants TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE guide_sets ADD COLUMN variant TEXT NOT NULL DEFAULT ''")
            }
        }

        // Equipment is no longer always a kettlebell: what it is gets recorded per set.
        // Everything saved so far was kettlebells (or none), which is what the default says.
        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE guide_runs ADD COLUMN gear TEXT NOT NULL DEFAULT 'Kettlebell'")
                db.execSQL("ALTER TABLE guide_sets ADD COLUMN gear TEXT NOT NULL DEFAULT 'Kettlebell'")
            }
        }

        // Holds: exercises done against a stopwatch, and sets logged in seconds.
        private val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE guide_exercises ADD COLUMN timed INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE guide_sets ADD COLUMN timed INTEGER NOT NULL DEFAULT 0")
            }
        }

        @Volatile
        private var INSTANCE: WorkoutDatabase? = null

        fun getDatabase(context: Context): WorkoutDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    WorkoutDatabase::class.java,
                    "workout_database"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14).build()
                INSTANCE = instance
                instance
            }
        }
    }
}
