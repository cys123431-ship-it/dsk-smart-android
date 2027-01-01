package com.dskapp.data.github

import android.content.Context
import androidx.core.content.edit
import com.dskapp.data.settings.KeystoreCipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A signed-in account. The token is stored apart, encrypted, and never leaves this class in state. */
@Serializable
data class GitHubAccount(val id: String, val login: String, val api: String = GitHubApi.PUBLIC_API)

/** How much of a repository may be sent to AI servers. */
@Serializable
enum class SendScope(val label: String) {
    /** Ask again before anything is sent. */
    NONE("보내지 않음"),

    /** Only files the user ticked. */
    SELECTED("내가 고른 파일만"),
    ALL("AI가 필요한 파일을 골라 읽기")
}

/** A repository the user works with in the app. */
@Serializable
data class LinkedRepo(
    val accountId: String,
    val fullName: String,
    val isPrivate: Boolean,
    val defaultBranch: String,
    val scope: SendScope = SendScope.NONE,
    /** AI servers the user allowed for this repository. */
    val allowedServers: Set<String> = emptySet(),
    val conversations: Set<Long> = emptySet()
) {
    val key: String get() = "$accountId/$fullName"
}

@Serializable
data class GitHubState(val accounts: List<GitHubAccount> = emptyList(), val repos: List<LinkedRepo> = emptyList()) {
    fun repo(key: String): LinkedRepo? = repos.firstOrNull { it.key == key }
    fun repoOf(conversationId: Long): LinkedRepo? = repos.firstOrNull { conversationId in it.conversations }
}

class GitHubStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("github", Context.MODE_PRIVATE)
    private val cipher = KeystoreCipher()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }

    private val _state = MutableStateFlow(
        prefs.getString(KEY_STATE, null)
            ?.let { runCatching { json.decodeFromString(GitHubState.serializer(), it) }.getOrNull() } ?: GitHubState()
    )
    val state: StateFlow<GitHubState> = _state.asStateFlow()

    fun token(accountId: String): String? = prefs.getString(tokenKey(accountId), null)?.let(cipher::decrypt)

    @Synchronized
    fun saveAccount(account: GitHubAccount, token: String) {
        prefs.edit { putString(tokenKey(account.id), cipher.encrypt(token.trim())) }
        update { it.copy(accounts = it.accounts.filterNot { a -> a.id == account.id } + account) }
    }

    @Synchronized
    fun removeAccount(accountId: String) {
        prefs.edit { remove(tokenKey(accountId)) }
        update { state ->
            state.copy(
                accounts = state.accounts.filterNot { it.id == accountId },
                repos = state.repos.filterNot { it.accountId == accountId }
            )
        }
    }

    fun link(repo: LinkedRepo) = update { state ->
        if (state.repo(repo.key) != null) state else state.copy(repos = state.repos + repo)
    }

    fun unlink(key: String) = update { it.copy(repos = it.repos.filterNot { repo -> repo.key == key }) }

    fun change(key: String, change: (LinkedRepo) -> LinkedRepo) = update { state ->
        state.copy(repos = state.repos.map { if (it.key == key) change(it) else it })
    }

    /** A conversation belongs to at most one repository. */
    fun connect(conversationId: Long, key: String?) = update { state ->
        state.copy(
            repos = state.repos.map {
                it.copy(conversations = if (it.key == key) it.conversations + conversationId else it.conversations - conversationId)
            }
        )
    }

    @Synchronized
    private fun update(change: (GitHubState) -> GitHubState) {
        val updated = change(_state.value)
        prefs.edit { putString(KEY_STATE, json.encodeToString(GitHubState.serializer(), updated)) }
        _state.value = updated
    }

    private fun tokenKey(accountId: String) = "token_enc_$accountId"

    private companion object {
        const val KEY_STATE = "state"
    }
}
