package com.pennywiseai.tracker.presentation.transactions

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.debug.UiVerificationActivity
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class ActivityRowActionTest {
    @get:Rule val compose = createAndroidComposeRule<UiVerificationActivity>()

    private val transaction = TransactionEntity(
        id = 7,
        amount = BigDecimal.TEN,
        merchantName = "Test Shop",
        category = "Food",
        transactionType = TransactionType.EXPENSE,
        dateTime = LocalDateTime.of(2026, 12, 1, 12, 0),
        transactionHash = "row-action",
    )
    private var edited: Long? = null

    private fun show(selectionMode: Boolean) = compose.setContent {
        MaterialTheme {
            ActivityRow(
                transaction = transaction, position = ListItemPosition.Single, showDate = false,
                selectionMode = selectionMode, isSelected = false, convertedAmount = null, splitShare = null,
                splitCount = 0, displayCurrency = null, profileAccountKeys = emptyMap(), viewedAccountKey = null,
                transferPartnerId = null, onOpen = {}, onToggleSelection = {}, onLongPress = {},
                onRequestCategoryEdit = { edited = it.id }, onMarkAsTransfer = {},
            )
        }
    }

    /** The node a screen reader focuses: the one that opens the row also carries its actions. */
    private fun row() = compose.onNode(hasText("Test Shop")).fetchSemanticsNode().config

    @Test
    fun theSwipesCategoryChangeIsAlsoAScreenReaderAction() {
        show(selectionMode = false)
        assertNotNull(row().getOrElseNullable(SemanticsActions.OnClick) { null })
        val action = row()[SemanticsActions.CustomActions].single()
        assertEquals(compose.activity.getString(com.pennywiseai.tracker.R.string.txn_list_change_category), action.label)
        compose.runOnUiThread { action.action() }
        assertEquals(7L, edited)
    }

    @Test
    fun pickingRowsOffersNoCategoryChange() {
        show(selectionMode = true)
        assertNull(row().getOrElseNullable(SemanticsActions.CustomActions) { null })
    }
}
