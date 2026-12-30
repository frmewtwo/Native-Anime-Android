package dev.nativeanime.alpha

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors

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
 * Pure-Kotlin storage policy invariants shared by [StillDatabase] and JVM regression tests.
 */
internal object StillProgressPolicy {
    const val MAX_ARTWORK_MAPPINGS = 500
    const val LEGACY_MIGRATED_KEY = "__migrated_to_sqlite_v1"

    fun isPlayableEpisodeKey(episodeKey: String): Boolean =
        episodeKey.isNotBlank() && !episodeKey.startsWith("fixture-")

    fun isEligibleForContinueWatching(row: EpisodeProgress): Boolean {
        val animeId = row.animeId ?: return false
        return animeId > 0L &&
            !row.completed &&
            row.positionMs > 0L &&
            isPlayableEpisodeKey(row.episodeKey)
    }

    private fun hasViewingActivity(row: EpisodeProgress): Boolean =
        isPlayableEpisodeKey(row.episodeKey) && (row.positionMs > 0L || row.completed)

    fun selectContinueWatching(rows: Iterable<EpisodeProgress>, limit: Int = 12): List<EpisodeProgress> {
        val capped = limit.coerceIn(1, 50)
        // Pick the latest activity per anime across ALL rows (including completed),
        // so completing a newer episode never resurrects an older unfinished one.
        val sorted = rows
            .asSequence()
            .filter { (it.animeId ?: 0L) > 0L && hasViewingActivity(it) }
            .sortedWith(
                compareByDescending<EpisodeProgress> { it.updatedAtMs }
                    .thenByDescending { it.episodeKey },
            )
        val seenAnimeIds = HashSet<Long>()
        val result = ArrayList<EpisodeProgress>(capped)
        for (row in sorted) {
            val animeId = row.animeId ?: continue
            if (seenAnimeIds.add(animeId) && isEligibleForContinueWatching(row)) {
                result += row
                if (result.size >= capped) break
            }
        }
        return result
    }

    fun filterProgressForAnime(rows: Iterable<EpisodeProgress>, animeId: Long): Map<String, EpisodeProgress> {
        if (animeId <= 0L) return emptyMap()
        val result = LinkedHashMap<String, EpisodeProgress>()
        for (row in rows) {
            if (row.animeId == animeId && isPlayableEpisodeKey(row.episodeKey)) {
                result[row.episodeKey] = row
            }
        }
        return result
    }

    fun selectLatestEpisodeForAnime(rows: Iterable<EpisodeProgress>, animeId: Long): EpisodeProgress? {
        if (animeId <= 0L) return null
        val latest = rows
            .asSequence()
            .filter { it.animeId == animeId && hasViewingActivity(it) }
            .maxWithOrNull(
                compareBy<EpisodeProgress> { it.updatedAtMs }
                    .thenBy { it.episodeKey },
            )
        return latest?.takeIf(::isEligibleForContinueWatching)
    }

    fun parseLegacyProgress(
        entries: Map<String, *>,
        nowMs: Long,
        migratedFlagKey: String = LEGACY_MIGRATED_KEY,
    ): List<EpisodeProgress> {
        val migrated = ArrayList<EpisodeProgress>()
        for ((key, value) in entries) {
            if (key == migratedFlagKey || !isPlayableEpisodeKey(key)) continue
            val position = (value as? Number)?.toLong() ?: continue
            if (position <= 0L) continue
            migrated += EpisodeProgress(
                episodeKey = key,
                animeId = null,
                title = "",
                positionMs = position,
                durationMs = 0L,
                completed = false,
                updatedAtMs = nowMs,
            )
        }
        return migrated
    }

    fun selectViewingHistory(rows: Iterable<EpisodeProgress>, limit: Int = 100): List<EpisodeProgress> {
        val capped = limit.coerceIn(1, 500)
        return rows
            .asSequence()
            .filter { isPlayableEpisodeKey(it.episodeKey) && (it.positionMs > 0L || it.completed) }
            .sortedWith(
                compareByDescending<EpisodeProgress> { it.updatedAtMs }
                    .thenByDescending { it.episodeKey },
            )
            .take(capped)
            .toList()
    }

    fun selectWatchlist(entries: Iterable<WatchlistEntry>, limit: Int = 100): List<WatchlistEntry> {
        val capped = limit.coerceIn(1, 500)
        val deduplicated = LinkedHashMap<Long, WatchlistEntry>()
        for (entry in entries) {
            if (entry.animeId <= 0L || entry.title.isBlank()) continue
            val prev = deduplicated[entry.animeId]
            if (prev == null || entry.addedAtMs >= prev.addedAtMs) {
                deduplicated[entry.animeId] = entry
            }
        }
        return deduplicated.values
            .sortedWith(
                compareByDescending<WatchlistEntry> { it.addedAtMs }
                    .thenByDescending { it.animeId },
            )
            .take(capped)
    }

    fun retainBoundedArtworkMappings(
        mappings: List<StoredArtworkMapping>,
        maxRows: Int = MAX_ARTWORK_MAPPINGS,
    ): List<StoredArtworkMapping> {
        if (maxRows <= 0) return emptyList()
        val deduplicated = LinkedHashMap<Pair<Long, Int>, StoredArtworkMapping>()
        for (mapping in mappings) {
            if (mapping.anilistId <= 0L ||
                mapping.rulesVersion <= 0 ||
                mapping.mediaKind.isBlank() ||
                mapping.externalId.isBlank()
            ) {
                continue
            }
            val key = mapping.anilistId to mapping.rulesVersion
            val previous = deduplicated[key]
            if (previous == null || mapping.validatedAtMs >= previous.validatedAtMs) {
                deduplicated[key] = mapping
            }
        }
        return deduplicated.values
            .sortedWith(
                compareByDescending<StoredArtworkMapping> { it.validatedAtMs }
                    .thenByDescending { it.anilistId },
            )
            .take(maxRows)
    }

    const val SCHEMA_VERSION = 4

    val WATCHLIST_TABLE_SQL = """
        CREATE TABLE IF NOT EXISTS watchlist (
            anime_id INTEGER PRIMARY KEY NOT NULL,
            title TEXT NOT NULL,
            cover_url TEXT,
            format TEXT,
            year INTEGER,
            added_at_ms INTEGER NOT NULL
        )
    """.trimIndent()

    const val WATCHLIST_INDEX_SQL =
        "CREATE INDEX IF NOT EXISTS idx_watchlist_added ON watchlist (added_at_ms DESC, anime_id DESC)"

    const val EPISODE_CACHE_SQL = """
        CREATE TABLE IF NOT EXISTS episode_catalog_cache (
            cache_key TEXT PRIMARY KEY NOT NULL,
            saved_at_ms INTEGER NOT NULL,
            payload TEXT NOT NULL
        )
    """

    const val ANIZIP_CACHE_SQL = """
        CREATE TABLE IF NOT EXISTS anizip_metadata (
            anilist_id INTEGER PRIMARY KEY NOT NULL,
            saved_at_ms INTEGER NOT NULL,
            payload TEXT NOT NULL
        )
    """

    fun upgradeStatementsFor(oldVersion: Int, newVersion: Int): List<String> {
        val statements = ArrayList<String>()
        if (oldVersion < 2 && newVersion >= 2) {
            statements += WATCHLIST_TABLE_SQL
            statements += WATCHLIST_INDEX_SQL
        }
        if (oldVersion < 3 && newVersion >= 3) statements += EPISODE_CACHE_SQL
        if (oldVersion < 4 && newVersion >= 4) statements += ANIZIP_CACHE_SQL
        return statements
    }
}

/**
 * Bounded, indexed SQLite store for durable playback progress and validated artwork mappings.
 *
 * Uses the platform SQLite engine with WAL enabled to avoid adding ORM/annotation-processor
 * overhead or APK size while providing atomic upserts and schema migrations.
 */
internal class StillDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DATABASE_NAME, null, DATABASE_VERSION) {

    private val dbWriteLock = Any()

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
        db.rawQuery("PRAGMA busy_timeout = 5000", null).use { cursor ->
            cursor.moveToFirst()
        }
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
        db.execSQL(StillProgressPolicy.WATCHLIST_TABLE_SQL)
        db.execSQL(StillProgressPolicy.WATCHLIST_INDEX_SQL)
        db.execSQL(StillProgressPolicy.EPISODE_CACHE_SQL)
        db.execSQL(StillProgressPolicy.ANIZIP_CACHE_SQL)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Preserve existing episode_progress and artwork_mappings rows across schema upgrades.
        for (statement in StillProgressPolicy.upgradeStatementsFor(oldVersion, newVersion)) {
            db.execSQL(statement)
        }
    }

    fun readEpisodeCatalog(key: String, earliestSavedAtMs: Long): String? =
        readableDatabase.query(
            "episode_catalog_cache", arrayOf("payload"),
            "cache_key = ? AND saved_at_ms >= ?", arrayOf(key, earliestSavedAtMs.toString()),
            null, null, null,
        ).use { if (it.moveToFirst()) it.getString(0) else null }

    fun writeEpisodeCatalog(
        key: String,
        savedAtMs: Long,
        payload: String?,
        isCurrent: () -> Boolean = { true },
    ) {
        synchronized(dbWriteLock) {
            if (!isCurrent()) return
            val db = writableDatabase
            if (payload == null) {
                db.delete("episode_catalog_cache", "cache_key = ?", arrayOf(key))
                return
            }
            db.beginTransactionNonExclusive()
            try {
                // Refresh the age of unchanged rows without rewriting their episode payload.
                val renewed = db.update(
                    "episode_catalog_cache", ContentValues().apply { put("saved_at_ms", savedAtMs) },
                    "cache_key = ? AND payload = ?", arrayOf(key, payload),
                )
                if (renewed == 0) {
                    db.insertWithOnConflict(
                        "episode_catalog_cache", null, ContentValues().apply {
                            put("cache_key", key)
                            put("saved_at_ms", savedAtMs)
                            put("payload", payload)
                        }, SQLiteDatabase.CONFLICT_REPLACE,
                    )
                    db.execSQL(
                        "DELETE FROM episode_catalog_cache WHERE cache_key IN " +
                            "(SELECT cache_key FROM episode_catalog_cache ORDER BY saved_at_ms DESC, cache_key LIMIT -1 OFFSET 128)",
                    )
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    fun clearEpisodeCatalog() {
        synchronized(dbWriteLock) { writableDatabase.delete("episode_catalog_cache", null, null) }
    }

    fun readAniZipMetadata(anilistId: Long, earliestSavedAtMs: Long): String? =
        runCatching {
            readableDatabase.query(
                "anizip_metadata", arrayOf("payload"),
                "anilist_id = ? AND saved_at_ms >= ?", arrayOf(anilistId.toString(), earliestSavedAtMs.toString()),
                null, null, null,
            ).use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()

    fun writeAniZipMetadata(anilistId: Long, savedAtMs: Long, payload: String) {
        if (anilistId <= 0L || payload.isBlank()) return
        runCatching {
            synchronized(dbWriteLock) {
                val db = writableDatabase
                db.beginTransactionNonExclusive()
                try {
                    db.insertWithOnConflict(
                        "anizip_metadata", null, ContentValues().apply {
                            put("anilist_id", anilistId)
                            put("saved_at_ms", savedAtMs)
                            put("payload", payload)
                        }, SQLiteDatabase.CONFLICT_REPLACE,
                    )
                    db.execSQL(
                        "DELETE FROM anizip_metadata WHERE anilist_id IN " +
                            "(SELECT anilist_id FROM anizip_metadata ORDER BY saved_at_ms DESC, anilist_id LIMIT -1 OFFSET 256)",
                    )
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
        }
    }

    private val legacyMigrationLock = Any()
    @Volatile private var legacyMigrationDone = false
    private var appContextForMigration: Context? = null

    fun scheduleLegacyMigration(context: Context) {
        if (legacyMigrationDone) return
        appContextForMigration = context.applicationContext
        writeExecutor.execute { ensureLegacyMigrated() }
    }

    private fun ensureLegacyMigrated() {
        if (legacyMigrationDone) return
        val ctx = appContextForMigration ?: return
        synchronized(legacyMigrationLock) {
            if (legacyMigrationDone) return
            migrateLegacyPreferences(ctx)
            legacyMigrationDone = true
            appContextForMigration = null
        }
    }

    fun migrateLegacyPreferences(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(LEGACY_MIGRATED_KEY, false)) return
        val rows = StillProgressPolicy.parseLegacyProgress(prefs.all, System.currentTimeMillis(), LEGACY_MIGRATED_KEY)
        if (rows.isEmpty()) {
            prefs.edit().putBoolean(LEGACY_MIGRATED_KEY, true).apply()
            return
        }
        runCatching {
            synchronized(dbWriteLock) {
                val db = writableDatabase
                db.beginTransactionNonExclusive()
                try {
                    for (row in rows) {
                        val values = ContentValues().apply {
                            put("episode_key", row.episodeKey)
                            put("title", row.title)
                            put("position_ms", row.positionMs)
                            put("duration_ms", row.durationMs)
                            put("completed", 0)
                            put("updated_at_ms", row.updatedAtMs)
                        }
                        db.insertWithOnConflict("episode_progress", null, values, SQLiteDatabase.CONFLICT_IGNORE)
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            prefs.edit().putBoolean(LEGACY_MIGRATED_KEY, true).apply()
        }.onFailure { error ->
            Log.w(TAG, "Legacy progress migration failed", error)
        }
    }

    fun getPositionMs(episodeKey: String): Long {
        if (episodeKey.isBlank()) return 0L
        ensureLegacyMigrated()
        return runCatching {
            readableDatabase.rawQuery(
                "SELECT position_ms, duration_ms, completed FROM episode_progress WHERE episode_key = ? LIMIT 1",
                arrayOf(episodeKey),
            ).use { cursor ->
                if (!cursor.moveToFirst()) return@use 0L
                computeResumePosition(
                    positionMs = cursor.getLong(0),
                    durationMs = cursor.getLong(1),
                    completed = cursor.getInt(2) != 0,
                )
            }
        }.getOrDefault(0L)
    }

    fun saveProgress(
        episodeKey: String,
        positionMs: Long,
        durationMs: Long = 0L,
        animeId: Long? = null,
        title: String = "",
        completed: Boolean = false,
        allowReset: Boolean = false,
    ) {
        if (episodeKey.isBlank()) return
        val safeDuration = durationMs.coerceAtLeast(0L)
        val safePosition = computeResumePosition(positionMs, safeDuration, completed)
        val validAnimeId = animeId?.takeIf { it > 0L }
        runCatching {
            var updated = false
            synchronized(dbWriteLock) {
                val db = writableDatabase
                if (!allowReset && !completed) {
                    db.rawQuery(
                        "SELECT position_ms, duration_ms, completed FROM episode_progress WHERE episode_key = ? LIMIT 1",
                        arrayOf(episodeKey),
                    ).use { cursor ->
                        if (cursor.moveToFirst()) {
                            val existingPos = cursor.getLong(0)
                            val existingCompleted = cursor.getInt(2) != 0
                            // Never let a delayed/transient incomplete write clobber a completed episode.
                            if (existingCompleted) return@synchronized
                            // Never let a transient zero position from an unprepared engine erase valid progress.
                            if (safePosition == 0L && existingPos > 0L) return@synchronized
                        }
                    }
                }
                val values = ContentValues().apply {
                    put("episode_key", episodeKey)
                    if (validAnimeId != null) put("anime_id", validAnimeId) else putNull("anime_id")
                    put("title", title)
                    put("position_ms", safePosition)
                    put("duration_ms", safeDuration)
                    put("completed", if (completed) 1 else 0)
                    put("updated_at_ms", System.currentTimeMillis())
                }
                db.insertWithOnConflict(
                    "episode_progress",
                    null,
                    values,
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
                updated = true
            }
            if (updated) {
                progressVersionFlow.update { it + 1L }
            }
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
        ensureLegacyMigrated()
        val capped = limit.coerceIn(1, 50)
        val fetchLimit = (capped * 2).coerceAtMost(100)
        readableDatabase.rawQuery(
            """
            SELECT p.episode_key, p.anime_id, p.title, p.position_ms, p.duration_ms, p.completed, p.updated_at_ms
            FROM episode_progress p
            INNER JOIN (
                SELECT anime_id, MAX(updated_at_ms) AS max_updated
                FROM episode_progress
                WHERE (position_ms > 0 OR completed = 1) AND anime_id IS NOT NULL AND anime_id > 0
                  AND length(trim(episode_key)) > 0 AND episode_key NOT LIKE 'fixture-%'
                GROUP BY anime_id
            ) latest ON p.anime_id = latest.anime_id AND p.updated_at_ms = latest.max_updated
            WHERE (p.position_ms > 0 OR p.completed = 1) AND p.anime_id IS NOT NULL AND p.anime_id > 0
              AND length(trim(p.episode_key)) > 0 AND p.episode_key NOT LIKE 'fixture-%'
            ORDER BY p.updated_at_ms DESC, p.episode_key DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(fetchLimit.toString()),
        ).use { cursor ->
            val rows = ArrayList<EpisodeProgress>(cursor.count)
            while (cursor.moveToNext()) {
                rows += EpisodeProgress(
                    episodeKey = cursor.getString(0),
                    animeId = if (cursor.isNull(1)) null else cursor.getLong(1),
                    title = cursor.getString(2),
                    positionMs = cursor.getLong(3),
                    durationMs = cursor.getLong(4),
                    completed = cursor.getInt(5) != 0,
                    updatedAtMs = cursor.getLong(6),
                )
            }
            StillProgressPolicy.selectContinueWatching(rows, capped)
        }
    }.getOrDefault(emptyList())

    fun progressForAnime(animeId: Long): Map<String, EpisodeProgress> {
        if (animeId <= 0L) return emptyMap()
        ensureLegacyMigrated()
        return runCatching {
            readableDatabase.rawQuery(
                """
                SELECT episode_key, anime_id, title, position_ms, duration_ms, completed, updated_at_ms
                FROM episode_progress
                WHERE anime_id = ? AND length(trim(episode_key)) > 0 AND episode_key NOT LIKE 'fixture-%'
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
    }

    fun latestEpisodeForAnime(animeId: Long): EpisodeProgress? {
        if (animeId <= 0L) return null
        ensureLegacyMigrated()
        return runCatching {
            readableDatabase.rawQuery(
                """
                SELECT episode_key, anime_id, title, position_ms, duration_ms, completed, updated_at_ms
                FROM episode_progress
                WHERE anime_id = ? AND (position_ms > 0 OR completed = 1)
                  AND length(trim(episode_key)) > 0 AND episode_key NOT LIKE 'fixture-%'
                ORDER BY updated_at_ms DESC, episode_key DESC
                LIMIT 1
                """.trimIndent(),
                arrayOf(animeId.toString()),
            ).use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val latest = EpisodeProgress(
                    episodeKey = cursor.getString(0),
                    animeId = if (cursor.isNull(1)) null else cursor.getLong(1),
                    title = cursor.getString(2),
                    positionMs = cursor.getLong(3),
                    durationMs = cursor.getLong(4),
                    completed = cursor.getInt(5) != 0,
                    updatedAtMs = cursor.getLong(6),
                )
                latest.takeIf(StillProgressPolicy::isEligibleForContinueWatching)
            }
        }.getOrNull()
    }

    fun markEpisodeCompleted(
        episodeKey: String,
        animeId: Long? = null,
        title: String = "",
        durationMs: Long = 0L,
        completed: Boolean = true,
    ) {
        saveProgress(
            episodeKey = episodeKey,
            positionMs = if (completed) durationMs else 0L,
            durationMs = durationMs,
            animeId = animeId,
            title = title,
            completed = completed,
            allowReset = true,
        )
    }

    fun getViewingHistory(limit: Int = 100): List<EpisodeProgress> = runCatching {
        ensureLegacyMigrated()
        val capped = limit.coerceIn(1, 500)
        readableDatabase.rawQuery(
            """
            SELECT episode_key, anime_id, title, position_ms, duration_ms, completed, updated_at_ms
            FROM episode_progress
            WHERE length(trim(episode_key)) > 0
              AND episode_key NOT LIKE 'fixture-%'
              AND (position_ms > 0 OR completed = 1)
            ORDER BY updated_at_ms DESC, episode_key DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(capped.toString()),
        ).use { cursor ->
            val rows = ArrayList<EpisodeProgress>(cursor.count)
            while (cursor.moveToNext()) {
                rows += EpisodeProgress(
                    episodeKey = cursor.getString(0),
                    animeId = if (cursor.isNull(1)) null else cursor.getLong(1),
                    title = cursor.getString(2),
                    positionMs = cursor.getLong(3),
                    durationMs = cursor.getLong(4),
                    completed = cursor.getInt(5) != 0,
                    updatedAtMs = cursor.getLong(6),
                )
            }
            StillProgressPolicy.selectViewingHistory(rows, capped)
        }
    }.getOrDefault(emptyList())

    fun removeHistoryEntry(episodeKey: String) {
        if (episodeKey.isBlank()) return
        runCatching {
            val deleted = synchronized(dbWriteLock) {
                writableDatabase.delete("episode_progress", "episode_key = ?", arrayOf(episodeKey))
            }
            if (deleted > 0) {
                progressVersionFlow.update { it + 1L }
            }
        }.onFailure { error ->
            Log.w(TAG, "Failed removing history entry", error)
        }
    }

    fun clearHistory() {
        runCatching {
            val deleted = synchronized(dbWriteLock) {
                writableDatabase.delete("episode_progress", "episode_key NOT LIKE 'fixture-%'", null)
            }
            if (deleted > 0) {
                progressVersionFlow.update { it + 1L }
            }
        }.onFailure { error ->
            Log.w(TAG, "Failed clearing viewing history", error)
        }
    }

    fun isInWatchlist(animeId: Long): Boolean {
        if (animeId <= 0L) return false
        return runCatching {
            readableDatabase.rawQuery(
                "SELECT 1 FROM watchlist WHERE anime_id = ? LIMIT 1",
                arrayOf(animeId.toString()),
            ).use { cursor -> cursor.moveToFirst() }
        }.getOrDefault(false)
    }

    fun toggleWatchlist(
        animeId: Long,
        title: String,
        coverUrl: String? = null,
        format: String? = null,
        year: Int? = null,
    ): Boolean {
        if (animeId <= 0L || title.isBlank()) return false
        return runCatching {
            var added = false
            synchronized(dbWriteLock) {
                val db = writableDatabase
                db.beginTransactionNonExclusive()
                try {
                    val exists = db.rawQuery(
                        "SELECT 1 FROM watchlist WHERE anime_id = ? LIMIT 1",
                        arrayOf(animeId.toString()),
                    ).use { cursor -> cursor.moveToFirst() }
                    if (exists) {
                        db.delete("watchlist", "anime_id = ?", arrayOf(animeId.toString()))
                        added = false
                    } else {
                        val values = ContentValues().apply {
                            put("anime_id", animeId)
                            put("title", title)
                            if (!coverUrl.isNullOrBlank()) put("cover_url", coverUrl) else putNull("cover_url")
                            if (!format.isNullOrBlank()) put("format", format) else putNull("format")
                            if (year != null && year > 0) put("year", year) else putNull("year")
                            put("added_at_ms", System.currentTimeMillis())
                        }
                        db.insertWithOnConflict("watchlist", null, values, SQLiteDatabase.CONFLICT_REPLACE)
                        added = true
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            watchlistVersionFlow.update { it + 1L }
            added
        }.getOrElse { error ->
            Log.w(TAG, "Failed toggling watchlist", error)
            false
        }
    }

    fun getWatchlist(limit: Int = 100): List<WatchlistEntry> = runCatching {
        val capped = limit.coerceIn(1, 500)
        readableDatabase.rawQuery(
            """
            SELECT anime_id, title, cover_url, format, year, added_at_ms
            FROM watchlist
            ORDER BY added_at_ms DESC, anime_id DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(capped.toString()),
        ).use { cursor ->
            val entries = ArrayList<WatchlistEntry>(cursor.count)
            while (cursor.moveToNext()) {
                entries += WatchlistEntry(
                    animeId = cursor.getLong(0),
                    title = cursor.getString(1),
                    coverUrl = if (cursor.isNull(2)) null else cursor.getString(2),
                    format = if (cursor.isNull(3)) null else cursor.getString(3),
                    year = if (cursor.isNull(4)) null else cursor.getInt(4),
                    addedAtMs = cursor.getLong(5),
                )
            }
            StillProgressPolicy.selectWatchlist(entries, capped)
        }
    }.getOrDefault(emptyList())

    fun saveArtworkMapping(mapping: StoredArtworkMapping) {
        if (mapping.anilistId <= 0L ||
            mapping.rulesVersion <= 0 ||
            mapping.mediaKind.isBlank() ||
            mapping.externalId.isBlank()
        ) {
            return
        }
        val values = ContentValues().apply {
            put("anilist_id", mapping.anilistId)
            put("rules_version", mapping.rulesVersion)
            put("media_kind", mapping.mediaKind)
            put("external_id", mapping.externalId)
            if (mapping.seasonNumber != null) put("season_number", mapping.seasonNumber) else putNull("season_number")
            put("validated_at_ms", mapping.validatedAtMs)
        }
        runCatching {
            synchronized(dbWriteLock) {
                val db = writableDatabase
                db.beginTransactionNonExclusive()
                try {
                    db.insertWithOnConflict("artwork_mappings", null, values, SQLiteDatabase.CONFLICT_REPLACE)
                    // Keep mapping cache bounded per PLAN.md §9 (500 rows).
                    db.execSQL(
                        """
                        DELETE FROM artwork_mappings
                        WHERE rowid NOT IN (
                            SELECT rowid FROM artwork_mappings
                            ORDER BY validated_at_ms DESC, rowid DESC
                            LIMIT ${StillProgressPolicy.MAX_ARTWORK_MAPPINGS}
                        )
                        """.trimIndent(),
                    )
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
        }.onFailure { error ->
            Log.w(TAG, "Failed saving artwork mapping", error)
        }
    }

    fun getArtworkMapping(anilistId: Long, rulesVersion: Int): StoredArtworkMapping? {
        if (anilistId <= 0L || rulesVersion <= 0) return null
        return runCatching {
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
    }

    companion object {
        private const val TAG = "StillDatabase"
        private const val DATABASE_NAME = "still_local.db"
        private const val DATABASE_VERSION = StillProgressPolicy.SCHEMA_VERSION
        private const val LEGACY_PREFS = "playback_progress"
        private const val LEGACY_MIGRATED_KEY = StillProgressPolicy.LEGACY_MIGRATED_KEY

        private val progressVersionFlow = MutableStateFlow(0L)
        val progressVersion: StateFlow<Long> = progressVersionFlow

        private val watchlistVersionFlow = MutableStateFlow(0L)
        val watchlistVersion: StateFlow<Long> = watchlistVersionFlow

        private val writeExecutor = Executors.newSingleThreadExecutor { task ->
            Thread(task, "still-db-writer").apply { isDaemon = true }
        }

        @Volatile
        private var instance: StillDatabase? = null

        fun get(context: Context): StillDatabase =
            instance ?: synchronized(this) {
                instance ?: StillDatabase(context.applicationContext).also { db ->
                    db.scheduleLegacyMigration(context.applicationContext)
                    instance = db
                }
            }
    }
}
