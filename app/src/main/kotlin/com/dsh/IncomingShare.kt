package com.dsh

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.io.File

/**
 * Что пришло в DSH снаружи: «Поделиться → DSH» из другого приложения, виджет, Quick Settings Tile,
 * системное меню `ACTION_PROCESS_TEXT` или ярлык на иконке.
 */
data class Incoming(
    val target: Target,
    val text: String? = null,
    val files: List<File> = emptyList(),
    val skipped: List<String> = emptyList(),
) {
    enum class Target { NEW_CHAT, TERMINAL, FILES, VOICE, CAMERA, INCOGNITO, CODE, DEVTOOLS_CONTEXT }
}

object IncomingShare {
    private val queueLock = Any()
    val pendingQueue = kotlinx.coroutines.flow.MutableStateFlow<List<Incoming>>(emptyList())
    val pending = kotlinx.coroutines.flow.MutableStateFlow<Incoming?>(null)

    /** Поставить входящую передачу в буферизованную очередь без потери параллельных «Поделиться» (DSH-139). */
    fun enqueue(item: Incoming) = synchronized(queueLock) {
        pendingQueue.value = pendingQueue.value + item
        pending.value = item
    }

    /** Извлечь обработанный элемент из очереди, сохранив остальные ожидающие передачи (DSH-139). */
    fun consume(item: Incoming) = synchronized(queueLock) {
        val current = pendingQueue.value
        val idx = current.indexOfFirst { it === item }.takeIf { it >= 0 } ?: current.indexOf(item)
        val remaining = if (idx >= 0) current.toMutableList().apply { removeAt(idx) } else current
        pendingQueue.value = remaining
        pending.value = when {
            remaining.isNotEmpty() -> remaining.first()
            pending.value === item || pending.value == item -> null
            else -> pending.value
        }
    }

    fun clearAll() = synchronized(queueLock) {
        pendingQueue.value = emptyList()
        pending.value = null
    }

    /** Действия ярлыков, виджета и QS Tile. */
    const val ACTION_NEW_CHAT = "app.dsh.action.NEW_CHAT"
    const val ACTION_TERMINAL = "app.dsh.action.TERMINAL"
    const val ACTION_FILES = "app.dsh.action.FILES"
    const val ACTION_VOICE = "app.dsh.action.VOICE"
    const val ACTION_CAMERA = "app.dsh.action.CAMERA"
    const val ACTION_INCOGNITO = "app.dsh.action.INCOGNITO"
    const val ACTION_CODE = "app.dsh.action.CODE"
    const val ACTION_DEVTOOLS_CONTEXT = "app.dsh.action.DEVTOOLS_CONTEXT"
    const val EXTRA_INTERNAL_TOKEN = "app.dsh.extra.INTERNAL_TOKEN"
    const val MAX_INCOMING_TEXT_CHARS = 32_000

    /** Больше — не копируем (телефон не должен забиться одним «поделиться»). */
    const val MAX_FILE_BYTES = 250L shl 20
    private const val MAX_FILES = 20
    private const val IPC_PREFS = "dsh_internal_ipc"
    private const val KEY_IPC_TOKEN = "shortcut_token"

    /** Криптостойкий токен приложения для защиты внутренних Intent-действий (голос/инкогнито/код/DevTools) от подмены. */
    @Synchronized
    fun internalToken(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(IPC_PREFS, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_IPC_TOKEN, null)?.takeIf { it.isNotBlank() }
        if (existing != null) return existing
        val bytes = ByteArray(24).also { java.security.SecureRandom().nextBytes(it) }
        val generated = bytes.joinToString("") { "%02x".format(it) }
        prefs.edit().putString(KEY_IPC_TOKEN, generated).commit()
        return generated
    }

    private fun hasTrustedInternalToken(context: Context?, intent: Intent?): Boolean {
        if (context == null || intent == null) return false
        val expected = internalToken(context).toByteArray(Charsets.UTF_8)
        val candidate = intent.getStringExtra(EXTRA_INTERNAL_TOKEN)?.toByteArray(Charsets.UTF_8) ?: return false
        return java.security.MessageDigest.isEqual(expected, candidate)
    }

    /** Ярлык или действие виджета/плитки/ACTION_PROCESS_TEXT из [intent] → в ожидание; true — обработано. */
    fun fromShortcut(intent: Intent?, context: Context? = null): Boolean {
        val action = intent?.action
        if (action == Intent.ACTION_PROCESS_TEXT) {
            val processText = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)
                ?.toString()
                ?.trim()
                ?.take(MAX_INCOMING_TEXT_CHARS)
                ?.takeIf { it.isNotBlank() }
            if (processText != null) {
                enqueue(Incoming(Incoming.Target.NEW_CHAT, text = processText))
                return true
            }
            return false
        }
        val privileged = action == ACTION_VOICE ||
            action == ACTION_CAMERA ||
            action == ACTION_INCOGNITO ||
            action == ACTION_CODE ||
            action == ACTION_DEVTOOLS_CONTEXT
        if (privileged && !hasTrustedInternalToken(context, intent)) {
            return false
        }
        val target = when (action) {
            ACTION_NEW_CHAT -> Incoming.Target.NEW_CHAT
            ACTION_TERMINAL -> Incoming.Target.TERMINAL
            ACTION_FILES -> Incoming.Target.FILES
            ACTION_VOICE -> Incoming.Target.VOICE
            ACTION_CAMERA -> Incoming.Target.CAMERA
            ACTION_INCOGNITO -> Incoming.Target.INCOGNITO
            ACTION_CODE -> Incoming.Target.CODE
            ACTION_DEVTOOLS_CONTEXT -> Incoming.Target.DEVTOOLS_CONTEXT
            else -> return false
        }
        val extraText = intent?.getStringExtra(Intent.EXTRA_TEXT)
            ?.take(MAX_INCOMING_TEXT_CHARS)
            ?.takeIf { it.isNotBlank() }
        val current = pending.value
        if (extraText != null || current == null || current.target != target || (current.text.isNullOrBlank() && current.files.isEmpty())) {
            enqueue(Incoming(target, text = extraText))
        }
        return true
    }

    /** Папка, куда «Поделиться» копирует файлы до переноса в проект. */
    fun inbox(context: Context): File = File(context.cacheDir, "incoming")

    /**
     * Разобрать ACTION_SEND / SEND_MULTIPLE: текст (тема + текст), файлы — копией в [inbox] с исходными именами,
     * пока у DSH есть право их читать. Возвращает null, если в намерении ничего полезного нет.
     */
    fun fromSend(context: Context, intent: Intent): Incoming? {
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty().take(MAX_INCOMING_TEXT_CHARS)
        val body = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim().orEmpty().take(MAX_INCOMING_TEXT_CHARS)
        val text = sharedText(subject, body)?.take(MAX_INCOMING_TEXT_CHARS)
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(streamOf(intent))
            Intent.ACTION_SEND_MULTIPLE -> streamsOf(intent)
            else -> emptyList()
        }
        val dir = inbox(context).apply { mkdirs() }
        val files = ArrayList<File>()
        val skipped = ArrayList<String>()
        for (uri in uris.take(MAX_FILES)) {
            val (name, size) = AttachmentImporter.meta(context, uri) ?: ("file-${System.currentTimeMillis()}" to 0L)
            if (size > MAX_FILE_BYTES) { skipped += name; continue }
            val target = uniqueIn(dir, safeAttachmentName(name))
            val ok = runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    target.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > MAX_FILE_BYTES) error("too big")
                            out.write(buf, 0, n)
                        }
                    }
                } ?: error("no stream")
            }.isSuccess
            if (ok) files += target else { target.delete(); skipped += name }
        }
        skipped += uris.drop(MAX_FILES).map { it.lastPathSegment ?: "file" }
        if (text == null && files.isEmpty() && skipped.isEmpty()) return null
        return Incoming(Incoming.Target.NEW_CHAT, text, files, skipped)
    }

    /** Тема и текст без повторов: ссылка из браузера часто приходит и темой (заголовок), и текстом. */
    internal fun sharedText(subject: String, body: String): String? = when {
        body.isEmpty() && subject.isEmpty() -> null
        body.isEmpty() -> subject
        subject.isEmpty() || body.contains(subject) -> body
        else -> "$subject\n$body"
    }

    @Suppress("DEPRECATION")
    private fun streamOf(intent: Intent): Uri? =
        if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else intent.getParcelableExtra(Intent.EXTRA_STREAM)

    @Suppress("DEPRECATION")
    private fun streamsOf(intent: Intent): List<Uri> =
        (if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) else intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)).orEmpty()

    private fun uniqueIn(dir: File, name: String): File {
        dir.mkdirs()
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "").let { if (it.isEmpty() || it == name) "" else ".$it" }
        var i = 0
        while (i < 10_000) {
            val candidate = File(dir, if (i == 0) name else "$base-$i$ext")
            try {
                java.nio.file.Files.createFile(candidate.toPath())
                return candidate
            } catch (_: java.nio.file.FileAlreadyExistsException) {
                i++
            }
        }
        val fallback = File(dir, "$base-${System.nanoTime()}$ext")
        java.nio.file.Files.createFile(fallback.toPath())
        return fallback
    }

    /** Ярлыки на иконке: новая сессия, терминал, файлы (динамические — работают и в debug-сборке). */
    fun publishShortcuts(context: Context) = runCatching {
        val token = internalToken(context)
        fun shortcut(id: String, action: String, label: Int, icon: Int) =
            androidx.core.content.pm.ShortcutInfoCompat.Builder(context, id)
                .setShortLabel(context.getString(label))
                .setIcon(androidx.core.graphics.drawable.IconCompat.createWithResource(context, icon))
                .setIntent(
                    Intent(context, MainActivity::class.java)
                        .setAction(action)
                        .putExtra(EXTRA_INTERNAL_TOKEN, token)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                )
                .build()
        androidx.core.content.pm.ShortcutManagerCompat.setDynamicShortcuts(
            context,
            listOf(
                shortcut("new", ACTION_NEW_CHAT, R.string.shortcut_new_chat, R.drawable.ic_shortcut_new),
                shortcut("terminal", ACTION_TERMINAL, R.string.shortcut_terminal, R.drawable.ic_shortcut_terminal),
                shortcut("files", ACTION_FILES, R.string.shortcut_files, R.drawable.ic_shortcut_files),
            ),
        )
    }
}

/**
 * Приём «Поделиться → DSH»: без интерфейса, копирует присланное (право читать есть только сейчас),
 * кладёт в [IncomingShare.pending] и открывает главный экран — новая сессия с вложениями и текстом в поле.
 */
class ShareActivity : androidx.activity.ComponentActivity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        // Защита от повторного импорта файлов при пересоздании Activity (DSH-140).
        if (savedInstanceState != null) {
            finish()
            return
        }
        val intent = intent
        Thread {
            val incoming = runCatching { IncomingShare.fromSend(applicationContext, intent) }.getOrNull()
            runOnUiThread {
                if (incoming != null) IncomingShare.enqueue(incoming)
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                )
                finish()
            }
        }.start()
    }
}
