package com.pennywiseai.tracker.aiaccess

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class AiStagedProposal(
    val operationId: String,
    val idempotencyKey: String,
    val grantId: String,
    val toolName: String,
    val arguments: JsonObject,
    val summaryTitle: String,
    val summaryDetails: List<String>,
    val status: String,
    val detailMessage: String? = null,
    val createdAtMillis: Long = System.currentTimeMillis(),
)

/**
 * Holds staged reviewed-write proposals for the current AI session (#1655).
 * Proposals start in `pending_confirmation`, transition once to a terminal status
 * (`applied`, `unchanged`, `refused`, or `cancelled`), and never mutate Room until [approve] is called.
 */
@Singleton
class AiProposalStore @Inject constructor(
    private val aiTools: AiTools,
) {
    private val lock = Mutex()
    private val _proposals = MutableStateFlow<List<AiStagedProposal>>(emptyList())
    val proposals: StateFlow<List<AiStagedProposal>> = _proposals.asStateFlow()

    private var currentSessionId: String? = null
    private val keyToOperationId = HashMap<String, String>()

    suspend fun startSession(sessionId: String) = lock.withLock {
        if (currentSessionId == sessionId) return@withLock
        currentSessionId = sessionId
        keyToOperationId.clear()
        _proposals.update { list ->
            list.map { p ->
                if (p.status == STATUS_PENDING) p.copy(status = STATUS_CANCELLED, detailMessage = "Session restarted")
                else p
            }
        }
    }

    suspend fun endSession() = lock.withLock {
        currentSessionId = null
        keyToOperationId.clear()
        _proposals.update { list ->
            list.map { p ->
                if (p.status == STATUS_PENDING) p.copy(status = STATUS_CANCELLED, detailMessage = "AI session ended")
                else p
            }
        }
    }

    suspend fun stageProposal(
        grantId: String,
        idempotencyKey: String,
        toolName: String,
        arguments: JsonObject,
    ): Pair<String, String> = lock.withLock {
        val dedupKey = "$grantId:$idempotencyKey"
        val existingId = keyToOperationId[dedupKey]
        if (existingId != null) {
            val existing = _proposals.value.firstOrNull { it.operationId == existingId }
            if (existing != null && existing.toolName == toolName) {
                return@withLock existing.operationId to existing.status
            }
            return@withLock UUID.randomUUID().toString() to STATUS_REFUSED
        }

        if (toolName !in SUPPORTED_PROPOSAL_TOOLS || keyToOperationId.size >= MAX_OPERATIONS) {
            return@withLock UUID.randomUUID().toString() to STATUS_REFUSED
        }

        val operationId = UUID.randomUUID().toString()
        val (title, details) = summarize(toolName, arguments)
        val proposal = AiStagedProposal(
            operationId = operationId,
            idempotencyKey = idempotencyKey,
            grantId = grantId,
            toolName = toolName,
            arguments = arguments,
            summaryTitle = title,
            summaryDetails = details,
            status = STATUS_PENDING,
        )
        keyToOperationId[dedupKey] = operationId
        _proposals.update { listOf(proposal) + it.take(MAX_HISTORY - 1) }
        operationId to STATUS_PENDING
    }

    fun statusOf(operationId: String): String? =
        _proposals.value.firstOrNull { it.operationId == operationId }?.status

    fun pendingCount(): Int =
        _proposals.value.count { it.status == STATUS_PENDING }

    suspend fun approve(operationId: String) {
        val proposal = lock.withLock {
            _proposals.value.firstOrNull { it.operationId == operationId }
                ?.takeIf { it.status == STATUS_PENDING }
        } ?: return

        val rawResult = aiTools.executeApprovedWrite(proposal.toolName, proposal.arguments)
        val (nextStatus, detail) = interpretOutcome(proposal.toolName, rawResult)

        lock.withLock {
            _proposals.update { list ->
                list.map { item ->
                    if (item.operationId == operationId && item.status == STATUS_PENDING) {
                        item.copy(status = nextStatus, detailMessage = detail)
                    } else {
                        item
                    }
                }
            }
        }
    }

    suspend fun reject(operationId: String) = lock.withLock {
        _proposals.update { list ->
            list.map { item ->
                if (item.operationId == operationId && item.status == STATUS_PENDING) {
                    item.copy(status = STATUS_REFUSED, detailMessage = "Declined on this phone")
                } else {
                    item
                }
            }
        }
    }

    fun clearCompleted() {
        _proposals.update { list -> list.filter { it.status == STATUS_PENDING } }
    }

    private fun interpretOutcome(toolName: String, result: JsonObject): Pair<String, String?> {
        val isError = (result["isError"] as? JsonPrimitive)?.booleanOrNull ?: false
        val text = (result["content"] as? JsonArray)
            ?.firstOrNull()
            ?.let { it as? JsonObject }
            ?.get("text")
            ?.jsonPrimitive
            ?.contentOrNull
            .orEmpty()
        if (isError) return STATUS_REFUSED to text.ifBlank { "Refused by ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME}" }

        if (toolName == "update_transactions") {
            val parsed = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
            val results = parsed?.get("results")?.jsonArray.orEmpty()
            val statuses = results.mapNotNull { it.jsonObject["result"]?.jsonPrimitive?.contentOrNull }
            if (statuses.isNotEmpty()) {
                return when {
                    statuses.all { it == "unchanged" } -> STATUS_UNCHANGED to "No changes needed (${statuses.size} already matched)"
                    statuses.all { it == "refused" } -> {
                        val reason = results.firstOrNull()?.jsonObject?.get("reason")?.jsonPrimitive?.contentOrNull
                        STATUS_REFUSED to (reason ?: "All updates refused")
                    }
                    else -> {
                        val updatedCount = statuses.count { it == "updated" }
                        STATUS_APPLIED to "Updated $updatedCount of ${statuses.size} transaction(s)"
                    }
                }
            }
        }
        return STATUS_APPLIED to "Applied"
    }

    private fun summarize(toolName: String, args: JsonObject): Pair<String, List<String>> = when (toolName) {
        "create_category" -> {
            val name = args.str("name") ?: "New category"
            val kind = if (args.bool("is_income") == true) "Income" else "Expense"
            "Create $kind category \"$name\"" to emptyList()
        }
        "set_merchant_aliases" -> {
            val list = args["aliases"] as? JsonArray ?: JsonArray(emptyList())
            val bullets = list.take(MAX_PREVIEW_LINES).mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val m = o.str("merchant") ?: return@mapNotNull null
                val a = (o["alias"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (a.isEmpty()) "$m → (clear alias)" else "$m → $a"
            } + overflowLine(list.size)
            "Set alias for ${list.size} merchant(s)" to bullets
        }
        "update_transactions" -> {
            val list = args["updates"] as? JsonArray ?: JsonArray(emptyList())
            val bullets = list.take(MAX_PREVIEW_LINES).mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val id = o.str("id") ?: return@mapNotNull null
                val parts = buildList {
                    o.str("category")?.let { add("category: $it") }
                    (o["tags"] as? JsonArray)?.let { add("tags: ${it.joinToString { t -> t.jsonPrimitive.content }}") }
                    o.bool("excluded_from_analytics")?.let { add(if (it) "exclude from analytics" else "include in analytics") }
                }
                "#$id (${parts.joinToString(", ")})"
            } + overflowLine(list.size)
            "Edit ${list.size} transaction(s)" to bullets
        }
        "categorize_merchants" -> {
            val list = args["mappings"] as? JsonArray ?: JsonArray(emptyList())
            val bullets = list.take(MAX_PREVIEW_LINES).mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val m = o.str("merchant") ?: return@mapNotNull null
                val c = o.str("category") ?: return@mapNotNull null
                "$m → $c"
            } + overflowLine(list.size)
            "Categorize ${list.size} merchant(s)" to bullets
        }
        "create_budget" -> {
            val name = args.str("name") ?: "Budget"
            val limit = args.str("limit")
            "Create budget \"$name\"" to listOfNotNull(limit?.let { "Limit: $it" }, args.str("period")?.let { "Period: $it" })
        }
        "update_budget" -> {
            val id = args.str("id") ?: "?"
            val name = args.str("name")
            "Update budget #$id" to listOfNotNull(name?.let { "Name: $it" }, args.str("limit")?.let { "Limit: $it" })
        }
        "delete_budget" -> "Delete budget #${args.str("id") ?: "?"}" to emptyList()
        "create_goal" -> {
            val name = args.str("name") ?: "Goal"
            val target = args.str("target_amount")
            "Create goal \"$name\"" to listOfNotNull(target?.let { "Target: $it" }, args.str("deadline")?.let { "Deadline: $it" })
        }
        "update_goal" -> {
            val id = args.str("id") ?: "?"
            "Update goal #$id" to listOfNotNull(args.str("name")?.let { "Name: $it" }, args.str("target_amount")?.let { "Target: $it" })
        }
        "delete_goal" -> "Delete goal #${args.str("id") ?: "?"}" to emptyList()
        "create_rule" -> "Create rule \"${args.str("name") ?: "Rule"}\"" to listOfNotNull(args.str("apply_to_past")?.let { "Apply to past: $it" })
        "update_rule" -> "Update rule #${args.str("id") ?: "?"}" to listOfNotNull(args.str("name")?.let { "Name: $it" }, args.str("apply_to_past")?.let { "Apply to past: $it" })
        "delete_rule" -> "Delete rule #${args.str("id") ?: "?"}" to emptyList()
        else -> toolName to emptyList()
    }

    private fun overflowLine(total: Int): List<String> =
        if (total > MAX_PREVIEW_LINES) listOf("+${total - MAX_PREVIEW_LINES} more") else emptyList()

    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun JsonObject.bool(key: String) = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

    companion object {
        const val STATUS_PENDING = "pending_confirmation"
        const val STATUS_APPLIED = "applied"
        const val STATUS_UNCHANGED = "unchanged"
        const val STATUS_REFUSED = "refused"
        const val STATUS_CANCELLED = "cancelled"

        private const val MAX_OPERATIONS = 64
        private const val MAX_HISTORY = 32
        private const val MAX_PREVIEW_LINES = 4

        val SUPPORTED_PROPOSAL_TOOLS = setOf(
            "create_category",
            "set_merchant_aliases",
            "update_transactions",
            "create_budget",
            "update_budget",
            "delete_budget",
            "create_goal",
            "update_goal",
            "delete_goal",
            "categorize_merchants",
            "create_rule",
            "update_rule",
            "delete_rule",
        )
    }
}
