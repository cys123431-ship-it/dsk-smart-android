package com.dskapp.data.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Room refuses to open a database whose columns differ from the exported schema, which would
 * lock the user out of every conversation. Compares what version 4 added with MIGRATION_3_4.
 */
class SchemaMigrationTest {

    private fun columns(version: Int): Map<String, Map<String, String>> {
        val file = File("schemas/com.dskapp.data.chat.ChatDatabase/$version.json")
        val database = Json.parseToJsonElement(file.readText()).jsonObject.getValue("database").jsonObject
        return database.getValue("entities").jsonArray.associate { entity ->
            entity.jsonObject.getValue("tableName").jsonPrimitive.content to
                entity.jsonObject.getValue("fields").jsonArray.associate { field ->
                    val info = field.jsonObject
                    val notNull = info["notNull"]?.jsonPrimitive?.content == "true"
                    info.getValue("columnName").jsonPrimitive.content to
                        info.getValue("affinity").jsonPrimitive.content + if (notNull) " NOT NULL" else ""
                }
        }
    }

    @Test
    fun version4AddsExactlyTheMigratedColumns() {
        val before = columns(3)
        val after = columns(4)
        assertEquals(before.keys, after.keys)

        val added = after.flatMap { (table, fields) ->
            (fields - before.getValue(table).keys).map { (name, type) -> "ALTER TABLE $table ADD COLUMN $name $type" }
        }.toSet()
        assertEquals(
            setOf("ALTER TABLE messages ADD COLUMN meta TEXT", "ALTER TABLE conversations ADD COLUMN options TEXT"),
            added
        )
        before.forEach { (table, fields) -> assertEquals(fields, after.getValue(table).filterKeys { it in fields }) }
    }
}
