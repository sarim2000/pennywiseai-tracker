package com.pennywiseai.tracker.presentation.common

import android.content.Context
import com.pennywiseai.tracker.core.Constants
import com.pennywiseai.tracker.data.email.BankEmailSenders
import com.pennywiseai.tracker.utils.DeviceEncryption
import java.net.URLEncoder

object SmsReportUrlBuilder {
    /**
     * Our report page with the message filled in, or an empty GitHub form when it came from the
     * user's email or there is no message (a row may be a copy of an email's): nothing read from
     * Gmail is ever sent to our server.
     */
    fun buildUrl(context: Context, smsBody: String?, smsSender: String?): String {
        if (BankEmailSenders.isEmailSender(smsSender)) return Constants.Links.BANK_REQUEST_URL
        if (smsBody == null) return Constants.Links.NEW_ISSUE_URL
        val encodedMessage = URLEncoder.encode(smsBody, "UTF-8")
        val encodedSender = URLEncoder.encode(smsSender ?: "", "UTF-8")
        val encryptedDeviceData = DeviceEncryption.encryptDeviceData(context)
        val encodedDeviceData = if (encryptedDeviceData != null) {
            URLEncoder.encode(encryptedDeviceData, "UTF-8")
        } else ""
        return "${Constants.Links.WEB_PARSER_URL}/#message=$encodedMessage&sender=$encodedSender&device=$encodedDeviceData&autoparse=true"
    }
}
