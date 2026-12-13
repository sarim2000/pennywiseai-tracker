package com.pennywiseai.tracker.data.manager

import android.app.DownloadManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Log
import com.pennywiseai.tracker.core.Constants
import com.pennywiseai.tracker.core.Constants.AiModelSpec
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.ModelRepository
import com.pennywiseai.tracker.data.repository.ModelState
import com.pennywiseai.tracker.di.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Downloads on-device chat models over HTTPS, for Chat and Settings alike.
 * Supports downloading multiple models independently with HTTP Range resume.
 */
@Singleton
class ModelDownloader @Inject constructor(
    @ApplicationContext private val context: Context,
    private val modelRepository: ModelRepository,
    private val userPreferencesRepository: UserPreferencesRepository,
    @ApplicationScope private val scope: CoroutineScope,
) {
    enum class Failure { NO_SPACE, NETWORK, ROAMING }

    data class Progress(
        val modelId: String = Constants.ModelDownload.DEFAULT_MODEL.id,
        val downloadedBytes: Long = 0,
        val totalBytes: Long = Constants.ModelDownload.DEFAULT_MODEL.sizeBytes,
        val failure: Failure? = null,
    )

    private val _downloads = MutableStateFlow<Map<String, Progress>>(emptyMap())
    val downloads: StateFlow<Map<String, Progress>> = _downloads.asStateFlow()

    private val _activeModelIds = MutableStateFlow<Set<String>>(emptySet())
    val activeModelIds: StateFlow<Set<String>> = _activeModelIds.asStateFlow()

    val progress: StateFlow<Progress> = combine(
        _downloads,
        modelRepository.selectedModel
    ) { map, selected ->
        map[selected.id] ?: Progress(modelId = selected.id, totalBytes = selected.sizeBytes)
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = Progress()
    )

    private val jobs = ConcurrentHashMap<String, Job>()

    val isRunning: Boolean get() = jobs.values.any { it.isActive }

    fun isRunning(modelId: String): Boolean = jobs[modelId]?.isActive == true

    private fun partFile(model: AiModelSpec) = File(modelRepository.getModelFile(model).path + PART_SUFFIX)

    private fun pausedMarkerFile(model: AiModelSpec) = File(partFile(model).path + PAUSED_SUFFIX)

    fun start(model: AiModelSpec = modelRepository.getSelectedModel()) {
        if (isRunning(model.id)) return
        pausedMarkerFile(model).delete()
        val previous = jobs[model.id]
        _activeModelIds.update { it + model.id }
        val partLength = partFile(model).length()
        updateProgress(Progress(modelId = model.id, downloadedBytes = partLength, totalBytes = model.sizeBytes))
        modelRepository.updateModelState(model.id, ModelState.DOWNLOADING)
        ModelDownloadService.start(context)
        val job = scope.launch(Dispatchers.IO) {
            previous?.join()
            download(model)
        }
        jobs[model.id] = job
    }

    /** Picks up any interrupted `.part` downloads that were not explicitly cancelled by the user. */
    fun resumeIfInterrupted(): Boolean {
        var any = false
        for (model in Constants.ModelDownload.MODELS) {
            if (!isRunning(model.id) && partFile(model).exists() && !pausedMarkerFile(model).exists()) {
                start(model)
                any = true
            } else if (isRunning(model.id)) {
                any = true
            }
        }
        return any
    }

    suspend fun adoptLegacyDownload(): Boolean {
        val id = userPreferencesRepository.getActiveDownloadId() ?: return false
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val finished = manager.query(DownloadManager.Query().setFilterById(id))?.use { cursor ->
            cursor.moveToFirst() &&
                cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_SUCCESSFUL
        } ?: false
        userPreferencesRepository.clearActiveDownloadId()
        if (finished) return false
        manager.remove(id)
        modelRepository.getModelFile().delete()
        start()
        return true
    }

    /**
     * Stops the active download for [modelId] while preserving the partial `.part` file
     * on disk so HTTP Range resume picks up from the same byte offset next time.
     */
    fun cancel(modelId: String = modelRepository.getSelectedModel().id) {
        val model = Constants.ModelDownload.findById(modelId)
        val part = partFile(model)
        if (part.exists()) {
            runCatching {
                part.parentFile?.mkdirs()
                pausedMarkerFile(model).createNewFile()
            }
        }
        jobs[modelId]?.takeIf { it.isActive }?.cancel(PauseDownload())
        _activeModelIds.update { it - modelId }
        _downloads.update { it - modelId }
        modelRepository.updateModelState(modelId, ModelState.NOT_DOWNLOADED)
    }

    private suspend fun download(model: AiModelSpec) {
        val part = partFile(model)
        try {
            if (!hasSpaceFor(part, model)) {
                fail(model, Failure.NO_SPACE)
                return
            }
            modelRepository.updateModelState(model.id, ModelState.DOWNLOADING)
            updateProgress(Progress(modelId = model.id, downloadedBytes = part.length(), totalBytes = model.sizeBytes))
            val fetch = ResumableFetch(
                url = model.url,
                expectedBytes = model.sizeBytes,
                onProgress = { downloaded, total ->
                    updateProgress(Progress(modelId = model.id, downloadedBytes = downloaded, totalBytes = total))
                },
            )

            var attempt = 0
            while (true) {
                if (isRoaming()) {
                    fail(model, Failure.ROAMING)
                    return
                }
                val before = part.length()
                try {
                    fetch.into(part)
                    break
                } catch (e: DiskFullException) {
                    fail(model, Failure.NO_SPACE)
                    return
                } catch (e: IOException) {
                    if (part.length() > before) attempt = 0
                    if (++attempt > MAX_ATTEMPTS) {
                        Log.w(TAG, "Model download failed (${model.id})", e)
                        fail(model, Failure.NETWORK)
                        return
                    }
                    delay(RETRY_DELAY_MS * attempt)
                }
            }

            val target = modelRepository.getModelFile(model)
            target.delete()
            if (!part.renameTo(target)) {
                fail(model, Failure.NETWORK)
                return
            }
            pausedMarkerFile(model).delete()
            modelRepository.updateModelState(model.id, ModelState.LOADING)
            if (modelRepository.finalizeDownloadedModel(model)) {
                _downloads.update { it - model.id }
                // If the currently selected model isn't downloaded yet, switch to the newly ready one.
                if (!modelRepository.isModelDownloaded()) {
                    modelRepository.selectModel(model.id)
                }
                userPreferencesRepository.onModelDownloadedEnableChatTab()
            } else {
                fail(model, Failure.NETWORK)
            }
        } catch (e: CancellationException) {
            throw e
        } finally {
            withContext(NonCancellable) {
                _activeModelIds.update { it - model.id }
            }
        }
    }

    private fun updateProgress(p: Progress) {
        _downloads.update { it + (p.modelId to p) }
    }

    private fun hasSpaceFor(part: File, model: AiModelSpec): Boolean {
        val dir = part.parentFile ?: return true
        dir.mkdirs()
        return dir.usableSpace >= model.requiredSpaceBytes - part.length()
    }

    private fun isRoaming(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            @Suppress("DEPRECATION")
            return cm.activeNetworkInfo?.isRoaming == true
        }
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)
    }

    private fun fail(model: AiModelSpec, failure: Failure) {
        updateProgress(
            (_downloads.value[model.id] ?: Progress(modelId = model.id, totalBytes = model.sizeBytes))
                .copy(failure = failure)
        )
        modelRepository.updateModelState(model.id, ModelState.NOT_DOWNLOADED)
    }

    private class PauseDownload : CancellationException("Model download cancelled")

    private companion object {
        const val TAG = "ModelDownloader"
        const val PART_SUFFIX = ".part"
        const val PAUSED_SUFFIX = ".paused"
        const val MAX_ATTEMPTS = 5
        const val RETRY_DELAY_MS = 3_000L
    }
}
