package com.pennywiseai.tracker.data.service

import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.ToolProvider
import com.google.ai.edge.litertlm.tool

/**
 * Tools offered to the on-device model in Chat (#170/#767). The runtime only
 * uses these for their schema: conversations are created with
 * automaticToolCalling = false, so nothing here ever executes — the app
 * intercepts the call and asks the user before writing anything.
 *
 * Written as JSON, not as `@Tool` methods: the runtime finds those by reflection, and R8
 * removed them from release builds as unused, so the model never heard of them.
 */
object PennyWiseTools {
    const val COMPARE_SPENDING = "compare_spending"
    const val ADD_TRANSACTIONS = "add_transactions"
    const val QUERY_SPENDING = "query_spending"
    const val PLANNING_STATUS = "planning_status"
    const val DELETE_TRANSACTION = "delete_transaction"
    const val UPDATE_TRANSACTION = "update_transaction"

    /** Everything Chat offers, in the order the model reads it. */
    fun all(): List<ToolProvider> = (listOf(AddTransactionsTool()) + others).map(::tool)

    /** Every tool but [AddTransactionsTool]. */
    internal val others: List<OpenApiTool> = listOf(
        SchemaTool(
            """
            {"name":"compare_spending","description":"Compare the user's spending so far this month with last month, or this week with last week. The app works out the figures.","parameters":{"type":"object","properties":{
            "period":{"type":"string","description":"month or week"},
            "category":{"type":"string","description":"One of the known category names, or empty for all spending"}
            },"required":["period","category"]}}
            """.trimIndent()
        ),
        SchemaTool(
            """
            {"name":"delete_transaction","description":"Delete a transaction the user recorded earlier, e.g. 'delete the starbucks coffee from yesterday'.","parameters":{"type":"object","properties":{
            "merchant":{"type":"string","description":"Merchant, shop or description words the user used to identify it"},
            "amount":{"type":"number","description":"Amount if the user mentioned one, else 0"},
            "days_ago":{"type":"integer","description":"How many days ago: 0 for today, 1 for yesterday, -1 if not mentioned"}
            },"required":["merchant","amount","days_ago"]}}
            """.trimIndent()
        ),
        SchemaTool(
            """
            {"name":"planning_status","description":"Look up the user's plans: how much is left of their budgets, or the bills due this week and any overdue.","parameters":{"type":"object","properties":{
            "kind":{"type":"string","description":"budget or bills"}
            },"required":["kind"]}}
            """.trimIndent()
        ),
        SchemaTool(
            """
            {"name":"query_spending","description":"Look up how much the user spent or received: a total, or the biggest categories, merchants or accounts. The app works out the figures.","parameters":{"type":"object","properties":{
            "period":{"type":"string","description":"this_month, last_month, this_week, last_week, today, yesterday, a month as YYYY-MM or a year as YYYY; empty for this month"},
            "from":{"type":"string","description":"First day as YYYY-MM-DD only when the user gave dates, else empty"},
            "to":{"type":"string","description":"Last day as YYYY-MM-DD, or empty for today"},
            "category":{"type":"string","description":"One of the known category names, or empty for all spending"},
            "merchant":{"type":"string","description":"Merchant or shop name the user asked about, or empty"},
            "group_by":{"type":"string","description":"none for a total, or category, merchant or account for the biggest ones"}
            },"required":["period","from","to","category","merchant","group_by"]}}
            """.trimIndent()
        ),
        SchemaTool(
            """
            {"name":"update_transaction","description":"Change the category or merchant name of a transaction the user recorded earlier, e.g. 'the uber yesterday was actually Transportation'.","parameters":{"type":"object","properties":{
            "merchant":{"type":"string","description":"Merchant, shop or description words the user used to identify it"},
            "amount":{"type":"number","description":"Amount if the user mentioned one, else 0"},
            "days_ago":{"type":"integer","description":"How many days ago: 0 for today, 1 for yesterday, -1 if not mentioned"},
            "new_category":{"type":"string","description":"The new category, or empty to keep it"},
            "new_merchant":{"type":"string","description":"The new merchant name, or empty to keep it"}
            },"required":["merchant","amount","days_ago","new_category","new_merchant"]}}
            """.trimIndent()
        )
    )
}

/** A tool the model only reads. */
private class SchemaTool(private val description: String) : OpenApiTool {
    override fun getToolDescriptionJsonString() = description

    override fun execute(paramsJsonString: String) = ""
}

/**
 * One call with every transaction of a message. Qwen2.5 merges amounts far less often this way
 * than with one call per transaction, and the array needs a hand-written schema. Never executed,
 * like the tools above.
 */
class AddTransactionsTool : OpenApiTool {
    override fun getToolDescriptionJsonString() = """
        {"name":"${PennyWiseTools.ADD_TRANSACTIONS}","description":"Record the transactions the user is telling you about: money they spent, paid, bought, or received.","parameters":{"type":"object","properties":{"items":{"type":"array","items":{"type":"object","properties":{
        "amount":{"type":"number","description":"Amount of money as a number, without currency symbol"},
        "merchant":{"type":"string","description":"The shop, service or person the money went to or came from. Never a bank or card."},
        "category":{"type":"string","description":"One of the known category names"},
        "type":{"type":"string","description":"EXPENSE for money spent or paid (the usual case), INCOME only for money received such as salary, refund or cashback"},
        "account":{"type":"string","description":"The bank, card or cash the user mentioned, or empty if not mentioned"},
        "currency":{"type":"string","description":"ISO currency code if the user named a currency, e.g. USD, or empty if not mentioned"},
        "days_ago":{"type":"integer","description":"How many days ago: 0 for today or if not mentioned, 1 for yesterday"}
        },"required":["amount","merchant","category","type","account","currency","days_ago"]}}},"required":["items"]}}
    """.trimIndent()

    override fun execute(paramsJsonString: String) = ""
}
