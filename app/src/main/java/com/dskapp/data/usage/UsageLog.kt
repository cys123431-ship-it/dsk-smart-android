package com.dskapp.data.usage

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** One request to a server: what it was for, how long it took and what it cost. */
@Entity(tableName = "usage_log", indices = [Index("at")])
data class UsageEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val at: Long,
    /** Model key including the server, e.g. "@superlinked/zai-org/GLM-5.4". */
    val model: String,
    val feature: String,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    /** USD; null when no price is known. 0 for free and flat-rate servers. */
    val costUsd: Double? = null,
    val durationMs: Long = 0L,
    val firstTokenMs: Long? = null,
    val ok: Boolean = true,
    /** Short kind of failure, never the server's text. */
    val error: String? = null
)

@Dao
interface UsageDao {
    @Insert
    suspend fun insert(entry: UsageEntry)

    @Query("SELECT * FROM usage_log WHERE at >= :since ORDER BY at ASC")
    fun observeSince(since: Long): Flow<List<UsageEntry>>

    @Query("SELECT * FROM usage_log WHERE at >= :since ORDER BY at ASC")
    suspend fun since(since: Long): List<UsageEntry>

    @Query("SELECT COALESCE(SUM(costUsd), 0) FROM usage_log WHERE at >= :since")
    suspend fun costSince(since: Long): Double

    @Query("DELETE FROM usage_log WHERE at < :before")
    suspend fun deleteBefore(before: Long)
}
