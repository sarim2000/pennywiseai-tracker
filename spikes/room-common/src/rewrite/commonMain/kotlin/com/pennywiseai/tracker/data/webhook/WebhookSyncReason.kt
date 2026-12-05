package com.pennywiseai.tracker.data.webhook

// Copied from app's data/webhook/WebhookModels.kt: the converters need only this enum, and the
// rest of that file is webhook payload code with its own java.time use.
enum class WebhookSyncReason {
    MANUAL,
    INTERVAL,
    SCHEDULED,
    TEST,
}
