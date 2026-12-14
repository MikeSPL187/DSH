package com.dsh.tile

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.dsh.AppLanguage
import com.dsh.IncomingShare
import com.dsh.MainActivity
import com.dsh.R

/**
 * Плитка Quick Settings для мгновенного 1-тап запуска быстрого чата DSH из шторки Android.
 * На Android 14+ (API 34) использует обязательную перегрузку с [PendingIntent].
 */
class DshQuickTileService : TileService() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.let { tile ->
            tile.state = Tile.STATE_ACTIVE
            tile.label = getString(R.string.tile_quick_chat_label)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = getString(R.string.tile_quick_chat_sub)
            }
            tile.updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        unlockAndRun {
            val launchIntent = Intent(this, MainActivity::class.java).apply {
                action = IncomingShare.ACTION_NEW_CHAT
                putExtra(IncomingShare.EXTRA_INTERNAL_TOKEN, IncomingShare.internalToken(this@DshQuickTileService))
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pending = PendingIntent.getActivity(
                    this,
                    REQUEST_CODE_TILE,
                    launchIntent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                startActivityAndCollapse(pending)
            } else {
                startActivityAndCollapseLegacy(launchIntent)
            }
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun startActivityAndCollapseLegacy(launchIntent: Intent) {
        startActivityAndCollapse(launchIntent)
    }

    private companion object {
        const val REQUEST_CODE_TILE = 6010
    }
}
