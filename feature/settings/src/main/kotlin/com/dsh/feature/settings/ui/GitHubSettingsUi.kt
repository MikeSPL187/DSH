package com.dsh.feature.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.FsView
import com.dsh.core.designsystem.kit.Gl
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.designsystem.kit.StRow
import com.dsh.core.designsystem.kit.SubNote
import com.dsh.core.designsystem.kit.body
import com.dsh.feature.settings.R

/** Аккаунт GitHub в «Настройках»: логин (null — не вошли) и когда вошли. Токен сюда не попадает никогда. */
@Immutable
data class GitHubUi(val login: String? = null, val signedAt: String? = null)

/** Страница «GitHub» (`37-3`, `74-1..74-4`) в Дизайн-системе 2.0. */
@Composable
internal fun GitHubPage(ui: GitHubUi, onSignIn: () -> Unit, onSignOut: () -> Unit) {
    val c = Dsh.colors
    FsView {
        val login = ui.login
        if (login == null) {
            DshBox(padding = 20.dp) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DshCircleBadge(size = 48.dp, bg = c.blueSoft, ink = c.accent) {
                        Icon(DshGlyphs.Git, null, modifier = Modifier.size(22.dp))
                    }
                    Text(
                        text = stringResource(R.string.st_gh_title),
                        style = Dsh.type.itemTitle,
                        color = c.ink,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = stringResource(R.string.st_gh_why),
                        style = Dsh.type.callout,
                        color = c.soft,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.widthIn(max = 300.dp).padding(bottom = 8.dp),
                    )
                    KBtn(
                        text = stringResource(R.string.st_gh_sign_in),
                        onClick = onSignIn,
                        modifier = Modifier.fillMaxWidth(),
                        kind = BtnKind.Primary,
                    )
                }
            }
            SubNote(stringResource(R.string.st_gh_how), top = 10.dp)
        } else {
            Gl {
                row {
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = DshSpace.rowMin).padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        DshCircleBadge(size = 42.dp, bg = c.primaryBtn, ink = Color.White) {
                            Text(
                                text = login.take(1).uppercase().ifEmpty { "G" },
                                style = body(16.sp, 20.sp, FontWeight.SemiBold),
                                color = Color.White,
                            )
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = if (login.isEmpty()) stringResource(R.string.st_gh_signed_unknown) else "@$login",
                                style = Dsh.type.itemTitle,
                                color = c.ink,
                            )
                            ui.signedAt?.let {
                                Text(stringResource(R.string.st_gh_since, it), style = Dsh.type.footnote, color = c.muted)
                            }
                        }
                    }
                }
                row {
                    StRow(
                        title = stringResource(R.string.st_gh_access),
                        icon = DshGlyphs.Lock,
                        value = stringResource(R.string.st_gh_access_repo),
                    )
                }
            }
            SubNote(stringResource(R.string.st_gh_revoke))
            Gl(Modifier.padding(top = 16.dp)) {
                row {
                    StRow(
                        title = stringResource(R.string.st_gh_sign_out),
                        icon = DshGlyphs.LogOut,
                        titleColor = c.danger,
                        onClick = onSignOut,
                    )
                }
            }
        }
    }
}
