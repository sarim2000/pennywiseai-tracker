package com.pennywiseai.tracker.backup.model

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class BackupFormat {
    PENNYWISE_JSON,
    BEANCOUNT
}

@Serializable
enum class RunStatus {
    IDLE,
    RUNNING,
    SUCCESS,
    RETRYING,
    FAILED
}

@Serializable
sealed class ScheduleConfig {
    @Serializable
    data class Daily(val hour: Int = 2, val minute: Int = 0) : ScheduleConfig()

    /** [dayOfWeek]: 1 = Monday, ..., 7 = Sunday */
    @Serializable
    data class Weekly(val dayOfWeek: Int = 7, val hour: Int = 2, val minute: Int = 0) : ScheduleConfig()

    /** [dayOfMonth]: 1..28 or 31. If [isLastDay] is true, executes on the final day of the month. */
    @Serializable
    data class Monthly(val dayOfMonth: Int = 1, val isLastDay: Boolean = false, val hour: Int = 2, val minute: Int = 0) : ScheduleConfig()

    /** [monthOfQuarter]: 1, 2, or 3 (e.g. 1 = Jan/Apr/Jul/Oct). */
    @Serializable
    data class Quarterly(val monthOfQuarter: Int = 1, val dayOfMonth: Int = 1, val hour: Int = 2, val minute: Int = 0) : ScheduleConfig()

    /** Standard 5-part cron syntax: minute hour day-of-month month day-of-week */
    @Serializable
    data class Cron(val expression: String = "0 2 * * 0") : ScheduleConfig()
}

@Serializable
sealed class BackupDestination {
    @Serializable
    data class LocalFolder(val treeUri: String = "") : BackupDestination()

    @Serializable
    data class GoogleDrive(val accountEmail: String? = null, val folderName: String = "PennyWise Backups") : BackupDestination()
}

@Serializable
sealed class BackupEncryptionConfig {
    @Serializable
    data object None : BackupEncryptionConfig()

    /** Passphrase for .pennywisebackup AES-256-GCM encryption. If null, falls back to the global backup passphrase. */
    @Serializable
    data class PennyWisePassphrase(val customPassphrase: String? = null) : BackupEncryptionConfig()

    /** Symmetric GPG passphrase for .bean.gpg OpenPGP encryption. */
    @Serializable
    data class GpgPassphrase(val passphrase: String = "") : BackupEncryptionConfig()
}

@Serializable
data class BackupProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "Default Backup",
    val isEnabled: Boolean = true,
    val scheduleConfig: ScheduleConfig = ScheduleConfig.Daily(),
    val destination: BackupDestination = BackupDestination.LocalFolder(),
    val format: BackupFormat = BackupFormat.PENNYWISE_JSON,
    val encryption: BackupEncryptionConfig = BackupEncryptionConfig.None,
    val retentionCount: Int = 5,
    val includeReceipts: Boolean = false,
    val lastRunTimestamp: Long? = null,
    val lastRunStatus: RunStatus = RunStatus.IDLE,
    val lastErrorMessage: String? = null
)
