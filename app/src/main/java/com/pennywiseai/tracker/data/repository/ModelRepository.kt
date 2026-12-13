package com.pennywiseai.tracker.data.repository

import android.content.Context
import android.os.Environment
import android.util.Log
import com.pennywiseai.tracker.core.Constants
import com.pennywiseai.tracker.core.Constants.AiModelSpec
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ModelRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val userPreferencesRepository: UserPreferencesRepository
) {
    private val _selectedModel = MutableStateFlow(Constants.ModelDownload.DEFAULT_MODEL)
    @get:JvmName("selectedModelStateFlow")
    val selectedModel: StateFlow<AiModelSpec> = _selectedModel.asStateFlow()

    private val _modelStates = MutableStateFlow(
        Constants.ModelDownload.MODELS.associate { model ->
            model.id to if (isModelDownloaded(model)) ModelState.READY else ModelState.NOT_DOWNLOADED
        }
    )
    val modelStates: StateFlow<Map<String, ModelState>> = _modelStates.asStateFlow()

    private val _modelState = MutableStateFlow(
        _modelStates.value[_selectedModel.value.id] ?: ModelState.NOT_DOWNLOADED
    )
    val modelState: Flow<ModelState> = _modelState.asStateFlow()

    fun getSelectedModel(): AiModelSpec = _selectedModel.value

    suspend fun syncSelectedModel() {
        val savedId = runCatching { userPreferencesRepository.getSelectedAiModelId() }
            .getOrNull()
        val resolved = Constants.ModelDownload.findById(savedId)
        _selectedModel.value = resolved
        _modelState.value = _modelStates.value[resolved.id] ?: ModelState.NOT_DOWNLOADED
    }

    suspend fun selectModel(modelId: String) {
        val model = Constants.ModelDownload.findById(modelId)
        userPreferencesRepository.setSelectedAiModelId(model.id)
        _selectedModel.value = model
        _modelState.value = _modelStates.value[model.id] ?: ModelState.NOT_DOWNLOADED
    }

    fun getModelFile(model: AiModelSpec = getSelectedModel()): File {
        val file = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), model.fileName)
        Log.d(TAG, "Model file path (${model.id}): ${file.absolutePath}")
        return file
    }

    fun isModelDownloaded(model: AiModelSpec = getSelectedModel()): Boolean {
        val modelFile = getModelFile(model)
        val exists = modelFile.exists()
        val size = if (exists) modelFile.length() else 0
        val isDownloaded = exists && size >= MIN_VALID_MODEL_BYTES
        Log.d(TAG, "Checking model ${model.id}: exists=$exists, size=$size, minSize=$MIN_VALID_MODEL_BYTES, isDownloaded=$isDownloaded")
        return isDownloaded
    }

    /** Checksum checking removed — only checks that a non-trivial model file exists on disk. */
    suspend fun verifyModelIntegrity(model: AiModelSpec = getSelectedModel()): Boolean =
        isModelDownloaded(model)

    fun isModelVerified(model: AiModelSpec = getSelectedModel()): Boolean =
        isModelDownloaded(model)

    fun updateModelState(state: ModelState) {
        updateModelState(_selectedModel.value.id, state)
    }

    fun updateModelState(modelId: String, state: ModelState) {
        _modelStates.update { it + (modelId to state) }
        if (_selectedModel.value.id == modelId) {
            Log.d(TAG, "Updating selected model state ($modelId) from ${_modelState.value} to $state")
            _modelState.value = state
        }
    }

    suspend fun refreshModelState(model: AiModelSpec = getSelectedModel()) {
        // Leave active downloads untouched.
        if (_modelStates.value[model.id] == ModelState.DOWNLOADING) return
        if (isModelDownloaded(model)) {
            updateModelState(model.id, ModelState.READY)
        } else {
            val file = getModelFile(model)
            if (file.exists() && file.length() < MIN_VALID_MODEL_BYTES) {
                Log.d(TAG, "Deleting empty/corrupt file for ${model.id} (${file.length()} bytes)")
                file.delete()
            }
            updateModelState(model.id, ModelState.NOT_DOWNLOADED)
        }
    }

    suspend fun refreshAllModelStates() {
        syncSelectedModel()
        for (model in Constants.ModelDownload.MODELS) {
            refreshModelState(model)
        }
    }

    suspend fun finalizeDownloadedModel(model: AiModelSpec = getSelectedModel()): Boolean {
        return if (isModelDownloaded(model)) {
            updateModelState(model.id, ModelState.READY)
            true
        } else {
            Log.e(TAG, "Downloaded model ${model.id} missing or empty — cleaning up")
            deleteModel(model)
            false
        }
    }

    fun deleteModel(model: AiModelSpec = getSelectedModel()): Boolean {
        val modelFile = getModelFile(model)
        val partFile = File(modelFile.path + ".part")
        val pausedMarker = File(partFile.path + ".paused")
        val deletedPart = if (partFile.exists()) partFile.delete() else false
        if (pausedMarker.exists()) pausedMarker.delete()
        val deletedMain = if (modelFile.exists()) modelFile.delete() else false
        updateModelState(model.id, ModelState.NOT_DOWNLOADED)
        return deletedMain || deletedPart
    }

    private companion object {
        const val TAG = "ModelRepository"
        const val MIN_VALID_MODEL_BYTES = 10L * 1024L * 1024L
    }
}

enum class ModelState {
    NOT_DOWNLOADED,
    DOWNLOADING,
    READY,
    LOADING,
    ERROR
}
