package com.pennywiseai.tracker.data.model

import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

/** A spoken entry for the quick add sheet, read without the model. */
class VoiceEntryTest {
    private val today = LocalDate.of(2026, 3, 10)
    private val categories = listOf(
        CategoryEntity(id = 1, name = "Food & Dining", color = "#000"),
        CategoryEntity(id = 2, name = "Groceries", color = "#000"),
        CategoryEntity(id = 3, name = "Transportation", color = "#000"),
        CategoryEntity(id = 4, name = "Others", color = "#000"),
        CategoryEntity(id = 5, name = "Salary", color = "#000", isIncome = true),
        CategoryEntity(id = 6, name = "Income", color = "#000", isIncome = true),
    )

    private fun parse(text: String, base: String = "JOD", label: (String) -> String = { it }) =
        VoiceEntry.parse(text, categories, base, today, label)

    private fun entry(text: String, base: String = "JOD", label: (String) -> String = { it }) =
        parse(text, base, label) ?: throw AssertionError("not an entry: $text")

    @Test
    fun `amount then what it was for, in the base currency, today`() {
        val e = entry("200 lunch cash")
        assertEquals(0, e.amount.compareTo(BigDecimal(200)))
        assertEquals("JOD", e.currency)
        assertEquals(TransactionType.EXPENSE, e.type)
        assertEquals("lunch", e.merchant)
        assertEquals("Food & Dining", e.category)
        assertEquals(today, e.date)
    }

    @Test
    fun `money moved between the user's own accounts is a transfer, with no category`() {
        val e = entry("Transferred 2000 from HDFC bank to SBI Bank")
        assertEquals(TransactionType.TRANSFER, e.type)
        assertEquals(0, e.amount.compareTo(BigDecimal(2000)))
        assertNull(e.category)
        assertEquals("HDFC Bank", VoiceEntry.transferSource(e.merchant, listOf("SBI", "HDFC Bank")) { it })
        assertEquals(TransactionType.TRANSFER, entry("moved 500 to my savings").type)
        assertNull(VoiceEntry.transferSource(entry("moved 500 to my savings").merchant, listOf("SBI")) { it })
    }

    @Test
    fun `the account after "to" is found, in either order and by a bank's initials`() {
        fun targets(said: String, vararg banks: String) = VoiceEntry.transferTargets(entry(said).merchant, banks.toList()) { it }
        assertEquals(listOf("State Bank Of India"), targets("moved 500 to SBI account", "State Bank Of India"))
        assertEquals(listOf("State Bank of India"), targets("Transferred 2000 from HDFC bank to SBI Bank", "HDFC Bank", "State Bank of India"))
        assertEquals(listOf("HDFC Bank"), targets("transferred 2000 to HDFC bank from SBI", "HDFC Bank", "State Bank of India"))
        assertEquals(listOf("Bank of Baroda"), targets("moved 500 to BOB account", "Bank of Baroda", "HDFC Bank"))
        assertEquals(emptyList<String>(), targets("moved 500 to my savings", "HDFC Bank"))
        // A debit card is the account's, not a credit card.
        assertEquals(listOf("ICICI Bank savings"), VoiceEntry.transferTargets("to ICICI debit card", listOf("ICICI Bank card", "ICICI Bank savings"), { it.endsWith("card") }) { "ICICI Bank" })
        assertEquals("State Bank of India", VoiceEntry.transferSource("from SBI to HDFC", listOf("HDFC Bank", "State Bank of India")) { it })
    }

    @Test
    fun `two accounts at the bank a transfer leaves are for the user to pick from`() {
        fun source(said: String, vararg accounts: String) =
            VoiceEntry.transferSource(said, accounts.toList(), { it.endsWith("card") }) { "HDFC Bank" }
        assertNull(source("from HDFC to HDFC", "HDFC Bank 1", "HDFC Bank 2"))
        assertEquals("HDFC Bank 1", source("from HDFC to SBI", "HDFC Bank card", "HDFC Bank 1"))
        assertEquals("HDFC Bank card", source("from HDFC card to SBI", "HDFC Bank card", "HDFC Bank 1"))
    }

    @Test
    fun `money sent to someone else is still a spend`() {
        fun type(said: String, vararg banks: String) = VoiceEntry.parse(said, categories, "JOD", today, banks = banks.toList())!!.type
        // A person who shares a bank's initials, and a bank named only as where it came from.
        assertEquals(TransactionType.EXPENSE, type("transferred 500 to Bob", "Bank of Baroda"))
        assertEquals(TransactionType.EXPENSE, type("transferred 500 to Sam from HDFC bank", "HDFC Bank"))
        assertEquals(TransactionType.EXPENSE, entry("transferred 500 to Sam").type)
        assertEquals(TransactionType.EXPENSE, entry("sent 500 to my brother").type)
        assertEquals(TransactionType.EXPENSE, entry("Transferred 500 from HDFC to Sam").type)
        // A bank named bare counts only when the user has an account there.
        assertEquals(TransactionType.EXPENSE, entry("transferred 500 from HDFC to SBI").type)
        assertEquals(
            TransactionType.TRANSFER,
            VoiceEntry.parse("transferred 500 from HDFC to SBI", categories, "JOD", today, banks = listOf("SBI"))!!.type
        )
    }

    @Test
    fun `a bare weekday is not dated today, it goes to the model`() {
        assertNull(parse("taxi 30 monday"))
        assertNull(parse("تاكسي ٣٠ يوم الاثنين"))
        assertTrue(VoiceEntry.needsModel("taxi 30 monday"))
        // Not a weekday on its own word: still today.
        assertEquals(today, entry("200 lunch cash").date)
    }

    @Test
    fun `a named currency and day are taken out of the merchant`() {
        val e = entry("spent 45 dollars on coffee yesterday", base = "INR")
        assertEquals(0, e.amount.compareTo(BigDecimal(45)))
        assertEquals("USD", e.currency)
        assertEquals("coffee", e.merchant)
        assertEquals("Food & Dining", e.category)
        assertEquals(today.minusDays(1), e.date)
    }

    @Test
    fun `arabic with arabic-indic digits`() {
        val e = entry("دفعت ٥٠ ريال قهوة", base = "SAR")
        assertEquals(0, e.amount.compareTo(BigDecimal(50)))
        assertEquals("SAR", e.currency)
        assertEquals(TransactionType.EXPENSE, e.type)
        assertEquals("قهوة", e.merchant)
        assertEquals("Food & Dining", e.category)

        val groceries = entry("١٬٢٥٠ بقالة")
        assertEquals(0, groceries.amount.compareTo(BigDecimal(1250)))
        assertEquals("Groceries", groceries.category)
    }

    @Test
    fun `a category's own label in the user's language picks it`() {
        val e = entry("٢٠ نقل", label = { if (it == "Transportation") "نقل" else it })
        assertEquals("Transportation", e.category)
    }

    @Test
    fun `arabic words with the article or a preposition on them still find the category`() {
        assertEquals("Food & Dining", entry("دفعت ٥٠ ريال على القهوة").category)
        assertEquals("Transportation", entry("٣٠ بالتاكسي").category)
        assertEquals("Groceries", entry("٢٠٠ للبقالة").category)
        // Said bare, the label with "the" on it.
        assertEquals("Transportation", entry("٢٠ نقل", label = { if (it == "Transportation") "النقل" else it }).category)
    }

    @Test
    fun `arabic spellings meet across hamza and ta marbuta`() {
        val withRent = categories + CategoryEntity(id = 7, name = "Rent", color = "#000")
        val label = { name: String -> if (name == "Rent") "إيجار" else name }
        assertEquals("Rent", VoiceEntry.parse("ايجار ٥٠٠", withRent, "JOD", today, label)?.category)
        assertEquals("Food & Dining", entry("٢٠ قهوه").category)
        assertEquals("Transportation", entry("٢٠ أوبر").category)
    }

    @Test
    fun `money in is income`() {
        val salary = entry("received 5000 salary")
        assertEquals(TransactionType.INCOME, salary.type)
        assertEquals("salary", salary.merchant)
        assertEquals("Salary", salary.category)

        assertEquals(TransactionType.INCOME, entry("استلمت راتب ٣٠٠٠").type)
        // "Got paid", spoken.
        assertEquals(TransactionType.INCOME, entry("قبضت ٥٠٠ من الشغل").type)
        // Said in Arabic with the app in English: "راتب" is salary.
        assertEquals("Salary", entry("قبضت ٥٠٠ ريال راتب").category)
        assertEquals("Salary", entry("استلمت الراتب ٣٠٠٠").category)
        assertEquals(TransactionType.INCOME, entry("تقاضيت ٢٠٠٠ راتب").type)
        // A meal said alongside is an expense word, not the income's category.
        assertEquals("Salary", entry("قبضت الراتب ٣٠٠٠ بعد الغداء").category)
    }

    @Test
    fun `a day's count is not a second amount`() {
        val e = entry("taxi 30 3 days ago")
        assertEquals(0, e.amount.compareTo(BigDecimal(30)))
        assertEquals("taxi", e.merchant)
        assertEquals("Transportation", e.category)
        assertEquals(today.minusDays(3), e.date)
    }

    @Test
    fun `scale words count`() {
        assertEquals(0, entry("15k rent").amount.compareTo(BigDecimal(15_000)))
    }

    @Test
    fun `words no rule knows leave the category to the user`() {
        val e = entry("200 something")
        assertEquals("something", e.merchant)
        assertNull(e.category)
        assertNull(entry("500").category)
    }

    @Test
    fun `questions are not entries`() {
        assertNull(parse("how much did I spend on lunch"))
        assertNull(parse("what did I spend 200 on"))
        assertNull(parse("lunch 200?"))
        assertNull(parse("كم صرفت على الأكل"))
        assertNull(parse("هل دفعت ٢٠٠ للإيجار"))
        assertNull(parse("صرفت ٢٠٠ على الأكل؟"))
    }

    @Test
    fun `a question after a lead-in word is still for Chat`() {
        assertTrue(VoiceEntry.asksOrPlans("okay how much did I spend this month"))
        assertTrue(VoiceEntry.asksOrPlans("hey what's my balance"))
        assertTrue(VoiceEntry.asksOrPlans("so, show my spending"))
        assertTrue(VoiceEntry.asksOrPlans("طيب كم صرفت هذا الشهر"))
        assertNull(parse("okay how much is 200"))
        // Not a question word: "so" leads into a spend.
        assertFalse(VoiceEntry.asksOrPlans("so lunch 20"))
        assertFalse(VoiceEntry.asksOrPlans("okay"))
    }

    @Test
    fun `plans are not entries`() {
        assertNull(parse("I will pay 500 rent tomorrow"))
        assertNull(parse("بكرة رح ادفع ١٠٠"))
    }

    @Test
    fun `a day still to come is a plan, for Chat`() {
        listOf(
            "rent 500 in two days", "rent 500 in 3 days", "gym 40 in a week", "netflix 15 in a couple of days",
            "rent 500 next friday", "rent 500 next month", "dinner 30 later today", "rent 500 tomorrow",
            "قهوة ٢٠٠ بعد يومين", "ايجار ٥٠٠ بعد ٣ أيام", "ايجار ٥٠٠ بعد أسبوع", "قهوة ٢٠ غداً", "قهوة ٢٠ بكره",
            "ايجار ٥٠٠ الأسبوع الجاي", "ايجار ٥٠٠ الشهر القادم",
        ).forEach {
            assertTrue(it, VoiceEntry.asksOrPlans(it))
            assertNull(it, parse(it))
        }
    }

    @Test
    fun `a day gone by is still an entry`() {
        assertEquals(today.minusDays(1), entry("lunch 20 yesterday").date)
        assertEquals(today.minusDays(3), entry("taxi 30 3 days ago").date)
        assertEquals(today.minusDays(2), entry("قهوة ٢٠٠ قبل يومين").date)
        assertEquals(today.minusDays(1), entry("قهوة ٢٠ أمس").date)
        assertEquals(today.minusDays(3), entry("تاكسي ٣٠ قبل ٣ أيام").date)
        // "بعد" with no span after it: after lunch, not a day to come.
        assertFalse(VoiceEntry.asksOrPlans("قبضت الراتب ٣٠٠٠ بعد الغداء"))
        // Bare "غدا" is lunch, spoken.
        assertEquals("Food & Dining", entry("٢٠ غدا").category)
    }

    @Test
    fun `two amounts are not one entry`() {
        assertNull(parse("lunch 200 and taxi 50"))
        assertNull(parse("غداء ٢٠٠ وتاكسي ٥٠"))
    }

    @Test
    fun `no amount, or a day it can't count, is not an entry`() {
        assertNull(parse("lunch"))
        assertNull(parse(""))
        assertNull(parse("taxi 30 last monday"))
        assertNull(parse("taxi 30 400 days ago"))
        assertNull(parse("taxi 30 60 weeks ago"))
        assertNull(parse("lunch 20 yesterday and today"))
    }
}
