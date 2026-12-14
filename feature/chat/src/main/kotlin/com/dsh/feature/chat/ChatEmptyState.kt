package com.dsh.feature.chat

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshSpinner

/** Пустое состояние чата: экран приветствия новой сессии или индикатор создания сессии. */
@Composable
internal fun ChatEmptyState(
    isSending: Boolean,
    homeScroll: ScrollState,
    threadTop: Dp,
    threadBottom: Dp,
    userName: String?,
    resume: ChatResume?,
    onResume: (ChatResume) -> Unit,
    onCardPrompt: (String) -> Unit,
    isCodingMode: Boolean = true,
    isIncognito: Boolean = false,
) {
    if (!isSending) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(homeScroll)
                .padding(start = 20.dp, end = 20.dp, top = threadTop, bottom = threadBottom),
        ) {
            ChatHome(
                name = userName,
                resume = resume,
                onResume = onResume,
                onCard = onCardPrompt,
                isCodingMode = isCodingMode,
                isIncognito = isIncognito,
            )
        }
    } else {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                DshSpinner(Dsh.colors.accent, 22.dp)
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    stringResource(R.string.chat_creating_session),
                    style = ckBody(13.5.sp, 18.sp),
                    color = Dsh.colors.t3,
                )
            }
        }
    }
}
