package com.pennywiseai.parser.core.email

import com.pennywiseai.parser.core.email.impl.HdfcEmailParser

data class SupportedEmailBankInfo(
    val bankName: String,
    val senderFilters: List<String>,
    val alertTypes: List<String>
)

/**
 * Central registry of all available [EmailParser] implementations.
 */
object EmailParserRegistry {

    private val parsers: List<EmailParser> = listOf(
        HdfcEmailParser()
    )

    fun getAllParsers(): List<EmailParser> = parsers

    fun getSupportedBankInfos(): List<SupportedEmailBankInfo> =
        parsers.map {
            SupportedEmailBankInfo(
                bankName = it.getBankName(),
                senderFilters = it.getSupportedSenderFilters(),
                alertTypes = it.getSupportedAlertTypes()
            )
        }

    fun getSupportedSenderFilters(): List<String> =
        parsers.flatMap { it.getSupportedSenderFilters() }
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()
}
