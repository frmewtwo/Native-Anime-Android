package dev.nativeanime.alpha

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log

/**
 * Persisted playback checkpoint for one episode.
 *
 * Mirrors the storage contract in PLAN.md §4: keyed by [episodeKey] with optional
 * [animeId] for Continue Watching grouping and minimal display text.
 */
internal data class EpisodeProgress(
    val episodeKey: String,
    val animeId: Long?,
    val title: String,
    val positionMs: Long,
    val durationMs: Long,
    val completed: Boolean,
    val updatedAtMs: Long,
)

/**
 * Persisted validated artwork mapping between an AniList entry and optional enhanced imagery.
 */
internal data class StoredArtworkMapping(
    val anilistId: Long,
    val rulesVersion: Int,
    val mediaKind: String,
    val externalId: String,
    val seasonNumber: Int?,
    val validatedAtMs: Long,
)

/**
 * Bounded, indexed SQLite store for durable playback progress and validated artwork mappings.
 *
 * Uses the platform SQLite engine with WAL enabled to avoid adding ORM/annotation-processor
 * overhead or APK size while providing atomic upserts and schema migrations.
 */
internal class StillDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DATABASE_NAME, null, DATABASE_VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE episode_progress (
                episode_key TEXT PRIMARY KEY NOT NULL,
                anime_id INTEGER,
                title TEXT NOT NULL DEFAULT '',
                position_ms INTEGER NOT NULL DEFAULT 0,
                duration_ms INTEGER NOT NULL DEFAULT 0,
                completed INTEGER NOT NULL DEFAULT 0,
                updated_at_ms INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX idx_progress_updated ON episode_progress (completed, updated_at_ms DESC)",
        )
        db.execSQL(
            "CREATE INDEX idx_progress_anime ON episode_progress (anime_id, updated_at_ms DESC)",
        )
        db.execSQL(
            """
            CREATE TABLE artwork_mappings (
                anilist_id INTEGER NOT NULL,
                rules_version INTEGER NOT NULL,
                media_kind TEXT NOT NULL,
                external_id TEXT NOT NULL,
                season_number INTEGER,
                validated_at_ms INTEGER NOT NULL,
                PRIMARY KEY (anilist_id, rules_version)
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Future schema migrations belong here; keep user progress intact across upgrades.
    }

    fun migrateLegacyPreferences(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(LEGACY_MIGRATED_KEY, false)) return
        val entries = prefs.all
        val now = System.currentTimeMillis()
        runCatching {
            val db = writableDatabase
            db.beginTransaction()
            try {
                for ((key, value) in entries) {
                    if (key == LEGACY_MIGRATED_KEY) continue
                    val position = (value as? Number)?.toLong() ?: continue
                    if (position <= 0L) continue
                    val values = ContentValues().apply {
                        put("episode_key", key)
                        put("title", "")
                        put("position_ms", position)
                        put("duration_ms", 0L)
                        put("completed", 0)
                        put("updated_at_ms", now)
                    }
                    db.insertWithOnConflict("episode_progress", null, values, SQLiteDatabase.CONFLICT_IGNORE)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            prefs.edit().putBoolean(LEGACY_MIGRATED_KEY, true).apply()
        }.onFailure { error ->
            Log.w(TAG, "Legacy progress migration failed", error)
        }
    }

    fun getPositionMs(episodeKey: String): Long = runCatching {
        readableDatabase.rawQuery(
            "SELECT position_ms, completed FROM episode_progress WHERE episode_key = ? LIMIT 1",
            arrayOf(episodeKey),
        ).use { cursor ->
            if (!cursor.moveToFirst()) return@use 0L
            if (cursor.getInt(1) != 0) 0L else cursor.getLong(0).coerceAtLeast(0L)
        }
    }.getOrDefault(0L)

    fun saveProgress(
        episodeKey: String,
        positionMs: Long,
        durationMs: Long = 0L,
        animeId: Long? = null,
        title: String = "",
        completed: Boolean = false,
    ) {
        val values = ContentValues().apply {
            put("episode_key", episodeKey)
            if (animeId != null) put("anime_id", animeId) else putNull("anime_id")
            put("title", title)
            put("position_ms", if (completed) 0L else positionMs.coerceAtLeast(0L))
            put("duration_ms", durationMs.coerceAtLeast(0L))
            put("completed", if (completed) 1 else 0)
            put("updated_at_ms", System.currentTimeMillis())
        }
        runCatching {
            writableDatabase.insertWithOnConflict(
                "episode_progress",
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            progressVersionFlow.value = progressVersionFlow.value + 1L
        }.onFailure { error ->
            Log.w(TAG, "Failed saving episode progress", error)
        }
    }

    fun saveProgressAsync(
        episodeKey: String,
        positionMs: Long,
        durationMs: Long = 0L,
        animeId: Long? = null,
        title: String = "",
        completed: Boolean = false,
    ) {
        writeExecutor.execute {
            saveProgress(episodeKey, positionMs, durationMs, animeId, title, completed)
        }
    }

    fun markCompleted(episodeKey: String, durationMs: Long = 0L, animeId: Long? = null, title: String = "") {
        saveProgress(
            episodeKey = episodeKey,
            positionMs = 0L,
            durationMs = durationMs,
            animeId = animeId,
            title = title,
            completed = true,
        )
    }

    fun markCompletedAsync(episodeKey: String, durationMs: Long = 0L, animeId: Long? = null, title: String = "") {
        writeExecutor.execute {
            markCompleted(episodeKey, durationMs, animeId, title)
        }
    }

    /**
     * Returns the most recent unfinished episode per anime for ordinary Continue Watching.
     * Synthetic QA fixtures and entries lacking a playable anime identity are excluded.
     */
    fun continueWatching(limit: Int = 12): List<EpisodeProgress> = runCatching {
        val capped = limit.coerceIn(1, 50)
        readableDatabase.rawQuery(
            """
            SELECT p.episode_key, p.anime_id, p.title, p.position_ms, p.duration_ms, p.completed, p.updated_at_ms
            FROM episode_progress p
            INNER JOIN (
                SELECT anime_id, MAX(updated_at_ms) AS max_updated
                FROM episode_progress
                WHERE completed = 0 AND position_ms > 0 AND anime_id IS NOT NULL AND episode_key NOT LIKE 'fixture-%'
                GROUP BY anime_id
            ) latest ON p.anime_id = latest.anime_id AND p.updated_at_ms = latest.max_updated
            WHERE p.completed = 0 AND p.position_ms > 0 AND p.anime_id IS NOT NULL AND p.episode_key NOT LIKE 'fixture-%'
            ORDER BY p.updated_at_ms DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(capped.toString()),
        ).use { cursor ->
            buildList(cursor.count) {
                while (cursor.moveToNext()) {
                    add(
                        EpisodeProgress(
                            episodeKey = cursor.getString(0),
                            animeId = if (cursor.isNull(1)) null else cursor.getLong(1),
                            title = cursor.getString(2),
                            positionMs = cursor.getLong(3),
                            durationMs = cursor.getLong(4),
                            completed = cursor.getInt(5) != 0,
                            updatedAtMs = cursor.getLong(6),
                        ),
                    )
                }
            }
        }
    }.getOrDefault(emptyList())

    fun progressForAnime(animeId: Long): Map<String, EpisodeProgress> = runCatching {
        readableDatabase.rawQuery(
            """
            SELECT episode_key, anime_id, title, position_ms, duration_ms, completed, updated_at_ms
            FROM episode_progress
            WHERE anime_id = ? AND episode_key NOT LIKE 'fixture-%'
            """.trimIndent(),
            arrayOf(animeId.toString()),
        ).use { cursor ->
            val result = HashMap<String, EpisodeProgress>(cursor.count)
            while (cursor.moveToNext()) {
                val row = EpisodeProgress(
                    episodeKey = cursor.getString(0),
                    animeId = if (cursor.isNull(1)) null else cursor.getLong(1),
                    title = cursor.getString(2),
                    positionMs = cursor.getLong(3),
                    durationMs = cursor.getLong(4),
                    completed = cursor.getInt(5) != 0,
                    updatedAtMs = cursor.getLong(6),
                )
                result[row.episodeKey] = row
            }
            result
        }
    }.getOrDefault(emptyMap())

    fun latestEpisodeForAnime(animeId: Long): EpisodeProgress? = runCatching {
        readableDatabase.rawQuery(
            """
            SELECT episode_key, anime_id, title, position_ms, duration_ms, completed, updated_at_ms
            FROM episode_progress
            WHERE anime_id = ? AND completed = 0 AND position_ms > 0 AND episode_key NOT LIKE 'fixture-%'
            ORDER BY updated_at_ms DESC
            LIMIT 1
            """.trimIndent(),
            arrayOf(animeId.toString()),
        ).use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            EpisodeProgress(
                episodeKey = cursor.getString(0),
                animeId = if (cursor.isNull(1)) null else cursor.getLong(1),
                title = cursor.getString(2),
                positionMs = cursor.getLong(3),
                durationMs = cursor.getLong(4),
                completed = cursor.getInt(5) != 0,
                updatedAtMs = cursor.getLong(6),
            )
        }
    }.getOrNull()

    fun saveArtworkMapping(mapping: StoredArtworkMapping) {
        val values = ContentValues().apply {
            put("anilist_id", mapping.anilistId)
            put("rules_version", mapping.rulesVersion)
            put("media_kind", mapping.mediaKind)
            put("external_id", mapping.externalId)
            if (mapping.seasonNumber != null) put("season_number", mapping.seasonNumber) else putNull("season_number")
            put("validated_at_ms", mapping.validatedAtMs)
        }
        runCatching {
            val db = writableDatabase
            db.insertWithOnConflict("artwork_mappings", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            // Keep mapping cache bounded per PLAN.md §9 (500 rows).
            db.execSQL(
                """
                DELETE FROM artwork_mappings
                WHERE rowid NOT IN (
                    SELECT rowid FROM artwork_mappings
                    ORDER BY validated_at_ms DESC
                    LIMIT 500
                )
                """.trimIndent(),
            )
        }.onFailure { error ->
            Log.w(TAG, "Failed saving artwork mapping", error)
        }
    }

    fun getArtworkMapping(anilistId: Long, rulesVersion: Int): StoredArtworkMapping? = runCatching {
        readableDatabase.rawQuery(
            """
            SELECT anilist_id, rules_version, media_kind, external_id, season_number, validated_at_ms
            FROM artwork_mappings
            WHERE anilist_id = ? AND rules_version = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(anilistId.toString(), rulesVersion.toString()),
        ).use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            StoredArtworkMapping(
                anilistId = cursor.getLong(0),
                rulesVersion = cursor.getInt(1),
                mediaKind = cursor.getString(2),
                externalId = cursor.getString(3),
                seasonNumber = if (cursor.isNull(4)) null else cursor.getInt(4),
                validatedAtMs = cursor.getLong(5),
            )
        }
    }.getOrNull()

    companion object {
        private const val TAG = "StillDatabase"
        private const val DATABASE_NAME = "still_local.db"
        private const val DATABASE_VERSION = 1
        private const val LEGACY_PREFS = "playback_progress"
        private const val LEGACY_MIGRATED_KEY = "__migrated_to_sqlite_v1"

        private val progressVersionFlow = kotlinx.coroutines.flow.MutableStateFlow(0L)
        val progressVersion: kotlinx.coroutines.flow.StateFlow<Long> = progressVersionFlow

        private val writeExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
            Thread(task, "still-db-writer").apply { isDaemon = true }
        }

        @Volatile
        private var instance: StillDatabase? = null

        fun get(context: Context): StillDatabase =
            instance ?: synchronized(this) {
                instance ?: StillDatabase(context.applicationContext).also { db ->
                    db.migrateLegacyPreferences(context.applicationContext)
                    instance = db
                }
            }
    }
}
