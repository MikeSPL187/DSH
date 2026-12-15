package com.dsh.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.unit.dp

/**
 * Иконки Дизайн-системы DSH 2.0 — полный набор Lucide (сетка 24 dp, контур 1,75 dp,
 * скруглённые концы и углы) и 7-лепестковый векторный логотип DSH (`viewBox 0 0 40 40`).
 * Сгенерировано из `docs/design/DSH2.html` скриптом `docs/design/tools/glyphs.py`, руками не править.
 */
object DshGlyphs {
    private class P(val d: String, val fill: Boolean, val stroke: Boolean, val width: Float?)

    private val cache = HashMap<String, ImageVector>()

    /** 7-лепестковый логотип DSH 2.0 (`viewBox 0 0 40 40`, контур 1,85). */
    val Dsh: ImageVector by lazy {
        ImageVector.Builder(
            name = "dsh-logo-2",
            defaultWidth = 40.dp,
            defaultHeight = 40.dp,
            viewportWidth = 40f,
            viewportHeight = 40f,
        ).apply {
            for ((deg, pathData) in logoPetals) {
                group(rotate = deg, pivotX = 20f, pivotY = 20f) {
                    addPath(
                        pathData = addPathNodes(pathData),
                        fill = null,
                        stroke = SolidColor(Color.Black),
                        strokeLineWidth = 1.85f,
                        strokeLineCap = StrokeCap.Round,
                        strokeLineJoin = StrokeJoin.Round,
                    )
                }
            }
        }.build()
    }

    /** Символ Lucide [name] с толщиной контура [stroke] (по умолчанию 1,75 dp). */
    fun get(name: String, stroke: Float = 1.75f): ImageVector = synchronized(cache) {
        if (name == "dsh") return@synchronized Dsh
        val resolved = if (parts.containsKey(name)) name else "info"
        cache.getOrPut("$resolved@$stroke") {
            val b = ImageVector.Builder(
                name = "dsh-$resolved",
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f,
            )
            for (p in parts.getValue(resolved)) {
                b.addPath(
                    pathData = addPathNodes(p.d),
                    fill = if (p.fill) SolidColor(Color.Black) else null,
                    stroke = if (p.stroke) SolidColor(Color.Black) else null,
                    strokeLineWidth = p.width ?: stroke,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
            b.build()
        }
    }

    /** Мелкая иконка (15–16 dp): чуть более плотная линия для читаемости. */
    fun xs(name: String): ImageVector = get(name, 2f)

    val Menu: ImageVector get() = get("menu")
    val New: ImageVector get() = get("new")
    val Plus: ImageVector get() = get("plus")
    val Mic: ImageVector get() = get("mic")
    val Up: ImageVector get() = get("up")
    val Stop: ImageVector get() = get("stop")
    val Folder: ImageVector get() = get("folder")
    val Term: ImageVector get() = get("term")
    val Tasks: ImageVector get() = get("tasks")
    val Chev: ImageVector get() = get("chev")
    val Right: ImageVector get() = get("right")
    val Search: ImageVector get() = get("search")
    val File: ImageVector get() = get("file")
    val Check: ImageVector get() = get("check")
    val Pause: ImageVector get() = get("pause")
    val X: ImageVector get() = get("x")
    val Alert: ImageVector get() = get("alert")
    val Copy: ImageVector get() = get("copy")
    val Redo: ImageVector get() = get("redo")
    val Share: ImageVector get() = get("share")
    val Bug: ImageVector get() = get("bug")
    val Code: ImageVector get() = get("code")
    val Book: ImageVector get() = get("book")
    val Flow: ImageVector get() = get("flow")
    val Camera: ImageVector get() = get("camera")
    val Image: ImageVector get() = get("image")
    val At: ImageVector get() = get("at")
    val Spark: ImageVector get() = get("spark")
    val Shield: ImageVector get() = get("shield")
    val Trash: ImageVector get() = get("trash")
    val Puzzle: ImageVector get() = get("puzzle")
    val Clock: ImageVector get() = get("clock")
    val Gear: ImageVector get() = get("gear")
    val Play: ImageVector get() = get("play")
    val Sliders: ImageVector get() = get("sliders")
    val Cpu: ImageVector get() = get("cpu")
    val Updown: ImageVector get() = get("updown")
    val Left: ImageVector get() = get("left")
    val More: ImageVector get() = get("more")
    val Arrow: ImageVector get() = get("arrow")
    val Text: ImageVector get() = get("text")
    val Mem: ImageVector get() = get("mem")
    val Pin: ImageVector get() = get("pin")
    val Link: ImageVector get() = get("link")
    val Globe: ImageVector get() = get("globe")
    val Lock: ImageVector get() = get("lock")
    val Key: ImageVector get() = get("key")
    val Bell: ImageVector get() = get("bell")
    val Speaker: ImageVector get() = get("speaker")
    val Down: ImageVector get() = get("down")
    val Box: ImageVector get() = get("box")
    val Git: ImageVector get() = get("git")
    val Msg: ImageVector get() = get("msg")
    val Undo: ImageVector get() = get("undo")
    val Pencil: ImageVector get() = get("pencil")
    val Bolt: ImageVector get() = get("bolt")
    val Sun: ImageVector get() = get("sun")
    val Moon: ImageVector get() = get("moon")
    val Phone: ImageVector get() = get("phone")
    val Server: ImageVector get() = get("server")
    val Hdd2: ImageVector get() = get("hdd2")
    val Info: ImageVector get() = get("info")
    val Eye: ImageVector get() = get("eye")
    val LayoutGrid: ImageVector get() = get("layout-grid")
    val Chats: ImageVector get() = get("chats")
    val MsgSquare: ImageVector get() = get("msg-square")
    val ArrowUpRight: ImageVector get() = get("arrow-up-right")
    val ArrowDown: ImageVector get() = get("arrow-down")
    val ChevronLeft: ImageVector get() = get("chevron-left")
    val ChevronUp: ImageVector get() = get("chevron-up")
    val Minus: ImageVector get() = get("minus")
    val Waveform: ImageVector get() = get("waveform")
    val Bookmark: ImageVector get() = get("bookmark")
    val BookmarkCheck: ImageVector get() = get("bookmark-check")
    val User: ImageVector get() = get("user")
    val Users: ImageVector get() = get("users")
    val Contrast: ImageVector get() = get("contrast")
    val Minimize: ImageVector get() = get("minimize")
    val Maximize: ImageVector get() = get("maximize")
    val LogOut: ImageVector get() = get("log-out")
    val Plug: ImageVector get() = get("plug")
    val Power: ImageVector get() = get("power")
    val Wrench: ImageVector get() = get("wrench")
    val GitPullRequest: ImageVector get() = get("git-pull-request")
    val GitCompare: ImageVector get() = get("git-compare")
    val GitCommit: ImageVector get() = get("git-commit")
    val GitFork: ImageVector get() = get("git-fork")
    val GitMerge: ImageVector get() = get("git-merge")
    val EyeOff: ImageVector get() = get("eye-off")
    val FileCode: ImageVector get() = get("file-code")
    val FileText: ImageVector get() = get("file-text")
    val FilePlus: ImageVector get() = get("file-plus")
    val FilePen: ImageVector get() = get("file-pen")
    val FileDiff: ImageVector get() = get("file-diff")
    val FolderOpen: ImageVector get() = get("folder-open")
    val FolderPlus: ImageVector get() = get("folder-plus")
    val FolderGit: ImageVector get() = get("folder-git")
    val ListEnd: ImageVector get() = get("list-end")
    val CornerDownLeft: ImageVector get() = get("corner-down-left")
    val Upload: ImageVector get() = get("upload")
    val Archive: ImageVector get() = get("archive")
    val Star: ImageVector get() = get("star")
    val ThumbsUp: ImageVector get() = get("thumbs-up")
    val ThumbsDown: ImageVector get() = get("thumbs-down")
    val Wifi: ImageVector get() = get("wifi")
    val WifiOff: ImageVector get() = get("wifi-off")
    val Layers: ImageVector get() = get("layers")
    val PanelLeft: ImageVector get() = get("panel-left")
    val LayoutPanel: ImageVector get() = get("layout-panel")
    val Wallet: ImageVector get() = get("wallet")
    val Activity: ImageVector get() = get("activity")
    val Refresh: ImageVector get() = get("refresh")
    val CircleCheck: ImageVector get() = get("circle-check")
    val CircleAlert: ImageVector get() = get("circle-alert")
    val CircleX: ImageVector get() = get("circle-x")
    val HelpCircle: ImageVector get() = get("help-circle")
    val ExternalLink: ImageVector get() = get("external-link")
    val Keyboard: ImageVector get() = get("keyboard")
    val Vibrate: ImageVector get() = get("vibrate")
    val Move: ImageVector get() = get("move")
    val Split: ImageVector get() = get("split")
    val ShieldCheck: ImageVector get() = get("shield-check")
    val ShieldAlert: ImageVector get() = get("shield-alert")
    val ShieldOff: ImageVector get() = get("shield-off")
    val Tag: ImageVector get() = get("tag")
    val Table: ImageVector get() = get("table")
    val BarChart: ImageVector get() = get("bar-chart")
    val Fingerprint: ImageVector get() = get("fingerprint")
    val History: ImageVector get() = get("history")
    val Filter: ImageVector get() = get("filter")
    val Palette: ImageVector get() = get("palette")
    val Monitor: ImageVector get() = get("monitor")
    val Laptop: ImageVector get() = get("laptop")
    val Bot: ImageVector get() = get("bot")
    val Paperclip: ImageVector get() = get("paperclip")
    val Webhook: ImageVector get() = get("webhook")
    val Save: ImageVector get() = get("save")
    val Clipboard: ImageVector get() = get("clipboard")
    val BellOff: ImageVector get() = get("bell-off")
    val CheckCheck: ImageVector get() = get("check-check")
    val Incognito: ImageVector get() = get("incognito")
    val Loader: ImageVector get() = get("loader")
    val MicOff: ImageVector get() = get("mic-off")
    val TerminalPrompt: ImageVector get() = get("terminal-prompt")
    val Languages: ImageVector get() = get("languages")
    val HardDrive: ImageVector get() = get("hard-drive")
    val Repeat: ImageVector get() = get("repeat")
    val Timer: ImageVector get() = get("timer")
    val Cloud: ImageVector get() = get("cloud")
    val ZoomIn: ImageVector get() = get("zoom-in")
    val ZoomOut: ImageVector get() = get("zoom-out")
    val Orbit: ImageVector get() = get("orbit")
    val SquareCheck: ImageVector get() = get("square-check")
    val List: ImageVector get() = get("list")
    val Gift: ImageVector get() = get("gift")
    val FileStack: ImageVector get() = get("file-stack")
    val Redo2: ImageVector get() = get("redo-2")
    val SquareCode: ImageVector get() = get("square-code")
    val Slash: ImageVector get() = get("slash")

    private val logoPetals: List<Pair<Float, String>> = listOf(
        -11f to "M7 4 C 47 1 47 39 7 36Z",
        -7f to "M8.35 5.38 C 44.3 1 44.3 39 8.35 34.62Z",
        -3f to "M9.7 6.76 C 41.6 1 41.6 39 9.7 33.24Z",
        1f to "M11.05 8.14 C 38.9 1 38.9 39 11.05 31.86Z",
        5f to "M12.4 9.52 C 36.2 1 36.2 39 12.4 30.48Z",
        9f to "M13.75 10.899999999999999 C 33.5 1 33.5 39 13.75 29.1Z",
        13f to "M15.100000000000001 12.28 C 30.799999999999997 1 30.799999999999997 39 15.100000000000001 27.72Z",
    )

    private val parts: Map<String, List<P>> = mapOf(
        "menu" to listOf(P("M21 5H3", false, true, null), P("M15 12H3", false, true, null), P("M17 19H3", false, true, null)),
        "new" to listOf(P("M12 3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-7", false, true, null), P("M18.375 2.625a1 1 0 0 1 3 3l-9.013 9.014a2 2 0 0 1-.853.505l-2.873.84a.5.5 0 0 1-.62-.62l.84-2.873a2 2 0 0 1 .506-.852z", false, true, null)),
        "plus" to listOf(P("M5 12h14", false, true, null), P("M12 5v14", false, true, null)),
        "mic" to listOf(P("M12 19v3", false, true, null), P("M19 10v2a7 7 0 0 1-14 0v-2", false, true, null), P("M12,2h0a3,3 0 0 1 3,3v7a3,3 0 0 1 -3,3h0a3,3 0 0 1 -3,-3v-7a3,3 0 0 1 3,-3Z", false, true, null)),
        "up" to listOf(P("m5 12 7-7 7 7", false, true, null), P("M12 19V5", false, true, null)),
        "stop" to listOf(P("M5,3h14a2,2 0 0 1 2,2v14a2,2 0 0 1 -2,2h-14a2,2 0 0 1 -2,-2v-14a2,2 0 0 1 2,-2Z", false, true, null)),
        "folder" to listOf(P("M20 20a2 2 0 0 0 2-2V8a2 2 0 0 0-2-2h-7.9a2 2 0 0 1-1.69-.9L9.6 3.9A2 2 0 0 0 7.93 3H4a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2Z", false, true, null)),
        "term" to listOf(P("m7 11 2-2-2-2", false, true, null), P("M11 13h4", false, true, null), P("M5,3h14a2,2 0 0 1 2,2v14a2,2 0 0 1 -2,2h-14a2,2 0 0 1 -2,-2v-14a2,2 0 0 1 2,-2Z", false, true, null)),
        "tasks" to listOf(P("M13 5h8", false, true, null), P("M13 12h8", false, true, null), P("M13 19h8", false, true, null), P("m3 17 2 2 4-4", false, true, null), P("m3 7 2 2 4-4", false, true, null)),
        "chev" to listOf(P("m6 9 6 6 6-6", false, true, null)),
        "right" to listOf(P("m9 18 6-6-6-6", false, true, null)),
        "search" to listOf(P("m21 21-4.34-4.34", false, true, null), P("M3,11a8,8 0 1,0 16,0a8,8 0 1,0 -16,0Z", false, true, null)),
        "file" to listOf(P("M6 22a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h8a2.4 2.4 0 0 1 1.704.706l3.588 3.588A2.4 2.4 0 0 1 20 8v12a2 2 0 0 1-2 2z", false, true, null), P("M14 2v5a1 1 0 0 0 1 1h5", false, true, null)),
        "check" to listOf(P("M20 6 9 17l-5-5", false, true, null)),
        "pause" to listOf(P("M15,3h3a1,1 0 0 1 1,1v16a1,1 0 0 1 -1,1h-3a1,1 0 0 1 -1,-1v-16a1,1 0 0 1 1,-1Z", false, true, null), P("M6,3h3a1,1 0 0 1 1,1v16a1,1 0 0 1 -1,1h-3a1,1 0 0 1 -1,-1v-16a1,1 0 0 1 1,-1Z", false, true, null)),
        "x" to listOf(P("M18 6 6 18", false, true, null), P("m6 6 12 12", false, true, null)),
        "alert" to listOf(P("m21.73 18-8-14a2 2 0 0 0-3.48 0l-8 14A2 2 0 0 0 4 21h16a2 2 0 0 0 1.73-3", false, true, null), P("M12 9v4", false, true, null), P("M12 17h.01", false, true, null)),
        "copy" to listOf(P("M10,8h10a2,2 0 0 1 2,2v10a2,2 0 0 1 -2,2h-10a2,2 0 0 1 -2,-2v-10a2,2 0 0 1 2,-2Z", false, true, null), P("M4 16c-1.1 0-2-.9-2-2V4c0-1.1.9-2 2-2h10c1.1 0 2 .9 2 2", false, true, null)),
        "redo" to listOf(P("M21 12a9 9 0 1 1-9-9c2.52 0 4.93 1 6.74 2.74L21 8", false, true, null), P("M21 3v5h-5", false, true, null)),
        "share" to listOf(P("M15,5a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null), P("M3,12a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null), P("M15,19a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null), P("M8.59,13.51L15.42,17.49", false, true, null), P("M15.41,6.51L8.59,10.49", false, true, null)),
        "bug" to listOf(P("M12 20v-9", false, true, null), P("M14 7a4 4 0 0 1 4 4v3a6 6 0 0 1-12 0v-3a4 4 0 0 1 4-4z", false, true, null), P("M14.12 3.88 16 2", false, true, null), P("M21 21a4 4 0 0 0-3.81-4", false, true, null), P("M21 5a4 4 0 0 1-3.55 3.97", false, true, null), P("M22 13h-4", false, true, null), P("M3 21a4 4 0 0 1 3.81-4", false, true, null), P("M3 5a4 4 0 0 0 3.55 3.97", false, true, null), P("M6 13H2", false, true, null), P("m8 2 1.88 1.88", false, true, null), P("M9 7.13V6a3 3 0 1 1 6 0v1.13", false, true, null)),
        "code" to listOf(P("m18 16 4-4-4-4", false, true, null), P("m6 8-4 4 4 4", false, true, null), P("m14.5 4-5 16", false, true, null)),
        "book" to listOf(P("M12 7v14", false, true, null), P("M3 18a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1h5a4 4 0 0 1 4 4 4 4 0 0 1 4-4h5a1 1 0 0 1 1 1v13a1 1 0 0 1-1 1h-6a3 3 0 0 0-3 3 3 3 0 0 0-3-3z", false, true, null)),
        "flow" to listOf(P("M5,3h4a2,2 0 0 1 2,2v4a2,2 0 0 1 -2,2h-4a2,2 0 0 1 -2,-2v-4a2,2 0 0 1 2,-2Z", false, true, null), P("M7 11v4a2 2 0 0 0 2 2h4", false, true, null), P("M15,13h4a2,2 0 0 1 2,2v4a2,2 0 0 1 -2,2h-4a2,2 0 0 1 -2,-2v-4a2,2 0 0 1 2,-2Z", false, true, null)),
        "camera" to listOf(P("M13.997 4a2 2 0 0 1 1.76 1.05l.486.9A2 2 0 0 0 18.003 7H20a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V9a2 2 0 0 1 2-2h1.997a2 2 0 0 0 1.759-1.048l.489-.904A2 2 0 0 1 10.004 4z", false, true, null), P("M9,13a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null)),
        "image" to listOf(P("M5,3h14a2,2 0 0 1 2,2v14a2,2 0 0 1 -2,2h-14a2,2 0 0 1 -2,-2v-14a2,2 0 0 1 2,-2Z", false, true, null), P("M7,9a2,2 0 1,0 4,0a2,2 0 1,0 -4,0Z", false, true, null), P("m21 15-3.086-3.086a2 2 0 0 0-2.828 0L6 21", false, true, null)),
        "at" to listOf(P("M8,12a4,4 0 1,0 8,0a4,4 0 1,0 -8,0Z", false, true, null), P("M16 8v5a3 3 0 0 0 6 0v-1a10 10 0 1 0-4 8", false, true, null)),
        "spark" to listOf(P("M11.017 2.814a1 1 0 0 1 1.966 0l1.051 5.558a2 2 0 0 0 1.594 1.594l5.558 1.051a1 1 0 0 1 0 1.966l-5.558 1.051a2 2 0 0 0-1.594 1.594l-1.051 5.558a1 1 0 0 1-1.966 0l-1.051-5.558a2 2 0 0 0-1.594-1.594l-5.558-1.051a1 1 0 0 1 0-1.966l5.558-1.051a2 2 0 0 0 1.594-1.594z", false, true, null), P("M20 2v4", false, true, null), P("M22 4h-4", false, true, null), P("M2,20a2,2 0 1,0 4,0a2,2 0 1,0 -4,0Z", false, true, null)),
        "shield" to listOf(P("M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z", false, true, null)),
        "trash" to listOf(P("M10 11v6", false, true, null), P("M14 11v6", false, true, null), P("M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6", false, true, null), P("M3 6h18", false, true, null), P("M8 6V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2", false, true, null)),
        "puzzle" to listOf(P("M10 22V7a1 1 0 0 0-1-1H4a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-5a1 1 0 0 0-1-1H2", false, true, null), P("M15,2h6a1,1 0 0 1 1,1v6a1,1 0 0 1 -1,1h-6a1,1 0 0 1 -1,-1v-6a1,1 0 0 1 1,-1Z", false, true, null)),
        "clock" to listOf(P("M2,12a10,10 0 1,0 20,0a10,10 0 1,0 -20,0Z", false, true, null), P("M12 6v6l4 2", false, true, null)),
        "gear" to listOf(P("M14 17H5", false, true, null), P("M19 7h-9", false, true, null), P("M14,17a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null), P("M4,7a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null)),
        "play" to listOf(P("M5 5a2 2 0 0 1 3.008-1.728l11.997 6.998a2 2 0 0 1 .003 3.458l-12 7A2 2 0 0 1 5 19z", false, true, null)),
        "sliders" to listOf(P("M10 5H3", false, true, null), P("M12 19H3", false, true, null), P("M14 3v4", false, true, null), P("M16 17v4", false, true, null), P("M21 12h-9", false, true, null), P("M21 19h-5", false, true, null), P("M21 5h-7", false, true, null), P("M8 10v4", false, true, null), P("M8 12H3", false, true, null)),
        "cpu" to listOf(P("M12 20v2", false, true, null), P("M12 2v2", false, true, null), P("M17 20v2", false, true, null), P("M17 2v2", false, true, null), P("M2 12h2", false, true, null), P("M2 17h2", false, true, null), P("M2 7h2", false, true, null), P("M20 12h2", false, true, null), P("M20 17h2", false, true, null), P("M20 7h2", false, true, null), P("M7 20v2", false, true, null), P("M7 2v2", false, true, null), P("M6,4h12a2,2 0 0 1 2,2v12a2,2 0 0 1 -2,2h-12a2,2 0 0 1 -2,-2v-12a2,2 0 0 1 2,-2Z", false, true, null), P("M9,8h6a1,1 0 0 1 1,1v6a1,1 0 0 1 -1,1h-6a1,1 0 0 1 -1,-1v-6a1,1 0 0 1 1,-1Z", false, true, null)),
        "updown" to listOf(P("m21 16-4 4-4-4", false, true, null), P("M17 20V4", false, true, null), P("m3 8 4-4 4 4", false, true, null), P("M7 4v16", false, true, null)),
        "left" to listOf(P("m12 19-7-7 7-7", false, true, null), P("M19 12H5", false, true, null)),
        "more" to listOf(P("M11,12a1,1 0 1,0 2,0a1,1 0 1,0 -2,0Z", false, true, null), P("M18,12a1,1 0 1,0 2,0a1,1 0 1,0 -2,0Z", false, true, null), P("M4,12a1,1 0 1,0 2,0a1,1 0 1,0 -2,0Z", false, true, null)),
        "arrow" to listOf(P("M5 12h14", false, true, null), P("m12 5 7 7-7 7", false, true, null)),
        "text" to listOf(P("M12 4v16", false, true, null), P("M4 7V5a1 1 0 0 1 1-1h14a1 1 0 0 1 1 1v2", false, true, null), P("M9 20h6", false, true, null)),
        "mem" to listOf(P("M12 18V5", false, true, null), P("M15 13a4.17 4.17 0 0 1-3-4 4.17 4.17 0 0 1-3 4", false, true, null), P("M17.598 6.5A3 3 0 1 0 12 5a3 3 0 1 0-5.598 1.5", false, true, null), P("M17.997 5.125a4 4 0 0 1 2.526 5.77", false, true, null), P("M18 18a4 4 0 0 0 2-7.464", false, true, null), P("M19.967 17.483A4 4 0 1 1 12 18a4 4 0 1 1-7.967-.517", false, true, null), P("M6 18a4 4 0 0 1-2-7.464", false, true, null), P("M6.003 5.125a4 4 0 0 0-2.526 5.77", false, true, null)),
        "pin" to listOf(P("M12 17v5", false, true, null), P("M9 10.76a2 2 0 0 1-1.11 1.79l-1.78.9A2 2 0 0 0 5 15.24V16a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1v-.76a2 2 0 0 0-1.11-1.79l-1.78-.9A2 2 0 0 1 15 10.76V7a1 1 0 0 1 1-1 2 2 0 0 0 0-4H8a2 2 0 0 0 0 4 1 1 0 0 1 1 1z", false, true, null)),
        "link" to listOf(P("M10 13a5 5 0 0 0 7.54.54l3-3a5 5 0 0 0-7.07-7.07l-1.72 1.71", false, true, null), P("M14 11a5 5 0 0 0-7.54-.54l-3 3a5 5 0 0 0 7.07 7.07l1.71-1.71", false, true, null)),
        "globe" to listOf(P("M2,12a10,10 0 1,0 20,0a10,10 0 1,0 -20,0Z", false, true, null), P("M12 2a14.5 14.5 0 0 0 0 20 14.5 14.5 0 0 0 0-20", false, true, null), P("M2 12h20", false, true, null)),
        "lock" to listOf(P("M5,11h14a2,2 0 0 1 2,2v7a2,2 0 0 1 -2,2h-14a2,2 0 0 1 -2,-2v-7a2,2 0 0 1 2,-2Z", false, true, null), P("M7 11V7a5 5 0 0 1 10 0v4", false, true, null)),
        "key" to listOf(P("M2.586 17.414A2 2 0 0 0 2 18.828V21a1 1 0 0 0 1 1h3a1 1 0 0 0 1-1v-1a1 1 0 0 1 1-1h1a1 1 0 0 0 1-1v-1a1 1 0 0 1 1-1h.172a2 2 0 0 0 1.414-.586l.814-.814a6.5 6.5 0 1 0-4-4z", false, true, null), P("M16,7.5a0.5,0.5 0 1,0 1,0a0.5,0.5 0 1,0 -1,0Z", true, true, null)),
        "bell" to listOf(P("M10.268 21a2 2 0 0 0 3.464 0", false, true, null), P("M3.262 15.326A1 1 0 0 0 4 17h16a1 1 0 0 0 .74-1.673C19.41 13.956 18 12.499 18 8A6 6 0 0 0 6 8c0 4.499-1.411 5.956-2.738 7.326", false, true, null)),
        "speaker" to listOf(P("M11 4.702a.705.705 0 0 0-1.203-.498L6.413 7.587A1.4 1.4 0 0 1 5.416 8H3a1 1 0 0 0-1 1v6a1 1 0 0 0 1 1h2.416a1.4 1.4 0 0 1 .997.413l3.383 3.384A.705.705 0 0 0 11 19.298z", false, true, null), P("M16 9a5 5 0 0 1 0 6", false, true, null), P("M19.364 18.364a9 9 0 0 0 0-12.728", false, true, null)),
        "down" to listOf(P("M12 15V3", false, true, null), P("M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4", false, true, null), P("m7 10 5 5 5-5", false, true, null)),
        "box" to listOf(P("M11 21.73a2 2 0 0 0 2 0l7-4A2 2 0 0 0 21 16V8a2 2 0 0 0-1-1.73l-7-4a2 2 0 0 0-2 0l-7 4A2 2 0 0 0 3 8v8a2 2 0 0 0 1 1.73z", false, true, null), P("M12 22V12", false, true, null), P("M3.29,7L12,12L20.71,7", false, true, null), P("m7.5 4.27 9 5.15", false, true, null)),
        "git" to listOf(P("M15 6a9 9 0 0 0-9 9V3", false, true, null), P("M15,6a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null), P("M3,18a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null)),
        "msg" to listOf(P("M2.992 16.342a2 2 0 0 1 .094 1.167l-1.065 3.29a1 1 0 0 0 1.236 1.168l3.413-.998a2 2 0 0 1 1.099.092 10 10 0 1 0-4.777-4.719", false, true, null)),
        "undo" to listOf(P("M9 14 4 9l5-5", false, true, null), P("M4 9h10.5a5.5 5.5 0 0 1 5.5 5.5a5.5 5.5 0 0 1-5.5 5.5H11", false, true, null)),
        "pencil" to listOf(P("M21.174 6.812a1 1 0 0 0-3.986-3.987L3.842 16.174a2 2 0 0 0-.5.83l-1.321 4.352a.5.5 0 0 0 .623.622l4.353-1.32a2 2 0 0 0 .83-.497z", false, true, null), P("m15 5 4 4", false, true, null)),
        "bolt" to listOf(P("M4 14a1 1 0 0 1-.78-1.63l9.9-10.2a.5.5 0 0 1 .86.46l-1.92 6.02A1 1 0 0 0 13 10h7a1 1 0 0 1 .78 1.63l-9.9 10.2a.5.5 0 0 1-.86-.46l1.92-6.02A1 1 0 0 0 11 14z", false, true, null)),
        "sun" to listOf(P("M8,12a4,4 0 1,0 8,0a4,4 0 1,0 -8,0Z", false, true, null), P("M12 2v2", false, true, null), P("M12 20v2", false, true, null), P("m4.93 4.93 1.41 1.41", false, true, null), P("m17.66 17.66 1.41 1.41", false, true, null), P("M2 12h2", false, true, null), P("M20 12h2", false, true, null), P("m6.34 17.66-1.41 1.41", false, true, null), P("m19.07 4.93-1.41 1.41", false, true, null)),
        "moon" to listOf(P("M20.985 12.486a9 9 0 1 1-9.473-9.472c.405-.022.617.46.402.803a6 6 0 0 0 8.268 8.268c.344-.215.825-.004.803.401", false, true, null)),
        "phone" to listOf(P("M7,2h10a2,2 0 0 1 2,2v16a2,2 0 0 1 -2,2h-10a2,2 0 0 1 -2,-2v-16a2,2 0 0 1 2,-2Z", false, true, null), P("M12 18h.01", false, true, null)),
        "server" to listOf(P("M4,2h16a2,2 0 0 1 2,2v4a2,2 0 0 1 -2,2h-16a2,2 0 0 1 -2,-2v-4a2,2 0 0 1 2,-2Z", false, true, null), P("M4,14h16a2,2 0 0 1 2,2v4a2,2 0 0 1 -2,2h-16a2,2 0 0 1 -2,-2v-4a2,2 0 0 1 2,-2Z", false, true, null), P("M6,6L6.01,6", false, true, null), P("M6,18L6.01,18", false, true, null)),
        "hdd2" to listOf(P("M3,5a9,3 0 1,0 18,0a9,3 0 1,0 -18,0Z", false, true, null), P("M3 5V19A9 3 0 0 0 21 19V5", false, true, null), P("M3 12A9 3 0 0 0 21 12", false, true, null)),
        "info" to listOf(P("M2,12a10,10 0 1,0 20,0a10,10 0 1,0 -20,0Z", false, true, null), P("M12 16v-4", false, true, null), P("M12 8h.01", false, true, null)),
        "eye" to listOf(P("M2.062 12.348a1 1 0 0 1 0-.696 10.75 10.75 0 0 1 19.876 0 1 1 0 0 1 0 .696 10.75 10.75 0 0 1-19.876 0", false, true, null), P("M9,12a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null)),
        "layout-grid" to listOf(P("M4,3h5a1,1 0 0 1 1,1v5a1,1 0 0 1 -1,1h-5a1,1 0 0 1 -1,-1v-5a1,1 0 0 1 1,-1Z", false, true, null), P("M15,3h5a1,1 0 0 1 1,1v5a1,1 0 0 1 -1,1h-5a1,1 0 0 1 -1,-1v-5a1,1 0 0 1 1,-1Z", false, true, null), P("M15,14h5a1,1 0 0 1 1,1v5a1,1 0 0 1 -1,1h-5a1,1 0 0 1 -1,-1v-5a1,1 0 0 1 1,-1Z", false, true, null), P("M4,14h5a1,1 0 0 1 1,1v5a1,1 0 0 1 -1,1h-5a1,1 0 0 1 -1,-1v-5a1,1 0 0 1 1,-1Z", false, true, null)),
        "chats" to listOf(P("M16 10a2 2 0 0 1-2 2H6.828a2 2 0 0 0-1.414.586l-2.202 2.202A.71.71 0 0 1 2 14.286V4a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2z", false, true, null), P("M20 9a2 2 0 0 1 2 2v10.286a.71.71 0 0 1-1.212.502l-2.202-2.202A2 2 0 0 0 17.172 19H10a2 2 0 0 1-2-2v-1", false, true, null)),
        "msg-square" to listOf(P("M22 17a2 2 0 0 1-2 2H6.828a2 2 0 0 0-1.414.586l-2.202 2.202A.71.71 0 0 1 2 21.286V5a2 2 0 0 1 2-2h16a2 2 0 0 1 2 2z", false, true, null)),
        "arrow-up-right" to listOf(P("M7 7h10v10", false, true, null), P("M7 17 17 7", false, true, null)),
        "arrow-down" to listOf(P("M12 5v14", false, true, null), P("m19 12-7 7-7-7", false, true, null)),
        "chevron-left" to listOf(P("m15 18-6-6 6-6", false, true, null)),
        "chevron-up" to listOf(P("m18 15-6-6-6 6", false, true, null)),
        "minus" to listOf(P("M5 12h14", false, true, null)),
        "waveform" to listOf(P("M2 10v3", false, true, null), P("M6 6v11", false, true, null), P("M10 3v18", false, true, null), P("M14 8v7", false, true, null), P("M18 5v13", false, true, null), P("M22 10v3", false, true, null)),
        "bookmark" to listOf(P("M17 3a2 2 0 0 1 2 2v15a1 1 0 0 1-1.496.868l-4.512-2.578a2 2 0 0 0-1.984 0l-4.512 2.578A1 1 0 0 1 5 20V5a2 2 0 0 1 2-2z", false, true, null)),
        "bookmark-check" to listOf(P("M17 3a2 2 0 0 1 2 2v15a1 1 0 0 1-1.496.868l-4.512-2.578a2 2 0 0 0-1.984 0l-4.512 2.578A1 1 0 0 1 5 20V5a2 2 0 0 1 2-2z", false, true, null), P("m9 10 2 2 4-4", false, true, null)),
        "user" to listOf(P("M7,8a5,5 0 1,0 10,0a5,5 0 1,0 -10,0Z", false, true, null), P("M20 21a8 8 0 0 0-16 0", false, true, null)),
        "users" to listOf(P("M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2", false, true, null), P("M16 3.128a4 4 0 0 1 0 7.744", false, true, null), P("M22 21v-2a4 4 0 0 0-3-3.87", false, true, null), P("M5,7a4,4 0 1,0 8,0a4,4 0 1,0 -8,0Z", false, true, null)),
        "contrast" to listOf(P("M2,12a10,10 0 1,0 20,0a10,10 0 1,0 -20,0Z", false, true, null), P("M12 18a6 6 0 0 0 0-12v12z", false, true, null)),
        "minimize" to listOf(P("m14 10 7-7", false, true, null), P("M20 10h-6V4", false, true, null), P("m3 21 7-7", false, true, null), P("M4 14h6v6", false, true, null)),
        "maximize" to listOf(P("M15 3h6v6", false, true, null), P("m21 3-7 7", false, true, null), P("m3 21 7-7", false, true, null), P("M9 21H3v-6", false, true, null)),
        "log-out" to listOf(P("m16 17 5-5-5-5", false, true, null), P("M21 12H9", false, true, null), P("M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4", false, true, null)),
        "plug" to listOf(P("M12 22v-5", false, true, null), P("M15 8V2", false, true, null), P("M17 8a1 1 0 0 1 1 1v4a4 4 0 0 1-4 4h-4a4 4 0 0 1-4-4V9a1 1 0 0 1 1-1z", false, true, null), P("M9 8V2", false, true, null)),
        "power" to listOf(P("M12 2v10", false, true, null), P("M18.4 6.6a9 9 0 1 1-12.77.04", false, true, null)),
        "wrench" to listOf(P("M14.7 6.3a1 1 0 0 0 0 1.4l1.6 1.6a1 1 0 0 0 1.4 0l3.106-3.105c.32-.322.863-.22.983.218a6 6 0 0 1-8.259 7.057l-7.91 7.91a1 1 0 0 1-2.999-3l7.91-7.91a6 6 0 0 1 7.057-8.259c.438.12.54.662.219.984z", false, true, null)),
        "git-pull-request" to listOf(P("M15,18a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null), P("M3,6a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null), P("M13 6h3a2 2 0 0 1 2 2v7", false, true, null), P("M6,9L6,21", false, true, null)),
        "git-compare" to listOf(P("M15,18a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null), P("M3,6a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null), P("M13 6h3a2 2 0 0 1 2 2v7", false, true, null), P("M11 18H8a2 2 0 0 1-2-2V9", false, true, null)),
        "git-commit" to listOf(P("M9,12a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null), P("M3,12L9,12", false, true, null), P("M15,12L21,12", false, true, null)),
        "git-fork" to listOf(P("M9,18a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null), P("M3,6a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null), P("M15,6a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null), P("M18 9v2c0 .6-.4 1-1 1H7c-.6 0-1-.4-1-1V9", false, true, null), P("M12 12v3", false, true, null)),
        "git-merge" to listOf(P("M2,6a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null), P("M5 9v6", false, true, null), P("M2,18a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null), P("M12 3v18", false, true, null), P("M16,6a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null), P("M16 15.7A9 9 0 0 0 19 9", false, true, null)),
        "eye-off" to listOf(P("M10.733 5.076a10.744 10.744 0 0 1 11.205 6.575 1 1 0 0 1 0 .696 10.747 10.747 0 0 1-1.444 2.49", false, true, null), P("M14.084 14.158a3 3 0 0 1-4.242-4.242", false, true, null), P("M17.479 17.499a10.75 10.75 0 0 1-15.417-5.151 1 1 0 0 1 0-.696 10.75 10.75 0 0 1 4.446-5.143", false, true, null), P("m2 2 20 20", false, true, null)),
        "file-code" to listOf(P("M4 12.15V4a2 2 0 0 1 2-2h8a2.4 2.4 0 0 1 1.706.706l3.588 3.588A2.4 2.4 0 0 1 20 8v12a2 2 0 0 1-2 2h-3.35", false, true, null), P("M14 2v5a1 1 0 0 0 1 1h5", false, true, null), P("m5 16-3 3 3 3", false, true, null), P("m9 22 3-3-3-3", false, true, null)),
        "file-text" to listOf(P("M6 22a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h8a2.4 2.4 0 0 1 1.704.706l3.588 3.588A2.4 2.4 0 0 1 20 8v12a2 2 0 0 1-2 2z", false, true, null), P("M14 2v5a1 1 0 0 0 1 1h5", false, true, null), P("M10 9H8", false, true, null), P("M16 13H8", false, true, null), P("M16 17H8", false, true, null)),
        "file-plus" to listOf(P("M6 22a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h8a2.4 2.4 0 0 1 1.704.706l3.588 3.588A2.4 2.4 0 0 1 20 8v12a2 2 0 0 1-2 2z", false, true, null), P("M14 2v5a1 1 0 0 0 1 1h5", false, true, null), P("M9 15h6", false, true, null), P("M12 18v-6", false, true, null)),
        "file-pen" to listOf(P("M12.659 22H18a2 2 0 0 0 2-2V8a2.4 2.4 0 0 0-.706-1.706l-3.588-3.588A2.4 2.4 0 0 0 14 2H6a2 2 0 0 0-2 2v9.34", false, true, null), P("M14 2v5a1 1 0 0 0 1 1h5", false, true, null), P("M10.378 12.622a1 1 0 0 1 3 3.003L8.36 20.637a2 2 0 0 1-.854.506l-2.867.837a.5.5 0 0 1-.62-.62l.836-2.869a2 2 0 0 1 .506-.853z", false, true, null)),
        "file-diff" to listOf(P("M6 22a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h8a2.4 2.4 0 0 1 1.704.706l3.588 3.588A2.4 2.4 0 0 1 20 8v12a2 2 0 0 1-2 2z", false, true, null), P("M14 2v5a1 1 0 0 0 1 1h5", false, true, null), P("M10 12.5 8 15l2 2.5", false, true, null), P("m14 12.5 2 2.5-2 2.5", false, true, null)),
        "folder-open" to listOf(P("m6 14 1.5-2.9A2 2 0 0 1 9.24 10H20a2 2 0 0 1 1.94 2.5l-1.54 6a2 2 0 0 1-1.95 1.5H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h3.9a2 2 0 0 1 1.69.9l.81 1.2a2 2 0 0 0 1.67.9H18a2 2 0 0 1 2 2v2", false, true, null)),
        "folder-plus" to listOf(P("M12 10v6", false, true, null), P("M9 13h6", false, true, null), P("M20 20a2 2 0 0 0 2-2V8a2 2 0 0 0-2-2h-7.9a2 2 0 0 1-1.69-.9L9.6 3.9A2 2 0 0 0 7.93 3H4a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2Z", false, true, null)),
        "folder-git" to listOf(P("M18 19a5 5 0 0 1-5-5v8", false, true, null), P("M9 20H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h3.9a2 2 0 0 1 1.69.9l.81 1.2a2 2 0 0 0 1.67.9H20a2 2 0 0 1 2 2v5", false, true, null), P("M11,12a2,2 0 1,0 4,0a2,2 0 1,0 -4,0Z", false, true, null), P("M18,19a2,2 0 1,0 4,0a2,2 0 1,0 -4,0Z", false, true, null)),
        "list-end" to listOf(P("M16 5H3", false, true, null), P("M16 12H3", false, true, null), P("M9 19H3", false, true, null), P("m16 16-3 3 3 3", false, true, null), P("M21 5v12a2 2 0 0 1-2 2h-6", false, true, null)),
        "corner-down-left" to listOf(P("M20 4v7a4 4 0 0 1-4 4H4", false, true, null), P("m9 10-5 5 5 5", false, true, null)),
        "upload" to listOf(P("M12 3v12", false, true, null), P("m17 8-5-5-5 5", false, true, null), P("M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4", false, true, null)),
        "archive" to listOf(P("M3,3h18a1,1 0 0 1 1,1v3a1,1 0 0 1 -1,1h-18a1,1 0 0 1 -1,-1v-3a1,1 0 0 1 1,-1Z", false, true, null), P("M4 8v11a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8", false, true, null), P("M10 12h4", false, true, null)),
        "star" to listOf(P("M11.525 2.295a.53.53 0 0 1 .95 0l2.31 4.679a2.123 2.123 0 0 0 1.595 1.16l5.166.756a.53.53 0 0 1 .294.904l-3.736 3.638a2.123 2.123 0 0 0-.611 1.878l.882 5.14a.53.53 0 0 1-.771.56l-4.618-2.428a2.122 2.122 0 0 0-1.973 0L6.396 21.01a.53.53 0 0 1-.77-.56l.881-5.139a2.122 2.122 0 0 0-.611-1.879L2.16 9.795a.53.53 0 0 1 .294-.906l5.165-.755a2.122 2.122 0 0 0 1.597-1.16z", false, true, null)),
        "thumbs-up" to listOf(P("M15 5.88 14 10h5.83a2 2 0 0 1 1.92 2.56l-2.33 8A2 2 0 0 1 17.5 22H4a2 2 0 0 1-2-2v-8a2 2 0 0 1 2-2h2.76a2 2 0 0 0 1.79-1.11L12 2a3.13 3.13 0 0 1 3 3.88Z", false, true, null), P("M7 10v12", false, true, null)),
        "thumbs-down" to listOf(P("M9 18.12 10 14H4.17a2 2 0 0 1-1.92-2.56l2.33-8A2 2 0 0 1 6.5 2H20a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2h-2.76a2 2 0 0 0-1.79 1.11L12 22a3.13 3.13 0 0 1-3-3.88Z", false, true, null), P("M17 14V2", false, true, null)),
        "wifi" to listOf(P("M12 20h.01", false, true, null), P("M2 8.82a15 15 0 0 1 20 0", false, true, null), P("M5 12.859a10 10 0 0 1 14 0", false, true, null), P("M8.5 16.429a5 5 0 0 1 7 0", false, true, null)),
        "wifi-off" to listOf(P("M12 20h.01", false, true, null), P("M8.5 16.429a5 5 0 0 1 7 0", false, true, null), P("M5 12.859a10 10 0 0 1 5.17-2.69", false, true, null), P("M19 12.859a10 10 0 0 0-2.007-1.523", false, true, null), P("M2 8.82a15 15 0 0 1 4.177-2.643", false, true, null), P("M22 8.82a15 15 0 0 0-11.288-3.764", false, true, null), P("m2 2 20 20", false, true, null)),
        "layers" to listOf(P("M12.83 2.18a2 2 0 0 0-1.66 0L2.6 6.08a1 1 0 0 0 0 1.83l8.58 3.91a2 2 0 0 0 1.66 0l8.58-3.9a1 1 0 0 0 0-1.83z", false, true, null), P("M2 12a1 1 0 0 0 .58.91l8.6 3.91a2 2 0 0 0 1.65 0l8.58-3.9A1 1 0 0 0 22 12", false, true, null), P("M2 17a1 1 0 0 0 .58.91l8.6 3.91a2 2 0 0 0 1.65 0l8.58-3.9A1 1 0 0 0 22 17", false, true, null)),
        "panel-left" to listOf(P("M5,3h14a2,2 0 0 1 2,2v14a2,2 0 0 1 -2,2h-14a2,2 0 0 1 -2,-2v-14a2,2 0 0 1 2,-2Z", false, true, null), P("M9 3v18", false, true, null)),
        "layout-panel" to listOf(P("M5,3h14a2,2 0 0 1 2,2v14a2,2 0 0 1 -2,2h-14a2,2 0 0 1 -2,-2v-14a2,2 0 0 1 2,-2Z", false, true, null), P("M3 9h18", false, true, null), P("M9 21V9", false, true, null)),
        "wallet" to listOf(P("M19 7V4a1 1 0 0 0-1-1H5a2 2 0 0 0 0 4h15a1 1 0 0 1 1 1v4h-3a2 2 0 0 0 0 4h3a1 1 0 0 0 1-1v-2a1 1 0 0 0-1-1", false, true, null), P("M3 5v14a2 2 0 0 0 2 2h15a1 1 0 0 0 1-1v-4", false, true, null)),
        "activity" to listOf(P("M22 12h-2.48a2 2 0 0 0-1.93 1.46l-2.35 8.36a.25.25 0 0 1-.48 0L9.24 2.18a.25.25 0 0 0-.48 0l-2.35 8.36A2 2 0 0 1 4.49 12H2", false, true, null)),
        "refresh" to listOf(P("M3 12a9 9 0 0 1 9-9 9.75 9.75 0 0 1 6.74 2.74L21 8", false, true, null), P("M21 3v5h-5", false, true, null), P("M21 12a9 9 0 0 1-9 9 9.75 9.75 0 0 1-6.74-2.74L3 16", false, true, null), P("M8 16H3v5", false, true, null)),
        "circle-check" to listOf(P("M2,12a10,10 0 1,0 20,0a10,10 0 1,0 -20,0Z", false, true, null), P("m9 12 2 2 4-4", false, true, null)),
        "circle-alert" to listOf(P("M2,12a10,10 0 1,0 20,0a10,10 0 1,0 -20,0Z", false, true, null), P("M12,8L12,12", false, true, null), P("M12,16L12.01,16", false, true, null)),
        "circle-x" to listOf(P("M2,12a10,10 0 1,0 20,0a10,10 0 1,0 -20,0Z", false, true, null), P("m15 9-6 6", false, true, null), P("m9 9 6 6", false, true, null)),
        "help-circle" to listOf(P("M2,12a10,10 0 1,0 20,0a10,10 0 1,0 -20,0Z", false, true, null), P("M9.09 9a3 3 0 0 1 5.83 1c0 2-3 3-3 3", false, true, null), P("M12 17h.01", false, true, null)),
        "external-link" to listOf(P("M15 3h6v6", false, true, null), P("M10 14 21 3", false, true, null), P("M18 13v6a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h6", false, true, null)),
        "keyboard" to listOf(P("M10 8h.01", false, true, null), P("M12 12h.01", false, true, null), P("M14 8h.01", false, true, null), P("M16 12h.01", false, true, null), P("M18 8h.01", false, true, null), P("M6 8h.01", false, true, null), P("M7 16h10", false, true, null), P("M8 12h.01", false, true, null), P("M4,4h16a2,2 0 0 1 2,2v12a2,2 0 0 1 -2,2h-16a2,2 0 0 1 -2,-2v-12a2,2 0 0 1 2,-2Z", false, true, null)),
        "vibrate" to listOf(P("m2 8 2 2-2 2 2 2-2 2", false, true, null), P("m22 8-2 2 2 2-2 2 2 2", false, true, null), P("M9,5h6a1,1 0 0 1 1,1v12a1,1 0 0 1 -1,1h-6a1,1 0 0 1 -1,-1v-12a1,1 0 0 1 1,-1Z", false, true, null)),
        "move" to listOf(P("M12 2v20", false, true, null), P("m15 19-3 3-3-3", false, true, null), P("m19 9 3 3-3 3", false, true, null), P("M2 12h20", false, true, null), P("m5 9-3 3 3 3", false, true, null), P("m9 5 3-3 3 3", false, true, null)),
        "split" to listOf(P("M5,3h14a2,2 0 0 1 2,2v14a2,2 0 0 1 -2,2h-14a2,2 0 0 1 -2,-2v-14a2,2 0 0 1 2,-2Z", false, true, null), P("M12 3v18", false, true, null)),
        "shield-check" to listOf(P("M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z", false, true, null), P("m9 12 2 2 4-4", false, true, null)),
        "shield-alert" to listOf(P("M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z", false, true, null), P("M12 8v4", false, true, null), P("M12 16h.01", false, true, null)),
        "shield-off" to listOf(P("m2 2 20 20", false, true, null), P("M5 5a1 1 0 0 0-1 1v7c0 5 3.5 7.5 7.67 8.94a1 1 0 0 0 .67.01c2.35-.82 4.48-1.97 5.9-3.71", false, true, null), P("M9.309 3.652A12.252 12.252 0 0 0 11.24 2.28a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1v7a9.784 9.784 0 0 1-.08 1.264", false, true, null)),
        "tag" to listOf(P("M13.172 2a2 2 0 0 1 1.414.586l6.71 6.71a2.4 2.4 0 0 1 0 3.408l-4.592 4.592a2.4 2.4 0 0 1-3.408 0l-6.71-6.71A2 2 0 0 1 6 9.172V3a1 1 0 0 1 1-1z", false, true, null), P("M2 7v6.172a2 2 0 0 0 .586 1.414l6.71 6.71a2.4 2.4 0 0 0 3.191.193", false, true, null), P("M10,6.5a0.5,0.5 0 1,0 1,0a0.5,0.5 0 1,0 -1,0Z", true, true, null)),
        "table" to listOf(P("M12 3v18", false, true, null), P("M5,3h14a2,2 0 0 1 2,2v14a2,2 0 0 1 -2,2h-14a2,2 0 0 1 -2,-2v-14a2,2 0 0 1 2,-2Z", false, true, null), P("M3 9h18", false, true, null), P("M3 15h18", false, true, null)),
        "bar-chart" to listOf(P("M3 3v16a2 2 0 0 0 2 2h16", false, true, null), P("M18 17V9", false, true, null), P("M13 17V5", false, true, null), P("M8 17v-3", false, true, null)),
        "fingerprint" to listOf(P("M12 10a2 2 0 0 0-2 2c0 1.02-.1 2.51-.26 4", false, true, null), P("M14 13.12c0 2.38 0 6.38-1 8.88", false, true, null), P("M17.29 21.02c.12-.6.43-2.3.5-3.02", false, true, null), P("M2 12a10 10 0 0 1 18-6", false, true, null), P("M2 16h.01", false, true, null), P("M21.8 16c.2-2 .131-5.354 0-6", false, true, null), P("M5 19.5C5.5 18 6 15 6 12a6 6 0 0 1 .34-2", false, true, null), P("M8.65 22c.21-.66.45-1.32.57-2", false, true, null), P("M9 6.8a6 6 0 0 1 9 5.2v2", false, true, null)),
        "history" to listOf(P("M3 12a9 9 0 1 0 9-9 9.75 9.75 0 0 0-6.74 2.74L3 8", false, true, null), P("M3 3v5h5", false, true, null), P("M12 7v5l4 2", false, true, null)),
        "filter" to listOf(P("M2 5h20", false, true, null), P("M6 12h12", false, true, null), P("M9 19h6", false, true, null)),
        "palette" to listOf(P("M12 22a1 1 0 0 1 0-20 10 9 0 0 1 10 9 5 5 0 0 1-5 5h-2.25a1.75 1.75 0 0 0-1.4 2.8l.3.4a1.75 1.75 0 0 1-1.4 2.8z", false, true, null), P("M13,6.5a0.5,0.5 0 1,0 1,0a0.5,0.5 0 1,0 -1,0Z", true, true, null), P("M17,10.5a0.5,0.5 0 1,0 1,0a0.5,0.5 0 1,0 -1,0Z", true, true, null), P("M6,12.5a0.5,0.5 0 1,0 1,0a0.5,0.5 0 1,0 -1,0Z", true, true, null), P("M8,7.5a0.5,0.5 0 1,0 1,0a0.5,0.5 0 1,0 -1,0Z", true, true, null)),
        "monitor" to listOf(P("M4,3h16a2,2 0 0 1 2,2v10a2,2 0 0 1 -2,2h-16a2,2 0 0 1 -2,-2v-10a2,2 0 0 1 2,-2Z", false, true, null), P("M8,21L16,21", false, true, null), P("M12,17L12,21", false, true, null)),
        "laptop" to listOf(P("M18 5a2 2 0 0 1 2 2v8.526a2 2 0 0 0 .212.897l1.068 2.127a1 1 0 0 1-.9 1.45H3.62a1 1 0 0 1-.9-1.45l1.068-2.127A2 2 0 0 0 4 15.526V7a2 2 0 0 1 2-2z", false, true, null), P("M20.054 15.987H3.946", false, true, null)),
        "bot" to listOf(P("M12 8V4H8", false, true, null), P("M6,8h12a2,2 0 0 1 2,2v8a2,2 0 0 1 -2,2h-12a2,2 0 0 1 -2,-2v-8a2,2 0 0 1 2,-2Z", false, true, null), P("M2 14h2", false, true, null), P("M20 14h2", false, true, null), P("M15 13v2", false, true, null), P("M9 13v2", false, true, null)),
        "paperclip" to listOf(P("m16 6-8.414 8.586a2 2 0 0 0 2.829 2.829l8.414-8.586a4 4 0 1 0-5.657-5.657l-8.379 8.551a6 6 0 1 0 8.485 8.485l8.379-8.551", false, true, null)),
        "webhook" to listOf(P("M18 16.98h-5.99c-1.1 0-1.95.94-2.48 1.9A4 4 0 0 1 2 17c.01-.7.2-1.4.57-2", false, true, null), P("m6 17 3.13-5.78c.53-.97.1-2.18-.5-3.1a4 4 0 1 1 6.89-4.06", false, true, null), P("m12 6 3.13 5.73C15.66 12.7 16.9 13 18 13a4 4 0 0 1 0 8", false, true, null)),
        "save" to listOf(P("M15.2 3a2 2 0 0 1 1.4.6l3.8 3.8a2 2 0 0 1 .6 1.4V19a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z", false, true, null), P("M17 21v-7a1 1 0 0 0-1-1H8a1 1 0 0 0-1 1v7", false, true, null), P("M7 3v4a1 1 0 0 0 1 1h7", false, true, null)),
        "clipboard" to listOf(P("M9,2h6a1,1 0 0 1 1,1v2a1,1 0 0 1 -1,1h-6a1,1 0 0 1 -1,-1v-2a1,1 0 0 1 1,-1Z", false, true, null), P("M16 4h2a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h2", false, true, null)),
        "bell-off" to listOf(P("M10.268 21a2 2 0 0 0 3.464 0", false, true, null), P("M17 17H4a1 1 0 0 1-.74-1.673C4.59 13.956 6 12.499 6 8a6 6 0 0 1 .258-1.742", false, true, null), P("m2 2 20 20", false, true, null), P("M8.668 3.01A6 6 0 0 1 18 8c0 2.687.77 4.653 1.707 6.05", false, true, null)),
        "check-check" to listOf(P("M18 6 7 17l-5-5", false, true, null), P("m22 10-7.5 7.5L13 16", false, true, null)),
        "incognito" to listOf(P("M14 18a2 2 0 0 0-4 0", false, true, null), P("m19 11-2.11-6.657a2 2 0 0 0-2.752-1.148l-1.276.61A2 2 0 0 1 12 4H8.5a2 2 0 0 0-1.925 1.456L5 11", false, true, null), P("M2 11h20", false, true, null), P("M14,18a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null), P("M4,18a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null)),
        "loader" to listOf(P("M12 2v4", false, true, null), P("m16.2 7.8 2.9-2.9", false, true, null), P("M18 12h4", false, true, null), P("m16.2 16.2 2.9 2.9", false, true, null), P("M12 18v4", false, true, null), P("m4.9 19.1 2.9-2.9", false, true, null), P("M2 12h4", false, true, null), P("m4.9 4.9 2.9 2.9", false, true, null)),
        "mic-off" to listOf(P("M12 19v3", false, true, null), P("M15 9.34V5a3 3 0 0 0-5.68-1.33", false, true, null), P("M16.95 16.95A7 7 0 0 1 5 12v-2", false, true, null), P("M18.89 13.23A7 7 0 0 0 19 12v-2", false, true, null), P("m2 2 20 20", false, true, null), P("M9 9v3a3 3 0 0 0 5.12 2.12", false, true, null)),
        "terminal-prompt" to listOf(P("M12 19h8", false, true, null), P("m4 17 6-6-6-6", false, true, null)),
        "languages" to listOf(P("m5 8 6 6", false, true, null), P("m4 14 6-6 2-3", false, true, null), P("M2 5h12", false, true, null), P("M7 2h1", false, true, null), P("m22 22-5-10-5 10", false, true, null), P("M14 18h6", false, true, null)),
        "hard-drive" to listOf(P("M10 16h.01", false, true, null), P("M2.212 11.577a2 2 0 0 0-.212.896V18a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2v-5.527a2 2 0 0 0-.212-.896L18.55 5.11A2 2 0 0 0 16.76 4H7.24a2 2 0 0 0-1.79 1.11z", false, true, null), P("M21.946 12.013H2.054", false, true, null), P("M6 16h.01", false, true, null)),
        "repeat" to listOf(P("m17 2 4 4-4 4", false, true, null), P("M3 11v-1a4 4 0 0 1 4-4h14", false, true, null), P("m7 22-4-4 4-4", false, true, null), P("M21 13v1a4 4 0 0 1-4 4H3", false, true, null)),
        "timer" to listOf(P("M10,2L14,2", false, true, null), P("M12,14L15,11", false, true, null), P("M4,14a8,8 0 1,0 16,0a8,8 0 1,0 -16,0Z", false, true, null)),
        "cloud" to listOf(P("M17.5 19H9a7 7 0 1 1 6.71-9h1.79a4.5 4.5 0 1 1 0 9Z", false, true, null)),
        "zoom-in" to listOf(P("M3,11a8,8 0 1,0 16,0a8,8 0 1,0 -16,0Z", false, true, null), P("M21,21L16.65,16.65", false, true, null), P("M11,8L11,14", false, true, null), P("M8,11L14,11", false, true, null)),
        "zoom-out" to listOf(P("M3,11a8,8 0 1,0 16,0a8,8 0 1,0 -16,0Z", false, true, null), P("M21,21L16.65,16.65", false, true, null), P("M8,11L14,11", false, true, null)),
        "orbit" to listOf(P("M20.341 6.484A10 10 0 0 1 10.266 21.85", false, true, null), P("M3.659 17.516A10 10 0 0 1 13.74 2.152", false, true, null), P("M9,12a3,3 0 1,0 6,0a3,3 0 1,0 -6,0Z", false, true, null), P("M17,5a2,2 0 1,0 4,0a2,2 0 1,0 -4,0Z", false, true, null), P("M3,19a2,2 0 1,0 4,0a2,2 0 1,0 -4,0Z", false, true, null)),
        "square-check" to listOf(P("M5,3h14a2,2 0 0 1 2,2v14a2,2 0 0 1 -2,2h-14a2,2 0 0 1 -2,-2v-14a2,2 0 0 1 2,-2Z", false, true, null), P("m9 12 2 2 4-4", false, true, null)),
        "list" to listOf(P("M3 5h.01", false, true, null), P("M3 12h.01", false, true, null), P("M3 19h.01", false, true, null), P("M8 5h13", false, true, null), P("M8 12h13", false, true, null), P("M8 19h13", false, true, null)),
        "gift" to listOf(P("M12 7v14", false, true, null), P("M20 11v8a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2v-8", false, true, null), P("M7.5 7a1 1 0 0 1 0-5A4.8 8 0 0 1 12 7a4.8 8 0 0 1 4.5-5 1 1 0 0 1 0 5", false, true, null), P("M4,7h16a1,1 0 0 1 1,1v2a1,1 0 0 1 -1,1h-16a1,1 0 0 1 -1,-1v-2a1,1 0 0 1 1,-1Z", false, true, null)),
        "file-stack" to listOf(P("M15 2h-4a2 2 0 0 0-2 2v11a2 2 0 0 0 2 2h8a2 2 0 0 0 2-2V8", false, true, null), P("M16.706 2.706A2.4 2.4 0 0 0 15 2v5a1 1 0 0 0 1 1h5a2.4 2.4 0 0 0-.706-1.706z", false, true, null), P("M5 7a2 2 0 0 0-2 2v11a2 2 0 0 0 2 2h8a2 2 0 0 0 1.732-1", false, true, null)),
        "redo-2" to listOf(P("m15 14 5-5-5-5", false, true, null), P("M20 9H9.5A5.5 5.5 0 0 0 4 14.5A5.5 5.5 0 0 0 9.5 20H13", false, true, null)),
        "square-code" to listOf(P("m10 9-3 3 3 3", false, true, null), P("m14 15 3-3-3-3", false, true, null), P("M5,3h14a2,2 0 0 1 2,2v14a2,2 0 0 1 -2,2h-14a2,2 0 0 1 -2,-2v-14a2,2 0 0 1 2,-2Z", false, true, null)),
        "slash" to listOf(P("M15 4 9 20", false, true, null)),
    )
}
