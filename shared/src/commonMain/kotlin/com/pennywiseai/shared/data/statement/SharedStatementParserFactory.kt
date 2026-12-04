package com.pennywiseai.shared.data.statement

object SharedStatementParserFactory {
    private val parsers: List<SharedStatementParser> = listOf(
        IciciSharedStatementParser(),
        PaytmSharedStatementParser(),
        GPaySharedStatementParser(),
        PhonePeSharedStatementParser(),
        SliceSharedStatementParser()
    )

    fun getParser(text: String): SharedStatementParser? = parsers.firstOrNull { it.canHandle(text) }
}
