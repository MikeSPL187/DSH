package com.dsh

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dsh.core.data.DshRepository
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshDialog
import com.dsh.core.designsystem.DshDialogButton
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.model.AccountBonusInfo
import kotlinx.coroutines.launch

/**
 * Непоказанные бонусы аккаунта (`account/getUnnotifiedBonuses`, макет `64-3`).
 */
@Composable
fun AccountBonusHost(
    repository: DshRepository,
    hostId: String,
    hostBound: Boolean,
) {
    var accountId by remember { mutableStateOf<String?>(null) }
    var bonuses by remember { mutableStateOf<List<AccountBonusInfo>>(emptyList()) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(hostId, hostBound) {
        if (!hostBound) return@LaunchedEffect
        val result = runCatching { repository.account.fetchUnnotifiedBonuses(hostId) }.getOrNull()
        if (result != null) {
            accountId = result.first
            bonuses = result.second
        }
    }
    if (bonuses.isEmpty()) return
    val latestHostId by rememberUpdatedState(hostId)
    fun acknowledge() {
        val id = accountId
        val pending = bonuses
        val targetHostId = latestHostId
        bonuses = emptyList()
        if (id != null) {
            scope.launch {
                pending.forEach { bonus -> runCatching { repository.account.ackBonusNotified(targetHostId, id, bonus.orderId) } }
            }
        }
    }
    AccountBonusDialogContent(
        bonuses = bonuses,
        onAcknowledge = { acknowledge() },
    )
}

/** Stateless лист бонусов аккаунта (`64-3`) для прод-вызова и UI-тестов. */
@Composable
internal fun AccountBonusDialogContent(
    bonuses: List<AccountBonusInfo>,
    onAcknowledge: () -> Unit,
) {
    val c = Dsh.colors
    DshDialog(
        onDismiss = onAcknowledge,
        title = stringResource(R.string.account_bonus_title),
        closeLabel = stringResource(R.string.account_bonus_ok),
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DshCircleBadge(size = 48.dp, bg = c.blueSoft, ink = c.accent) {
                    Icon(DshGlyphs.Gift, contentDescription = null, modifier = Modifier.size(22.dp))
                }
                bonuses.forEach { bonus ->
                    DshBox {
                        Text(
                            text = bonus.title ?: bonus.message,
                            style = Dsh.type.itemTitle,
                            color = c.ink,
                            textAlign = TextAlign.Start,
                        )
                        if (!bonus.title.isNullOrBlank() && bonus.message.isNotBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = bonus.message,
                                style = Dsh.type.body,
                                color = c.soft,
                            )
                        }
                    }
                }
            }
        },
        footer = {
            DshDialogButton(
                text = stringResource(R.string.account_bonus_ok),
                primary = true,
                enabled = true,
                onClick = onAcknowledge,
            )
        },
    )
}
