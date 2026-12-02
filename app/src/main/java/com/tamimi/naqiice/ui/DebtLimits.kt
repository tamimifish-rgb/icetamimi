package com.tamimi.naqiice.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.tamimi.naqiice.core.boughtBlockIce
import com.tamimi.naqiice.core.debtCeiling
import com.tamimi.naqiice.core.isBlockIce
import com.tamimi.naqiice.core.num
import com.tamimi.naqiice.core.str

/** A customer's debt ceiling, and whether the lower block-ice ceiling applies. */
class DebtRule(val ceiling: Double, val blockIce: Boolean)

/**
 * Each customer's debt ceiling, from what the phone knows: his own credit limit, else 30,000 if he
 * has bought block ice (last year's history or this campaign), else 100,000.
 */
@Composable
fun rememberDebtRules(): (String) -> DebtRule {
    val repo = LocalRepo.current
    val snap by repo.snapshot.collectAsState()
    val history by repo.customerProducts.collectAsState()
    return remember(snap, history) {
        val blockIds = snap.variants.filter(::isBlockIce).mapNotNull { it.str("id") }.toSet()
        val sales = snap.day.sales
        val rule = { id: String ->
            val blockIce = boughtBlockIce(id, history, sales, blockIds)
            DebtRule(debtCeiling(snap.customer(id)?.num("credit_limit") ?: 0.0, blockIce), blockIce)
        }
        rule
    }
}
