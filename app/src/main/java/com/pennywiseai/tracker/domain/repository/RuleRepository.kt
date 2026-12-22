package com.pennywiseai.tracker.domain.repository

import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.domain.model.rule.RuleApplication
import com.pennywiseai.tracker.domain.model.rule.TransactionRule
import kotlinx.coroutines.flow.Flow

interface RuleRepository {
    fun getAllRules(): Flow<List<TransactionRule>>
    suspend fun getActiveRules(): List<TransactionRule>
    suspend fun getActiveRulesByType(type: TransactionType): List<TransactionRule>
    suspend fun getActiveRulesByTypes(types: List<TransactionType>): List<TransactionRule>
    suspend fun getRuleById(ruleId: String): TransactionRule?
    suspend fun insertRule(rule: TransactionRule)

    /**
     * Inserts [rules] as one unit. Room runs a list insert in a single
     * transaction, so a failure part-way through can't leave an imported rule
     * set half-persisted.
     */
    suspend fun insertRules(rules: List<TransactionRule>)
    suspend fun updateRule(rule: TransactionRule)
    /** Rewrites rules that name category [oldName] to use [newName] (category rename). */
    suspend fun renameCategory(oldName: String, newName: String)
    suspend fun deleteRule(ruleId: String)
    suspend fun deleteAllRules()
    suspend fun setRuleActive(ruleId: String, isActive: Boolean)
    suspend fun updateRulePriority(ruleId: String, priority: Int)

    suspend fun saveRuleApplication(application: RuleApplication)
    suspend fun saveRuleApplications(applications: List<RuleApplication>)
    suspend fun getRuleApplicationsForTransaction(transactionId: String): List<RuleApplication>
    fun getRuleApplicationsForRule(ruleId: String): Flow<List<RuleApplication>>
    suspend fun getRuleApplicationCount(ruleId: String): Int
    /** Names of the rules that ran on this transaction. */
    fun observeRuleNamesForTransaction(transactionId: Long): Flow<List<String>>
    suspend fun deleteRuleApplicationsForTransaction(transactionId: String)
}
