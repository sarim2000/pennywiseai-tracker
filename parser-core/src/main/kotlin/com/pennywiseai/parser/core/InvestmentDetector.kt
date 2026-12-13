package com.pennywiseai.parser.core

/**
 * Detects investment transactions (mutual funds, SIPs, stockbrokers, clearing corporations,
 * depositories, bonds/gold, and investment NACH/ACH/ECS mandates) using word-boundary matching.
 */
object InvestmentDetector {

    private val INVESTMENT_PATTERNS = listOf(
        // Clearing corporations & clearing systems
        "indian clearing corporation",
        "indian clearing corp",
        "nse clearing",
        "clearing corporation",
        "iccl",
        "nsccl",
        "nach",
        "ach",
        "ecs",

        // Investment platforms & brokers
        "coin by zerodha",
        "angel broking",
        "angel one",
        "icici securities",
        "icici direct",
        "hdfc securities",
        "kotak securities",
        "motilal oswal",
        "paytm money",
        "axis direct",
        "sbi securities",
        "indmoney",
        "ind money",
        "prudent corporate advisory",
        "groww",
        "zerodha",
        "upstox",
        "kite",
        "kuvera",
        "etmoney",
        "smallcase",
        "5paisa",
        "sharekhan",
        "edelweiss",
        "kfintech",
        "cams",

        // Investment instruments & depositories
        "mutual fund",
        "digital gold",
        "sovereign gold",
        "stockbroker",
        "demat",
        "folio",
        "elss",
        "sip",
        "ipo",
        "nse",
        "bse",
        "cdsl",
        "nsdl"
    ).map { keyword ->
        Regex("""\b${Regex.escape(keyword)}\b""", RegexOption.IGNORE_CASE)
    }

    fun isInvestmentText(vararg textParts: String?): Boolean {
        return textParts.any { part ->
            !part.isNullOrBlank() && INVESTMENT_PATTERNS.any { pattern -> pattern.containsMatchIn(part) }
        }
    }
}
