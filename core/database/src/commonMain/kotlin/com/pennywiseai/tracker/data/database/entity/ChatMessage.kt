package com.pennywiseai.tracker.data.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.PrimaryKey
import com.pennywiseai.tracker.data.database.newUid
import kotlinx.serialization.Serializable
import kotlin.time.Clock

@Entity(tableName = "chat_messages")
@Serializable
data class ChatMessage(
    @PrimaryKey
    val id: String = newUid(),
    val message: String,
    val isUser: Boolean,
    val timestamp: Long = Clock.System.now().toEpochMilliseconds(),
    // Hide from UI but include in context
    @ColumnInfo(defaultValue = "false")
    val isSystemPrompt: Boolean = false
)
