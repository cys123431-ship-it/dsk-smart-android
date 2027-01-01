package com.dskapp.ui.mcp

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dskapp.data.mcp.McpPrompt
import com.dskapp.data.mcp.McpRepository
import com.dskapp.data.mcp.McpResource
import com.dskapp.data.mcp.McpServer
import com.dskapp.data.mcp.McpServerInfo
import com.dskapp.data.mcp.McpTool
import com.dskapp.data.tools.ToolPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class McpResourceState(
    val serverId: String,
    val title: String,
    val text: String = "",
    val isLoading: Boolean = true,
    val isError: Boolean = false,
)

data class McpPromptPreview(
    val serverId: String,
    val promptName: String,
    val text: String,
)

class McpViewModel(private val mcp: McpRepository) : ViewModel() {
    val servers: StateFlow<List<McpServer>> = mcp.servers

    private val _refreshing = MutableStateFlow<Set<String>>(emptySet())
    val refreshing: StateFlow<Set<String>> = _refreshing.asStateFlow()

    private val _serverInfo = MutableStateFlow<Map<String, McpServerInfo>>(emptyMap())
    val serverInfo: StateFlow<Map<String, McpServerInfo>> = _serverInfo.asStateFlow()

    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    private val _resource = MutableStateFlow<McpResourceState?>(null)
    val resource: StateFlow<McpResourceState?> = _resource.asStateFlow()

    private val _promptPreview = MutableStateFlow<McpPromptPreview?>(null)
    val promptPreview: StateFlow<McpPromptPreview?> = _promptPreview.asStateFlow()

    private val _promptLoading = MutableStateFlow(false)
    val promptLoading: StateFlow<Boolean> = _promptLoading.asStateFlow()

    private val _promptError = MutableStateFlow<String?>(null)
    val promptError: StateFlow<String?> = _promptError.asStateFlow()

    private val refreshJobs = mutableMapOf<String, Job>()
    private var resourceJob: Job? = null
    private var promptJob: Job? = null
    private var promptRequest = 0

    fun hasSecret(id: String): Boolean = mcp.hasSecret(id)

    suspend fun save(server: McpServer, secret: String?): Result<McpServer> {
        // A check that is still running would report about the old address.
        refreshJobs[server.id]?.cancelAndJoin()
        _serverInfo.value = _serverInfo.value - server.id
        return withContext(Dispatchers.IO) {
            try {
                Result.success(mcp.save(server, secret))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    fun refresh(id: String) {
        if (refreshJobs[id]?.isActive == true) return
        _refreshing.value = _refreshing.value + id
        refreshJobs[id] = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { mcp.refresh(id) }
                result.onSuccess { info ->
                    _serverInfo.value = _serverInfo.value + (id to info)
                }.onFailure { error ->
                    _notice.value = failureText("연결 검사에 실패했습니다.", error)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _notice.value = failureText("연결 검사에 실패했습니다.", e)
            } finally {
                refreshJobs.remove(id)
                _refreshing.value = _refreshing.value - id
            }
        }
    }

    fun remove(id: String) = runRepositoryTask("서버를 삭제하지 못했습니다.") {
        mcp.remove(id)
    }

    fun setEnabled(id: String, enabled: Boolean) = runRepositoryTask("설정을 바꾸지 못했습니다.") {
        mcp.setEnabled(id, enabled)
    }

    fun setPolicy(id: String, tool: McpTool, policy: ToolPolicy) =
        runRepositoryTask("도구 권한을 바꾸지 못했습니다.") {
            mcp.setPolicy(id, tool, policy)
        }

    fun openResource(serverId: String, resource: McpResource) {
        resourceJob?.cancel()
        val title = resource.title.ifBlank { resource.uri }
        _resource.value = McpResourceState(serverId = serverId, title = title)
        resourceJob = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    mcp.readResource(serverId, resource.uri)
                }
                _resource.value = McpResourceState(
                    serverId = serverId,
                    title = title,
                    text = result.text,
                    isLoading = false,
                    isError = result.isError,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _resource.value = null
                _notice.value = failureText("자료를 읽지 못했습니다.", e)
            }
        }
    }

    fun dismissResource() {
        resourceJob?.cancel()
        resourceJob = null
        _resource.value = null
    }

    fun requestPrompt(serverId: String, prompt: McpPrompt, arguments: Map<String, String>) {
        promptJob?.cancel()
        val request = ++promptRequest
        _promptPreview.value = null
        _promptError.value = null
        _promptLoading.value = true
        promptJob = viewModelScope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    mcp.getPrompt(serverId, prompt.name, arguments)
                }
                if (request == promptRequest) {
                    _promptPreview.value = McpPromptPreview(serverId, prompt.name, text)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (request == promptRequest) {
                    _promptError.value = failureText("프롬프트를 만들지 못했습니다.", e)
                }
            } finally {
                if (request == promptRequest) _promptLoading.value = false
            }
        }
    }

    fun clearPrompt() {
        promptRequest++
        promptJob?.cancel()
        promptJob = null
        _promptLoading.value = false
        _promptPreview.value = null
        _promptError.value = null
    }

    fun consumeNotice() {
        _notice.value = null
    }

    private fun runRepositoryTask(message: String, block: () -> Unit) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _notice.value = failureText(message, e)
            }
        }
    }

    private fun failureText(message: String, error: Throwable): String {
        val detail = error.message?.trim().orEmpty()
        return if (detail.isEmpty()) message else "$message\n$detail"
    }

    companion object {
        fun factory(mcp: McpRepository): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    require(modelClass.isAssignableFrom(McpViewModel::class.java)) {
                        "Unknown ViewModel class"
                    }
                    return McpViewModel(mcp) as T
                }
            }
    }
}
