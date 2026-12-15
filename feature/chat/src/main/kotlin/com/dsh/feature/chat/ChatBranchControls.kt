package com.dsh.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs

/**
 * Компактный переключатель веток `< 1 / 3 >` прямо под сообщением с касанием >= 40 dp.
 */
@Composable
fun ChatBranchControls(
    branchIndex: Int,
    siblingCount: Int,
    onPrevBranch: () -> Unit,
    onNextBranch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (siblingCount <= 1) return
    val c = Dsh.colors
    val safeIndex = branchIndex.coerceIn(0, siblingCount - 1)
    val canPrev = safeIndex > 0
    val canNext = safeIndex < siblingCount - 1
    Row(
        modifier = modifier
            .padding(top = 2.dp, bottom = 6.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(c.low)
            .border(1.dp, c.line, RoundedCornerShape(18.dp))
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        BranchArrowButton(
            icon = DshGlyphs.Left,
            description = stringResource(R.string.w6_branch_prev),
            enabled = canPrev,
            onClick = onPrevBranch,
        )
        Text(
            text = stringResource(R.string.w6_branch_counter, safeIndex + 1, siblingCount),
            style = ckBody(12.5.sp, 16.sp, FontWeight.Medium),
            color = c.soft,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        BranchArrowButton(
            icon = DshGlyphs.Right,
            description = stringResource(R.string.w6_branch_next),
            enabled = canNext,
            onClick = onNextBranch,
        )
    }
}

@Composable
private fun BranchArrowButton(
    icon: ImageVector,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val c = Dsh.colors
    Box(
        modifier = Modifier
            .size(40.dp)
            .heightIn(min = 40.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .graphicsLayer { alpha = if (enabled) 1f else 0.35f }
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = c.ink, modifier = Modifier.size(16.dp))
    }
}
