package com.pennywiseai.tracker.core


/**
 * Application-wide constants to avoid hardcoded values
 */
object Constants {
    
    /**
     * SMS Processing Configuration
     */
    object SmsProcessing {
        const val DEFAULT_BATCH_SIZE = 100
        const val SMS_PREVIEW_LENGTH = 200
        const val QUERY_LIMIT = 100
        const val INITIAL_SCAN_MONTHS = 3
        const val SCANNING_DELAY_MS = 3000L
        /** Stored in [last_scan_period] when SMS scan period is set to all time. */
        const val SCAN_PERIOD_ALL_TIME = -1
        /** Stored in [last_scan_period] when SMS scan period is a custom start date. */
        const val SCAN_PERIOD_CUSTOM_DATE = -2
    }
    
    /**
     * UI Configuration - Moved to ui/theme/Dimensions.kt for better organization
     * Keeping only non-dimension constants here
     */
    object UI {
        const val BUTTON_WIDTH_RATIO = 0.8f
        const val PROGRESS_STROKE_WIDTH = 2f
    }
    
    /**
     * Database Configuration
     */
    object Database {
        const val DATABASE_NAME = "pennywise_database"
        const val CURRENT_VERSION = 2
        const val TRANSACTION_HASH_DEFAULT = ""
    }
    
    /**
     * WorkManager Configuration
     */
    object WorkManager {
        const val SMS_READER_WORK_NAME = "sms_reader_work"
        const val PERIODIC_SCAN_INTERVAL_HOURS = 24L
        const val INITIAL_DELAY_MINUTES = 15L
    }
    
    /**
     * Parsing Configuration
     */
    object Parsing {
        const val MIN_MERCHANT_NAME_LENGTH = 2
        const val MD5_ALGORITHM = "MD5"
        const val AMOUNT_SCALE = 2
        const val CONFIDENCE_PATTERN_BASED = 0.7f
        const val CONFIDENCE_AI_BASED = 0.9f
    }
    
    /**
     * Navigation Routes
     */
    object Routes {
        const val HOME = "home"
        const val TRANSACTIONS = "transactions"
        const val ANALYTICS = "analytics"
        const val CHAT = "chat"
        const val SETTINGS = "settings"
    }
    
    data class AiModelSpec(
        val id: String,
        val displayName: String,
        val fileName: String,
        val url: String,
        val sizeMb: Long,
        val sizeBytes: Long,
        val requiredSpaceBytes: Long,
        val summary: String,
        val useQwenTemplate: Boolean,
        val disableThinking: Boolean
    )

    /**
     * LLM Model Configuration
     *
     * Supported on-device LiteRT-LM models.
     */
    object ModelDownload {
        val MODELS: List<AiModelSpec> = listOf(
            AiModelSpec(
                id = "qwen2_5_1_5b",
                displayName = "Qwen2.5-1.5B-Instruct",
                fileName = "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
                url = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
                sizeMb = 1524L,
                sizeBytes = 1_597_922_856L,
                requiredSpaceBytes = 3_195_845_712L,
                summary = "Most accurate at tool calling & categories; heavier on RAM and storage.",
                useQwenTemplate = true,
                disableThinking = false
            ),
            AiModelSpec(
                id = "qwen3_0_6b",
                displayName = "Qwen3-0.6B",
                fileName = "Qwen3-0.6B.litertlm",
                url = "https://huggingface.co/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B.litertlm",
                sizeMb = 585L,
                sizeBytes = 613_722_264L,
                requiredSpaceBytes = 1_227_444_528L,
                summary = "Lightest & fastest for basic logging on most phones; weaker on complex queries.",
                useQwenTemplate = false,
                disableThinking = true
            ),
            AiModelSpec(
                id = "gemma3_1b_it",
                displayName = "Gemma 3 1B-IT",
                fileName = "Gemma3-1B-IT_multi-prefill-seq_q4_ekv4096.litertlm",
                url = "https://huggingface.co/cuesetac/gemma-3-1b-it-litertlm/resolve/main/Gemma3-1B-IT_multi-prefill-seq_q4_ekv4096.litertlm",
                sizeMb = 557L,
                sizeBytes = 584_417_280L,
                requiredSpaceBytes = 1_168_834_560L,
                summary = "Google 4-bit model with solid summaries at ~557 MB; may occasionally miss tool schemas.",
                useQwenTemplate = false,
                disableThinking = false
            )
        )

        val DEFAULT_MODEL: AiModelSpec = MODELS.first()

        fun findById(id: String?): AiModelSpec = MODELS.firstOrNull { it.id == id } ?: DEFAULT_MODEL

        val MODEL_FILE_NAME = DEFAULT_MODEL.fileName
        val MODEL_URL = DEFAULT_MODEL.url
        val MODEL_SIZE_MB = DEFAULT_MODEL.sizeMb
        val MODEL_SIZE_BYTES = DEFAULT_MODEL.sizeBytes
        val REQUIRED_SPACE_BYTES = DEFAULT_MODEL.requiredSpaceBytes
    }

    /**
     * External Links
     */
    object Links {
        const val DISCORD_URL = "https://discord.gg/H3xWeMWjKQ"
        const val GITHUB_URL = "https://github.com/sarim2000/pennywiseai-tracker"
        const val WEB_PARSER_URL = "https://pennywise.zynth.dev"
        /** Where Pro is sold. The Play upgrade sheet shows it as plain text only — never a link. */
        const val PRO_PAGE_URL = "$WEB_PARSER_URL/pro"
        /** `?app=1` serves the guide without Get Pro or links to purchase pages (Play anti-steering). */
        const val USER_GUIDE_URL = "$WEB_PARSER_URL/guide?app=1"
        const val FDROID_URL = "https://f-droid.org/packages/com.pennywiseai.tracker/"
    }
}
