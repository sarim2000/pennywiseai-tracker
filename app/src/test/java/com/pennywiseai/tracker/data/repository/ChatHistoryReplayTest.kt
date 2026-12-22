package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.dao.ChatDao
import com.pennywiseai.tracker.data.database.entity.ChatMessage
import com.pennywiseai.tracker.domain.service.LlmEvent
import com.pennywiseai.tracker.domain.service.LlmService
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** A rebuilt conversation replays the saved chat, but not the message that is being sent. */
class ChatHistoryReplayTest {

    @Test
    fun `message being sent is not replayed as history`() = runTest {
        val saved = mutableListOf(
            ChatMessage(message = "system prompt", isUser = false, timestamp = 1, isSystemPrompt = true),
            ChatMessage(message = "coffee 120", isUser = true, timestamp = 2),
            ChatMessage(message = "Here's what I'll add", isUser = false, timestamp = 3)
        )
        val chatDao = mockk<ChatDao>(relaxed = true) {
            coEvery { getAllMessagesForContext() } answers { saved.sortedBy { it.timestamp } }
            coEvery { insertMessage(any()) } answers { saved += firstArg<ChatMessage>() }
        }
        val history = slot<List<Pair<String, Boolean>>>()
        val llmService = mockk<LlmService> {
            every { isInitialized() } returns true
            every { isInitializedFor(any()) } returns true
            every { hasActiveConversation() } returns false
            coEvery { createConversation(any(), capture(history), any()) } returns Result.success(Unit)
            coEvery { tokenCount() } returns 100
            every { sendMessageEvents(any()) } returns flowOf(LlmEvent.Text("ok"))
        }
        val mockContext = mockk<android.content.Context>(relaxed = true) {
            every { getExternalFilesDir(any()) } returns java.io.File(System.getProperty("java.io.tmpdir") ?: ".")
        }
        val modelRepository = io.mockk.spyk(ModelRepository(mockContext, mockk(relaxed = true))) {
            every { modelState } returns flowOf(ModelState.READY)
            every { getModelFile(any()) } returns java.io.File("model.litertlm")
            coEvery { syncSelectedModel() } returns Unit
            coEvery { verifyModelIntegrity(any()) } returns true
        }
        val repository = LlmRepository(
            context = mockk(relaxed = true),
            llmService = llmService,
            chatDao = chatDao,
            modelRepository = modelRepository,
            aiContextRepository = mockk(relaxed = true),
            userPreferencesRepository = mockk(relaxed = true) { every { baseCurrency } returns flowOf("INR") },
            categoryRepository = mockk(relaxed = true) { every { getVisibleCategories() } returns flowOf(emptyList()) },
            accountBalanceRepository = mockk(relaxed = true),
            transactionRepository = mockk(relaxed = true),
            ignoredAccountsStore = mockk(relaxed = true)
        )

        repository.sendMessageStream("how much on food?").collect()

        assertEquals(listOf("coffee 120" to true, "Here's what I'll add" to false), history.captured)
    }

    @Test
    fun `demo mode chats are isolated in memory and never touch chatDao`() = runTest {
        val savedReal = mutableListOf(
            ChatMessage(message = "Real message", isUser = true, timestamp = 1)
        )
        val chatDao = mockk<ChatDao>(relaxed = true) {
            coEvery { getAllMessagesForContext() } answers { savedReal }
            coEvery { insertMessage(any()) } answers { savedReal += firstArg<ChatMessage>() }
        }
        val demoDataStore = com.pennywiseai.tracker.data.demo.DemoDataStore()
        val demoModeManager = mockk<com.pennywiseai.tracker.data.demo.DemoModeManager> {
            every { isDemoActive } returns true
            every { isDemoModeActive } returns kotlinx.coroutines.flow.MutableStateFlow(true)
        }
        val llmService = mockk<LlmService>(relaxed = true) {
            every { isInitialized() } returns true
            every { isInitializedFor(any()) } returns true
            every { hasActiveConversation() } returns true
            coEvery { tokenCount() } returns 100
            every { sendMessageEvents(any()) } returns flowOf(LlmEvent.Text("demo response"))
        }
        val userPreferencesRepository = mockk<com.pennywiseai.tracker.data.preferences.UserPreferencesRepository>(relaxed = true) {
            every { baseCurrency } returns flowOf("USD")
        }
        val categoryRepository = mockk<CategoryRepository>(relaxed = true) {
            every { getVisibleCategories() } returns flowOf(emptyList())
        }
        val repository = LlmRepository(
            context = mockk(relaxed = true),
            llmService = llmService,
            chatDao = chatDao,
            modelRepository = io.mockk.spyk(
                ModelRepository(
                    mockk<android.content.Context>(relaxed = true) {
                        every { getExternalFilesDir(any()) } returns java.io.File(System.getProperty("java.io.tmpdir") ?: ".")
                    },
                    mockk(relaxed = true)
                )
            ) {
                every { modelState } returns flowOf(ModelState.READY)
                every { getModelFile(any()) } returns java.io.File("model.litertlm")
                coEvery { syncSelectedModel() } returns Unit
                coEvery { verifyModelIntegrity(any()) } returns true
            },
            aiContextRepository = mockk(relaxed = true),
            userPreferencesRepository = userPreferencesRepository,
            categoryRepository = categoryRepository,
            accountBalanceRepository = mockk(relaxed = true),
            transactionRepository = mockk(relaxed = true),
            ignoredAccountsStore = mockk(relaxed = true),
            demoModeManager = demoModeManager,
            demoDataStore = demoDataStore
        )

        repository.sendMessageStream("Hello in demo mode").collect()

        // Real chat in chatDao must NOT be modified or have any new messages added
        assertEquals(1, savedReal.size)
        assertEquals("Real message", savedReal.first().message)

        // Demo chat store should contain the user message and response
        val demoMsgs = demoDataStore.demoChatMessages.value
        org.junit.Assert.assertTrue(demoMsgs.any { it.message == "Hello in demo mode" })
        org.junit.Assert.assertTrue(demoMsgs.any { it.message == "demo response" })
    }
}
