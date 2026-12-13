package com.dsh

import android.os.Build
import android.os.Bundle
import android.os.Trace
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dsh.core.data.StreamingTextBuffer
import com.dsh.core.designsystem.DshTheme
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.MessageRole
import com.dsh.feature.chat.ModernChatScreen
import com.dsh.feature.files.FilesScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/** Synthetic keyless workloads. This Activity exists only in the isolated benchmark APK. */
class PerformanceFixtureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scenario = intent.getStringExtra("scenario") ?: "chat"
        val count = intent.getIntExtra("count", 1000).coerceIn(100, 10_000)
        val deferMount = intent.getBooleanExtra("deferMount", false)
        val deferStart = intent.getBooleanExtra("deferStart", false)
        setContent {
            DshTheme {
                when (scenario) {
                    "files" -> {
                        val root = remember { File(cacheDir, "benchmark-files-$count") }
                        var ready by remember { mutableStateOf(false) }
                        var mounted by remember { mutableStateOf(!deferMount) }
                        LaunchedEffect(root, count) {
                            withContext(Dispatchers.IO) {
                                ensureExactBenchmarkFolders(root, count)
                            }
                            ready = true
                        }
                        if (ready && mounted) {
                            DisposableEffect(root, count) {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                    Trace.beginAsyncSection(TRACE_FILES_OPEN, TRACE_COOKIE_FILES)
                                }
                                onDispose {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                        Trace.endAsyncSection(TRACE_FILES_OPEN, TRACE_COOKIE_FILES)
                                    }
                                }
                            }
                            // K2 Compose Compiler запрещает @Composable внутри try/finally:
                            // ограничиваем beginSection/endSection без try-блока (async-секция уже в DisposableEffect).
                            Trace.beginSection(TRACE_FILES_OPEN)
                            FilesScreen(
                                root = root,
                                rootLabel = "Benchmark ($count)",
                                refreshKey = 0,
                                git = null,
                                onClose = { finish() },
                                onAttach = {},
                                onAsk = {},
                                onReview = {},
                                commitMessage = null,
                                onShare = {},
                                onImport = {},
                                onToast = {},
                            )
                            Trace.endSection()
                        } else if (ready) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Button(onClick = { mounted = true }) {
                                    Text(ACTION_OPEN_BENCHMARK_DIR)
                                }
                            }
                        }
                    }
                    "stream_buffered" -> {
                        val messages = remember { syntheticChatMessages() }
                        val scope = rememberCoroutineScope()
                        val buffer = remember(scope) { StreamingTextBuffer(scope) }
                        var started by remember { mutableStateOf(!deferStart) }
                        var finished by remember { mutableStateOf(false) }
                        LaunchedEffect(started) {
                            if (!started) return@LaunchedEffect
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                Trace.beginAsyncSection(TRACE_STREAM_BUFFERED, TRACE_COOKIE_STREAM)
                            }
                            try {
                                repeat(2000) { idx ->
                                    buffer.append(" streaming-$idx", baseline = false)
                                    if (idx % 4 == 3) delay(4)
                                }
                                buffer.flushNow()
                                finished = true
                            } finally {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                    Trace.endAsyncSection(TRACE_STREAM_BUFFERED, TRACE_COOKIE_STREAM)
                                }
                            }
                        }
                        Box(Modifier.fillMaxSize()) {
                            ModernChatScreen(
                                messages = messages,
                                onSendMessage = {},
                                streamingTextFlow = buffer.snapshots,
                                isThinking = started && !finished,
                            )
                            if (!started) {
                                Button(
                                    onClick = { started = true },
                                    modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(16.dp),
                                ) {
                                    Text(ACTION_START_STREAM)
                                }
                            }
                        }
                    }
                    else -> {
                        val messages = remember { syntheticChatMessages() }
                        var stream by remember { mutableStateOf("") }
                        LaunchedEffect(scenario) {
                            if (scenario == "stream") repeat(2000) {
                                delay(16)
                                stream += " streaming-$it"
                            }
                        }
                        ModernChatScreen(
                            messages = messages,
                            onSendMessage = {},
                            streamingText = stream,
                            isThinking = scenario == "stream",
                        )
                    }
                }
            }
        }
    }

    private fun syntheticChatMessages(): List<ChatMessage> = List(400) { index ->
        ChatMessage(
            "fixture",
            "fixture",
            "m$index",
            if (index % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT,
            if (index % 2 == 0) {
                "Question $index"
            } else {
                "answer-$index\n\n" + "A paragraph of synthetic text for scrolling. ".repeat(12) +
                    "\n\n```python\nprint('benchmark')\n```"
            },
            seq = index.toLong(),
            createdAt = index.toLong(),
        )
    }

    private fun ensureExactBenchmarkFolders(root: File, count: Int) {
        Trace.beginSection("DSH.Files.prepareFixture")
        try {
            val expected = HashSet<String>(count * 2).apply {
                for (index in 0 until count) {
                    add("folder-%05d".format(Locale.ROOT, index))
                }
            }
            if (matchesExactFolders(root, expected)) return
            if (root.exists()) {
                check(root.deleteRecursively()) { "Failed to clean benchmark fixture dir: $root" }
            }
            check(root.mkdirs() || root.isDirectory) { "Failed to create benchmark root dir: $root" }
            for (index in 0 until count) {
                val dir = File(root, "folder-%05d".format(Locale.ROOT, index))
                check(dir.mkdir() || dir.isDirectory) { "Failed to create benchmark folder: $dir" }
            }
            check(matchesExactFolders(root, expected)) {
                "Benchmark fixture directory verification failed for exact count=$count in $root"
            }
        } finally {
            Trace.endSection()
        }
    }

    private fun matchesExactFolders(root: File, expected: Set<String>): Boolean {
        if (!root.isDirectory) return false
        val children = root.listFiles() ?: return false
        if (children.size != expected.size) return false
        val seen = HashSet<String>(expected.size * 2)
        for (child in children) {
            if (!child.isDirectory) return false
            val name = child.name
            if (name !in expected || !seen.add(name)) return false
        }
        return seen.size == expected.size
    }

    companion object {
        const val ACTION_OPEN_BENCHMARK_DIR = "Open benchmark directory"
        const val ACTION_START_STREAM = "Start stream"
        private const val TRACE_FILES_OPEN = "DSH.Files.openDir"
        private const val TRACE_STREAM_BUFFERED = "DSH.Chat.streamBuffered"
        private const val TRACE_COOKIE_FILES = 6601
        private const val TRACE_COOKIE_STREAM = 6602
    }
}
