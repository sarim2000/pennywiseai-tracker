package com.pennywiseai.tracker.presentation.common

import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test

class SmsReportUrlBuilderTest {
    @Test
    fun `an email is never put in the link`() {
        val form = "https://github.com/sarim2000/pennywiseai-tracker/issues/new?template=bank_support_request.yml"
        assertEquals(form, SmsReportUrlBuilder.buildUrl(mockk(), "Rs.42 debited", "HDFC EMAIL"))
        assertEquals(form, SmsReportUrlBuilder.buildUrl(mockk(), "Rs.42 debited", "alerts@bank.example"))
    }

    @Test
    fun `a transaction without a message sends nothing about it`() {
        assertEquals("https://github.com/sarim2000/pennywiseai-tracker/issues/new/choose", SmsReportUrlBuilder.buildUrl(mockk(), null, null))
    }
}
