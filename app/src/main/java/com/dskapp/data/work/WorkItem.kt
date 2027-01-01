package com.dskapp.data.work

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

enum class WorkState(val label: String) {
    /** A plan is ready and waits for the user's yes. */
    REVIEW("계획 확인 필요"),
    QUEUED("대기 중"),
    RUNNING("진행 중"),
    PAUSED("멈춤"),
    DONE("완료"),
    FAILED("실패"),
    CANCELLED("취소함");

    val isFinished: Boolean get() = this == DONE || this == FAILED || this == CANCELLED
}

/**
 * A long job that goes on while the app is in the background: a document, a multi-step task,
 * a media conversion. [payload] is the job's own JSON including the steps already finished,
 * so it can go on after the app was killed.
 */
@Entity(tableName = "work", indices = [Index("state")])
data class WorkItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val kind: String,
    val title: String,
    val state: String,
    val payload: String,
    val done: Int = 0,
    val total: Int = 0,
    val status: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    /** Time spent working, without the waiting in between. */
    val workedMs: Long = 0L,
    val conversationId: Long? = null,
    val costUsd: Double? = null,
    val error: String? = null,
    val log: String = ""
) {
    val workState: WorkState get() = WorkState.entries.firstOrNull { it.name == state } ?: WorkState.FAILED
}

@Dao
interface WorkDao {
    @Insert
    suspend fun insert(item: WorkItem): Long

    @Update
    suspend fun update(item: WorkItem)

    @Query("SELECT * FROM work WHERE id = :id")
    suspend fun get(id: Long): WorkItem?

    @Query("SELECT * FROM work WHERE id = :id")
    fun observe(id: Long): Flow<WorkItem?>

    @Query("SELECT * FROM work ORDER BY createdAt DESC, id DESC")
    fun observeAll(): Flow<List<WorkItem>>

    @Query("SELECT * FROM work WHERE state = :state ORDER BY createdAt ASC, id ASC")
    suspend fun inState(state: String): List<WorkItem>

    @Query("DELETE FROM work WHERE id = :id")
    suspend fun delete(id: Long)
}
