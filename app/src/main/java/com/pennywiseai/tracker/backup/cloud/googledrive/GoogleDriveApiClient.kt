package com.pennywiseai.tracker.backup.cloud.googledrive

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GoogleDriveApiClient @Inject constructor(
    private val oAuthManager: GoogleDriveOAuthManager,
    private val okHttpClient: OkHttpClient
) {
    sealed class Result<out T> {
        data class Success<out T>(val data: T) : Result<T>()
        data class Failure(val message: String, val throwable: Throwable? = null) : Result<Nothing>()
    }

    suspend fun getOrCreateFolder(folderName: String = com.pennywiseai.tracker.core.Constants.Brand.DRIVE_BACKUP_FOLDER): Result<String> = withContext(Dispatchers.IO) {
        val token = oAuthManager.getValidAccessToken()
            ?: return@withContext Result.Failure("Google Drive is not authenticated or token expired")

        try {
            // Check if folder exists
            val query = "name = '$folderName' and mimeType = 'application/vnd.google-apps.folder' and trashed = false"
            val encodedQuery = URLEncoder.encode(query, "UTF-8")
            val searchRequest = Request.Builder()
                .url("https://www.googleapis.com/drive/v3/files?q=$encodedQuery&spaces=drive&fields=files(id,name)")
                .header("Authorization", "Bearer $token")
                .get()
                .build()

            val (isSearchSuccess, searchBody) = okHttpClient.newCall(searchRequest).execute().use { res ->
                Pair(res.isSuccessful, res.body.string())
            }

            if (!isSearchSuccess) {
                return@withContext Result.Failure("Failed to search Drive folder: $searchBody")
            }

            val searchJson = JSONObject(searchBody)
            val files = searchJson.optJSONArray("files")
            if (files != null && files.length() > 0) {
                val folderId = files.getJSONObject(0).getString("id")
                return@withContext Result.Success(folderId)
            }

            // Create folder
            val folderMetadata = JSONObject().apply {
                put("name", folderName)
                put("mimeType", "application/vnd.google-apps.folder")
            }

            val createRequest = Request.Builder()
                .url("https://www.googleapis.com/drive/v3/files")
                .header("Authorization", "Bearer $token")
                .post(folderMetadata.toString().toRequestBody("application/json".toMediaType()))
                .build()

            val (isCreateSuccess, createBody) = okHttpClient.newCall(createRequest).execute().use { res ->
                Pair(res.isSuccessful, res.body.string())
            }

            if (!isCreateSuccess) {
                return@withContext Result.Failure("Failed to create Drive folder: $createBody")
            }

            val folderId = JSONObject(createBody).getString("id")
            Result.Success(folderId)
        } catch (e: Exception) {
            Result.Failure("Network error communicating with Google Drive: ${e.message}", e)
        }
    }

    suspend fun uploadFile(
        file: File,
        fileName: String,
        folderId: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val token = oAuthManager.getValidAccessToken()
            ?: return@withContext Result.Failure("Google Drive is not authenticated")

        try {
            val metadataJson = JSONObject().apply {
                put("name", fileName)
                put("parents", JSONArray().put(folderId))
            }.toString()

            val multipartBody = MultipartBody.Builder()
                .setType("multipart/related".toMediaType())
                .addPart(
                    metadataJson.toRequestBody("application/json; charset=UTF-8".toMediaType())
                )
                .addPart(
                    file.asRequestBody("application/octet-stream".toMediaType())
                )
                .build()

            val uploadRequest = Request.Builder()
                .url("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart")
                .header("Authorization", "Bearer $token")
                .post(multipartBody)
                .build()

            val (isUploadSuccess, responseCode, responseBody) = okHttpClient.newCall(uploadRequest).execute().use { res ->
                Triple(res.isSuccessful, res.code, res.body.string())
            }

            if (!isUploadSuccess) {
                return@withContext Result.Failure("Failed to upload backup to Drive ($responseCode): $responseBody")
            }

            val uploadedFileId = JSONObject(responseBody).getString("id")
            Result.Success(uploadedFileId)
        } catch (e: Exception) {
            Result.Failure("Drive upload failed: ${e.message}", e)
        }
    }

    suspend fun pruneOldBackups(
        folderId: String,
        prefix: String,
        keepCount: Int
    ): Result<Int> = withContext(Dispatchers.IO) {
        val token = oAuthManager.getValidAccessToken()
            ?: return@withContext Result.Failure("Google Drive token not available")

        try {
            val query = "'$folderId' in parents and name contains '$prefix' and trashed = false"
            val encodedQuery = URLEncoder.encode(query, "UTF-8")
            val listRequest = Request.Builder()
                .url("https://www.googleapis.com/drive/v3/files?q=$encodedQuery&orderBy=createdTime desc&fields=files(id,name,createdTime)")
                .header("Authorization", "Bearer $token")
                .get()
                .build()

            val (isListSuccess, listBody) = okHttpClient.newCall(listRequest).execute().use { res ->
                Pair(res.isSuccessful, res.body.string())
            }
            if (!isListSuccess) return@withContext Result.Success(0)

            val json = JSONObject(listBody)
            val filesArray = json.optJSONArray("files") ?: return@withContext Result.Success(0)

            var deletedCount = 0
            if (filesArray.length() > keepCount) {
                for (i in keepCount until filesArray.length()) {
                    val fileObj = filesArray.getJSONObject(i)
                    val fileId = fileObj.getString("id")
                    val deleteRequest = Request.Builder()
                        .url("https://www.googleapis.com/drive/v3/files/$fileId")
                        .header("Authorization", "Bearer $token")
                        .delete()
                        .build()
                    val isDelSuccess = okHttpClient.newCall(deleteRequest).execute().use { it.isSuccessful }
                    if (isDelSuccess) deletedCount++
                }
            }
            Result.Success(deletedCount)
        } catch (e: Exception) {
            Result.Failure("Pruning failed: ${e.message}", e)
        }
    }
}
