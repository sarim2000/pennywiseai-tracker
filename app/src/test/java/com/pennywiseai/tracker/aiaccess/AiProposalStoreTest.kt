package com.pennywiseai.tracker.aiaccess

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiProposalStoreTest {
    private val aiTools = mockk<AiTools>(relaxed = true)
    private val store = AiProposalStore(aiTools)

    private fun obj(json: String) = Json.parseToJsonElement(json).jsonObject

    @Test
    fun `stages proposal with idempotency, approves once, and cancels pending on session end`() = runBlocking {
        store.startSession("s1")

        val (op1, status1) = store.stageProposal(
            grantId = "g1",
            idempotencyKey = "k1",
            toolName = "create_category",
            arguments = obj("""{"name":"Coffee","is_income":false}"""),
        )
        assertEquals(AiProposalStore.STATUS_PENDING, status1)
        assertEquals(1, store.pendingCount())

        // Retry with same grantId + idempotencyKey + toolName returns the same operationId
        val (opRetry, statusRetry) = store.stageProposal(
            grantId = "g1",
            idempotencyKey = "k1",
            toolName = "create_category",
            arguments = obj("""{"name":"Coffee","is_income":false}"""),
        )
        assertEquals(op1, opRetry)
        assertEquals(AiProposalStore.STATUS_PENDING, statusRetry)

        // Reuse same idempotencyKey for a different tool -> refused
        val (opConflict, statusConflict) = store.stageProposal(
            grantId = "g1",
            idempotencyKey = "k1",
            toolName = "create_goal",
            arguments = obj("""{"name":"Trip","target_amount":"100"}"""),
        )
        assertNotEquals(op1, opConflict)
        assertEquals(AiProposalStore.STATUS_REFUSED, statusConflict)

        coEvery { aiTools.executeApprovedWrite("create_category", any()) } returns obj(
            """{"content":[{"type":"text","text":"{\"created\":\"Coffee\",\"kind\":\"expense\"}"}],"isError":false}"""
        )
        store.approve(op1)
        assertEquals(AiProposalStore.STATUS_APPLIED, store.statusOf(op1))
        assertEquals(0, store.pendingCount())
        coVerify(exactly = 1) { aiTools.executeApprovedWrite("create_category", any()) }

        // Second approve does not re-execute
        store.approve(op1)
        coVerify(exactly = 1) { aiTools.executeApprovedWrite("create_category", any()) }

        // Pending proposal becomes cancelled when session ends
        val (op2, _) = store.stageProposal("g1", "k2", "delete_budget", obj("""{"id":"4"}"""))
        store.endSession()
        assertEquals(AiProposalStore.STATUS_CANCELLED, store.statusOf(op2))
    }

    @Test
    fun `reject sets terminal refused status without executing write`() = runBlocking {
        store.startSession("s2")
        val (opId, _) = store.stageProposal(
            grantId = "g1",
            idempotencyKey = "k3",
            toolName = "set_merchant_aliases",
            arguments = obj("""{"aliases":[{"merchant":"AMZN","alias":"Amazon"}]}"""),
        )
        store.reject(opId)
        assertEquals(AiProposalStore.STATUS_REFUSED, store.statusOf(opId))
        coVerify(exactly = 0) { aiTools.executeApprovedWrite(any(), any()) }
        assertTrue(store.proposals.value.first().summaryTitle.contains("merchant"))
    }
}
