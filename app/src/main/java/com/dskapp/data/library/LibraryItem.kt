package com.dskapp.data.library

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

enum class LibraryKind(val label: String) {
    DOCUMENT("문서"), IMAGE("이미지"), AUDIO("음성"), VIDEO("영상"), OTHER("기타");

    companion object {
        fun of(mime: String): LibraryKind = when {
            mime.startsWith("image/") -> IMAGE
            mime.startsWith("audio/") -> AUDIO
            mime.startsWith("video/") -> VIDEO
            mime.startsWith("text/") || "pdf" in mime || "document" in mime || "sheet" in mime ||
                "presentation" in mime || "epub" in mime || "json" in mime -> DOCUMENT
            else -> OTHER
        }
    }
}

/** A file the app made for the user. The original stays in app storage until they delete it. */
@Entity(tableName = "library", indices = [Index("createdAt")])
data class LibraryItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val path: String,
    val name: String,
    val mime: String,
    val kind: String,
    val sizeBytes: Long,
    val createdAt: Long,
    val conversationId: Long? = null,
    /** What made it: "문서 작성", "이미지 만들기", "음성 편집"... */
    val source: String,
    val model: String? = null,
    val prompt: String? = null
)

@Dao
interface LibraryDao {
    @Insert
    suspend fun insert(item: LibraryItem): Long

    @Query("SELECT * FROM library ORDER BY createdAt DESC, id DESC")
    fun observeAll(): Flow<List<LibraryItem>>

    @Query("SELECT * FROM library WHERE id = :id")
    suspend fun get(id: Long): LibraryItem?

    @Query("UPDATE library SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Query("UPDATE library SET sizeBytes = :size WHERE id = :id")
    suspend fun setSize(id: Long, size: Long)

    @Query("DELETE FROM library WHERE id = :id")
    suspend fun delete(id: Long)
}
