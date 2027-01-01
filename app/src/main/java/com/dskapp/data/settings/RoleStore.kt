package com.dskapp.data.settings

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.UUID

/** A saved way of answering: used for a conversation or for a step of a bigger job. */
@Serializable
data class Role(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val instructions: String,
    /** Model key; null uses the default model. */
    val model: String? = null,
    /** EffortChoice id; null uses the default. */
    val effort: String? = null,
    /** AnswerDetail id. */
    val detail: String = "",
    val useTools: Boolean = true
)

class RoleStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("roles", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
    private val list = ListSerializer(Role.serializer())

    private val _roles = MutableStateFlow(
        prefs.getString(KEY, null)?.let { runCatching { json.decodeFromString(list, it) }.getOrNull() }.orEmpty()
    )
    val roles: StateFlow<List<Role>> = _roles.asStateFlow()

    @Synchronized
    fun save(role: Role) {
        val current = _roles.value
        store(if (current.any { it.id == role.id }) current.map { if (it.id == role.id) role else it } else current + role)
    }

    @Synchronized
    fun delete(id: String) = store(_roles.value.filterNot { it.id == id })

    private fun store(roles: List<Role>) {
        prefs.edit { putString(KEY, json.encodeToString(list, roles)) }
        _roles.value = roles
    }

    companion object {
        private const val KEY = "roles"

        val examples: List<Role> = listOf(
            Role("example-research", "조사원", "자료를 찾아 사실과 숫자를 모읍니다. 출처를 함께 적고, 확인하지 못한 것은 확인하지 못했다고 씁니다."),
            Role("example-writer", "글쓴이", "모은 내용으로 읽기 쉬운 글을 씁니다. 결론을 먼저 쓰고 같은 말을 되풀이하지 않습니다."),
            Role("example-reviewer", "검토자", "틀린 사실, 빠진 내용, 앞뒤가 맞지 않는 곳을 찾아 근거와 함께 고칩니다."),
            Role("example-developer", "개발자", "동작하는 코드를 씁니다. 오류가 날 수 있는 경우를 처리하고 실행 방법을 함께 적습니다."),
            Role("example-translator", "번역가", "뜻과 말투를 살려 자연스럽게 옮깁니다. 이름과 숫자는 그대로 둡니다.")
        )
    }
}
