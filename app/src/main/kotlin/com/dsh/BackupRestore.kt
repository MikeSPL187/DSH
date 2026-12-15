package com.dsh

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshDialog
import com.dsh.core.designsystem.DshDialogButton
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshRow2
import com.dsh.runtime.host.BackupSigner
import com.dsh.runtime.host.RestorePlan
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/**
 * Подпись резервной копии ключом HMAC-SHA256 этого телефона (G-05). Ключ живёт в Android Keystore
 * и не покидает устройство: копия с другого телефона или изменённая копия подпись не пройдёт.
 */
internal object KeystoreBackupSigner : BackupSigner {
    private const val ALIAS = "dsh_backup_hmac"

    override fun sign(data: ByteArray): ByteArray? = runCatching {
        Mac.getInstance("HmacSHA256").apply { init(key()) }.doFinal(data)
    }.getOrNull()

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN).build())
        return gen.generateKey()
    }
}

/**
 * «Восстановить из копии?» (`03-4`, `66-4`): сколько файлов добавится и заменится,
 * для чужой или перезаписывающей копии — явное предупреждение `.note.w`.
 */
@Composable
internal fun RestoreConfirmDialog(plan: RestorePlan, onConfirm: () -> Unit, onCancel: () -> Unit) {
    val c = Dsh.colors
    val newCount = (plan.files.size - plan.replaced.size).coerceAtLeast(0)
    val replacedCount = plan.replaced.size
    DshDialog(
        onDismiss = onCancel,
        title = stringResource(if (plan.trusted) R.string.restore_confirm_title else R.string.restore_foreign_title),
        closeLabel = stringResource(R.string.restore_cancel),
        description = if (plan.trusted) stringResource(R.string.restore_confirm_desc) else null,
        content = {
            DshBox {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
                        Icon(DshGlyphs.Archive, contentDescription = null, modifier = Modifier.size(20.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = Dsh.type.itemTitle,
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(R.string.restore_files, plan.files.size, replacedCount),
                            style = Dsh.type.footnote,
                            color = c.muted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (!plan.trusted || replacedCount > 0) {
                Spacer(Modifier.height(10.dp))
                DshNote(
                    text = stringResource(
                        if (!plan.trusted) R.string.restore_foreign_desc else R.string.restore_overwrite_warn,
                    ),
                    kind = DshNoteKind.Warn,
                )
            }
            Spacer(Modifier.height(10.dp))
            DshFlatRows {
                row {
                    DshRow2(
                        title = stringResource(R.string.restore_new_files),
                        icon = DshGlyphs.FilePlus,
                        trailingText = newCount.toString(),
                        dense = true,
                    )
                }
                row {
                    DshRow2(
                        title = stringResource(R.string.restore_replaced_files),
                        icon = DshGlyphs.FilePen,
                        trailingText = replacedCount.toString(),
                        trailingColor = if (replacedCount > 0) c.warn else c.muted,
                        dense = true,
                    )
                }
            }
            if (plan.files.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                plan.files.take(6).forEach { path ->
                    Text(
                        text = path,
                        style = Dsh.type.code,
                        color = if (path in plan.replaced) c.ink else c.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 2.dp),
                    )
                }
                if (plan.files.size > 6) {
                    Text(
                        text = stringResource(R.string.restore_more, plan.files.size - 6),
                        style = Dsh.type.footnote,
                        color = c.muted,
                        modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp),
                    )
                }
            }
        },
        footer = {
            DshDialogButton(stringResource(R.string.restore_cancel), primary = false, enabled = true, onClick = onCancel)
            DshDialogButton(
                stringResource(R.string.restore_apply),
                primary = true,
                enabled = true,
                onClick = onConfirm,
                danger = !plan.trusted || replacedCount > 0,
            )
        },
    )
}
