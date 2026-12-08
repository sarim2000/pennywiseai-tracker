package com.pennywiseai.shared.data.statement

interface SharedStatementParser {
    fun canHandle(text: String): Boolean
    fun parse(text: String): List<SharedParsedStatementTransaction>

    /** Number of transaction entries discernible in the document, including incomplete entries. */
    fun recognizedRows(text: String, parsedCount: Int): Int = parsedCount
}
