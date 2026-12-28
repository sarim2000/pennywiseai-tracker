package com.pennywiseai.tracker.data.database

import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** A random UUID as text, as `java.util.UUID.randomUUID().toString()` writes it. */
@OptIn(ExperimentalUuidApi::class)
internal fun newUid(): String = Uuid.random().toString()
