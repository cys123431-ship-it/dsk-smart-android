package com.dskapp.ui.task

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dskapp.di.ServiceLocator
import com.dskapp.data.attachment.AttachmentStore
import com.dskapp.data.attachment.DocumentImporter
import com.dskapp.data.settings.Role
import com.dskapp.data.settings.SettingsRepository
import com.dskapp.data.work.TaskHandler
import com.dskapp.data.work.TaskRole
import com.dskapp.data.work.TaskSpec
import com.dskapp.data.work.WorkPayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

data class TaskMaterial(
    val id: String,
    val name: String,
    val text: String,
) {
    val characterCount: Int get() = text.length
}

data class TaskUiState(
    val request: String = "",
    val materials: List<TaskMaterial> = emptyList(),
    val model: String? = null,
    val selectedRoleIds: Set<String> = emptySet(),
    val reviewers: List<String> = emptyList(),
    val reviewPlan: Boolean = true,
    val useWeb: Boolean = true,
    val useTools: Boolean = true,
    val costLimit: String = "",
    val importing: Boolean = false,
    val starting: Boolean = false,
    val message: String? = null,
)

internal fun taskMaterialText(materials: List<TaskMaterial>): String =
    materials.joinToString("\n\n") { "[${it.name}]\n${it.text}" }

class TaskViewModel(context: Context) : ViewModel() {

    private val appContext = context.applicationContext
    private val settings = ServiceLocator.settings(appContext)
    private val roleStore = ServiceLocator.roles(appContext)
    private val work = ServiceLocator.work(appContext)

    private val _state = MutableStateFlow(TaskUiState())
    val state: StateFlow<TaskUiState> = _state.asStateFlow()
    val settingsState: StateFlow<SettingsRepository.AppSettings> = settings.state
    val savedRoles: StateFlow<List<Role>> = roleStore.roles

    private var initialRequestApplied = false

    fun applyInitialRequest(text: String) {
        if (initialRequestApplied) return
        initialRequestApplied = true
        if (text.isNotEmpty()) _state.update { it.copy(request = text) }
    }

    fun setRequest(value: String) = _state.update { it.copy(request = value) }

    fun setModel(value: String?) = _state.update { it.copy(model = value) }

    fun toggleRole(id: String) = _state.update {
        val selected = it.selectedRoleIds
        it.copy(selectedRoleIds = if (id in selected) selected - id else selected + id)
    }

    fun addReviewer(model: String) {
        if (model.isBlank()) return
        _state.update {
            if (it.reviewers.size >= MAX_REVIEWERS) it
            else it.copy(reviewers = it.reviewers + model)
        }
    }

    fun updateReviewer(index: Int, model: String) {
        if (model.isBlank()) return
        _state.update {
            it.copy(reviewers = it.reviewers.mapIndexed { i, old -> if (i == index) model else old })
        }
    }

    fun removeReviewer(index: Int) = _state.update {
        it.copy(reviewers = it.reviewers.filterIndexed { i, _ -> i != index })
    }

    fun setReviewPlan(value: Boolean) = _state.update { it.copy(reviewPlan = value) }

    fun setUseWeb(value: Boolean) = _state.update { it.copy(useWeb = value) }

    fun setUseTools(value: Boolean) = _state.update { it.copy(useTools = value) }

    fun setCostLimit(value: String) = _state.update { it.copy(costLimit = value) }

    fun removeMaterial(id: String) = _state.update {
        it.copy(materials = it.materials.filterNot { material -> material.id == id })
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

    fun importMaterials(uris: List<Uri>) {
        if (uris.isEmpty() || _state.value.importing) return
        _state.update { it.copy(importing = true, message = null) }
        viewModelScope.launch {
            try {
                val imported = withContext(Dispatchers.IO) {
                    uris.map { uri -> importMaterial(uri) }
                }
                _state.update { it.copy(materials = it.materials + imported, importing = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        importing = false,
                        message = "파일을 읽지 못했습니다. 다른 파일로 다시 시도해 주세요.",
                    )
                }
            }
        }
    }

    private suspend fun importMaterial(uri: Uri): TaskMaterial {
        val name = AttachmentStore.displayName(appContext, uri) ?: "첨부 파일"
        val attachments = DocumentImporter.import(appContext, uri).getOrThrow()
        try {
            val text = attachments.map { AttachmentStore.readText(it) }.joinToString("\n\n").trim()
            if (text.isEmpty()) throw IllegalStateException("The document has no readable text")
            return TaskMaterial(UUID.randomUUID().toString(), name, text)
        } finally {
            // The task keeps the extracted text, so the temporary imported files are unnecessary.
            attachments.forEach { AttachmentStore.delete(it) }
        }
    }

    fun start(conversationId: Long?, onStarted: (Long) -> Unit) {
        val current = _state.value
        if (current.starting || current.importing) return
        val request = current.request.trim()
        if (request.isEmpty()) {
            _state.update { it.copy(message = "할 일을 입력해 주세요.") }
            return
        }
        val maxCost = if (current.costLimit.isBlank()) {
            null
        } else {
            current.costLimit.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
        }
        if (current.costLimit.isNotBlank() && maxCost == null) {
            _state.update { it.copy(message = "비용 제한은 0보다 큰 숫자로 입력해 주세요.") }
            return
        }

        val selectedRoles = roleStore.roles.value
            .filter { it.id in current.selectedRoleIds }
            .map { TaskRole(it.name, it.instructions, it.model, it.useTools) }
        val spec = TaskSpec(
            request = request,
            model = current.model ?: settings.state.value.model,
            reviewPlan = current.reviewPlan,
            roles = selectedRoles,
            reviewers = current.reviewers.distinct().take(MAX_REVIEWERS),
            useTools = current.useTools,
            useWeb = current.useWeb,
            material = taskMaterialText(current.materials).take(MAX_MATERIAL_CHARACTERS),
        )
        val title = request.lineSequence().first().trim().take(MAX_TITLE_CHARACTERS)

        _state.update { it.copy(starting = true, message = null) }
        viewModelScope.launch {
            try {
                val id = work.add(
                    TaskHandler.KIND,
                    title,
                    WorkPayload(spec = spec.encode(), maxCostUsd = maxCost),
                    conversationId,
                )
                _state.update { it.copy(starting = false) }
                onStarted(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        starting = false,
                        message = "작업을 시작하지 못했습니다. 잠시 후 다시 시도해 주세요.",
                    )
                }
            }
        }
    }

    companion object {
        const val MAX_MATERIAL_CHARACTERS = TaskHandler.MAX_MATERIAL
        private const val MAX_REVIEWERS = 2
        private const val MAX_TITLE_CHARACTERS = 60

        fun factory(context: Context): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                if (modelClass.isAssignableFrom(TaskViewModel::class.java)) {
                    @Suppress("UNCHECKED_CAST")
                    return TaskViewModel(context.applicationContext) as T
                }
                throw IllegalArgumentException("Unknown ViewModel class")
            }
        }
    }
}
