package com.piezmaker

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File

/** 一个项目标签的数据（含全部输入与素材 URI），支持 JSON 持久化 */
private class TabData {
    var id: String = java.util.UUID.randomUUID().toString()
    var name = ""
    var composer = ""
    var charter = ""
    var level = ""
    var bpm = "120"
    var speed = "1.0"
    var linePos = "60"
    var delay = "0"
    /** BPM 偏移（毫秒，正数 = 谱面整体比音乐延后；和 Phiedit 的"bpm偏移"一致） */
    var bpmOffset = "0"
    /** 多 BPM 分段（"0:222|153000:146.5"）；空 = 单 BPM，用 [bpm] */
    var bpmSegments = ""
    var hLines = "4"
    var vLines = "8"
    var music: String? = null
    var image: String? = null
    /** 用户看到的原始文件名（素材复制进应用目录后 URI 会变成 music.mp3，靠这两个字段还原名字） */
    var musicLabel: String? = null
    var imageLabel: String? = null
    /** 联机角色：null=普通项目 "host"=服务端副本（蓝框） "client"=客户端房间（绿框，不落盘） */
    var roomRole: String? = null
    /** 服务端副本对应的原始项目 id（"退出保存至项目"要用） */
    var roomSource: String? = null
    /** 最后一次修改时间（草稿文件 mtime 优先，这里兜底） */
    var lastMod: Long = 0L
    /** 项目创建时间（新建/导入/复制时记一次；老项目没有这个字段 → 0 = 未知，界面显示 "—"） */
    var createdMs: Long = System.currentTimeMillis()

    fun toJson(): org.json.JSONObject {
        val o = org.json.JSONObject()
        o.put("id", id); o.put("name", name); o.put("composer", composer); o.put("charter", charter)
        o.put("level", level); o.put("bpm", bpm); o.put("speed", speed); o.put("linePos", linePos)
        o.put("delay", delay); o.put("hLines", hLines); o.put("vLines", vLines)
        o.put("bpmOffset", bpmOffset)
        if (bpmSegments.isNotEmpty()) o.put("bpmSegments", bpmSegments)
        music?.let { o.put("music", it) }; image?.let { o.put("image", it) }
        musicLabel?.let { o.put("musicLabel", it) }; imageLabel?.let { o.put("imageLabel", it) }
        o.put("lastMod", lastMod)
        o.put("createdMs", createdMs)
        roomRole?.let { o.put("roomRole", it) }
        roomSource?.let { o.put("roomSource", it) }
        return o
    }

        companion object {
        fun fromJson(o: org.json.JSONObject): TabData {
            val t = TabData()
            // 空 id 不能直接用：会和别的标签共用 drafts/ 与 imported/ 下的同一路径
            val savedId = o.optString("id", "")
            if (savedId.isNotBlank()) t.id = savedId
            t.name = o.optString("name", ""); t.composer = o.optString("composer", ""); t.charter = o.optString("charter", "")
            t.level = o.optString("level", ""); t.bpm = o.optString("bpm", "120"); t.speed = o.optString("speed", "1.0")
            t.linePos = o.optString("linePos", "60"); t.delay = o.optString("delay", "0")
            t.bpmOffset = o.optString("bpmOffset", "0")
            t.bpmSegments = o.optString("bpmSegments", "")
            t.hLines = o.optString("hLines", "4"); t.vLines = o.optString("vLines", "8")
            if (o.has("music")) t.music = o.optString("music")
            if (o.has("image")) t.image = o.optString("image")
            if (o.has("musicLabel")) t.musicLabel = o.optString("musicLabel")
            if (o.has("imageLabel")) t.imageLabel = o.optString("imageLabel")
            t.lastMod = o.optLong("lastMod", 0L)
            // 老版本 tabs.json 没有 createdMs：保持 0（界面显示 "—"），不拿修改时间冒充创建时间
            t.createdMs = o.optLong("createdMs", 0L)
            if (o.has("roomRole")) t.roomRole = o.optString("roomRole")
            if (o.has("roomSource")) t.roomSource = o.optString("roomSource")
            return t
        }
    }
}

/** 设置页：标签栏多项目 + 选素材填信息（可全部留空直接进入编辑） */
class MainActivity : Activity() {

    private companion object {
        /** 客户端「找房间 / 连房间」窗口（秒）：到点就结束，再按一次也结束 */
        const val JOIN_WINDOW_SEC = 60
        const val REQ_MUSIC = 1001
        const val REQ_IMAGE = 1002
        const val REQ_CALIB = 1003
        const val REQ_IMPORT = 1004
        const val REQ_PLAY_COVER = 1005
        const val REQ_PLAY_BG = 1006
        const val REQ_EXPORT_TAB = 3001
        const val REQ_MAIN_LOG = 3002
        const val REQ_RESPACK = 3003
        const val REQ_EXPORT_RESPACK = 3004
    }

    /** 待导出的资源包临时文件（zip） */
    private var pendingResPackZip: File? = null

    private lateinit var tabBar: LinearLayout
    // 左侧灰条 + 项目抽屉
    private lateinit var sideBar: View
    private lateinit var drawerScrim: View
    private lateinit var drawerPanel: LinearLayout
    private lateinit var drawerList: LinearLayout
    private var drawerOpen = false
    /** 快捷操作「快速」态：Tab 按住开的左抽屉，松手要还原 */
    private var qHeldDrawer = false
    /** 抽屉键盘预选择：当前下标 + "/" 修饰 + Shift 组合键判定 */
    private var kbDrawerIndex = -1
    private var kbSlashHeld = false
    private var kbSlashUsed = false
    private var kbShiftArmed = false
    private var kbShiftUsed = false
    /** 主界面空白态：2 秒内连按两次 ESC 才退出应用 */
    private var lastEscAt = 0L
    /** 左抽屉 / 列表的白色虚线焦点框（懒加载） */
    private var focusOverlay: KeyboardFocusOverlay? = null
    /** 主界面右滑导出的待写内容 */
    private class PendExport(
        val meta: ChartMeta,
        val lines: List<Line>,
        val notes: List<RecordedNote>,
        /** 噪域：导出时按当前字段写回 blockAreaList（编辑过则带 _frphi） */
        val noise: List<NoiseArea> = emptyList(),
        /** Phira extra.json effects（异象）：原样写回 */
        val extraEffects: String = "",
        /** 异象自定义 shader 所在的项目导入目录 */
        val assetsDir: File? = null
    )
    private var pendingExport: PendExport? = null
    /** 项目缩略图缓存：按访问顺序的 LRU（最多 24 个，避免项目一多就把内存占满） */
    private val drawerThumbs = object : java.util.LinkedHashMap<String, android.graphics.Bitmap?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, android.graphics.Bitmap?>?): Boolean =
            size > 24
    }
    private val drawerItems = ArrayList<View>()
    private var drawerDragTo = -1
    // 项目单击框选 / 右侧抽屉
    private var framedTab: String? = null
    private var rightOpen = false
    private lateinit var rightPanel: ScrollView          // 外层：负责滑出/滑入动画
    private lateinit var rightPanelBody: LinearLayout    // 内层：真正的内容容器
    private lateinit var drawerDivider: View
    private lateinit var drawerScroll: ScrollView
    private lateinit var editName: EditText
    private lateinit var editComposer: EditText
    private lateinit var editCharter: EditText
    private lateinit var editLevel: EditText
    private lateinit var editBpm: EditText
    private lateinit var editSpeed: EditText
    private lateinit var editLinePos: EditText
    private lateinit var editDelay: EditText
    private lateinit var editBpmOffset: EditText
    private lateinit var editHLines: EditText
    private lateinit var editVLines: EditText
    private lateinit var txtMusic: TextView
    private lateinit var txtImage: TextView
    private lateinit var txtLastMod: TextView
    private lateinit var txtCreated: TextView
    // 联机面板
    private var coopPw = ""
    private var coopLen = 4                  // 密码位数（可调 1~8）
    private var coopPanelMode = "host"       // "host"=从谱子进来（只能服务端） "client"=从＋进来（只能客户端）
    private var coopLenView: TextView? = null
    private var coopPwView: TextView? = null
    private var coopStatus: TextView? = null
    private var coopIpBox: EditText? = null
    private var coopPortBox: EditText? = null
    private var quickHostBtn: TextView? = null
    private var clientJoinBtn: TextView? = null
    private var quickJoinBtn: TextView? = null
    private var coopPlayersBox: LinearLayout? = null
    // 快速服务端倒计时
    private var quickHosting = false
    private var quickLeft = 0
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    // AI 面板（聊天记录长期保存在本地，右上角可清空）
    private var aiChatMessages = mutableListOf<Pair<Boolean, String>>()   // true=我 false=AI
    private var aiChatBusy = false
    private var aiChatCancel: AiClient.Cancel? = null
    private var aiChatCol: LinearLayout? = null
    /** 聊天记录是否已经从本地读过（避免每次重建面板都重复读盘） */
    private var aiChatLoaded = false
    /** 会话代数：清空记录时 +1，异步回复回来时据此判断要不要丢弃 */
    private var aiChatGen = 0
    /** 悬浮在右侧抽屉底部的输入条（键盘弹出时跟着上移） */
    private var aiBarView: LinearLayout? = null
    /** 悬浮在右侧抽屉右上角的「撤回 / 清空」（不随聊天记录滚动） */
    private var aiHeaderView: LinearLayout? = null
    /** AI 代理操作的撤回栈（每项 = 说明 + 逆向操作） */
    private val agentUndo = ArrayDeque<Pair<String, () -> Unit>>()

    // BPM 检测（本地 BPM Detect）：进度弹窗 + 取消
    private var bpmDlg: android.app.AlertDialog? = null
    private var bpmBar: android.widget.ProgressBar? = null
    private var bpmInfo: TextView? = null
    private var bpmOk: android.widget.Button? = null
    private var bpmCancel: AiClient.Cancel? = null

    private val tabs = mutableListOf<TabData>()
    private var current = 0
    /** 与 tabs 一一对应的标签控件（用来就地刷新标签名） */
    private val tabChips = ArrayList<TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 崩溃时把堆栈 + 崩溃前的 DebugLog 落盘（进程重启后内存日志会丢）
        CrashLog.install(this)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyFullscreen()
        setContentView(R.layout.activity_main)
        // 项目文件放应用专属外部目录（用户可见、卸载自动删除）；拿不到外部存储时退回内部
        ProjectStorage.init(getExternalFilesDir(null) ?: filesDir, filesDir)
        ProjectStorage.migrateLegacy()

        tabBar = findViewById(R.id.tabBar)
        sideBar = findViewById(R.id.sideBar)
        drawerScrim = findViewById(R.id.drawerScrim)
        drawerPanel = findViewById(R.id.drawerPanel)
        drawerList = findViewById(R.id.drawerList)
        drawerScroll = findViewById(R.id.drawerScroll)
        rightPanel = findViewById(R.id.rightPanel)
        rightPanelBody = findViewById(R.id.rightPanelBody)
        drawerDivider = findViewById(R.id.drawerDivider)
        editName = findViewById(R.id.editName)
        editComposer = findViewById(R.id.editComposer)
        editCharter = findViewById(R.id.editCharter)
        editLevel = findViewById(R.id.editLevel)
        editBpm = findViewById(R.id.editBpm)
        editSpeed = findViewById(R.id.editSpeed)
        editLinePos = findViewById(R.id.editLinePos)
        editDelay = findViewById(R.id.editDelay)
        editBpmOffset = findViewById(R.id.editBpmOffset)
        editHLines = findViewById(R.id.editHLines)
        editVLines = findViewById(R.id.editVLines)
        txtMusic = findViewById(R.id.txtMusic)
        txtImage = findViewById(R.id.txtImage)
        txtLastMod = findViewById(R.id.txtLastMod)
        txtCreated = findViewById(R.id.txtCreated)
        Coop.appContext = applicationContext
        // 上次被划掉时可能留下房间媒体（客户端本地不该留东西），启动时清掉
        if (!Coop.isInRoom()) {
            try { File(filesDir, "roommedia").deleteRecursively() } catch (_: Exception) {}
        }
        bindCoopCallbacks()

        findViewById<View>(R.id.btnPickMusic).setOnClickListener {
            pendingTabId = tabs.getOrNull(current)?.id
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            startActivityForResult(i, REQ_MUSIC)
        }
        findViewById<View>(R.id.btnPickImage).setOnClickListener {
            pendingTabId = tabs.getOrNull(current)?.id
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
            }
            startActivityForResult(i, REQ_IMAGE)
        }
        findViewById<View>(R.id.btnCalibrate).setOnClickListener {
            startActivityForResult(Intent(this, CalibrationActivity::class.java), REQ_CALIB)
        }
        findViewById<View>(R.id.btnStart).setOnClickListener { startRecord() }
        // 「检测 BPM」：本地 BPM Detect 分析当前项目的音乐（不需要联网/AI）
        findViewById<View>(R.id.btnDetectBpm).setOnClickListener { detectBpmDialog() }
        findViewById<View>(R.id.btnImport).setOnClickListener { openImportChart(forPlayPage = false) }

        // 只有第一次用（没有存档）才自动建一个项目；用户把标签全删了要能保持空着
        val hadSaved = loadTabs()
        // 旧版内部路径 → 新外部目录（只改真的已经搬过去的文件）
        for (t in tabs) {
            t.music = ProjectStorage.remapLegacyUri(t.music)
            t.image = ProjectStorage.remapLegacyUri(t.image)
        }
        if (!hadSaved) tabs.add(TabData())
        // 选曲页自己的谱面库（必须在 cleanupCaches / renderTabs 之前读：旧数据要从 tabs 里搬出去）
        loadPlayCharts()
        saveTabs()
        cleanupCaches()                  // 启动时清掉临时产物与已删项目留下的孤儿缓存
        if (tabs.isEmpty()) clearInputs() else restore(tabs[current])
        renderTabs()
        setupProjectDrawer()
        applySideBarTouchArea()
        migrateMediaToProjectDirs()       // 旧项目素材在后台复制进应用目录
        // 灰条判定区跟随"触摸兼容"：编辑页切换后回到主界面要生效
        findViewById<View>(R.id.sideBarTouch).post { applySideBarTouchArea() }
        setupPlayPage()
        maybeShowPrivacy()
    }

    /** 首次启动必须先同意隐私政策；同意后记录在本地，不再重复弹出 */
    private fun maybeShowPrivacy() {
        if (getSharedPreferences("frphi_privacy", 0).getBoolean("accepted", false)) return
        showPrivacyDialog(true)
    }

    /** 安卓原生风格隐私政策弹窗：首次启动=同意/不同意；从关于页查看=仅关闭 */
    private fun showPrivacyDialog(firstRun: Boolean) {
        val policy = try {
            assets.open("privacy_policy.txt").bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            "隐私政策读取失败：" + e.message
        }
        val tv = TextView(this).apply {
            text = policy
            textSize = 12f
            setTextColor(0xFF222222.toInt())
            setLineSpacing(dp(2).toFloat(), 1.2f)
            setPadding(dp(22), dp(12), dp(22), dp(12))
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this).apply { addView(tv) }
        // 高度交给正文（ScrollView）来固定，window 本身用 WRAP_CONTENT：
        // 如果直接把 window 高度钉成 82% 屏高，圆角主题的 ROM 会因圆角内边距把底部按钮挤出窗口裁掉。
        val bodyH = (resources.displayMetrics.heightPixels * 0.82f - dp(130))
            .toInt().coerceAtLeast(dp(220))
        val holder = android.widget.FrameLayout(this).apply {
            addView(scroll, android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, bodyH
            ))
        }
        val builder = KbAlertBuilder(this)
            .setTitle("FRPHI 隐私政策")
            .setView(holder)
            .setCancelable(!firstRun)
        if (firstRun) {
            builder.setPositiveButton("同意") { d, _ ->
                getSharedPreferences("frphi_privacy", 0).edit()
                    .putBoolean("accepted", true).apply()
                d.dismiss()
            }
            builder.setNegativeButton("不同意") { _, _ -> finishAffinity() }
        } else {
            builder.setPositiveButton("关闭", null)
        }
        val dialog = builder.create()
        dialog.setOnShowListener {
            // 只固定宽度，高度交给内容自适应 —— 保证底部按钮任何 ROM 上都能完整显示
            dialog.window?.setLayout(
                (resources.displayMetrics.widthPixels * 0.72f).toInt(),
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        dialog.show()
    }

    /** 从 SharedPreferences 恢复标签列表（退出重进保留项目与草稿 id） */
    private fun loadTabs(): Boolean {
        try {
            val raw = getSharedPreferences("frphi_tabs", 0).getString("tabs", null) ?: return false
            val arr = org.json.JSONArray(raw)
            val seen = HashSet<String>()
            for (i in 0 until arr.length()) {
                val t = TabData.fromJson(arr.getJSONObject(i))
                // id 是草稿/素材目录的唯一键：空或重复会导致两个标签共用同一份文件，
                // 删一个就把另一个的草稿和素材一起清掉。这里统一补成新的唯一 id。
                if (!seen.add(t.id)) t.id = java.util.UUID.randomUUID().toString()
                seen.add(t.id)
                tabs.add(t)
            }
            return true
        } catch (_: Exception) {
            return false
        }
    }

    /** 保存标签列表 */
    private fun saveTabs() {
        try {
            val arr = org.json.JSONArray()
            // 客户端房间项目不落盘（本地什么都不存）
            for (t in tabs) if (t.roomRole != "client") arr.put(t.toJson())
            getSharedPreferences("frphi_tabs", 0).edit().putString("tabs", arr.toString()).apply()
        } catch (_: Exception) {}
    }

    /**
     * 清理不再需要的缓存（启动时跑一次，全部 best-effort）：
     *  1) cacheDir 里的一次性产物（导出 pez / 剪贴板 / 视频导出的音频 / 校音 wav / 资源包解压临时目录）
     *  2) 项目已删除后剩下的草稿与素材目录
     *  3) 没有任何项目再引用的 AI 生成歌曲
     *  4) 内存缩略图缓存里已经不存在的项目
     */
    private fun cleanupCaches() {
        // 存活的项目 = 主界面标签 + 选曲页自己的谱面库（两边都不许被当成孤儿删掉）
        val ids = (tabs.map { it.id } + playTabs.map { it.id }).toHashSet()
        try {
            for (n in listOf("pez", "respack_tmp")) File(cacheDir, n).deleteRecursively()
            for (n in listOf("export.pez", "clip.frclip", "imported_audio.wav", "calibration.wav")) {
                File(cacheDir, n).delete()
            }
        } catch (_: Exception) {}
        try {
            ProjectStorage.draftsDir().listFiles()?.forEach { f ->
                if (f.name.endsWith(".json") && f.name.removeSuffix(".json") !in ids) f.delete()
            }
        } catch (_: Exception) {}
        try {
            ProjectStorage.importedRoot().listFiles()?.forEach { f ->
                if (f.isDirectory && f.name !in ids) f.deleteRecursively()
            }
        } catch (_: Exception) {}
        try {
            // 项目素材副本：项目已删除 → 整份清掉
            ProjectStorage.mediaRoot().listFiles()?.forEach { f ->
                if (f.isDirectory && f.name !in ids) f.deleteRecursively()
            }
        } catch (_: Exception) {}
        try {
            // AI 删除项目的撤回副本只活到重启（撤回记录在内存里，重启就没意义了）
            ProjectStorage.mediaTrashRoot().deleteRecursively()
        } catch (_: Exception) {}
        try {
            val refs = (tabs.mapNotNull { it.music } + playTabs.mapNotNull { it.music }).toHashSet()
            File(filesDir, "music").listFiles()?.forEach { f ->
                val mine = f.name.startsWith("ai_song_") || f.name.startsWith("video_")
                if (mine && android.net.Uri.fromFile(f).toString() !in refs) f.delete()
            }
        } catch (_: Exception) {}
        drawerThumbs.keys.toList().forEach { if (it !in ids) drawerThumbs.remove(it) }
    }

    // ---------------- 标签栏 ----------------
    /** 标签栏（浏览器式）：显示项目标签 + ＋ 新建；点标签切换、长按标签删除 */
    // ---------------------------------------------------------------- 左侧项目抽屉
    private fun setupProjectDrawer() {
        // 点背景 / 点别的项目 = 一级一级关：① 右抽屉 ② 取消框选（也算一级）③ 收左抽屉
        drawerScrim.setOnClickListener { if (!dismissOneLevel()) openDrawer(false) }
        // 点抽屉里的空白处也按"一级一级关"来（右抽屉 → 取消框选 → 收抽屉）
        drawerPanel.setOnClickListener { if (!dismissOneLevel()) openDrawer(false) }
        drawerScroll.setOnClickListener { if (!dismissOneLevel()) openDrawer(false) }
        buildCoopPanel()
        // 灰条：按住上下滑 → 调出抽屉；松手也算（点一下也能开）
        // 判定区域默认就是灰条本身（左右各放宽一点点）；「触摸兼容」开启时再明显放大，
        // 和编辑页里的触摸兼容是同一个开关（frphi_rec 的 compatMode）。
        findViewById<View>(R.id.sideBarTouch).setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { drawerBarDownY = ev.rawY; drawerBarPressed = true; true }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (!drawerOpen && Math.abs(ev.rawY - drawerBarDownY) > dp(6)) openDrawer(true)
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    if (drawerBarPressed && !drawerOpen) openDrawer(true)
                    drawerBarPressed = false
                    true
                }
                else -> false
            }
        }
        // 先摆到屏幕左侧外面，打开时才有滑入动画
        drawerPanel.post { if (!drawerOpen) drawerPanel.translationX = -(drawerPanel.width + dp(20)).toFloat() }
        openDrawer(false)
    }

    private var drawerBarDownY = 0f
    private var drawerBarPressed = false

    /** 「其他 → 操作 → 隐藏灰条」：只隐藏视觉（alpha），触摸判定区域不变 */
    private fun applySideBarVisibility() {
        val hide = try {
            getSharedPreferences("frphi_rec", 0).getBoolean("hideSideBars", false)
        } catch (_: Exception) { false }
        val a = if (hide) 0f else 1f
        findViewById<View>(R.id.sideBar)?.alpha = a
        findViewById<View>(R.id.sideBarRight)?.alpha = a
        findViewById<View>(R.id.sideBarRightPlay)?.alpha = a
    }

    /** 灰条判定区：默认只有灰条本身那么大，触摸兼容开启时放大（跟随编辑页的那个开关） */
    private fun applySideBarTouchArea() {
        val compat = try {
            getSharedPreferences("frphi_rec", 0).getInt("compatMode", 0) >= 1
        } catch (_: Exception) { false }
        // 左抽屉灰条 + 主界面右灰条 + 选曲页右灰条：三个都跟「触摸兼容」走
        for (id in intArrayOf(
            R.id.sideBarTouch, R.id.sideBarRightTouch, R.id.sideBarRightPlayTouch
        )) {
            val v = findViewById<View>(id) ?: continue
            val lp = v.layoutParams ?: continue
            lp.width = dp(if (compat) 36 else 12)
            lp.height = dp(if (compat) 324 else 264)
            v.layoutParams = lp
        }
    }

    private fun openDrawer(open: Boolean) {
        if (drawerOpen == open) return
        if (!open) { focusOverlay?.clear(); kbDrawerIndex = -1 }   // 抽屉收起：撤掉键盘焦点虚线框
        drawerOpen = open
        if (open) {
            renderProjectDrawer()
            drawerScrim.visibility = View.VISIBLE
            drawerPanel.visibility = View.VISIBLE
            if (drawerPanel.translationX == 0f) drawerPanel.translationX = -(drawerPanel.width + dp(20)).toFloat()
            drawerPanel.animate().translationX(0f).setDuration(170).start()
            drawerSideBarFade(true)
        } else {
            closeRightPanel()
            framedTab = null
            drawerScrim.visibility = View.GONE
            drawerPanel.animate().translationX(-drawerPanel.width.toFloat() - dp(20)).setDuration(160)
                .withEndAction { drawerPanel.visibility = View.GONE }.start()
            drawerSideBarFade(false)
        }
    }

    /**
     * 主界面抽屉"点别处"的一级：① 右抽屉开着 → 只关右抽屉；② 有红框 → 只取消框选（也算一级）；
     * ③ 都没有 → 返回 false，由调用方去收左抽屉。
     * 返回 true = 这次点击已经被"关一层"吃掉了（不再切项目/不再做别的）。
     */
    private fun dismissOneLevel(): Boolean = when {
        rightOpen -> { closeRightPanel(); true }
        // 蓝框（房间副本）还在时红框不能消失 —— 两个是绑定的，跳过这一级
        framedTab != null && framedTab != boundSourceId() -> {
            framedTab = null; renderProjectDrawer(); true
        }
        else -> false
    }

    /** 右侧抽屉的实际宽度：GONE 的 View 还没测量时 getWidth() 是 0，用 XML 里的 304dp 兜底 */
    private fun rightPanelW(): Float =
        if (rightPanel.width > 0) rightPanel.width.toFloat() else dp(304).toFloat()

    /** 打开右侧抽屉（宽度 = 左抽屉 2 倍，紧贴左抽屉右边，中间黑线分隔） */
    private fun openRightPanel() {
        // 按 coopPanelMode 重建：host=服务端 / client=客户端 / about=版权声明 / respack=资源包
        aiBarView?.visibility = View.GONE
        aiHeaderView?.visibility = View.GONE
        when (coopPanelMode) {
            "about" -> buildAboutPanel()
            "respack" -> buildRespackPanel()
            "aiChat" -> buildAiChatPanel()
            "aiSettings" -> buildAiSettingsPanel()
            else -> buildCoopPanel()
        }
        val leftW = drawerPanel.width.toFloat()
        val target = leftW + dp(2)
        drawerDivider.translationX = leftW          // 黑线紧贴左抽屉右边
        drawerDivider.visibility = View.VISIBLE
        rightPanel.visibility = View.VISIBLE
        // 收起过（GONE）之后 getWidth() = 0，直接用 width 算"收起位置"会得到 target 本身
        // → 起始位置 = 终点位置，看起来就是"瞬间出现、没有滑出动画"。所以必须用兜底宽度。
        val w = rightPanelW()
        rightPanel.animate().cancel()
        rightPanel.translationX = target - w        // 先摆在左抽屉背后（收起）
        rightOpen = true
        rightPanel.alpha = 1f
        rightPanel.animate().translationX(target).setDuration(170).start()
        renderProjectDrawer()
    }

    private fun closeRightPanel() {
        if (!rightOpen) return
        rightOpen = false
        aiBarView?.visibility = View.GONE
        aiHeaderView?.visibility = View.GONE
        val leftW = drawerPanel.width.toFloat()
        // 收回时只滑到左抽屉右边（它的右边缘正好贴着左抽屉），同时淡出，避免从左抽屉的
        // 半透明背景里透出来
        rightPanel.animate()
            .translationX(leftW + dp(2) - rightPanelW())
            .alpha(0f)
            .setDuration(150)
            .withEndAction {
                rightPanel.visibility = View.GONE
                rightPanel.alpha = 1f
                drawerDivider.visibility = View.GONE
            }.start()
    }

    private fun drawerSideBarFade(open: Boolean) {
        sideBar.animate().alpha(if (open) 0f else 1f).setDuration(120).start()
    }

    /** 缩略图（背景图）；没有就画一个占位色块 + 首字 */
    private fun thumbFor(t: TabData): android.graphics.Bitmap? {
        val key = t.id
        if (drawerThumbs.containsKey(key)) return drawerThumbs[key]
        var bmp: android.graphics.Bitmap? = null
        val uriStr = t.image
        if (!uriStr.isNullOrEmpty()) {
            try {
                val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 }
                contentResolver.openInputStream(android.net.Uri.parse(uriStr))?.use { ins ->
                    bmp = android.graphics.BitmapFactory.decodeStream(ins, null, opts)
                }
            } catch (_: Exception) { bmp = null }
        }
        if (bmp == null) {
            val size = dp(120)
            val b = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(b)
            c.drawColor(0xFF3A4150.toInt())
            val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFFFFFFF.toInt(); textSize = size * 0.42f; textAlign = android.graphics.Paint.Align.CENTER
            }
            val label = t.name.ifEmpty { "?" }.take(1)
            val fm = p.fontMetrics
            c.drawText(label, size / 2f, size / 2f - (fm.ascent + fm.descent) / 2f, p)
            bmp = b
        }
        drawerThumbs[key] = bmp
        return bmp
    }

    private fun renderProjectDrawer() {
        drawerList.removeAllViews()
        drawerItems.clear()
        // 最上面：和"没设置图片的项目"一样的占位块，只有一个「+」，点开联机（只作为客户端）
        run {
            val item = LinearLayout(this)
            item.orientation = LinearLayout.VERTICAL
            item.setPadding(dp(4), dp(6), dp(4), dp(8))     // 和普通项目项一致 → 宽度也一致
            val plus = TextView(this)
            plus.text = "+"
            plus.gravity = android.view.Gravity.CENTER
            plus.setTextColor(0x66FFFFFF.toInt())
            plus.textSize = 28f
            plus.includeFontPadding = false
            plus.setBackgroundColor(0x22FFFFFF)             // 没设图片的项目就是这块底色（无圆角）
            plus.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38)   // 高度 = 项目图片的一半
            )
            item.addView(plus)
            item.setOnClickListener {
                coopPanelMode = "client"
                openRightPanel()
            }
            item.setOnLongClickListener {
                coopPanelMode = "respack"
                openRightPanel()
                true
            }
            drawerList.addView(item)
        }
        // 「联机」下面：同款占位块，写着「日志」，点一下导出全部日志；长按看版权声明
        run {
            val item = LinearLayout(this)
            item.orientation = LinearLayout.VERTICAL
            item.setPadding(dp(4), 0, dp(4), dp(8))
            val tv = TextView(this)
            tv.text = "日志"
            tv.gravity = android.view.Gravity.CENTER
            tv.setTextColor(0xAAFFFFFF.toInt())
            tv.textSize = 13f
            tv.includeFontPadding = false
            tv.setBackgroundColor(0x22FFFFFF)
            tv.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38)   // 高度 = 项目图片的一半
            )
            item.addView(tv)
            item.setOnClickListener { exportAllLogs() }
            item.setOnLongClickListener {
                coopPanelMode = "about"
                openRightPanel()
                true
            }
            drawerList.addView(item)
        }
        if (tabs.isEmpty()) {
            val tv = TextView(this)
            tv.text = "还没有项目"
            tv.setTextColor(0x99FFFFFF.toInt())
            tv.textSize = 12f
            drawerList.addView(tv)
            addAiDrawerItem()
            return
        }
        for ((i, t) in tabs.withIndex()) {
            val item = LinearLayout(this)
            item.orientation = LinearLayout.VERTICAL
            item.setPadding(dp(4), dp(6), dp(4), dp(8))
            val name = TextView(this)
            name.text = t.name.ifEmpty { "未命名" }
            name.setTextColor(if (i == current) 0xFF00E5FF.toInt() else 0xFFFFFFFF.toInt())
            name.textSize = 13f
            name.maxLines = 1
            name.ellipsize = android.text.TextUtils.TruncateAt.END
            item.addView(name)
            // 框的颜色：蓝=服务端副本（始终蓝框）/ 绿=客户端加入的房间 / 紫=MC传谱的伪房主项目 / 红=被框选
            val frameColor = when {
                t.roomRole == "host" -> FRAME_BLUE
                t.roomRole == "client" -> FRAME_GREEN
                t.roomRole == "pseudo" -> FRAME_PURPLE
                // 蓝框副本绑定的那个项目：红框一直留着（两个框是一对的）
                t.id == framedTab || t.id == boundSourceId() -> 0xFFFF5252.toInt()
                else -> 0
            }
            if (frameColor != 0) {
                val gd = android.graphics.drawable.GradientDrawable()
                gd.setColor((frameColor and 0x00FFFFFF) or 0x22000000)
                gd.setStroke(dp(2), frameColor)
                // 直角框（用户点名：左侧抽屉的红/紫/绿/蓝框都不要圆角）
                gd.cornerRadius = 0f
                item.background = gd
            }
            if (t.roomRole != null) {
                val sub = TextView(this)
                sub.text = when (t.roomRole) {
                    "host" -> "联机 · 服务端副本"
                    "pseudo" -> "联机 · 传谱者（伪房主）"
                    else -> "联机 · 已加入房间"
                }
                sub.setTextColor(
                    when (t.roomRole) {
                        "host" -> 0xFF7FB6FF.toInt()
                        "pseudo" -> 0xFFC79BFF.toInt()
                        else -> 0xFF7CFF9B.toInt()
                    }
                )
                sub.textSize = 10f
                item.addView(sub)
            }
            val img = android.widget.ImageView(this)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(76))
            lp.topMargin = dp(4)
            img.layoutParams = lp
            img.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            img.setBackgroundColor(0x22FFFFFF)
            img.setImageBitmap(thumbFor(t))
            item.addView(img)
            drawerList.addView(item)
            drawerItems.add(item)
            attachDrawerItem(item, i)
        }
        addAiDrawerItem()
    }

    /** 项目列表最下方的「AI」按钮：点=聊天抽屉，长按=接口设置抽屉 */
    private fun addAiDrawerItem() {
        val item = LinearLayout(this)
        item.orientation = LinearLayout.VERTICAL
        item.setPadding(dp(4), dp(2), dp(4), dp(8))
        val tv = TextView(this)
        tv.text = "AI"
        tv.gravity = android.view.Gravity.CENTER
        tv.setTextColor(0xAAFFFFFF.toInt())
        tv.textSize = 13f
        tv.includeFontPadding = false
        tv.setBackgroundColor(0x22FFFFFF)
        tv.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(38)
        )
        item.addView(tv)
        item.setOnClickListener {
            coopPanelMode = "aiChat"
            openRightPanel()
        }
        item.setOnLongClickListener {
            coopPanelMode = "aiSettings"
            openRightPanel()
            true
        }
        drawerList.addView(item)
    }

    /** 单项手势：点=切换项目；长按0.5s=试听；长按0.3s后上下拖=排序；左滑=删除 */
    /** 单项手势：点=切项目；长按0.5s后上下拖=排序；左滑=删除；右滑=导出 pez（阈值 80% 项宽） */
    private fun attachDrawerItem(item: View, index: Int) {
        var downRawX = 0f
        var downRawY = 0f
        var dragging = false
        var swiping = false
        var canDragY = false
        var armedLong = false          // 长按 0.5s 触发（松手时用来"框住"）
        var pending: Runnable? = null
        item.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    dragging = false
                    swiping = false
                    canDragY = false
                    armedLong = false
                    // 键盘 "/" 会把 downTime 往前拨 600ms ⇒ 长按意图立刻成立，不用真等 0.5 秒。
                    // 手指按下时 eventTime - downTime ≈ 0，仍走原来的 500ms 计时。
                    if (ev.eventTime - ev.downTime >= 500L) {
                        canDragY = true
                        armedLong = true
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                    } else {
                        // 先不抢手势：竖滑交给外层 ScrollView（列表能滚）；长按到点才接管
                        pending = Runnable {
                            canDragY = true
                            armedLong = true
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                            v.translationZ = dp(12).toFloat()  // 抬到最上层：否则拖最上面那个时缩略图会被下面的项盖住
                            v.animate().scaleX(1.1f).scaleY(1.1f).setDuration(90).start()
                        }.also { v.postDelayed(it, 500) }
                    }
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    // 横向意图一露头就禁止外层 ScrollView 抢手势 —— 否则手指稍微带点竖直弧度，
                    // 滑动就被列表滚动截走（这就是"项目滑动困难、不灵敏"的根因；
                    // 判定线/剪贴板是画布自绘，没有这个竞争，所以顺滑得多）
                    if (!dragging && Math.abs(dx) > dp(6) && Math.abs(dx) > Math.abs(dy) * 0.9f) {
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (!dragging && !swiping) {
                        if (Math.abs(dx) > dp(8) && Math.abs(dx) > Math.abs(dy) * 0.9f) {
                            swiping = true                        // 左右：秒拖
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                            pending?.let { v.removeCallbacks(it) }
                        } else if (canDragY && Math.abs(dy) > dp(8)) {
                            dragging = true                       // 上下：长按之后才拖
                        }
                    }
                    if (dragging) {
                        v.translationY = dy
                        val newTo = (index + Math.round(dy / dp(96).toFloat())).coerceIn(0, tabs.lastIndex)
                        // 只有"插入位真的变了"才让其它项动，且用 130ms 动画让位（原来是瞬间贴过去）
                        if (newTo != drawerDragTo) {
                            drawerDragTo = newTo
                            val itemH = dp(96).toFloat()
                            for ((k, c) in drawerItems.withIndex()) {
                                if (c === v) continue
                                val target = when {
                                    index < drawerDragTo && k in (index + 1)..drawerDragTo -> -itemH
                                    index > drawerDragTo && k in drawerDragTo until index -> itemH
                                    else -> 0f
                                }
                                c.animate().translationY(target).setDuration(130).start()
                            }
                        }
                        true
                    }
                    else if (swiping) { v.translationX = dx; true }
                    else true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    pending?.let { v.removeCallbacks(it) }
                    val up = ev.actionMasked == android.view.MotionEvent.ACTION_UP
                    v.animate().scaleX(1f).scaleY(1f).setDuration(90).start()
                    v.translationZ = 0f
                    val need = v.width.toFloat().coerceAtLeast(dp(80).toFloat()) * 0.6f
                    if (dragging) {
                        v.animate().translationY(0f).setDuration(120).start()
                        for (c in drawerItems) if (c !== v) c.animate().translationY(0f).setDuration(120).start()
                        if (up && drawerDragTo != index) {
                            val curId = tabs.getOrNull(current)?.id
                            val it2 = tabs.removeAt(index)
                            tabs.add(drawerDragTo.coerceIn(0, tabs.size), it2)
                            current = tabs.indexOfFirst { it.id == curId }.coerceAtLeast(0)
                            saveTabs(); renderTabs(); renderProjectDrawer()
                        }
                    } else if (swiping) {
                        val outL = v.translationX <= -need
                        val outR = v.translationX >= need
                        val roomRole = tabs.getOrNull(index)?.roomRole
                        // ★ 伪房主的紫框只是本地「传谱源」项目，不是房间：左滑它**不关房**。
                        //   关房只认蓝色框项目（roomRole == "host"）。
                        if (roomRole != null && roomRole != "pseudo") {
                            v.animate().translationX(0f).setDuration(120).start()
                            if (up && outL) {
                                // 左滑：蓝框 = 服务端退出弹窗；绿框 = 客户端退出弹窗
                                if (roomRole == "host") askExitHostRoom() else askExitClientRoom()
                            } else if (up && outR && roomRole == "client") {
                                // 右滑绿框：把服务端当前谱面拷一份到本地（放最后）
                                copyRoomChartToLocal()
                            } else if (up && outR && roomRole == "host") {
                                // 右滑蓝框：把副本内容同步回被红框框住的那个项目（要确认）
                                askSaveRoomCopyToSource()
                            }
                            return@setOnTouchListener true
                        }
                        if (up && outL) {
                            KbAlertBuilder(this)
                                .setTitle("删除项目")
                                .setMessage("删除「" + tabs[index].name.ifEmpty { "未命名" } + "」？")
                                .setPositiveButton("删除") { _, _ -> deleteTab(index); renderProjectDrawer() }
                                .setNegativeButton("取消", null)
                                .show()
                        } else if (up && outR) {
                            // 右滑：弹窗（底部一排按钮）选「取消 / [MC传谱] / 复制 / 导出谱面」
                            showChartOpsDialog(index)
                        }
                        v.animate().translationX(0f).setDuration(140).start()
                    } else if (up) {
                        val id = tabs[index].id
                        val room = tabs[index].roomRole
                        if (room != null) {
                            // 联机项目：点一下直接进编辑（客户端进的是服务端那份谱面）
                            openRecordAt(index)
                            openDrawer(false)
                            return@setOnTouchListener true
                        }
                        when {
                            armedLong -> {          // 键盘 "/"（或手指长按）：第一次框住
                                if (framedTab == id) {
                                    // 已经框住：再按一次 = 打开联机界面，不是取消框住
                                    coopPanelMode = "host"
                                    openRightPanel()
                                } else {
                                    framedTab = id
                                    renderProjectDrawer()
                                }
                            }
                            framedTab == id || id == boundSourceId() -> {   // 点已框住/绑定的 → 右侧抽屉（只作为服务端）
                                coopPanelMode = "host"
                                openRightPanel()
                            }
                            else -> {
                                // 点别的项目 = 和点背景一个意思：一级一级关（右抽屉 → 取消框选 → 收抽屉），
                                // 关掉一层就到此为止，不切项目
                                if (!dismissOneLevel()) {
                                    switchTab(index)              // 没东西可关 → 正常单击切项目
                                    openDrawer(false)
                                }
                            }
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }

    /** 复制一个项目（草稿一起复制），放在项目列表末尾 */
    private fun duplicateTab(index: Int) {
        val src = tabs.getOrNull(index) ?: return
        val t = TabData()
        t.name = src.name            // 复制的项目保持同名（用户要求）
        t.composer = src.composer
        t.charter = src.charter
        t.level = src.level
        t.bpm = src.bpm
        t.speed = src.speed
        t.linePos = src.linePos
        t.delay = src.delay
        t.bpmOffset = src.bpmOffset
        t.hLines = src.hLines
        t.vLines = src.vLines
        t.music = src.music
        t.image = src.image
        t.musicLabel = src.musicLabel
        t.imageLabel = src.imageLabel
        // 草稿复制一份（id 不同）
        try {
            val a = ProjectStorage.draftFile(src.id)
            if (a.exists()) {
                val b = ProjectStorage.draftFile(t.id)
                b.parentFile?.mkdirs()
                b.writeText(a.readText())
            }
        } catch (_: Exception) {}
        // 素材也复制一份到新项目自己的目录：两个项目共用一个文件的话，
        // 删掉其中一个会把另一个的音频/图片一起删掉。
        try {
            val srcDir = projectMediaDir(src.id)
            if (srcDir.isDirectory) {
                val dstDir = projectMediaDir(t.id)
                dstDir.deleteRecursively()
                srcDir.copyRecursively(dstDir, overwrite = true)
                dstDir.listFiles()?.firstOrNull { it.name.startsWith("music.") }?.let {
                    t.music = Uri.fromFile(it).toString()
                }
                dstDir.listFiles()?.firstOrNull { it.name.startsWith("image.") }?.let {
                    t.image = Uri.fromFile(it).toString()
                }
            }
            // 导入谱面的素材（含图片线的图）在 imported/<id>/ 里（不在 project_media），也要复制一份
            // —— 图片线的图现在跟着项目走（就在这个目录），不复制的话复制出来的项目图片全丢
            val srcImported = ProjectStorage.importedDir(src.id)
            if (srcImported.isDirectory) {
                val dstImported = ProjectStorage.importedDir(t.id)
                dstImported.deleteRecursively()
                srcImported.copyRecursively(dstImported, overwrite = true)
            }
            // 导入谱面的素材在 imported/<id>/ 里（不在 project_media），也要复制一份
            val srcMusic = src.music?.let { runCatching { Uri.parse(it) }.getOrNull() }
            if (srcMusic != null && !isProjectMediaUri(srcMusic, src.id)) {
                copyMediaToProject(t.id, REQ_MUSIC, srcMusic, displayNameOf(srcMusic))?.let {
                    t.music = it.toString()
                }
            }
            val srcImage = src.image?.let { runCatching { Uri.parse(it) }.getOrNull() }
            if (srcImage != null && !isProjectMediaUri(srcImage, src.id)) {
                copyMediaToProject(t.id, REQ_IMAGE, srcImage, displayNameOf(srcImage))?.let {
                    t.image = it.toString()
                }
            }
        } catch (_: Exception) {}
        tabs.add(t)                      // 复制到列表末尾
        saveTabs()
        renderTabs()
        renderProjectDrawer()
    }

    /**
     * 标签列表插入/删除之后，按 **id** 把「当前项目」找回来。
     * 以前只改下标：在当前项目的上面插一个标签，current 就指到别的项目上，
     * 下一次 saveCurrent() 会把「界面上那一份」写进刚插进来的副本里
     * —— 表现就是"开的是 light 的房间，进房间看到的却是别的项目"，
     * 导出也会因为这个副本的素材被抹空而失败。
     */
    private fun rebindCurrent(prevId: String?) {
        if (prevId != null) {
            val i = tabs.indexOfFirst { it.id == prevId }
            if (i >= 0) current = i
        }
        if (tabs.isEmpty()) current = 0
        else current = current.coerceIn(0, tabs.size - 1)
    }

    /** 直接从项目导出 .pez（读草稿 + 设置）；条件不足返回 false */
    private fun exportTabPez(t: TabData): Boolean {
        // 缺什么写进联机日志：导出失败时能直接看出是素材没了还是根本没草稿
        fun no(why: String): Boolean {
            val nm = t.name.ifEmpty { "未命名" }
            Coop.log("导出「" + nm + "」失败：" + why)
            return false
        }
        val img = t.image ?: return no("这个项目没有背景图")
        val music = t.music ?: return no("这个项目没有音频")
        val draftFile = ProjectStorage.draftFile(t.id)
        if (!draftFile.exists()) return no("还没有草稿（这个项目没进过编辑页）")
        val draft = DraftCodec.decode(draftFile.readText()) ?: return no("草稿文件读不出来")
        val meta = ChartMeta(
            name = t.name, composer = t.composer, charter = t.charter, level = t.level,
            bpm = t.bpm.toDoubleOrNull() ?: 120.0,
            speed = t.speed.toFloatOrNull()?.toDouble() ?: 1.0,
            linePosPct = t.linePos.toIntOrNull() ?: 60,
            delayMs = t.delay.toIntOrNull() ?: 0,
            hLines = t.hLines.toIntOrNull() ?: 4,
            vLines = t.vLines.toIntOrNull() ?: 8,
            musicUri = android.net.Uri.parse(music),
            imageUri = android.net.Uri.parse(img),
            tabId = t.id,
            bpmOffsetMs = round3(t.bpmOffset.toDoubleOrNull() ?: 0.0)
        )
        pendingExport = PendExport(
            meta, draft.lines, draft.notes, draft.noise, draft.extraEffects,
            ProjectStorage.importedDir(t.id)
        )
        val safe = t.name.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").ifEmpty { "未命名" }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_TITLE, safe + ".zip")
        }
        startActivityForResult(intent, REQ_EXPORT_TAB)
        return true
    }

    // ---------------------------------------------------------------- 标签拖动排序
    private var dragChip: View? = null
    private var dragFrom = -1
    private var dragTo = -1
    private var dragBaseLeft = 0f
    private var dragDownRawX = 0f
    private var lastRawX = 0f
    private var dragActive = false
    private var dragEndedAt = 0L
    private var dragMoved = false
    private var dragDownAt = 0L
    private var dragPending: Runnable? = null

    /** 手指靠近标签栏左右边缘时持续滚动（越靠边越快） */
    private val dragAutoScroll = object : Runnable {
        override fun run() {
            if (!dragActive) return
            val sv = tabBar.parent as? android.widget.HorizontalScrollView
            if (sv != null) {
                val loc = IntArray(2)
                sv.getLocationOnScreen(loc)
                val left = loc[0].toFloat()
                val right = left + sv.width
                val edge = dp(64).toFloat()
                var dx = 0f
                if (lastRawX < left + edge) {
                    dx = -(((left + edge - lastRawX) / edge).coerceIn(0f, 1f) * dp(20))
                } else if (lastRawX > right - edge) {
                    dx = ((lastRawX - (right - edge)) / edge).coerceIn(0f, 1f) * dp(20)
                }
                if (dx != 0f) {
                    sv.scrollBy(dx.toInt(), 0)
                    updateDragTarget()
                }
            }
            tabBar.postDelayed(this, 16)
        }
    }

    /** 按当前手指位置算出"插到第几个"，并让其它标签让位（实时跟手） */
    private fun updateDragTarget() {
        val chip = dragChip ?: return
        if (chip.width == 0) return
        val curCenter = dragBaseLeft + chip.width / 2f + chip.translationX
        var to = 0
        for (c in tabChips) {
            if (c === chip) continue
            if (c.left + c.width / 2f < curCenter) to++
        }
        val newTo = to.coerceIn(0, tabChips.size - 1)
        if (newTo == dragTo) return                       // 插入位没变：不动其它标签
        dragTo = newTo
        val w = (chip.width + dp(6)).toFloat()
        for ((k, c) in tabChips.withIndex()) {
            if (c === chip) continue
            val target = when {
                dragFrom < dragTo && k in (dragFrom + 1)..dragTo -> -w
                dragFrom > dragTo && k in dragTo until dragFrom -> w
                else -> 0f
            }
            c.animate().translationX(target).setDuration(130).start()
        }
    }

    /** 给一个标签挂上"长按 0.26s 后左右拖 = 换位置"（松手没拖动 = 删除确认） */
    private fun attachDrag(chip: View, index: Int, label: String) {
        chip.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    dragDownRawX = ev.rawX
                    lastRawX = ev.rawX
                    dragBaseLeft = v.left.toFloat()
                    dragFrom = index
                    dragTo = index
                    dragActive = false
                    dragMoved = false
                    dragDownAt = System.currentTimeMillis()
                    // 长按 0.5s 才进入拖动（放大 10%）；这期间的横滑交给标签栏滚动
                    dragPending = Runnable {
                        dragActive = true
                        dragChip = v
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        v.animate().scaleX(1.1f).scaleY(1.1f).setDuration(90).start()
                        tabBar.post(dragAutoScroll)
                    }.also { tabBar.postDelayed(it, 500) }
                    false          // 点击照常走
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    lastRawX = ev.rawX
                    val dx = ev.rawX - dragDownRawX
                    if (!dragActive) {
                        // 没进入拖动前横滑 = 滚动标签栏（取消长按）
                        if (Math.abs(dx) > dp(10)) {
                            dragPending?.let { tabBar.removeCallbacks(it); dragPending = null }
                        }
                        return@setOnTouchListener false
                    }
                    if (Math.abs(dx) > dp(2)) dragMoved = true
                    v.translationX = dx
                    updateDragTarget()
                    true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    dragPending?.let { tabBar.removeCallbacks(it); dragPending = null }
                    if (!dragActive) {
                        // 没拖动：按得够久（>500ms）就当作"删除标签"
                        if (ev.actionMasked == android.view.MotionEvent.ACTION_UP &&
                            System.currentTimeMillis() - dragDownAt > 500
                        ) {
                            KbAlertBuilder(this)
                                .setTitle("删除标签")
                                .setMessage("删除「$label」？该项目的配置将一并清除。")
                                .setPositiveButton("删除") { _, _ -> deleteTab(index) }
                                .setNegativeButton("取消", null)
                                .show()
                            return@setOnTouchListener true
                        }
                        return@setOnTouchListener false
                    }
                    dragActive = false
                    tabBar.removeCallbacks(dragAutoScroll)
                    dragEndedAt = System.currentTimeMillis()
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    v.animate().scaleX(1f).scaleY(1f).setDuration(80).start()
                    val from = dragFrom
                    val to = dragTo
                    if (ev.actionMasked == android.view.MotionEvent.ACTION_UP && dragMoved && to != from) {
                        val item = tabs.removeAt(from)
                        tabs.add(to, item)
                        current = when {
                            current == from -> to
                            from < current && current <= to -> current - 1
                            to <= current && current < from -> current + 1
                            else -> current
                        }
                        saveTabs()
                        renderTabs()
                    } else {
                        v.animate().translationX(0f).setDuration(120).start()
                        for (c in tabChips) if (c !== v) c.animate().translationX(0f).setDuration(120).start()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun renderTabs() {
        tabBar.removeAllViews()
        tabChips.clear()
        for ((i, t) in tabs.withIndex()) {
            val chip = TextView(this)
            val label = t.name.ifEmpty { "未命名" }
            chip.text = label
            chip.setTextSize(14f)
            chip.setPadding(dp(14), dp(8), dp(14), dp(8))
            chip.setTextColor(if (i == current) 0xFF1E88E5.toInt() else 0xFF667085.toInt())
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.marginEnd = dp(6)
            chip.layoutParams = lp
            chip.setOnClickListener {
                // 刚拖完的那一下不要当成点击
                if (System.currentTimeMillis() - dragEndedAt < 250) return@setOnClickListener
                switchTab(i)
            }
            attachDrag(chip, i, label)
            if (i == current) chip.setBackgroundResource(R.drawable.bg_btn_outline)
            tabChips.add(chip)
            tabBar.addView(chip)
        }
        // ＋ 新建标签
        val addBtn = TextView(this)
        addBtn.text = "＋"
        addBtn.setTextSize(18f)
        addBtn.setTextColor(0xFF1E88E5.toInt())
        addBtn.setPadding(dp(10), dp(6), dp(10), dp(6))
        addBtn.setOnClickListener {
            saveCurrent()
            tabs.add(TabData())
            current = tabs.lastIndex
            restore(tabs[current])
            saveTabs()
            renderTabs()
        }
        tabBar.addView(addBtn)
        // 标签多了之后自动滑到当前标签（标签栏外面套了 HorizontalScrollView）
        tabBar.post {
            val chip = tabChips.getOrNull(current) ?: return@post
            val sv = tabBar.parent as? android.widget.HorizontalScrollView ?: return@post
            val x = chip.left - (sv.width - chip.width) / 2
            sv.smoothScrollTo(x.coerceAtLeast(0), 0)
        }
        renderPlayList()          // 新建 / 删除 / 导入项目后，选曲页列表跟着变
    }

    /**
     * 删除第 i 个标签。
     * 顺序很重要：**先**把界面上正在编辑的内容存回当前标签，再移除、再切索引、再 restore。
     * （原来先 removeAt 再 saveCurrent，会把被删标签的输入框内容写进"顶上来"的那个标签，
     *   等于把别的项目覆盖掉——就是"删一个标签把另一个删了"的现象。）
     */
    private fun deleteTab(i: Int) {
        if (i !in tabs.indices) return
        val sizeBefore = tabs.size
        val removed = tabs[i]

        saveCurrent()                 // 界面上的编辑内容先落到当前标签
        val keepId = tabs.getOrNull(current)?.id
        tabs.removeAt(i)
        if (tabs.isEmpty()) {
            // 允许把标签删光：只剩标签栏里的「＋」占位，输入框恢复成空白项目
            current = 0
            clearInputs()
        } else {
            current = TabOps.afterDelete(sizeBefore, i, current)
            rebindCurrent(keepId)
            restore(tabs[current])    // 切到相邻标签，输入框随之刷新
        }
        saveTabs()
        renderTabs()
        purgeTabFiles(removed.id)     // 只清被删标签自己的草稿与导入素材
    }

    /** 一个标签都不剩时，把界面上的输入框/素材清空（像一个空白新项目） */
    private fun clearInputs() {
        editName.setText("")
        editComposer.setText("")
        editCharter.setText("")
        editLevel.setText("")
        editBpm.setText("120")
        editSpeed.setText("1.0")
        editLinePos.setText("60")
        editDelay.setText("0")
        editBpmOffset.setText("0")
        editHLines.setText("4")
        editVLines.setText("8")
        musicUri = null
        imageUri = null
        txtMusic.text = "音频：未选择"
        txtImage.text = "背景：未选择"
    }

    /** 删除标签时清掉它自己的草稿、导入素材与项目素材副本（只动应用私有目录） */
    private fun purgeTabFiles(id: String) {
        // id 直接拼进路径：空 id 会变成 imported/ 目录本身（一删全没），带分隔符会跑到目录外
        if (!TabOps.isSafeId(id)) return
        try {
            ProjectStorage.draftFile(id).delete()
            ProjectStorage.importedDir(id).deleteRecursively()
            projectMediaDir(id).deleteRecursively()
        } catch (_: Exception) {}
    }

    private fun switchTab(i: Int) {
        if (i !in tabs.indices || i == current) return
        saveCurrent()
        saveTabs()
        current = i
        restore(tabs[i])
        renderTabs()
    }

    private fun saveCurrent() {
        if (tabs.isEmpty() || current !in tabs.indices) return
        val t = tabs[current]
        t.name = editName.text.toString().trim()
        t.composer = editComposer.text.toString().trim()
        t.charter = editCharter.text.toString().trim()
        t.level = editLevel.text.toString().trim()
        t.bpm = editBpm.text.toString().trim()
        t.speed = editSpeed.text.toString().trim()
        t.linePos = editLinePos.text.toString().trim()
        t.delay = editDelay.text.toString().trim()
        t.bpmOffset = editBpmOffset.text.toString().trim()
        t.hLines = editHLines.text.toString().trim()
        t.vLines = editVLines.text.toString().trim()
        // 素材也以界面上的状态为准（选素材时可能已经切过标签）
        t.music = musicUri?.toString()
        t.image = imageUri?.toString()
        // 标签名改了立刻反映到标签栏，不用等切换
        if (current < tabChips.size) {
            val label = t.name.ifEmpty { "未命名" }
            if (tabChips[current].text.toString() != label) tabChips[current].text = label
        }
    }

    private fun restore(t: TabData) {
        editName.setText(t.name)
        editComposer.setText(t.composer)
        editCharter.setText(t.charter)
        editLevel.setText(t.level)
        editBpm.setText(t.bpm.ifEmpty { "120" })
        editSpeed.setText(t.speed.ifEmpty { "1.0" })
        editLinePos.setText(t.linePos.ifEmpty { "60" })
        editDelay.setText(t.delay.ifEmpty { "0" })
        editBpmOffset.setText(t.bpmOffset.ifEmpty { "0" })
        editHLines.setText(t.hLines.ifEmpty { "4" })
        editVLines.setText(t.vLines.ifEmpty { "8" })
        musicUri = t.music?.let { runCatching { Uri.parse(it) }.getOrNull() }
        imageUri = t.image?.let { runCatching { Uri.parse(it) }.getOrNull() }
        txtMusic.text = "音频：" + (if (musicUri == null) "未选择"
            else t.musicLabel ?: musicUri?.lastPathSegment ?: "已选择")
        txtImage.text = "背景：" + (if (imageUri == null) "未选择"
            else t.imageLabel ?: imageUri?.lastPathSegment ?: "已选择")
        refreshLastMod(t)
    }

    /** 项目详情页显示创建时间（左）与修改时间（右，精确到秒） */
    private fun refreshLastMod(t: TabData?) {
        val f = t?.let { ProjectStorage.draftFile(it.id) }
        val ms = f?.takeIf { it.exists() }?.lastModified() ?: (t?.lastMod ?: 0L)
        txtLastMod.text = if (ms <= 0L) "修改时间：—" else
            "修改时间：" + java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                .format(java.util.Date(ms))
        val created = t?.createdMs ?: 0L
        txtCreated.text = if (created <= 0L) "创建时间：—" else
            "创建时间：" + java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                .format(java.util.Date(created))
    }

    private var musicUri: Uri? = null
    private var imageUri: Uri? = null
    /** 发起"选素材"时所在的标签 id（结果回来时按它落位，避免写到别的标签） */
    private var pendingTabId: String? = null

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_EXPORT_RESPACK) {
            val zip = pendingResPackZip
            pendingResPackZip = null
            val outUri = data?.data
            if (resultCode == RESULT_OK && outUri != null && zip != null) {
                Thread {
                    try {
                        contentResolver.openOutputStream(outUri)?.use { out ->
                            zip.inputStream().use { it.copyTo(out, 65536) }
                        }
                        ui.post { toast("已导出资源包") }
                    } catch (e: Exception) {
                        ui.post { toast("导出失败：" + (e.message ?: "")) }
                    } finally {
                        zip.delete()
                    }
                }.start()
            } else {
                zip?.delete()
            }
            return
        }
        if (requestCode == REQ_EXPORT_TAB && resultCode == RESULT_OK && data?.data != null) {
            val pe = pendingExport ?: return
            try {
                val tmp = File(cacheDir, "export.zip")
                if (PezExporter.export(
                        pe.meta, pe.lines, pe.notes, contentResolver, tmp, pe.noise,
                        extraEffects = pe.extraEffects,
                        extraAssetsDir = pe.assetsDir
                    )
                ) {
                    contentResolver.openOutputStream(data.data!!)?.use { out ->
                        tmp.inputStream().use { it.copyTo(out, 65536) }
                    }
                    toast("已导出 .zip")
                } else {
                    toast("导出失败")
                }
            } catch (e: Exception) {
                toast("导出失败：" + e.message)
            }
            return
        }
        if (resultCode != RESULT_OK || data == null) return
        if (requestCode == REQ_CALIB) {
            // 注意：延迟可以是负数（提前点），原来用 `if (v >= 0)` 会把负数结果直接丢掉
            val v = data.getIntExtra("delay", Int.MIN_VALUE)
            if (v != Int.MIN_VALUE) {
                editDelay.setText(v.toString())
                saveCurrent()
                saveTabs()
                toast("已应用延迟：${v} ms")
            }
            return
        }
        if (requestCode == REQ_PLAY_COVER) {
            val u = data?.data ?: return
            if (resultCode != RESULT_OK) return
            try {
                contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {}
            // ★ 复制一份进 App 私有目录：本地相册里的照片删了也不会丢（用户点名）
            val stored = savePlayImage(u, "cover")
            if (stored == null) { toast("图片导入失败"); return }
            getSharedPreferences("frphi_play", 0).edit().putString("cover", stored).apply()
            restorePlayCover()
            return
        }
        if (requestCode == REQ_PLAY_BG) {
            val u = data?.data ?: return
            if (resultCode != RESULT_OK) return
            try {
                contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {}
            val stored = savePlayImage(u, "bg")
            if (stored == null) { toast("图片导入失败"); return }
            getSharedPreferences("frphi_play", 0).edit().putString("bg", stored).apply()
            restorePlayBg()
            return
        }
        if (requestCode == REQ_IMPORT) {
            val uri = data?.data
            if (uri == null) { importForPlayPage = false; return }   // 选文件时取消
            startImport(uri)
            return
        }
        if (requestCode == REQ_RESPACK) {
            importResPack(data.data ?: return)
            return
        }
        if (requestCode == REQ_MAIN_LOG) {
            val text = pendingLogText ?: return
            try {
                contentResolver.openOutputStream(data.data!!)?.use { out ->
                    out.write(text.toByteArray(Charsets.UTF_8))
                }
                toast("日志已导出")
            } catch (e: Exception) {
                Coop.log("导出日志失败：" + (e.message ?: ""))
            }
            pendingLogText = null
            return
        }
        val uri = data.data ?: return
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {}
        when (requestCode) {
            REQ_MUSIC -> handleAudioPicked(uri)
            REQ_IMAGE -> copyImageThenApply(uri)
        }
    }

    /**
     * 把选好的素材写到**发起选择时**的那个标签上（按 id 找，不是按 current）。
     * 选素材期间界面可能被系统回收重建、标签可能被切走，按 current 写会写到别的项目里。
     */
    private fun applyPickedAsset(kind: Int, uri: Uri, label: String) {
        val id = pendingTabId
        val target = (if (id != null) tabs.firstOrNull { it.id == id } else null)
            ?: tabs.getOrNull(current) ?: return
        if (kind == REQ_MUSIC) {
            target.music = uri.toString()
            target.musicLabel = label
        } else {
            target.image = uri.toString()
            target.imageLabel = label
        }

        // 只有当它还是当前标签时才刷新界面状态
        if (target === tabs.getOrNull(current)) {
            if (kind == REQ_MUSIC) {
                musicUri = uri
                txtMusic.text = "音频：$label"
            } else {
                imageUri = uri
                txtImage.text = "背景：$label"
            }
        }
        saveTabs()
    }

    // ---------------------------------------------------------------- 项目素材落盘
    /**
     * 项目素材在应用私有目录中的位置：
     * `files/project_media/<项目 id>/`（应用内路径 = `/data/data/com.piezmaker/files/project_media/<id>/`）。
     *
     * 用户选择的音频/图片、视频提取出的音轨都只引用这里的副本，
     * 原文件（相册/下载目录里的那一份）删掉也不会影响项目。
     */
    private fun projectMediaDir(id: String): File = ProjectStorage.mediaDir(id)

    private fun isProjectMediaUri(uri: Uri, id: String): Boolean {
        if (uri.scheme != "file") return false
        val path = uri.path ?: return false
        return path.startsWith(projectMediaDir(id).absolutePath + File.separator)
    }

    /** 选择图片时的扩展名：优先看原文件名，其次看 MIME，兜底 png */
    private fun imageExtOf(uri: Uri, label: String): String {
        val ext = label.substringAfterLast('.', "").lowercase()
        if (ext in setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")) {
            return if (ext == "jpeg") "jpg" else ext
        }
        val mime = try { contentResolver.getType(uri) } catch (_: Exception) { null } ?: ""
        return when {
            mime.contains("jpeg") -> "jpg"
            mime.contains("webp") -> "webp"
            mime.contains("gif") -> "gif"
            mime.contains("bmp") -> "bmp"
            else -> "png"
        }
    }

    /**
     * 把选中的素材复制进应用私有目录。
     * 返回应用内 `file://` URI；失败返回 null（调用方保持原状态）。
     */
    private fun copyMediaToProject(
        id: String, kind: Int, uri: Uri, label: String, extOverride: String? = null
    ): Uri? {
        if (!TabOps.isSafeId(id)) return null
        val dir = projectMediaDir(id)
        if (!dir.exists() && !dir.mkdirs()) return null
        val prefix = if (kind == REQ_MUSIC) "music" else "image"
        val ext = extOverride ?: if (kind == REQ_MUSIC) {
            PezExporter.sniffAudioExt(contentResolver, uri, label)
        } else {
            imageExtOf(uri, label)
        }
        val tmp = File(dir, ".copy_$prefix.tmp")
        val dst = File(dir, "$prefix.$ext")
        return try {
            val ins = contentResolver.openInputStream(uri) ?: return null
            ins.use { input ->
                tmp.outputStream().use { out -> input.copyTo(out, 64 * 1024) }
            }
            // 先写临时文件成功，再删旧副本：复制失败时原素材仍然可用
            dir.listFiles()?.forEach { if (it.name.startsWith("$prefix.")) it.delete() }
            if (!tmp.renameTo(dst)) {
                tmp.copyTo(dst, overwrite = true)
                tmp.delete()
            }
            Uri.fromFile(dst)
        } catch (_: Exception) {
            try { if (tmp.exists()) tmp.delete() } catch (_: Exception) {}
            null
        }
    }

    /** 后台复制图片，再回到 UI 落到标签上（大图也不卡主线程） */
    private fun copyImageThenApply(uri: Uri) {
        val id = pendingTabId ?: tabs.getOrNull(current)?.id ?: return
        val label = displayNameOf(uri)
        Thread {
            val local = copyMediaToProject(id, REQ_IMAGE, uri, label)
            ui.post {
                if (isFinishing || isDestroyed) return@post
                if (local != null) applyPickedAsset(REQ_IMAGE, local, label)
            }
        }.start()
    }

    /** AI 删除项目可撤回：先把素材目录挪到回收区，撤回时挪回来 */
    private fun stashProjectMedia(id: String): File? {
        try {
            val src = projectMediaDir(id)
            if (!src.exists()) return null
            val dst = ProjectStorage.mediaTrashDir(id)
            dst.parentFile?.mkdirs()
            if (dst.exists()) dst.deleteRecursively()
            return if (src.renameTo(dst)) dst else null
        } catch (_: Exception) {
            return null
        }
    }

    private fun restoreProjectMedia(id: String, stash: File?) {
        if (stash == null || !stash.exists()) return
        try {
            val dst = projectMediaDir(id)
            dst.parentFile?.mkdirs()
            dst.deleteRecursively()
            stash.renameTo(dst)
        } catch (_: Exception) {}
    }

    /**
     * 旧项目兼容：以前只记录用户选择文件的原 URI，本地文件一删项目就废。
     * 启动后在后台把还没进项目目录的素材复制一份进来，再更新标签。
     */
    private fun migrateMediaToProjectDirs() {
        class Job(val id: String, val music: String?, val image: String?, val musicLabel: String?, val imageLabel: String?)
        val jobs = tabs.map { Job(it.id, it.music, it.image, it.musicLabel, it.imageLabel) }
        if (jobs.isEmpty()) return
        Thread {
            for (job in jobs) {
                val srcMusic = job.music?.let { runCatching { Uri.parse(it) }.getOrNull() }
                val srcImage = job.image?.let { runCatching { Uri.parse(it) }.getOrNull() }
                val newMusic = srcMusic?.takeIf { !isProjectMediaUri(it, job.id) }?.let {
                    copyMediaToProject(job.id, REQ_MUSIC, it, displayNameOf(it))
                }
                val newImage = srcImage?.takeIf { !isProjectMediaUri(it, job.id) }?.let {
                    copyMediaToProject(job.id, REQ_IMAGE, it, displayNameOf(it))
                }
                if (newMusic == null && newImage == null) continue
                // 旧标签没存名字时，从原始文件重新取一次（复制前还读得到）
                val musicLabel = job.musicLabel ?: srcMusic?.let { displayNameOf(it) }?.takeIf { it != "已选择" }
                val imageLabel = job.imageLabel ?: srcImage?.let { displayNameOf(it) }?.takeIf { it != "已选择" }
                ui.post {
                    if (isFinishing || isDestroyed) return@post
                    val t = tabs.firstOrNull { it.id == job.id } ?: return@post
                    if (newMusic != null && t.music == job.music) {
                        t.music = newMusic.toString()
                        if (t.musicLabel.isNullOrEmpty()) t.musicLabel = musicLabel
                    }
                    if (newImage != null && t.image == job.image) {
                        t.image = newImage.toString()
                        if (t.imageLabel.isNullOrEmpty()) t.imageLabel = imageLabel
                    }
                    if (t === tabs.getOrNull(current)) {
                        val mu = t.music?.let { runCatching { Uri.parse(it) }.getOrNull() }
                        val iu = t.image?.let { runCatching { Uri.parse(it) }.getOrNull() }
                        musicUri = mu
                        imageUri = iu
                        txtMusic.text = "音频：" + (if (mu == null) "未选择"
                            else t.musicLabel ?: mu.lastPathSegment ?: "已选择")
                        txtImage.text = "背景：" + (if (iu == null) "未选择"
                            else t.imageLabel ?: iu.lastPathSegment ?: "已选择")
                    }
                    saveTabs()
                }
            }
        }.start()
    }

    private fun displayNameOf(uri: Uri): String {
        try {
            contentResolver.query(
                uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (i >= 0) {
                        val n = c.getString(i)
                        if (!n.isNullOrBlank()) return n
                    }
                }
            }
        } catch (_: Exception) {}
        val seg = uri.lastPathSegment ?: return "已选择"
        val tail = seg.substringAfterLast('/')
        return if (tail.isBlank() || tail.all { it.isDigit() }) "已选择" else tail
    }

    /** 探测视频：0 = 不是视频（当普通音频用）；1 = 视频且有音轨（要提取）；2 = 视频但没有音轨 */
    private fun probeVideo(uri: Uri): Int {
        return try {
            val ex = android.media.MediaExtractor()
            ex.setDataSource(this, uri, null)
            var hasVideo = false
            var hasAudio = false
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val mime = f.getString(android.media.MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) hasVideo = true
                if (mime.startsWith("audio/")) hasAudio = true
            }
            ex.release()
            when {
                !hasVideo -> 0
                hasAudio -> 1
                else -> 2
            }
        } catch (_: Exception) { 0 }
    }

    // ---------------------------------------------------------------- 视频提取音轨（后台线程 + 进度条弹窗）
    private var extractDlg: android.app.AlertDialog? = null
    private var extractBar: android.widget.ProgressBar? = null
    private var extractInfo: TextView? = null
    private var extractOk: android.widget.Button? = null
    private var extractCancelled = false
    private var extractDone = false
    private var extractWav: File? = null

    /**
     * 选完「音频」之后：视频 → 弹进度条、在**后台线程**抽音轨；普通音频 → 直接应用。
     * 探测也放后台（云盘上的 content:// 打开可能要几百毫秒，不能卡 UI）。
     */
    private fun handleAudioPicked(uri: Uri) {
        val id = pendingTabId ?: tabs.getOrNull(current)?.id ?: return
        val label = displayNameOf(uri)
        Thread {
            val kind = probeVideo(uri)
            if (kind == 1) {
                ui.post { if (!isFinishing && !isDestroyed) showExtractDialog(uri) }
                return@Thread
            }
            if (kind == 2) {
                ui.post { if (!isFinishing && !isDestroyed) toast("这个视频里没有音轨，换一个有声音的视频") }
                return@Thread
            }
            // Phira 只认 MP3 / OGG / WAV；其他格式（FLAC、裸 PCM、m4a…）按你的要求不做转码，
            // 直接拒绝并弹窗提示，不写入项目。
            val ext = PezExporter.sniffAudioExt(contentResolver, uri, label)
            if (!isPhiraAudioExt(ext)) {
                ui.post {
                    if (isFinishing || isDestroyed) return@post
                    KbAlertBuilder(this)
                        .setMessage("音频格式不受支持")
                        .setPositiveButton("确定", null)
                        .show()
                }
                return@Thread
            }
            // 普通音频：复制进项目素材目录，之后删掉本地原文件也不影响项目
            val local = copyMediaToProject(id, REQ_MUSIC, uri, label, ext)
            ui.post {
                if (isFinishing || isDestroyed) return@post
                if (local != null) applyPickedAsset(REQ_MUSIC, local, label)
            }
        }.start()
    }

    private fun isPhiraAudioExt(ext: String): Boolean =
        ext == "mp3" || ext == "ogg" || ext == "wav"

    /** 「提取音轨」弹窗：标题 + 进度条 + 百分比 + 取消/确认（和「导入谱面」同一套样式） */
    private fun showExtractDialog(uri: Uri) {
        extractCancelled = false
        extractDone = false
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(18), dp(22), dp(4))
        }
        extractBar = android.widget.ProgressBar(
            this, null, android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 100
            progress = 0
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(14)
            ).also { it.topMargin = dp(16) }
        }
        box.addView(extractBar)
        extractInfo = TextView(this).apply {
            text = ""
            setTextColor(0xFF777777.toInt())
            textSize = 12f
            gravity = android.view.Gravity.END
            setPadding(0, dp(6), 0, 0)
        }
        box.addView(extractInfo)
        val dlg = KbAlertBuilder(this)
            .setTitle("提取音轨")
            .setView(box)
            .setCancelable(false)
            .setPositiveButton("确认", null)
            .setNegativeButton("取消", null)
            .create()
        extractDlg = dlg
        dlg.setOnShowListener {
            // 进度没走完，"确认"按不了
            extractOk = dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).apply {
                isEnabled = false
                setOnClickListener {
                    dlg.dismiss()
                    extractDlg = null
                }
            }
            dlg.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)
                .setOnClickListener { cancelExtract() }
        }
        dlg.show()
        runExtract(uri)
    }

    private fun runExtract(uri: Uri) {
        // 写进当前项目的素材目录（不是 cacheDir：重启后还要能用）。
        // 先写临时文件，成功了再替换旧的 music.*，失败/取消时不会把已有音乐删掉。
        val id = pendingTabId ?: tabs.getOrNull(current)?.id
        val dir = if (id != null) projectMediaDir(id) else File(filesDir, "music")
        if (!dir.exists()) dir.mkdirs()
        val tmp = File(dir, ".extract_tmp.wav")
        extractWav = tmp
        Thread {
            val ok = extractAudioToWav(
                uri, tmp,
                onProgress = { pct ->
                    ui.post {
                        if (extractCancelled || isFinishing || isDestroyed) return@post
                        if (pct < 0) {
                            extractBar?.isIndeterminate = true     // 拿不到时长（个别容器）→ 转圈
                            extractInfo?.text = ""
                        } else {
                            extractBar?.isIndeterminate = false
                            extractBar?.progress = pct
                            extractInfo?.text = "$pct%"
                        }
                    }
                },
                isCancelled = { extractCancelled }
            )
            ui.post {
                if (extractCancelled || isFinishing || isDestroyed) return@post
                extractBar?.isIndeterminate = false
                extractBar?.progress = 100
                if (ok) {
                    // 替换项目里原来的音频（视频提取没有撤销步骤，可以安全删除旧副本）
                    dir.listFiles()?.forEach { if (it.name.startsWith("music.")) it.delete() }
                    val dst = File(dir, "music.wav")
                    val installed = if (tmp.renameTo(dst)) dst else tmp
                    extractWav = null
                    extractDone = true
                    extractInfo?.text = "100%"
                    extractOk?.isEnabled = true
                    // 成功之后不能再"取消"（那会把已经是项目音乐的 wav 删掉）
                    try { extractDlg?.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.isEnabled = false } catch (_: Exception) {}
                    applyPickedAsset(REQ_MUSIC, android.net.Uri.fromFile(installed), displayNameOf(uri) + "（已提取音轨）")
                } else {
                    try { tmp.delete() } catch (_: Exception) {}
                    extractWav = null
                    extractInfo?.text = "音轨提取失败"
                    extractOk?.isEnabled = true
                }
            }
        }.start()
    }

    private fun cancelExtract() {
        extractDlg?.dismiss()
        extractDlg = null
        // 已经提取成功 = 这个 wav 已经是项目音乐了，删不得
        if (extractDone) { extractWav = null; return }
        extractCancelled = true
        extractWav?.let { try { it.delete() } catch (_: Exception) {} }
        extractWav = null
    }

    /** 提取音轨 → MediaCodec 解码 PCM → 写 WAV（仅音频，不重编码视频） */
    private fun extractAudioToWav(
        uri: Uri, dst: File,
        onProgress: ((Int) -> Unit)? = null,
        isCancelled: (() -> Boolean)? = null
    ): Boolean {
        return try {
            val ex = android.media.MediaExtractor()
            ex.setDataSource(this, uri, null)
            var audioIdx = -1
            var fmt: android.media.MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    audioIdx = i; fmt = f; break
                }
            }
            if (audioIdx < 0 || fmt == null) { ex.release(); return false }
            ex.selectTrack(audioIdx)
            // 进度用"已解码到的时间 / 音轨总时长"算（拿不到时长就给 -1 → 弹窗转圈）
            val durationUs = try {
                fmt.getLong(android.media.MediaFormat.KEY_DURATION)
            } catch (_: Exception) { 0L }

            val name = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).findDecoderForFormat(fmt)
            if (name == null) { ex.release(); return false }
            val codec = android.media.MediaCodec.createByCodecName(name)
            codec.configure(fmt, null, null, 0)
            codec.start()

            val info = android.media.MediaCodec.BufferInfo()
            val pcm = java.io.ByteArrayOutputStream()
            var sampleRate = 44100
            var channels = 2
            var inputEos = false
            var outputEos = false
            var lastPct = -2

            while (!outputEos) {
                if (isCancelled?.invoke() == true) {          // 用户点了取消：立刻停
                    try { codec.stop() } catch (_: Exception) {}
                    try { codec.release() } catch (_: Exception) {}
                    try { ex.release() } catch (_: Exception) {}
                    return false
                }
                // 喂输入
                if (!inputEos) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val sz = ex.readSampleData(buf, 0)
                        if (sz < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEos = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sz, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                // 收输出
                when (val outIdx = codec.dequeueOutputBuffer(info, 10_000)) {
                    android.media.MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = codec.outputFormat
                        sampleRate = f.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE)
                        channels = f.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT)
                    }
                    android.media.MediaCodec.INFO_TRY_AGAIN_LATER -> {}
                    else -> if (outIdx >= 0) {
                        if (info.size > 0) {
                            val ob = codec.getOutputBuffer(outIdx)!!
                            ob.position(info.offset)
                            ob.limit(info.offset + info.size)
                            val arr = ByteArray(info.size)
                            ob.get(arr)
                            pcm.write(arr)
                            // 每变 1% 才回一次 UI（解码很快，别让 post 把主线程塞满）
                            if (onProgress != null) {
                                val pct = if (durationUs > 0) {
                                    ((info.presentationTimeUs * 100L) / durationUs).toInt().coerceIn(0, 99)
                                } else -1
                                if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputEos = true
                    }
                }
            }
            codec.stop(); codec.release(); ex.release()

            val bytes = pcm.toByteArray()
            // 写 WAV
            val byteData = ByteArray(44 + bytes.size)
            fun putStr(off: Int, s4: String) { for (j in 0 until 4) byteData[off + j] = s4[j].code.toByte() }
            fun putInt(off: Int, v: Int) { byteData[off] = (v and 0xFF).toByte(); byteData[off+1] = ((v shr 8) and 0xFF).toByte(); byteData[off+2] = ((v shr 16) and 0xFF).toByte(); byteData[off+3] = ((v shr 24) and 0xFF).toByte() }
            fun putShort(off: Int, v: Int) { byteData[off] = (v and 0xFF).toByte(); byteData[off+1] = ((v shr 8) and 0xFF).toByte() }
            putStr(0, "RIFF"); putInt(4, 36 + bytes.size); putStr(8, "WAVE")
            putStr(12, "fmt "); putInt(16, 16); putShort(20, 1); putShort(22, channels)
            putInt(24, sampleRate); putInt(28, sampleRate * channels * 2); putShort(32, channels * 2); putShort(34, 16)
            putStr(36, "data"); putInt(40, bytes.size)
            System.arraycopy(bytes, 0, byteData, 44, bytes.size)
            dst.writeBytes(byteData)
            onProgress?.invoke(100)
            true
        } catch (_: Exception) { false }
    }

    /**
     * 导入 pez 谱面：解析 RPE JSON（音符 + BPM + 流速 + 判定线位置/动画 + 横线竖线）
     * 并抽取包内的音频/背景图，然后新建标签 + 写入草稿。
     * 解析在后台线程做（大谱面包可能要读写几 MB 素材）。
     */
    // ---------------------------------------------------------------- 导入谱面（大弹窗 + 进度条）
    private var importDlg: android.app.AlertDialog? = null
    private var importBar: android.widget.ProgressBar? = null
    private var importInfo: TextView? = null
    private var importOk: android.widget.Button? = null
    private var importTicker: Runnable? = null
    private var importCancelled = false
    private var importId: String? = null
    private var importTabId: String? = null

    private fun startImport(uri: Uri) {
        importCancelled = false
        importTabId = null
        val id = java.util.UUID.randomUUID().toString()
        importId = id

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(18), dp(22), dp(4))
        }
        importBar = android.widget.ProgressBar(
            this, null, android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 100
            progress = 0
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(14)
            ).also { it.topMargin = dp(16) }
        }
        box.addView(importBar)
        importInfo = TextView(this).apply {
            text = "0%"
            setTextColor(0xFF777777.toInt())
            textSize = 12f
            gravity = android.view.Gravity.END
            setPadding(0, dp(6), 0, 0)
        }
        box.addView(importInfo)

        val dlg = KbAlertBuilder(this)
            .setTitle("导入谱面")
            .setView(box)
            .setCancelable(false)
            .setPositiveButton("确认", null)
            .setNegativeButton("取消", null)
            .create()
        importDlg = dlg
        dlg.setOnShowListener {
            // 进度没走完，"确认"是灰的按不了
            importOk = dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).apply {
                isEnabled = false
                setOnClickListener {
                    dlg.dismiss()
                    importDlg = null
                    importForPlayPage = false
                }
            }
            dlg.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)
                .setOnClickListener { cancelImport() }
        }
        dlg.show()
        startImportTicker()
        runImport(uri, id)
    }

    private fun startImportTicker() {
        importTicker?.let { ui.removeCallbacks(it) }
        importTicker = object : Runnable {
            override fun run() {
                val bar = importBar ?: return
                if (bar.progress < 90) {          // 90% 之前是"估的"，真正完成才跳到 100%
                    bar.progress += 1
                    importInfo?.text = bar.progress.toString() + "%"
                    ui.postDelayed(this, 70)
                }
            }
        }
        ui.postDelayed(importTicker!!, 70)
    }

    /** 取消导入：删掉这次产生的临时文件；如果已经导完了，把刚建的项目也一起删掉 */
    private fun cancelImport() {
        importCancelled = true
        importForPlayPage = false
        importTicker?.let { ui.removeCallbacks(it) }
        val done = importTabId
        if (done != null) {
            removeTabById(done)
            purgeTabFiles(done)
        } else {
            importId?.let { purgeTabFiles(it) }
        }
        importDlg?.dismiss()
        importDlg = null
        Coop.log("已取消导入，临时文件已删除")
    }

    private fun finishImport(msg: String) {
        importTicker?.let { ui.removeCallbacks(it) }
        importBar?.progress = 100
        // ★ 走到头必须停住显示 100%：成功时 msg 是空串，不能把百分比文字顶成空白
        importInfo?.text = if (msg.isEmpty()) "100%" else msg
        importOk?.isEnabled = true
    }

    private fun runImport(uri: Uri, id: String) {
        Thread {
            try {
                val dir = ProjectStorage.importedDir(id)
                if (!dir.exists()) dir.mkdirs()
                val chart = PezImporter.import(
                    openZip = {
                        val ins = contentResolver.openInputStream(uri)
                            ?: throw IllegalStateException("无法读取该文件")
                        val buf = java.io.BufferedInputStream(ins)
                        // pez 就是 zip：后缀叫 .pez / .zip / 甚至没有后缀都无所谓，
                        // 只看包头（"PK"）。不是压缩包时给一句人话，而不是抛 zip 内部异常。
                        buf.mark(4)
                        val head = ByteArray(4)
                        var n = 0
                        while (n < 4) {
                            val r = buf.read(head, n, 4 - n)
                            if (r < 0) break
                            n += r
                        }
                        buf.reset()
                        if (n < 2 || head[0] != 'P'.code.toByte() || head[1] != 'K'.code.toByte()) {
                            // ---------- 不是压缩包：可能是单独一个谱面 .json ----------
                            // Phigros 官谱/自制谱经常就一个 json 文件，直接选它也要能进
                            val text = runCatching {
                                contentResolver.openInputStream(uri)?.use { st ->
                                    st.readBytes().toString(Charsets.UTF_8)
                                }
                            }.getOrNull()
                            val baseName = queryDisplayName(uri)?.substringBeforeLast('.') ?: "导入的官谱"
                            if (text != null && text.trimStart().startsWith("{")) {
                                throw SingleJsonChart(text, baseName)
                            }
                            throw IllegalStateException("这不是 pez/zip 压缩包，也不是谱面 JSON（文件头不对）")
                        }
                        // ★ 只给普通字节流：zip 条目解析由 PezImporter 内部 ZipReader 做
                        //   （Java21/新版 Android 的 ZipInputStream 对非 UTF-8 文件名会崩）
                        buf
                    },
                    saveAsset = { name, ins ->
                        val f = File(dir, name.replace('\\', '/').substringAfterLast('/'))
                        f.outputStream().use { out -> ins.copyTo(out, 64 * 1024) }
                        true
                    }
                )
                finishImportRun(chart, id, dir)
            } catch (e: SingleJsonChart) {
                // 选中的是一个单独的谱面 .json（Phigros 官谱/自制谱常见形态）
                try {
                    val dir = ProjectStorage.importedDir(id)
                    if (!dir.exists()) dir.mkdirs()
                    val chart = PezImporter.importText(e.json, e.name)
                    finishImportRun(chart, id, dir)
                } catch (e2: Exception) {
                    runOnUiThread {
                        if (importCancelled) purgeTabFiles(id)
                        else finishImport("导入失败：" + (e2.message ?: e2.javaClass.simpleName))
                    }
                }
            } catch (e: OutOfMemoryError) {
                // 大谱（几十 MB JSON、几十万事件）解析兜底：给一句人话，别让用户看到 OOM
                runOnUiThread {
                    if (importCancelled) purgeTabFiles(id)
                    else finishImport("导入失败：谱面太大，内存不足（$e）".substringBefore("\n"))
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (importCancelled) purgeTabFiles(id)
                    else finishImport("导入失败：" + (e.message ?: e.javaClass.simpleName))
                }
            }
        }.start()
    }

    /** 单独一个 json 文件时用的中转异常（把解析挪到 catch 分支里做） */
    private class SingleJsonChart(val json: String, val name: String) : Exception()

    /** 从系统文件选择器里拿显示名（去掉 .json 就当曲名） */
    private fun queryDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (_: Exception) {
            null
        }
    }

    /** 解析结果落到草稿 + 素材 + 新标签（压缩包和单文件两条路共用） */
    private fun finishImportRun(chart: ImportedChart, id: String, dir: File) {
        val musicFile = chart.musicName?.let {
            File(dir, it.replace('\\', '/').substringAfterLast('/')).takeIf { f -> f.length() > 0 }
        }
        val imageFile = chart.imageName?.let {
            File(dir, it.replace('\\', '/').substringAfterLast('/')).takeIf { f -> f.length() > 0 }
        }
        // 草稿在后台线程序列化 + 落盘：上万音符的谱面在 UI 线程做这件事会明显卡一下
        try {
            val draftFile = ProjectStorage.draftFile(id)
            draftFile.parentFile?.mkdirs()
            val draftLines = chart.lines.map { il ->
                Line(il.id).apply {
                    name = il.name
                    posPct = il.posPct
                    moveX = il.moveX
                    moveY = il.moveY
                    rotate = il.rotate
                    speed = il.speed
                    alpha = il.alpha
                    keyframes.addAll(il.keyframes)
                    fatherId = il.father
                    rotWithFather = il.rotWithFather
                    ctrlYEvents.addAll(il.ctrlY)
                    ctrlPosEvents.addAll(il.ctrlPos)
                    ctrlSizeEvents.addAll(il.ctrlSize)
                    ctrlAlphaEvents.addAll(il.ctrlAlpha)
                    inclineEvents.addAll(il.incline)
                    // 图片线/文字线：贴图从导入目录里找（PezImporter 已按 Texture 文件名抽出）
                    if (il.texture.isNotEmpty()) {
                        texture = il.texture
                        val tf = File(dir, il.texture)
                        if (tf.exists()) texturePath = tf.absolutePath
                    }
                    zOrder = il.zOrder
                    if (il.lineText.isNotEmpty()) lineText = il.lineText
                    // 原始文字事件（两种线都要存）：
                    //  · 图片线：textEvents 是"副标题"，丢了导出就没了；
                    //  · 文字线：RPE 的一条线可以有**几十条** textEvents，按时间逐条换字——
                    //    以前只在 texture 非空时才存，文字线（Texture=line.png ⇒ texture 为空）
                    //    的事件全被丢掉，只剩第一句静态显示，所以"文字线只显示 2 条"。
                    if (il.textEvents.isNotEmpty()) {
                        textEvents.addAll(
                            il.textEvents.map {
                                TextEvent(
                                    startMs = it.startMs,
                                    endMs = it.endMs,
                                    start = it.start, end = it.end,
                                    easingType = it.easingType, font = it.font, linkGroup = it.linkGroup
                                )
                            }
                        )
                    }
                    // 缩放：普通线（长度/粗细）、图片线、文字线都要按 RPE 的 scaleX/scaleY 保留。
                    // 以前只在"文字线"分支里赋值，图片线和普通线的缩放都会被丢掉（判定线粗细重置就是这个）
                    scaleX = il.scaleX
                    scaleY = il.scaleY
                    cover = il.cover
                    if (il.colorEvents.isNotEmpty()) colorEvents.addAll(il.colorEvents)
                    invalidate()
                }
            }
            draftFile.writeText(
                DraftCodec.encode(
                    draftLines, chart.notes, emptyList(), chart.noiseAreas,
                    emptySet(), emptySet(), chart.videos, chart.extraEffects
                )
            )
        } catch (e: Exception) {
            Coop.log("草稿写入失败：" + (e.message ?: ""))
        }
        runOnUiThread {
            if (importCancelled) {
                purgeTabFiles(id)
                return@runOnUiThread
            }
            applyImported(chart, id, musicFile, imageFile)
            importTabId = id
            finishImport("")
        }
    }

    /** 把解析结果落到项目标签 + 谱面草稿 */
    private fun applyImported(chart: ImportedChart, id: String, music: File?, image: File?) {
        if (isFinishing || isDestroyed) return
        val t = TabData()
        t.id = id
        t.name = chart.name
        t.composer = chart.composer
        t.charter = chart.charter
        t.level = chart.level
        t.bpm = numText(chart.bpm)
        t.bpmSegments = BpmTimeline.encode(chart.bpmSegments)
        t.speed = numText(chart.speed)
        t.linePos = chart.linePosPct.toString()
        t.hLines = chart.hLines.toString()
        t.vLines = chart.vLines.toString()
        t.delay = "0"
        music?.let {
            t.music = Uri.fromFile(it).toString()
            t.musicLabel = it.name
        }
        image?.let {
            t.image = Uri.fromFile(it).toString()
            t.imageLabel = it.name
        }

        // 草稿在后台线程已经用 DraftCodec 写好了（见 importPez），这里不再做任何序列化

        // 导入结果落位：**选曲页「＋」导入的只进选曲页自己的谱面库**（不进主界面，两套完全隔离）
        val parts = ArrayList<String>()
        parts.add("${chart.notes.size} 个音符")
        parts.add(if (music != null) "音频" else "无音频")
        parts.add(if (image != null) "背景图" else "无背景图")
        parts.add("判定线 ${chart.lineCount} 条")
        val kfTotal = chart.lines.sumOf { it.keyframes.size }
        if (kfTotal > 0) parts.add("关键帧 $kfTotal 个")
        if (chart.noiseAreas.isNotEmpty()) parts.add("噪域 ${chart.noiseAreas.size} 块（只读）")
        if (chart.videos.isNotEmpty()) parts.add("视频 ${chart.videos.size} 段")
        if (importForPlayPage) {
            addPlayTab(t)
            toast("导入成功：${t.name}（${parts.joinToString(" · ")}）· 已加入选曲页")
        } else {
            saveCurrent()
            tabs.add(t)
            current = tabs.lastIndex
            restore(t)
            saveTabs()
            renderTabs()
            toast("导入成功：${t.name}（${parts.joinToString(" · ")}）· 已新建标签")
        }
        // 导入提示窗口已按用户要求去掉（warnings 仍保留在 ImportedChart 里）
    }

    /** 保留 3 位小数（BPM 偏移支持 3 位小数） */
    private fun round3(v: Double): Double = if (!v.isFinite()) 0.0 else Math.round(v * 1000.0) / 1000.0

    /** 数字转文本（整数不带小数点） */
    private fun numText(v: Double): String {
        if (!v.isFinite()) return "1"
        val r = Math.round(v * 1000.0) / 1000.0
        return if (r == Math.floor(r)) r.toLong().toString() else r.toString()
    }


    // ---------------------------------------------------------------- 联机面板
    /** 密码显示条：没密码时就是空的（用户点名：不显示"无密码"字样） */
    private fun pwText(): String = if (coopPw.isEmpty()) "" else coopPw

    private fun roomStatusText(): String {
        val who = if (Coop.role == Coop.ROLE_HOST) "服务端" else "客户端"
        return "$who · ${Coop.hostIp}:${Coop.port} · ${Coop.players.size} 人"
    }

    /** 右侧抽屉内容：ip / 端口 / 4 位密码（小键盘）+ 作为服务端 / 作为客户端 */
    private fun buildCoopPanel() {
        rightPanelBody.removeAllViews()
        val hostMode = coopPanelMode != "client"
        val prevIp = coopIpBox?.text?.toString()?.trim()
        val prevPort = coopPortBox?.text?.toString()?.trim()

        fun cap(txt: String, size: Float, color: Int, top: Int = 6): TextView = TextView(this).apply {
            text = txt; setTextColor(color); textSize = size
            setPadding(dp(2), dp(top), 0, dp(2))
        }
        fun box(def: String, numeric: Boolean, h: Int = 34): EditText = EditText(this).apply {
            setText(def)
            setTextColor(0xFFFFFFFF.toInt()); setTextSize(13f)
            includeFontPadding = false
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0x33FFFFFF); setStroke(dp(1), 0x66FFFFFF); cornerRadius = dp(4).toFloat()
            }
            setPadding(dp(8), dp(4), dp(8), dp(4))
            inputType = if (numeric) android.text.InputType.TYPE_CLASS_NUMBER
            else android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(h))
        }
        /**
         * 大按钮：配色直接取"房间框"那一套 —— 底色 = 框色的淡化(0x22)，2dp 框色描边，
         * 文字 = 框色淡化后的亮色。服务端传蓝框色、客户端传绿框色，不另外定义颜色。
         */
        fun wideBtn(txt: String, frame: Int, h: Int, onClick: () -> Unit): TextView = TextView(this).apply {
            text = txt
            gravity = android.view.Gravity.CENTER
            setTextColor(frameTint(frame, 0.45f)); setTextSize(13f)
            includeFontPadding = false
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor((frame and 0x00FFFFFF) or 0x33000000)      // 框色 + 淡化
                setStroke(dp(2), frame)                              // 框色本身（就是"蓝框/绿框"）
                cornerRadius = dp(8).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(h)
            ).also { it.setMargins(dp(2), dp(6), dp(2), 0) }
            setOnClickListener { onClick() }
        }

        rightPanelBody.addView(
            cap(if (hostMode) "联机 · 作为服务端" else "联机 · 作为客户端", 14f, 0xFFFFFFFF.toInt(), 0)
        )
        rightPanelBody.addView(cap("IP", 10f, 0x99FFFFFF.toInt()))
        coopIpBox = box(prevIp?.takeIf { it.isNotEmpty() } ?: Coop.localIp(), false).apply {
            hint = "IP 或 域名:端口"
            setHintTextColor(0x66FFFFFF.toInt())
        }
        rightPanelBody.addView(coopIpBox)
        rightPanelBody.addView(cap("端口", 10f, 0x99FFFFFF.toInt()))
        coopPortBox = box(prevPort?.takeIf { it.isNotEmpty() } ?: Coop.DEFAULT_PORT.toString(), true)
        rightPanelBody.addView(coopPortBox)

        // ---- 密码：输入框样式的显示条 + 位数调节 ----
        val pwRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        coopPwView = TextView(this).apply {
            text = pwText()
            setTextColor(0xFFFFFFFF.toInt()); setTextSize(16f)
            gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
            setPadding(dp(10), 0, dp(10), 0)
            includeFontPadding = false
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0x33FFFFFF); setStroke(dp(1), 0x66FFFFFF); cornerRadius = dp(4).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f).also {
                it.setMargins(dp(2), dp(6), dp(4), 0)
            }
        }
        val lenBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)
            ).also { it.setMargins(0, dp(6), dp(2), 0) }
        }
        fun lenBtn(t: String, d: Int): TextView = TextView(this).apply {
            text = t
            gravity = android.view.Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt()); setTextSize(14f)
            includeFontPadding = false
            setBackgroundColor(0x33FFFFFF)
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
            setOnClickListener { changePwLen(d) }
        }
        coopLenView = TextView(this).apply {
            text = coopLen.toString()
            setTextColor(0xFF00E5FF.toInt()); textSize = 13f
            gravity = android.view.Gravity.CENTER
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(dp(24), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        lenBox.addView(lenBtn("−", -1)); lenBox.addView(coopLenView); lenBox.addView(lenBtn("+", 1))
        pwRow.addView(coopPwView); pwRow.addView(lenBox)
        rightPanelBody.addView(pwRow)

        // ---- 小键盘：所有键同高同字号、关掉 fontPadding（不然"清空"会偏下）----
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "清空", "0", "⌫")
        var row: LinearLayout? = null
        for ((i, k) in keys.withIndex()) {
            if (i % 3 == 0) {
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }
                rightPanelBody.addView(row)
            }
            val b = TextView(this).apply {
                text = k
                gravity = android.view.Gravity.CENTER
                setTextColor(0xFFFFFFFF.toInt())
                setTextSize(15f)
                includeFontPadding = false
                setBackgroundColor(0x26FFFFFF)
                layoutParams = LinearLayout.LayoutParams(0, dp(34), 1f).also {
                    it.setMargins(dp(2), dp(2), dp(2), dp(2))
                }
                setOnClickListener { onCoopKey(k) }
            }
            row?.addView(b)
        }

        // ---- 主按钮：从谱子进来只有服务端，从＋进来只有客户端 ----
        // 颜色不写死：直接用房间框的蓝 #2D7FF9 / 绿 #22C55E，按钮描边就是框本身，底色是它的淡化
        if (hostMode) {
            rightPanelBody.addView(wideBtn("作为服务端", FRAME_BLUE, 38) { doHostRoom() })
            quickHostBtn = wideBtn("快速服务端", FRAME_BLUE, 38) { toggleQuickHost() }
            if (quickHosting) quickHostBtn?.text = "快速服务端 ${quickLeft}s"
            rightPanelBody.addView(quickHostBtn)
            quickJoinBtn = null
            clientJoinBtn = null
        } else {
            clientJoinBtn = wideBtn("作为客户端", FRAME_GREEN, 38) { doJoinRoom() }
            rightPanelBody.addView(clientJoinBtn)
            quickJoinBtn = wideBtn("快速客户端", FRAME_GREEN, 38) { doQuickJoin() }
            rightPanelBody.addView(quickJoinBtn)
            quickHostBtn = null
        }

        coopStatus = TextView(this).apply {
            text = if (Coop.isInRoom()) roomStatusText() else "未联机"
            setTextColor(0x99FFFFFF.toInt()); textSize = 10f
            setPadding(dp(2), dp(6), 0, 0)
        }
        rightPanelBody.addView(coopStatus)

        // 复制联机地址（ip:port），供 MC 端 FRPHIMC 模组输入使用
        rightPanelBody.addView(TextView(this).apply {
            text = if (Coop.isInRoom()) "MC 联机地址：${Coop.hostIp}:${Coop.port}" else "MC 联机地址：开房后显示"
            setTextColor(0xCCFFE27A.toInt()); textSize = 11f
            setPadding(dp(2), dp(4), 0, 0)
            setOnClickListener {
                if (!Coop.isInRoom()) return@setOnClickListener
                val addr = "${Coop.hostIp}:${Coop.port}"
                try {
                    (getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                        .setPrimaryClip(android.content.ClipData.newPlainText("frphi", addr))
                    Coop.log("复制联机地址：$addr")
                    toast("UI执行成功")
                } catch (_: Exception) {
                    toast("UI执行失败")
                }
            }
        })

        rightPanelBody.addView(cap("玩家列表", 11f, 0xFFFFFFFF.toInt()))
        coopPlayersBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rightPanelBody.addView(coopPlayersBox)
        renderCoopPlayers()
        if (Coop.isInRoom()) {
            coopPw = Coop.password
            coopLen = coopPw.length.coerceIn(0, 8)
            coopLenView?.text = coopLen.toString()
            coopPwView?.text = pwText()
        }
    }

    /** 当前 APK 版本（从 PackageManager 读取，保证显示的版本号和构建配置一致） */
    private fun appVersionText(): String {
        return try {
            val info = packageManager.getPackageInfo(packageName, 0)
            val code = if (android.os.Build.VERSION.SDK_INT >= 28) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            "v${info.versionName}（Build $code）"
        } catch (_: Exception) {
            "未知"
        }
    }

    // ---------------------------------------------------------------- 资源包面板
    /** 选 Phira 资源包压缩包 */
    private fun pickResPack() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(i, REQ_RESPACK)
    }

    /** 解压 + 校验 + 落盘到 filesDir/respacks，成功后设为当前资源包 */
    private fun importResPack(uri: Uri) {
        Thread {
            var ok = false
            var msg = "导入失败"
            try {
                val tmp = File(cacheDir, "respack_tmp")
                tmp.deleteRecursively()
                tmp.mkdirs()
                val rootPath = tmp.canonicalPath
                contentResolver.openInputStream(uri)?.use { ins ->
                    java.util.zip.ZipInputStream(ins).use { z ->
                        var total = 0L
                        var entry = z.nextEntry
                        while (entry != null) {
                            val name = entry.name.replace('\\', '/')
                            if (name.isNotEmpty() && !name.startsWith("/") && !name.contains("..")) {
                                val f = File(tmp, name)
                                if (f.canonicalPath.startsWith(rootPath)) {
                                    if (entry.isDirectory) {
                                        f.mkdirs()
                                    } else {
                                        total += entry.size.coerceAtLeast(0)
                                        if (total > 200L * 1024 * 1024) throw Exception("资源包过大")
                                        f.parentFile?.mkdirs()
                                        f.outputStream().use { out -> z.copyTo(out, 16384) }
                                    }
                                }
                            }
                            z.closeEntry()
                            entry = z.nextEntry
                        }
                    }
                }
                val pack = ResPack.find(tmp)
                if (pack == null) {
                    msg = "不是有效的 Phira 资源包"
                } else {
                    val dirName = pack.name.replace(Regex("[^0-9A-Za-z\\u4e00-\\u9fa5_-]"), "_")
                        .take(40).ifEmpty { "pack" }
                    val target = File(ResPackStore.root(filesDir), dirName)
                    target.deleteRecursively()
                    val moved = pack.dir.renameTo(target) || pack.dir.copyRecursively(target, true)
                    if (moved) {
                        ResPackStore.setActive(this, ResPack(target))
                        ResPackStore.appendToEnd(this, filesDir, target.name)
                        msg = "已导入：" + pack.name
                        ok = true
                    } else {
                        msg = "写入资源包失败"
                    }
                }
                tmp.deleteRecursively()
            } catch (e: Exception) {
                msg = "导入失败：" + (e.message ?: "")
            }
            runOnUiThread {
                if (ok && coopPanelMode == "respack") buildRespackPanel()
                toast(msg)
            }
        }.start()
    }

    /** 资源包操作弹窗（和「谱面操作」同一套原生底部按钮样式） */
    private fun showResPackDialog(name: String, pack: ResPack?, builtin: Boolean) {
        KbAlertBuilder(this)
            .setTitle("资源包操作")
            .setMessage(name)
            .setNeutralButton("取消", null)
            .setNegativeButton("复制") { _, _ ->
                toast("正在复制资源包…")
                Thread {
                    val copied = if (builtin) ResPackStore.copyBuiltin(this@MainActivity, filesDir)
                    else pack?.let { ResPackStore.copyPack(this@MainActivity, filesDir, it) }
                    ui.post {
                        if (copied == null) {
                            toast("复制失败")
                        } else {
                            if (coopPanelMode == "respack") buildRespackPanel()
                            toast("已复制：" + name)
                        }
                    }
                }.start()
            }
            .setPositiveButton("导出") { _, _ -> exportResPack(name, pack, builtin) }
            .show()
    }

    /** 把资源包压成 zip，然后走系统的"保存到…" */
    private fun exportResPack(name: String, pack: ResPack?, builtin: Boolean) {
        Thread {
            var tmpDir: File? = null
            try {
                val src = if (builtin) {
                    val d = File(cacheDir, "respack_export_src")
                    d.deleteRecursively()
                    if (!ResPackStore.materializeBuiltin(this, d, name)) throw Exception("读不到自带资源包")
                    tmpDir = d
                    d
                } else {
                    pack?.dir ?: throw Exception("资源包不存在")
                }
                // Phira 的 info.yml 是强反序列化：老版本做出来的包缺 holdAtlas/holdAtlasMH，
                // 导出前补齐（只补缺失键，已有值不动）
                ResPackStore.ensureInfo(src, name)
                val zip = File(cacheDir, "respack_export.zip")
                zip.delete()
                val rootPath = src.toPath()
                java.util.zip.ZipOutputStream(zip.outputStream().buffered()).use { zos ->
                    src.walkTopDown().filter { it.isFile }.forEach { f ->
                        val rel = rootPath.relativize(f.toPath()).toString().replace('\\', '/')
                        zos.putNextEntry(java.util.zip.ZipEntry(rel))
                        f.inputStream().use { it.copyTo(zos, 16384) }
                        zos.closeEntry()
                    }
                }
                pendingResPackZip = zip
                ui.post {
                    val safe = name.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").ifEmpty { "respack" }
                    val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "application/octet-stream"
                        putExtra(Intent.EXTRA_TITLE, safe + ".zip")
                    }
                    startActivityForResult(intent, REQ_EXPORT_RESPACK)
                }
            } catch (e: Exception) {
                ui.post { toast("导出失败：" + (e.message ?: "")) }
            } finally {
                tmpDir?.deleteRecursively()
            }
        }.start()
    }

    /** 打开资源包编辑页（画图） */
    private fun openResPackPage(pack: ResPack) {
        startActivity(
            Intent(this, ResPackActivity::class.java).putExtra("dirName", pack.dir.name)
        )
    }

    /**
     * 资源包条目手势：
     *  - 点 = 使用
     *  - 长按不动 = 进资源包项目页；长按后上下拖 = 排序（自带包也能拖）
     *  - 右滑 = 资源包操作（取消/复制/导出）
     *  - 左滑 = 导入的包直接删除；自带包不删除，松手弹回
     */
    private fun attachPackItem(
        v: View, index: Int, key: String, pack: ResPack?, builtin: Boolean,
        rows: MutableList<View>, keys: MutableList<String>
    ) {
        var downX = 0f
        var downY = 0f
        var dragging = false
        var swiping = false
        var canDragY = false
        var armedLong = false
        var dragTo = index
        var pending: Runnable? = null
        val step = dp(42).toFloat()

        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    dragging = false
                    swiping = false
                    canDragY = false
                    armedLong = false
                    dragTo = index
                    view.animate().cancel()
                    view.translationX = 0f
                    view.translationY = 0f
                    pending = Runnable {
                        canDragY = true
                        armedLong = true
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                        view.translationZ = dp(12).toFloat()
                        view.animate().scaleX(1.06f).scaleY(1.06f).setDuration(80).start()
                    }.also { view.postDelayed(it, 500) }
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && !swiping) {
                        if (Math.abs(dx) > dp(10) && Math.abs(dx) > Math.abs(dy)) {
                            swiping = true
                            pending?.let { view.removeCallbacks(it) }
                            view.parent?.requestDisallowInterceptTouchEvent(true)
                        } else if (canDragY && Math.abs(dy) > dp(8)) {
                            dragging = true
                        }
                    }
                    if (dragging) {
                        view.translationY = dy
                        val newTo = (index + Math.round(dy / step)).coerceIn(0, rows.lastIndex.coerceAtLeast(0))
                        if (newTo != dragTo) {
                            dragTo = newTo
                            for ((k, c) in rows.withIndex()) {
                                if (c === view) continue
                                val target = when {
                                    index < dragTo && k in (index + 1)..dragTo -> -step
                                    index > dragTo && k in dragTo until index -> step
                                    else -> 0f
                                }
                                c.animate().translationY(target).setDuration(110).start()
                            }
                        }
                        true
                    } else if (swiping) {
                        view.translationX = dx
                        true
                    } else true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    pending?.let { view.removeCallbacks(it) }
                    pending = null
                    val up = e.actionMasked == android.view.MotionEvent.ACTION_UP
                    view.animate().scaleX(1f).scaleY(1f).setDuration(80).start()
                    view.translationZ = 0f
                    if (dragging) {
                        view.animate().translationY(0f).setDuration(110).start()
                        for (c in rows) if (c !== view) c.animate().translationY(0f).setDuration(110).start()
                        if (up && dragTo != index && dragTo in keys.indices && index in keys.indices) {
                            val k = keys.removeAt(index)
                            keys.add(dragTo, k)
                            ResPackStore.saveOrder(this, keys)
                            buildRespackPanel()
                        }
                    } else if (swiping) {
                        val dx = view.translationX
                        view.animate().translationX(0f).setDuration(130).start()
                        if (up) {
                            if (dx < -dp(60) && !builtin && pack != null) {
                                ResPackStore.remove(this, pack)
                                buildRespackPanel()
                                toast("已删除：" + pack.name)
                            } else if (dx > dp(60)) {
                                showResPackDialog(if (builtin) "默认" else (pack?.name ?: key), pack, builtin)
                            }
                        }
                    } else if (up) {
                        if (armedLong) {
                            if (builtin || pack == null) {
                                toast("自带资源包不能直接编辑，可先在右侧「资源包操作」里复制一份")
                            } else {
                                openResPackPage(pack)
                            }
                        } else {
                            view.performClick()
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }

    /** 右侧抽屉内容：资源包（导入加号 → 自带包 + 已导入/空白包，可排序/左右滑/长按） */
    private fun buildRespackPanel() {
        rightPanelBody.removeAllViews()
        val active = ResPackStore.active(this)
        val entries = ResPackStore.ordered(this, filesDir)

        rightPanelBody.addView(TextView(this).apply {
            text = "资源包"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            includeFontPadding = false
            setPadding(dp(2), 0, dp(2), dp(2))
        })
        rightPanelBody.addView(TextView(this).apply {
            text = "当前：" + (active?.name ?: "默认")
            setTextColor(0x99FFFFFF.toInt())
            textSize = 11f
            includeFontPadding = false
            setPadding(dp(2), 0, dp(2), dp(6))
        })

        fun box(txt: String, selected: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
            text = txt
            textSize = 12f
            includeFontPadding = false
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = android.view.Gravity.CENTER_VERTICAL
            setTextColor(if (selected) 0xFF00E5FF.toInt() else 0xFFFFFFFF.toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(if (selected) 0x2200E5FF else 0x22FFFFFF)
                setStroke(dp(1), if (selected) 0xFF00E5FF.toInt() else 0x66FFFFFF)
                cornerRadius = dp(6).toFloat()
            }
            setPadding(dp(10), 0, dp(10), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38)   // 高度 = 左侧「+」按钮高度
            ).also { it.setMargins(dp(4), dp(4), dp(4), 0) }
            setOnClickListener { onClick() }
        }

        // 最上面：加号，点击导入资源包；长按新建空白资源包项目（放最后）
        rightPanelBody.addView(TextView(this).apply {
            text = "+"
            gravity = android.view.Gravity.CENTER
            setTextColor(0x66FFFFFF.toInt())
            textSize = 28f
            includeFontPadding = false
            setBackgroundColor(0x22FFFFFF)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38)
            ).also { it.setMargins(dp(4), dp(4), dp(4), 0) }
            setOnClickListener { pickResPack() }
            setOnLongClickListener {
                val p = ResPackStore.createBlank(this@MainActivity, filesDir)
                buildRespackPanel()
                toast("已新建：" + p.name)
                true
            }
        })

        val rows = ArrayList<View>()
        val keys = entries.map { it.first }.toMutableList()
        for ((index, entry) in entries.withIndex()) {
            val key = entry.first
            val pack = entry.second
            val builtin = key == ResPackStore.BUILTIN_KEY
            val name = if (builtin) "默认" else (pack?.name ?: key)
            val selected = if (builtin) active == null else active?.dir?.name == pack?.dir?.name
            val v = box(name, selected) {
                ResPackStore.setActive(this, pack)
                buildRespackPanel()
                toast("已使用：" + name)
            }
            attachPackItem(v, index, key, pack, builtin, rows, keys)
            rows.add(v)
            rightPanelBody.addView(v)
        }
    }

    // ---------------------------------------------------------------- BPM 检测（本地 BPM Detect）
    /** 当前项目的音乐；没选音乐返回 null */
    private fun bpmUriOfCurrent(): Uri? {
        val t = tabs.getOrNull(current) ?: return null
        val s = t.music ?: return null
        return try { Uri.parse(s) } catch (_: Exception) { null }
    }

    /**
     * 「检测 BPM」按钮：和导入谱面一样弹进度条（分析要几秒到几十秒），可取消。
     * 检测完弹结果，可以「一键应用」（BPM + BPM 偏移）/「只改 BPM」。
     */
    private fun detectBpmDialog() {
        val uri = bpmUriOfCurrent()
        if (uri == null) { toast("先给这个项目选一首音乐"); return }
        if (bpmDlg != null) { toast("正在检测 BPM…"); return }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(16), dp(22), dp(4))
        }
        val msg = TextView(this).apply {
            text = "正在分析音频…"
            setTextColor(0xFF777777.toInt())
            textSize = 12f
        }
        val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(14)
            ).also { it.topMargin = dp(14) }
        }
        val pct = TextView(this).apply {
            text = "0%"
            setTextColor(0xFF777777.toInt())
            textSize = 12f
            gravity = android.view.Gravity.END
            setPadding(0, dp(6), 0, 0)
        }
        box.addView(msg)
        box.addView(bar)
        box.addView(pct)
        bpmBar = bar
        bpmInfo = pct

        val dlg = KbAlertBuilder(this)
            .setTitle("检测 BPM")
            .setView(box)
            .setCancelable(false)
            .setPositiveButton("关闭", null)
            .setNegativeButton("取消", null)
            .create()
        bpmDlg = dlg
        dlg.setOnShowListener {
            bpmOk = dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).apply {
                isEnabled = false
                setOnClickListener { dlg.dismiss(); bpmDlg = null }
            }
            dlg.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                bpmCancel?.cancelled = true
                dlg.dismiss()
                bpmDlg = null
            }
        }
        dlg.show()

        val cancel = AiClient.Cancel()
        bpmCancel = cancel
        Thread {
            val r = BpmDetect.detect(
                applicationContext, uri,
                onProgress = { p ->
                    ui.post {
                        bpmBar?.isIndeterminate = false
                        bpmBar?.progress = p
                        bpmInfo?.text = if (p >= 100) "分析完成" else p.toString() + "%"
                        if (p >= 86 && p < 100) bpmInfo?.text = "正在算节拍…"
                    }
                },
                isCancelled = { cancel.cancelled }
            )
            ui.post {
                bpmCancel = null
                bpmBar?.progress = 100
                bpmOk?.isEnabled = true
                if (r == null) {
                    bpmInfo?.text = "检测失败（音频解码不出来或已取消）"
                } else {
                    bpmInfo?.text = r.shortText()
                    bpmDlg?.dismiss()
                    bpmDlg = null
                    showBpmResult(r)
                }
            }
        }.start()
    }

    /** 检测结果弹窗：加入偏移 / 取消 / 一键应用（只写 BPM） */
    private fun showBpmResult(r: BpmDetect.Result) {
        if (isFinishing || isDestroyed) return
        // 按用户给的样式：不显示标题，正文就是三行 BPM / 首个重拍 / 置信度
        KbAlertBuilder(this)
            .setMessage(
                "BPM：" + r.bpmText() + "\n" +
                    "首个重拍：" + r.offsetText() + "\n" +
                    "置信度：" + r.confidenceText()
            )
            // 按钮顺序（左→右）：加入偏移 / 取消 / 一键应用
            .setNeutralButton("加入偏移") { _, _ -> applyBpmToCurrent(r.bpm, r.offsetMs.toDouble()) }
            .setNegativeButton("取消", null)
            .setPositiveButton("一键应用") { _, _ -> applyBpmToCurrent(r.bpm, null) }
            .show()
    }

    /** 把检测结果写进当前项目（[offsetMs] 为 null 时不动 BPM 偏移） */
    private fun applyBpmToCurrent(bpm: Double, offsetMs: Double?) {
        val t = tabs.getOrNull(current) ?: return
        t.bpm = numText(bpm)
        t.bpmSegments = ""                 // 一键应用的是"一个 BPM"，原来的分段作废
        offsetMs?.let { t.bpmOffset = numText(round3(it)) }
        editBpm.setText(t.bpm)
        editBpmOffset.setText(t.bpmOffset)
        t.lastMod = System.currentTimeMillis()
        saveCurrent()
        refreshLastMod(t)
        saveTabs()
        // 用户要求：应用 BPM / 应用偏移之后不要在屏幕下方弹提示
        Coop.log("BPM 已应用：" + numText(bpm) +
            if (offsetMs != null) "，偏移 " + numText(round3(offsetMs)) + "ms" else "")
    }

    /** 聊天里问 BPM（没接 AI 时用）：本地检测 + 可点的一键应用 */
    private fun bpmAnswerFromChat() {
        val uri = bpmUriOfCurrent()
        if (uri == null) {
            val msg = "这个项目还没选音乐，没法检测 BPM。先点「选择音乐」再问我。"
            rememberChat(false, msg)
            aiChatCol?.let { addAiBubble(it, false, msg) }
            return
        }
        val bubble = aiChatCol?.let { addAiBubble(it, false, "正在用本地 BPM Detect 分析音频…") }
        Thread {
            val r = BpmDetect.detect(applicationContext, uri)
            ui.post {
                if (r == null) {
                    val msg = "BPM 检测失败（音频解码不出来）。"
                    bubble?.text = "AI：" + msg
                    rememberChat(false, msg)
                } else {
                    val msg = "检测到 " + r.shortText() + "，置信度 " + r.confidenceText() + "。"
                    bubble?.text = "AI：" + msg
                    rememberChat(false, msg)
                    aiChatCol?.let { col ->
                        val act = TextView(this).apply {
                            text = "一键应用 " + r.shortText()
                            setTextColor(0xFF00E5FF.toInt())
                            textSize = 12f
                            includeFontPadding = false
                            setPadding(dp(10), dp(8), dp(10), dp(8))
                            background = android.graphics.drawable.GradientDrawable().apply {
                                setColor(0x2200E5FF)
                                setStroke(dp(1), 0x6600E5FF)
                                cornerRadius = dp(6).toFloat()
                            }
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                            ).also { it.setMargins(dp(4), 0, dp(4), dp(6)) }
                            setOnClickListener { applyBpmToCurrent(r.bpm, r.offsetMs.toDouble()) }
                        }
                        col.addView(act)
                        rightPanel.post { rightPanel.fullScroll(View.FOCUS_DOWN) }
                    }
                }
            }
        }.start()
    }

    /** AI 的工具：本地检测 BPM（可以在工作线程里跑） */
    private fun runAgentBpm(o: org.json.JSONObject): String {
        val uri = bpmUriOfCurrent() ?: return "当前项目还没选音乐，无法检测 BPM，请让用户先选音乐。"
        val r = BpmDetect.detect(applicationContext, uri)
            ?: return "BPM 检测失败（音频解码不出来）。"
        val apply = o.optInt("apply", 0) == 1
        if (apply) ui.post { applyBpmToCurrent(r.bpm, r.offsetMs.toDouble()) }
        return "本地 BPM Detect：" + r.shortText() + "，置信度 " + r.confidenceText() +
            if (apply) "（已写入当前项目）" else "（还没应用，用户确认后再应用）"
    }

    private fun bpmKeyword(text: String): Boolean =
        Regex("(?i)(bpm|节拍|曲速|速度多少)").containsMatchIn(text)

    // ---------------------------------------------------------------- AI 面板
    /** 右侧抽屉：AI 聊天（点 AI 按钮）/ AI 接口设置（长按 AI 按钮） */
    private fun aiTitle(panelTitle: String) {
        rightPanelBody.addView(TextView(this).apply {
            text = panelTitle
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            includeFontPadding = false
            setPadding(dp(2), 0, dp(2), dp(6))
        })
    }

    private fun addAiBubble(parent: LinearLayout, mine: Boolean, text: String): TextView {
        val tv = TextView(this).apply {
            this.text = (if (mine) "我：" else "AI：") + text
            setTextColor(if (mine) 0xFF00E5FF.toInt() else 0xFFFFFFFF.toInt())
            textSize = 12f
            includeFontPadding = false
            setLineSpacing(0f, 1.15f)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(if (mine) 0x2200E5FF else 0x22FFFFFF)
                cornerRadius = dp(6).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).also { it.setMargins(dp(4), 0, dp(4), dp(6)) }
        }
        parent.addView(tv)
        return tv
    }

    private fun buildAiChatPanel() {
        rightPanelBody.removeAllViews()
        // 第一次打开：从本地读回聊天记录（重启应用也还在）
        // 每次都从本地读一遍：编辑页的 AI 抽屉写的是同一份记录，两边要看到同一段对话
        if (!aiChatBusy) {
            val saved = AiChatStore.load(this)
            if (saved != aiChatMessages) aiChatMessages = saved
            aiChatLoaded = true
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rightPanelBody.addView(col)
        aiChatCol = col
        for ((mine, text) in aiChatMessages) addAiBubble(col, mine, text)

        // 标题 + 撤回/清空 做成悬浮层：固定在抽屉右上角，聊天记录再多也滚不走
        rightPanelBody.setPadding(dp(10), dp(46), dp(10), dp(52))
        ensureAiHeader()
        aiHeaderView?.visibility = View.VISIBLE
        // 输入条做成悬浮层（在右侧抽屉底部、压住聊天记录上，键盘弹出时整体上移）
        ensureAiInputBar()
        aiBarView?.visibility = View.VISIBLE
        rightPanel.post { rightPanel.fullScroll(View.FOCUS_DOWN) }
    }

    /** 悬浮标题栏：左边「AI 助手」，右上角「撤回 / 清空」 */
    private fun ensureAiHeader() {
        if (aiHeaderView != null) return
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(4), dp(6), dp(4))
        }
        bar.addView(TextView(this).apply {
            text = "撤回"
            setTextColor(0xCCFFFFFF.toInt())
            textSize = 12f
            includeFontPadding = false
            setPadding(dp(8), dp(4), dp(2), dp(4))
            setOnClickListener { aiUndoLast() }
        })
        bar.addView(TextView(this).apply {
            text = "清空"
            setTextColor(0xCCFFFFFF.toInt())
            textSize = 12f
            includeFontPadding = false
            setPadding(dp(10), dp(4), dp(2), dp(4))
            setOnClickListener { confirmClearAiChat() }
        })
        aiHeaderView = bar
        val root = findViewById<ViewGroup>(android.R.id.content)
        val lp = android.widget.FrameLayout.LayoutParams(
            dp(304), dp(40),
            android.view.Gravity.TOP or android.view.Gravity.START
        )
        lp.leftMargin = dp(152) + dp(2)
        lp.topMargin = dp(6)
        root.addView(bar, lp)
        bar.visibility = View.GONE
    }

    /** 半透明输入框底色（和联机密码输入框同一套） */
    private fun aiInputBackground(): android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(0x33FFFFFF)
            setStroke(dp(1), 0x66FFFFFF)
            cornerRadius = dp(4).toFloat()
        }

    /** 创建悬浮输入条：贴在右侧抽屉底部，键盘弹出时跟着键盘上沿走 */
    private fun ensureAiInputBar() {
        if (aiBarView != null) return
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        val input = EditText(this).apply {
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 12f
            setSingleLine(true)
            background = aiInputBackground()
            setPadding(dp(8), 0, dp(8), 0)
        }
        val send = TextView(this).apply {
            text = "发送"
            gravity = android.view.Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 12f
            includeFontPadding = false
            background = aiInputBackground()
            setOnClickListener {
                val t = input.text.toString()
                input.setText("")
                sendAiChat(t)
            }
        }
        bar.addView(input, LinearLayout.LayoutParams(0, dp(30), 1f))
        bar.addView(View(this), LinearLayout.LayoutParams(dp(6), 1))
        bar.addView(send, LinearLayout.LayoutParams(dp(56), dp(30)))
        aiBarView = bar
        val root = findViewById<ViewGroup>(android.R.id.content)
        val lp = android.widget.FrameLayout.LayoutParams(
            dp(304), ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.Gravity.BOTTOM or android.view.Gravity.START
        )
        lp.leftMargin = dp(152) + dp(2)
        lp.bottomMargin = dp(6)
        root.addView(bar, lp)
        bar.visibility = View.GONE
        // 键盘弹出时：输入条抬到键盘上沿，同时把右侧抽屉缩短到键盘上方（聊天记录跟着上移）
        val decor = window.decorView
        fun applyIme(ime: Int) {
            bar.translationY = -ime.toFloat()
            val lp = rightPanel.layoutParams
            lp.height = if (ime > 0) (decor.height - ime).coerceAtLeast(dp(120))
            else ViewGroup.LayoutParams.MATCH_PARENT
            rightPanel.layoutParams = lp
            rightPanel.requestLayout()
        }
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            decor.setOnApplyWindowInsetsListener { v, insets ->
                applyIme(insets.getInsets(android.view.WindowInsets.Type.ime()).bottom)
                v.onApplyWindowInsets(insets)
            }
        } else {
            decor.viewTreeObserver.addOnGlobalLayoutListener {
                val r = android.graphics.Rect()
                decor.getWindowVisibleDisplayFrame(r)
                applyIme((decor.height - r.bottom).coerceAtLeast(0))
            }
        }
    }

    /** 记一条聊天消息；不限制条数，上下文满了由 AiHistoryCompressor 压进 memory.md */
    private fun rememberChat(mine: Boolean, text: String) {
        aiChatMessages.add(mine to text)
        AiChatStore.save(this, aiChatMessages)
    }

    /** 没接 AI 时：把问题里的词逐个和内置知识库比对，返回所有相关的原文 */
    private fun answerFromKnowledge(text: String) {
        if (aiChatBusy) return
        rememberChat(true, text)
        aiChatCol?.let { addAiBubble(it, true, text) }
        // 关键词命中 BPM → 直接用本地 BPM Detect 分析音频并返回
        if (bpmKeyword(text)) { bpmAnswerFromChat(); return }
        val hit = AiKnowledge.search(text)
        val reply = if (hit != null) {
            "（未接入 AI，以下是内置知识库里最相关的内容）\n" + hit
        } else {
            "（未接入 AI）知识库里没找到相关内容。长按 AI 按钮配置接口后，可以用自然语言提问，也能让我帮你操作应用。"
        }
        rememberChat(false, reply)
        aiChatCol?.let {
            addAiBubble(it, false, reply)
            rightPanel.post { rightPanel.fullScroll(View.FOCUS_DOWN) }
        }
    }

    /** 发一条聊天消息（流式刷新同一个气泡；搜索/抓网页会多跑一轮再回答） */
    private fun sendAiChat(raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) return
        val ep = AiStore.active(this)
        // 没接 AI：不走网络，直接在本地知识库里按关键词检索；接入了 AI 就强制用 AI
        if (ep == null || !ep.usable) {
            answerFromKnowledge(text)
            return
        }
        if (aiChatBusy) { toast("AI 还在回复…"); return }
        rememberChat(true, text)
        val col = aiChatCol ?: return
        addAiBubble(col, true, text)
        val bubble = addAiBubble(col, false, "正在回复…")
        aiChatBusy = true
        val cancel = AiClient.Cancel()
        aiChatCancel = cancel
        val gen = aiChatGen
        Thread {
            try {
                // 上下文不设条数上限：默认全发；只有 API 报上下文超长时才压缩进 memory.md
                fun buildMsgs(): ArrayList<Pair<String, String>> {
                    val list = ArrayList<Pair<String, String>>()
                    val mem = AiMemory.load(this@MainActivity)
                    list.add("system" to (AiPrompts.systemAgentChat(ep.persona) +
                        if (mem.isNotBlank()) "\n\n【长期记忆（本地 memory.md）】\n$mem" else ""))
                    val hist = ArrayList(aiChatMessages)
                    val start = if (mem.isBlank()) 0 else
                        AiMemory.compressedCount(this@MainActivity).coerceIn(0, hist.size)
                    for (i in start until hist.size) {
                        val (mine, t) = hist[i]
                        list.add((if (mine) "user" else "assistant") to t)
                    }
                    return list
                }

                var msgs = buildMsgs()
                var round = 0
                var lastPush = 0L
                var ctxRetried = false

                fun call(m: List<Pair<String, String>>): String = AiClient.chat(
                    ep, m, cancel, maxTokens = 2048, temperature = 0.7,
                    onDelta = { s ->
                        // 流式增量很多，限流到 ~150ms 一次，避免频繁整段重排版
                        if (round == 0) {
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - lastPush > 150) {
                                lastPush = now
                                ui.post { bubble.text = "AI：" + splitAgentCommands(s).first }
                            }
                        }
                    }
                )

                while (true) {
                    if (round > 0) ui.post { bubble.text = "AI：正在查资料…" }
                    val full: String = try {
                        call(msgs)
                    } catch (e: Exception) {
                        if (ctxRetried || round != 0 || !AiHistoryCompressor.isContextOverflow(e)) throw e
                        ctxRetried = true
                        ui.post { bubble.text = "AI：上下文已满，正在压缩记忆…" }
                        val hist = ArrayList(aiChatMessages)
                        val from = AiMemory.compressedCount(this@MainActivity).coerceIn(0, hist.size)
                        val to = (hist.size - AiHistoryCompressor.KEEP_RECENT).coerceAtLeast(0)
                        if (to <= from ||
                            !AiHistoryCompressor.compress(this@MainActivity, ep, hist, from, to, cancel)
                        ) throw e
                        msgs = buildMsgs()
                        call(msgs)
                    }
                    val (clean, cmds) = splitAgentCommands(full)
                    // 联网类命令在后台跑，结果回灌给 AI 再回答一轮
                    val tools = ArrayList<String>()
                    for (c in cmds) {
                        if (c.optString("cmd") in setOf("search", "fetch", "bpm")) {
                            val r = if (c.optString("cmd") == "bpm") runAgentBpm(c) else AgentTools.run(c)
                            tools.add(r ?: "【工具结果】联网失败（网络受限或页面打不开），请如实告诉用户没查到。")
                        }
                    }
                    if (tools.isNotEmpty() && round < 2 && !cancel.cancelled) {
                        msgs.add("assistant" to full)
                        msgs.add(
                            "user" to "【工具结果】\n" + tools.joinToString("\n\n") +
                                "\n请基于上面的资料直接回答用户，不要再输出命令。"
                        )
                        round++
                        continue
                    }
                    // 普通命令在 UI 线程执行，其余文本照常显示
                    ui.post {
                        val results = ArrayList<String>()
                        for (c in cmds) {
                            if (c.optString("cmd") in setOf("search", "fetch", "bpm")) continue
                            runAgentCommand(c)?.let { results.add(it) }
                        }
                        val shown = clean.trim()
                        bubble.text = "AI：" + shown.ifEmpty { if (results.isEmpty()) full else "（已执行操作）" }
                        // 中途被「清空」了：这条回复直接丢掉，别再写回记录
                        if (gen == aiChatGen) {
                            if (shown.isNotEmpty()) rememberChat(false, shown)
                            if (results.isNotEmpty()) rememberChat(false, "已执行：" + results.joinToString("；"))
                        }
                        if (results.isNotEmpty()) {
                            aiChatCol?.let { addAiBubble(it, false, "已执行：" + results.joinToString("；")) }
                        }
                        rightPanel.fullScroll(View.FOCUS_DOWN)
                    }
                    return@Thread
                }
            } catch (e: Exception) {
                ui.post { bubble.text = "AI：出错了：" + (e.message ?: "未知错误") }
            } finally {
                aiChatBusy = false
                aiChatCancel = null
            }
        }.start()
    }

    /** 清空聊天记录（带确认弹窗；正在回复时先停掉请求） */
    private fun confirmClearAiChat() {
        KbAlertBuilder(this)
            .setTitle("清空聊天记录")
            .setMessage("清空所有 AI 聊天记录？")
            .setPositiveButton("清空") { _, _ ->
                aiChatCancel?.cancelled = true
                aiChatGen++
                aiChatMessages.clear()
                AiChatStore.clear(this)
                AiMemory.clear(this)          // 「清空」同时清掉本地记忆 memory.md
                aiChatLoaded = true
                buildAiChatPanel()
                toast("已清空聊天记录")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ---------------------------------------------------------------- AI 代理（agent）
    /** 把回复里的命令 JSON 摘出来（带 cmd 的对象），其余文本原样保留 */
    private fun splitAgentCommands(full: String): Pair<String, List<org.json.JSONObject>> {
        val sb = StringBuilder()
        val cmds = ArrayList<org.json.JSONObject>()
        var i = 0
        val n = full.length
        while (i < n) {
            if (full[i] != '{') { sb.append(full[i]); i++; continue }
            var depth = 0
            var inStr = false
            var esc = false
            var j = i
            var end = -1
            while (j < n) {
                val c = full[j]
                if (inStr) {
                    if (esc) esc = false
                    else if (c == '\\') esc = true
                    else if (c == '"') inStr = false
                } else when (c) {
                    '"' -> inStr = true
                    '{' -> depth++
                    '}' -> { depth--; if (depth == 0) { end = j; break } }
                }
                j++
            }
            if (end < 0) { sb.append(full.substring(i)); break }
            val objStr = full.substring(i, end + 1)
            val o = try { org.json.JSONObject(objStr) } catch (_: Exception) { null }
            if (o != null && o.has("cmd")) cmds.add(o) else sb.append(objStr)
            i = end + 1
        }
        return sb.toString() to cmds
    }

    /** 执行一条 AI 命令，返回一句执行结果（null = 不认识/没执行） */
    private fun runAgentCommand(o: org.json.JSONObject): String? {
        // 撤回栈最多留 10 步，删项目的快照不小，别让它无限长
        while (agentUndo.size > 10) agentUndo.removeFirst()
        return when (o.optString("cmd", "")) {
            "setting" -> runAgentSetting(o)
            "meta" -> runAgentMeta(o)
            "room" -> runAgentRoom(o)
            "project" -> runAgentProject(o)
            "song" -> runAgentSong(o)
            "clear_chat" -> { confirmClearAiChat(); "正在清空聊天记录" }
            "undo" -> runAgentUndo()
            else -> null
        }
    }

    /** AI 生成一段简单旋律（本地正弦合成 WAV）并设为当前项目的音乐 */
    private fun runAgentSong(o: org.json.JSONObject): String? {
        val t = tabs.getOrNull(current) ?: return "当前没有项目"
        saveCurrent()
        val old = t.music
        val oldLabel = t.musicLabel
        val secs = o.optInt("seconds", 30).coerceIn(5, 180)
        val bpm = o.optDouble("bpm", 120.0)
        // 生成歌曲也写进项目素材目录（用唯一文件名，撤回时还能找回上一首）
        val dir = projectMediaDir(t.id)
        if (!dir.exists()) dir.mkdirs()
        val f = File(dir, "music_" + System.currentTimeMillis() + ".wav")
        if (!ToneSynth.write(f, secs, bpm)) return "生成歌曲失败"
        t.music = android.net.Uri.fromFile(f).toString()
        t.musicLabel = "AI 生成歌曲（${secs}秒）"
        refreshLastMod(t)
        saveTabs()
        restore(t)
        renderProjectDrawer()
        agentUndo.addLast(("生成歌曲（" + secs + " 秒）") to {
            t.music = old
            t.musicLabel = oldLabel
            try {
                val uriStr = android.net.Uri.fromFile(f).toString()
                if (tabs.none { it.music == uriStr }) f.delete()   // 没有项目再引用才删文件
            } catch (_: Exception) {}
            saveTabs()
            if (tabs.isNotEmpty()) restore(t)
            renderProjectDrawer()
        })
        return "已生成 " + secs + " 秒的简单旋律，并设为当前项目的音乐"
    }

    /** 改当前项目信息（难度/名称/BPM/线数等），改完立刻刷新 */
    private fun runAgentMeta(o: org.json.JSONObject): String? {
        val t = tabs.getOrNull(current) ?: return "当前没有项目"
        val before = t.toJson().toString()
        // 11 个字段都能改，数值统一在这里夹到合法范围（AI 偶尔会给 0 或离谱的数字）
        if (o.has("name")) editName.setText(o.optString("name", t.name))
        if (o.has("composer")) editComposer.setText(o.optString("composer", t.composer))
        if (o.has("charter")) editCharter.setText(o.optString("charter", t.charter))
        if (o.has("level")) editLevel.setText(o.optString("level", t.level))
        if (o.has("bpm")) {
            val v = o.optDouble("bpm", t.bpm.toDoubleOrNull() ?: 120.0)
            if (v > 20.0 && v < 1000.0) {
                editBpm.setText(numText(v))
                t.bpmSegments = ""       // 改成单 BPM：丢掉原来的分段，避免导出时两套 BPM 打架
            }
        }
        if (o.has("speed")) {
            val v = o.optDouble("speed", t.speed.toDoubleOrNull() ?: 1.0)
            if (v > 0.05 && v < 100.0) editSpeed.setText(numText(v))
        }
        if (o.has("linePos")) {
            val v = o.optInt("linePos", t.linePos.toIntOrNull() ?: 60)
            editLinePos.setText(v.coerceIn(0, 100).toString())
        }
        if (o.has("delay")) {
            val v = o.optInt("delay", t.delay.toIntOrNull() ?: 0)
            editDelay.setText(v.coerceIn(-2000, 2000).toString())
        }
        if (o.has("bpmOffset")) {
            val v = o.optDouble("bpmOffset", t.bpmOffset.toDoubleOrNull() ?: 0.0)
            editBpmOffset.setText(numText(round3(v.coerceIn(-60000.0, 60000.0))))
        }
        if (o.has("hLines")) {
            val v = o.optInt("hLines", t.hLines.toIntOrNull() ?: 4)
            editHLines.setText(v.coerceIn(1, 16).toString())
        }
        if (o.has("vLines")) {
            val v = o.optInt("vLines", t.vLines.toIntOrNull() ?: 8)
            editVLines.setText(v.coerceIn(1, 32).toString())
        }
        saveCurrent()
        refreshLastMod(t)
        saveTabs()
        renderTabs()
        renderProjectDrawer()
        agentUndo.addLast(("修改项目信息「" + t.name.ifEmpty { "未命名" } + "」") to {
            val old = try { TabData.fromJson(org.json.JSONObject(before)) } catch (_: Exception) { null }
            val cur = tabs.firstOrNull { it.id == t.id }
            if (old != null && cur != null) {
                copyTabFields(old, cur)
                saveTabs()
                restore(cur)
                renderTabs()
                renderProjectDrawer()
            }
        })
        return "已更新项目信息"
    }

    private fun copyTabFields(src: TabData, dst: TabData) {
        dst.name = src.name; dst.composer = src.composer; dst.charter = src.charter
        dst.level = src.level; dst.bpm = src.bpm; dst.speed = src.speed
        dst.linePos = src.linePos; dst.delay = src.delay; dst.bpmOffset = src.bpmOffset
        dst.hLines = src.hLines; dst.vLines = src.vLines
        dst.music = src.music; dst.image = src.image
    }

    private fun asBool(v: Any?): Boolean? = when (v) {
        is Boolean -> v
        is Number -> v.toInt() != 0
        is String -> when {
            v.contains("开") || v.contains("true") || v.contains("启用") || v == "1" -> true
            v.contains("关") || v.contains("false") || v.contains("停") || v == "0" -> false
            else -> null
        }
        else -> null
    }

    private fun asInt(v: Any?): Int? = when (v) {
        is Number -> v.toInt()
        is Boolean -> if (v) 1 else 0
        is String -> v.trim().toIntOrNull()
        else -> null
    }

    private fun snapshotRecPrefs(): Map<String, Any?> =
        getSharedPreferences("frphi_rec", 0).all.toMap()

    private fun restoreRecPrefs(m: Map<String, Any?>) {
        val e = getSharedPreferences("frphi_rec", 0).edit().clear()
        for ((k, v) in m) when (v) {
            is Boolean -> e.putBoolean(k, v)
            is Int -> e.putInt(k, v)
            is Long -> e.putLong(k, v)
            is Float -> e.putFloat(k, v)
            is String -> e.putString(k, v)
        }
        e.apply()
    }

    /** 设置类命令：改编辑页的开关（存在 frphi_rec，下次进编辑页生效） */
    private fun runAgentSetting(o: org.json.JSONObject): String? {
        val key = o.optString("key", "")
        if (key.isEmpty()) return null
        val bools = setOf(
            "smoothMove", "autoEdgeScroll", "doubleHint", "sound", "overlapFrame",
            "markReverse", "lineHi", "placeLines", "quickSwitch", "hRotate",
            "ghostPlace", "ghostFrame", "fullMode"
        )
        val ints = mapOf(
            "compatMode" to (0..2), "gridMode" to (0..3),
            "ghostShow" to (0..1), "realProcess" to (0..2)
        )
        val before = snapshotRecPrefs()
        val v = o.opt("value")
        return when {
            key in bools -> {
                val b = asBool(v) ?: return null
                getSharedPreferences("frphi_rec", 0).edit().putBoolean(key, b).apply()
                agentUndo.addLast(("设置 " + key) to { restoreRecPrefs(before) })
                "已" + (if (b) "开启 " else "关闭 ") + key + "（进编辑页生效）"
            }
            key in ints -> {
                val iv = asInt(v) ?: return null
                val r = ints[key]!!
                val nv = iv.coerceIn(r.first, r.last)
                getSharedPreferences("frphi_rec", 0).edit().putInt(key, nv).apply()
                agentUndo.addLast(("设置 " + key) to { restoreRecPrefs(before) })
                "已把 " + key + " 设为 " + nv + "（进编辑页生效）"
            }
            else -> null
        }
    }

    private fun runAgentRoom(o: org.json.JSONObject): String? {
        when (o.optString("action", "")) {
            "open" -> {
                coopPanelMode = if (tabs.isEmpty()) "client" else "host"
                openRightPanel()
                return "已打开联机面板"
            }
            "close" -> {
                if (!Coop.isInRoom()) return "当前没有联机房间"
                if (Coop.role == Coop.ROLE_HOST) askExitHostRoom() else askExitClientRoom()
                return "正在关闭联机房间"
            }
        }
        return null
    }

    private fun runAgentProject(o: org.json.JSONObject): String? {
        val act = o.optString("action", "")
        if (act == "new") {
            saveCurrent()
            tabs.add(TabData())
            current = tabs.lastIndex
            restore(tabs[current])
            saveTabs()
            renderTabs()
            renderProjectDrawer()
            val created = tabs.lastOrNull() ?: return "新建失败"
            agentUndo.addLast(("新建项目") to { removeTabById(created.id) })
            return "已新建一个空项目"
        }
        if (act == "delete_all") {
            if (tabs.isEmpty()) return "当前没有项目"
            val snapshot = ArrayList(tabs)
            val drafts = snapshot.map { it.id to draftTextOf(it.id) }
            val stashes = snapshot.map { it.id to stashProjectMedia(it.id) }
            val n = snapshot.size
            drawerThumbs.keys.toList().forEach { drawerThumbs.remove(it) }
            tabs.clear()
            current = 0
            clearInputs()
            saveTabs()
            renderTabs()
            renderProjectDrawer()
            agentUndo.addLast(("清空所有项目（$n 个）") to {
                tabs.clear()
                tabs.addAll(snapshot)
                for ((id, txt) in drafts) if (txt != null) writeDraft(id, txt)
                for ((id, st) in stashes) restoreProjectMedia(id, st)
                current = 0
                saveTabs()
                renderTabs()
                renderProjectDrawer()
                if (tabs.isNotEmpty()) restore(tabs[0])
            })
            return "已清空所有项目（$n 个，可撤回）"
        }
        if (act == "delete_except" || act == "keep") {
            // 只保留 names 里列出的项目，其余全删（不写 names 就保留当前项目）
            val keepNames = ArrayList<String>()
            val arr = o.optJSONArray("names")
            if (arr != null) {
                for (i in 0 until arr.length()) keepNames.add(arr.optString(i, ""))
            } else {
                val single = o.optString("name", "")
                if (single.isNotEmpty()) keepNames.add(single)
                else tabs.getOrNull(current)?.let { keepNames.add(it.name) }
            }
            if (keepNames.isEmpty()) return "没有指定要保留的项目"
            val victims = tabs.filter { it.name !in keepNames }
            if (victims.isEmpty()) return "没有需要删除的项目"
            val drafts = victims.map { it.id to draftTextOf(it.id) }
            val idxMap = victims.map { tabs.indexOf(it) }
            val stashes = victims.map { it.id to stashProjectMedia(it.id) }
            for (v in victims) removeTabById(v.id)
            agentUndo.addLast(("删除 " + victims.size + " 个项目") to {
                val pos = victims.mapIndexed { k, v -> idxMap[k] to v }
                for ((idx, v) in pos.sortedBy { it.first }) {
                    tabs.add(idx.coerceIn(0, tabs.size), v)
                }
                for ((id, txt) in drafts) if (txt != null) writeDraft(id, txt)
                for ((id, st) in stashes) restoreProjectMedia(id, st)
                saveTabs(); renderTabs(); renderProjectDrawer()
            })
            return "已删除 " + victims.size + " 个项目（保留 " + keepNames.joinToString("、") + "）"
        }
        if (act == "delete" && (o.has("name") || o.has("id"))) {
            val byId = o.optString("id", "")
            val byName = o.optString("name", "")
            val target = tabs.firstOrNull { it.id == byId }
                ?: tabs.firstOrNull { it.name == byName }
                ?: return "没找到该项目"
            val oldDraft = draftTextOf(target.id)
            val oldIdx = tabs.indexOf(target)
            val stash = stashProjectMedia(target.id)
            removeTabById(target.id)
            agentUndo.addLast(("删除项目「" + target.name.ifEmpty { "未命名" } + "」") to {
                tabs.add(oldIdx.coerceIn(0, tabs.size), target)
                if (oldDraft != null) writeDraft(target.id, oldDraft)
                restoreProjectMedia(target.id, stash)
                saveTabs(); renderTabs(); renderProjectDrawer()
            })
            return "已删除项目「" + target.name.ifEmpty { "未命名" } + "」"
        }
        val t = tabs.getOrNull(current) ?: return "当前没有项目"
        // 先把界面上的输入框内容写回项目，再做操作
        switchTab(current)
        when (act) {
            "export" -> return if (exportTabPez(t)) {
                "已导出「" + t.name.ifEmpty { "未命名" } + "」"
            } else {
                "导出失败：缺少背景图/音频或没有草稿"
            }
            "copy" -> {
                val before = tabs.map { it.id }.toHashSet()
                duplicateTab(current)
                val created = tabs.lastOrNull { it.id !in before }
                if (created != null) {
                    agentUndo.addLast(("复制项目「" + created.name.ifEmpty { "未命名" } + "」") to {
                        try { ProjectStorage.draftFile(created.id).delete() } catch (_: Exception) {}
                        removeTabById(created.id)
                    })
                }
                return "已复制项目「" + t.name.ifEmpty { "未命名" } + "」"
            }
            "delete" -> {
                val idx = current
                val draft = draftTextOf(t.id)
                val stash = stashProjectMedia(t.id)
                removeTabById(t.id)
                agentUndo.addLast(("删除项目「" + t.name.ifEmpty { "未命名" } + "」") to {
                    tabs.add(idx.coerceIn(0, tabs.size), t)
                    if (draft != null) writeDraft(t.id, draft)
                    restoreProjectMedia(t.id, stash)
                    saveTabs()
                    renderTabs()
                    renderProjectDrawer()
                    if (tabs.isNotEmpty()) switchTab(idx.coerceIn(0, tabs.size - 1))
                })
                return "已删除项目「" + t.name.ifEmpty { "未命名" } + "」（可撤回）"
            }
        }
        return null
    }

    private fun runAgentUndo(): String? {
        val top = agentUndo.removeLastOrNull() ?: return "没有可撤回的 AI 操作"
        top.second.invoke()
        return "已撤回：" + top.first
    }

    /** 聊天标题栏的「撤回」按钮：撤掉上一条 AI 代理操作 */
    private fun aiUndoLast() {
        val top = agentUndo.removeLastOrNull()
        if (top == null) { toast("没有可撤回的 AI 操作"); return }
        top.second.invoke()
        val msg = "已撤回：" + top.first
        aiChatMessages.add(false to msg)
        AiChatStore.save(this, aiChatMessages)
        buildAiChatPanel()
        toast(msg)
    }

    /** 右侧抽屉：AI 接口设置（官方 + 自定义 N；左滑删/清空、右滑编辑、点击选用） */
    private fun buildAiSettingsPanel() {
        rightPanelBody.removeAllViews()
        val list = AiStore.load(this)
        val activeIdx = AiStore.activeIndex(this, list)
        aiTitle("AI 接口")
        for ((i, ep) in list.withIndex()) {
            val selected = i == activeIdx
            val desc = (if (ep.usable) ep.name + " · " + ep.model else ep.name + " · 未配置") +
                (if (ep.persona.isNotBlank()) " · 自定义人设" else "")
            val v = TextView(this).apply {
                text = desc
                textSize = 12f
                includeFontPadding = false
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = android.view.Gravity.CENTER_VERTICAL
                setTextColor(if (selected) 0xFF00E5FF.toInt() else 0xFFFFFFFF.toInt())
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(if (selected) 0x2200E5FF else 0x22FFFFFF)
                    setStroke(dp(1), if (selected) 0xFF00E5FF.toInt() else 0x66FFFFFF)
                    cornerRadius = dp(6).toFloat()
                }
                setPadding(dp(10), 0, dp(10), 0)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(38)
                ).also { it.setMargins(dp(4), dp(4), dp(4), 0) }
                setOnClickListener {
                    AiStore.setActive(this@MainActivity, list, i)
                    buildAiSettingsPanel()
                    toast("已选用：" + ep.name)
                }
            }
            attachSwipeBoth(v,
                onLeft = { if (ep.official) confirmClearOfficial(i) else confirmDeleteEndpoint(i, ep) },
                onRight = { editAiEndpoint(i) },
                onLongPress = { editAiPersona(i) })
            rightPanelBody.addView(v)
        }
        // 最下面：加号 → 新建「自定义N」
        rightPanelBody.addView(TextView(this).apply {
            text = "+"
            gravity = android.view.Gravity.CENTER
            setTextColor(0x66FFFFFF.toInt())
            textSize = 28f
            includeFontPadding = false
            setBackgroundColor(0x22FFFFFF)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38)
            ).also { it.setMargins(dp(4), dp(4), dp(4), 0) }
            setOnClickListener { createAiEndpoint() }
        })
    }

    private fun confirmDeleteEndpoint(index: Int, ep: AiEndpoint) {
        KbAlertBuilder(this)
            .setTitle("删除接口")
            .setMessage("删除「" + ep.name + "」？")
            .setPositiveButton("删除") { _, _ ->
                val list = AiStore.load(this)
                if (index in list.indices) list.removeAt(index)
                var active = AiStore.activeIndex(this, list)
                if (active >= list.size) active = list.size - 1
                AiStore.save(this, list, active)
                buildAiSettingsPanel()
                toast("已删除：" + ep.name)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmClearOfficial(index: Int) {
        KbAlertBuilder(this)
            .setTitle("清空接口设置")
            .setMessage("清空「DeepSeek」官方接口设置？")
            .setPositiveButton("清空") { _, _ ->
                val list = AiStore.load(this)
                if (index in list.indices) {
                    list[index].apiKey = ""
                    list[index].apiUrl = AiStore.OFFICIAL_URL
                    list[index].model = AiStore.OFFICIAL_MODEL
                    list[index].name = "DeepSeek 官方"
                }
                AiStore.save(this, list, AiStore.activeIndex(this, list))
                buildAiSettingsPanel()
                toast("已清空官方接口内容")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun createAiEndpoint() {
        val list = AiStore.load(this)
        val ep = AiEndpoint(AiStore.nextCustomName(list), "", "", "deepseek-chat", false)
        list.add(ep)
        AiStore.save(this, list, AiStore.activeIndex(this, list))
        editAiEndpoint(list.size - 1)
    }

    /** 编辑接口：名称 / 地址 / API Key / 模型 */
    private fun editAiEndpoint(index: Int) {
        val list = AiStore.load(this)
        val ep = list.getOrNull(index) ?: return
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), 0)
        }
        fun field(hint: String, value: String): EditText = EditText(this).apply {
            this.hint = hint
            setText(value)
            textSize = 12f
            setSingleLine(true)
        }
        val fName = field("名称", ep.name)
        val fUrl = field("接口地址（…/chat/completions）", ep.apiUrl)
        val fKey = field("API Key", ep.apiKey)
        val fModel = field("模型名（如 deepseek-chat）", ep.model)
        box.addView(TextView(this).apply {
            text = "名称"; textSize = 11f; setTextColor(0xFF333333.toInt())
        })
        box.addView(fName)
        box.addView(TextView(this).apply {
            text = "接口地址"; textSize = 11f; setTextColor(0xFF333333.toInt())
        })
        box.addView(fUrl)
        box.addView(TextView(this).apply {
            text = "API Key"; textSize = 11f; setTextColor(0xFF333333.toInt())
        })
        box.addView(fKey)
        box.addView(TextView(this).apply {
            text = "模型"; textSize = 11f; setTextColor(0xFF333333.toInt())
        })
        box.addView(fModel)
        val dlg = KbAlertBuilder(this)
            .setTitle("编辑接口")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                val l = AiStore.load(this)
                val t = l.getOrNull(index) ?: return@setPositiveButton
                val name = fName.text.toString().trim()
                t.name = if (name.isEmpty()) t.name else name
                val url = fUrl.text.toString().trim()
                t.apiUrl = if (t.official && url.isEmpty()) AiStore.OFFICIAL_URL else url
                t.apiKey = fKey.text.toString().trim()
                t.model = if (fModel.text.toString().trim().isEmpty())
                    (if (t.official) AiStore.OFFICIAL_MODEL else "") else fModel.text.toString().trim()
                AiStore.save(this, l, AiStore.activeIndex(this, l))
                buildAiSettingsPanel()
                toast(if (t.usable) "已保存：" + t.name else "已保存（还缺地址或 API Key）")
            }
            .setNegativeButton("取消", null)
            .create()
        // 和「AI 人设」弹窗用同一个宽度，两个弹窗看起来一样大
        dlg.setOnShowListener {
            dlg.window?.setLayout(
                (resources.displayMetrics.widthPixels * 0.82f).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        dlg.show()
    }

    /**
     * 长按接口列表里的一项 → 改这个接口的「人设」（系统提示词）。
     * 弹窗和「编辑接口」一样宽，人设输入框做得又高又能多行。
     */
    private fun editAiPersona(index: Int) {
        val list = AiStore.load(this)
        val ep = list.getOrNull(index) ?: return
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), 0)
        }
        val f = EditText(this).apply {
            setText(ep.persona)
            textSize = 13f
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            isSingleLine = false
            setPadding(dp(8), dp(8), dp(8), dp(8))
            isVerticalScrollBarEnabled = true
            setTextColor(0xFF222222.toInt())
            setHintTextColor(0xFF9AA3AF.toInt())
        }
        box.addView(f, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(300)
        ).also { it.topMargin = dp(4) })

        val dlg = KbAlertBuilder(this)
            .setTitle("AI 人设 · " + ep.name)
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                val l = AiStore.load(this)
                val t = l.getOrNull(index) ?: return@setPositiveButton
                t.persona = f.text.toString().trim()
                AiStore.save(this, l, AiStore.activeIndex(this, l))
                buildAiSettingsPanel()
                toast(if (t.persona.isEmpty()) "已恢复默认人设" else "已保存人设：" + t.name)
            }
            .setNeutralButton("恢复默认") { _, _ ->
                val l = AiStore.load(this)
                l.getOrNull(index)?.persona = ""
                AiStore.save(this, l, AiStore.activeIndex(this, l))
                buildAiSettingsPanel()
                toast("已恢复默认人设")
            }
            .setNegativeButton("取消", null)
            .create()
        dlg.setOnShowListener {
            dlg.window?.setLayout(
                (resources.displayMetrics.widthPixels * 0.82f).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        dlg.show()
    }

    /**
     * 左右滑同一个 View：左滑回调 [onLeft]（删除/清空），右滑回调 [onRight]（编辑），
     * 长按回调 [onLongPress]（改人设）。
     * 注意：这里自己吃掉了 DOWN，系统的长按检测不会触发，所以长按要自己计时。
     */
    private fun attachSwipeBoth(
        v: View,
        onLeft: () -> Unit,
        onRight: () -> Unit,
        onLongPress: (() -> Unit)? = null
    ) {
        var downX = 0f
        var downY = 0f
        var dragging = false
        var dir = 0                       // -1 = 左滑，+1 = 右滑
        var longFired = false
        val longRun = Runnable {
            if (!dragging && !longFired && onLongPress != null) {
                longFired = true
                v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                onLongPress.invoke()
            }
        }
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    dragging = false; dir = 0; longFired = false
                    view.animate().cancel()
                    view.translationX = 0f
                    if (onLongPress != null) ui.postDelayed(longRun, 450)
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && Math.abs(dx) > dp(8) && Math.abs(dx) > Math.abs(dy)) {
                        dragging = true
                        dir = if (dx < 0) -1 else 1
                        ui.removeCallbacks(longRun)
                    }
                    if (dragging) view.translationX = dx
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    ui.removeCallbacks(longRun)
                    if (!dragging && !longFired) {
                        view.performClick()
                    } else if (dragging && Math.abs(view.translationX) >= dp(60)) {
                        val w = view.width.toFloat().coerceAtLeast(1f)
                        view.animate()
                            .translationX(if (dir < 0) -w else w).alpha(0f)
                            .setDuration(130)
                            .withEndAction {
                                view.translationX = 0f
                                view.alpha = 1f
                                if (dir < 0) onLeft() else onRight()
                            }.start()
                    } else {
                        view.animate().translationX(0f).setDuration(130).start()
                    }
                    true
                }
                android.view.MotionEvent.ACTION_CANCEL -> {
                    ui.removeCallbacks(longRun)
                    view.animate().translationX(0f).setDuration(130).start()
                    true
                }
                else -> false
            }
        }
    }

    /** GPL-3.0 许可证全文（res/raw/gpl3.txt），读不到时给网页链接兜底 */
    private fun gplText(): String = try {
        resources.openRawResource(R.raw.gpl3).bufferedReader().use { it.readText() }
    } catch (_: Exception) {
        "许可证全文加载失败，请访问 https://www.gnu.org/licenses/gpl-3.0.html"
    }

    /** 右侧抽屉内容：版权声明 / 开源致谢（长按左侧「日志」打开） */
    private fun buildAboutPanel() {
        rightPanelBody.removeAllViews()

        fun head(txt: String, top: Int = 12): TextView = TextView(this).apply {
            text = txt
            setTextColor(0xFF00E5FF.toInt())
            textSize = 12f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            includeFontPadding = false
            setPadding(dp(2), dp(top), dp(2), dp(3))
        }
        fun body(txt: String, size: Float = 11f): TextView = TextView(this).apply {
            text = txt
            setTextColor(0xD9FFFFFF.toInt())
            textSize = size
            includeFontPadding = false
            setLineSpacing(0f, 1.16f)
            setPadding(dp(2), dp(1), dp(2), 0)
        }

        rightPanelBody.addView(TextView(this).apply {
            text = "版权声明 · Credits"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            includeFontPadding = false
            setPadding(dp(2), 0, dp(2), dp(4))
        })
        rightPanelBody.addView(body(
            "FRPHI 是面向 Phira 谱面生态的手机端录制 / 编辑工具。以下开源项目、资源与作者" +
                "为本项目提供了重要参考与素材，在此致谢。"
        ))

        rightPanelBody.addView(head("隐私政策"))
        rightPanelBody.addView(TextView(this).apply {
            text = "点此查看《FRPHI 隐私政策》全文"
            setTextColor(0xFF00E5FF.toInt())
            textSize = 11f
            includeFontPadding = false
            setPadding(dp(2), dp(2), dp(2), dp(4))
            setOnClickListener { showPrivacyDialog(false) }
        })

        rightPanelBody.addView(head("FRPHI"))
        rightPanelBody.addView(body(
            """
            版本号：${appVersionText()}
            开源协议：GNU GPL-3.0
            Copyright © 2026 FRPHI contributors

            本项目原创代码以 GNU GPL-3.0 开源，可自由使用、修改和分发；
            分发修改后的版本时须同样以 GPL-3.0 开放源码，并保留版权与许可声明。

            说明：项目中借鉴的 Phira / Re:PhiEdit / 噪域等算法思路均为独立实现，
            不构成对上述项目的衍生作品；各上游项目自身的许可证见上文对应条目。
            """.trimIndent()
        ))
        rightPanelBody.addView(body(
            "本应用为社区工具，与 Phira、Re:PhiEdit 官方无隶属关系。" +
                "谱面中使用的音乐、曲绘等素材版权归各自权利人所有。"
        ))


        rightPanelBody.addView(head("Phira"))
        rightPanelBody.addView(body(
            """
            版权所有：TeamFlos 及 Phira 贡献者
            许可证：GNU GPL-3.0
            源码：https://github.com/TeamFlos/phira（参考版本 0.8.2）

            借鉴内容：RPE 谱面解析（prpr/src/parse/rpe.rs）、判定与音效映射（judge.rs）、
            判定线高度、双押提示、hit_fx 等渲染参数，以及 PEZ 谱面格式的兼容实现。

            说明：本项目仅参考 Phira 的谱面格式与判定语义（见上），以 Kotlin 独立实现，
            未包含或改编其源码，不构成 GPL-3.0 衍生作品；本声明仅作致谢，不代表本项目按 GPL 分发。
            许可证全文（Phira 自身）：https://www.gnu.org/licenses/gpl-3.0.html
            """.trimIndent()
        ))

        rightPanelBody.addView(head("Phira Pro（Phira-Pro）"))
        rightPanelBody.addView(body(
            """
            Phira Pro 是基于 Phira 的社区增强版（prpr-0.8.2-pro.18，GPL-3.0）。
            源码：https://github.com/TeamFlos/phira（Pro 分支）

            借鉴内容（仅思路，无源码搬运）：
              · 谱面渲染 page/render/ —— ChartVideoRenderer（chart_video/session.rs）的
                「AUTOPLAY 逐帧渲染 + 把音乐编进视频」整体流程，FRPHI「渲染铺面」按同思路
                用 Android MediaCodec/MediaMuxer 独立实现；
              · 渲染时间线 RenderTimeline / 状态机（Loading → Rendering → Done → Failed）
                的分阶段进度概念。
            同 Phira 一样，仅参考其格式语义与流程，FRPHI 以 Kotlin 独立实现，不构成衍生作品。
            """.trimIndent()
        ))
        rightPanelBody.addView(head("Re:PhiEdit（Phiedit-2573）"))
        rightPanelBody.addView(body(
            """
            版权所有：Copyright © 2025 程序小袁_2573
            许可证：MIT
            源码：https://github.com/Chengxuxiaoyuan-2573/Phiedit-2573（参考版本 0.2.2）

            借鉴内容：RPE 谱面格式、note type（1=Tap / 2=Hold / 3=Flick / 4=Drag）定义、
            moveX / moveY / rotate 坐标与缓动映射。
            """.trimIndent()
        ))

        rightPanelBody.addView(head("BPM 检测（BPM Detect · 开源参考）"))
        rightPanelBody.addView(body(
            """
            主界面的「检测 BPM」、AI 的「查 BPM」都用本地算法，不联网、不上传音频。

            SoundTouch · BPMDetect
            版权所有：Copyright © Olli Parviainen / SoundTouch contributors
            许可证：GNU LGPL-2.1
            源码：https://gitlab.com/soundtouch/soundtouch（BPMDetect.cpp）
            借鉴内容：把音频切成短窗口算能量突增的起音包络，再在 60~200 BPM 之间
            逐个候选拍长做自相关 / 梳状滤波打分取最高分。本项目用 Kotlin 重写该流程，
            没有编译或分发 SoundTouch 的 C++ 源码。

            aubio · tempo
            版权所有：Copyright © 2003-2024 Paul Brossier 及 aubio 贡献者
            许可证：GNU GPL-3.0
            源码：https://github.com/aubio/aubio（src/tempo/）
            借鉴内容：onset 检测函数 + 按候选周期的"节拍梳"累加，以及用先验
            （流行曲多在 90~160 BPM）压掉半速 / 双速的倍频错误。

            librosa · beat.tempo（思路参考）
            许可证：ISC
            源码：https://github.com/librosa/librosa
            借鉴内容：起音包络 → 自相关 → 分数聚合取峰值的整体流程。
            """.trimIndent()
        ))
        rightPanelBody.addView(head("LGPL-2.1 声明（SoundTouch）"))
        rightPanelBody.addView(body(
            """
            This app uses an independent Kotlin re-implementation of the BPM detection
            approach found in SoundTouch (LGPL-2.1). SoundTouch is free software: you can
            redistribute it and/or modify it under the terms of the GNU Lesser General
            Public License as published by the Free Software Foundation, either version 2.1
            of the License, or (at your option) any later version. SoundTouch is distributed
            in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the
            implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
            See https://www.gnu.org/licenses/lgpl-2.1.html for the full license text.
            """.trimIndent(), 9.5f
        ))

        rightPanelBody.addView(head("噪域（RPE blockAreaList · 开源参考）"))
        rightPanelBody.addView(body(
            """
            FRPHI 的噪域支持是**数据可编辑、玩法完整**的：读 .pez 里的 blockAreaList，在编辑器里画出
            区域框、激活区间和事件概览；右侧「噪域」页签可以长按编辑，拖动四角、打关键帧、
            切换显示/深浅、新建/复制/删除、按 layerId 分图层，导出时写回（不认识的字段也保留）；
            Autoplay 里按 Phigros 的规则渲染噪域并断触。所有噪域改动都能撤销/重做。

            Re:PhiEdit Next
            Required Notice: Copyright 2026 cmdysj.
            许可证：PolyForm Noncommercial License 1.0.0
            源码：https://github.com/kclg-YSJ/rpe-next
            借鉴内容与文件：
              · src/core/noise-areas.mjs —— blockAreaList 的字段结构（Name / bottomLeft /
                topRight / appearTime / disappearTime / isInvert / activeIntervals /
                moveXEvents·moveYEvents·rotateEvents·scaleXEvents·scaleYEvents）、
                事件上的 anchor 与 readyFlash 语义、激活区间裁剪到生命周期内的规则；
              · src/core/official-noise.mjs —— 官谱 isSubtract 与 RPE isInvert 的对应关系；
              · src/core/noise-skin.mjs —— 2.3.0 皮肤层的 layerId / noiseAreaLayers 位置。
            本项目仅按其数据结构用 Kotlin 重写了读取与画框，未复制其渲染与噪点着色器。
            Autoplay 里的噪域渲染与断触判定是按 Phigros（第九章）的公开规则自行实现的。

            许可证条款（PolyForm Noncommercial 1.0.0）：
            https://polyformproject.org/licenses/noncommercial/1.0.0
            该许可证允许在非商业目的下使用、修改与再分发，但须随分发保留上述
            Required Notice 与许可证（或指向许可证的 URL）。
            """.trimIndent()
        ))

        rightPanelBody.addView(head("Phigros 官谱导入（开源参考）"))
        rightPanelBody.addView(body(
            """
            FRPHI 可以直接导入 Phigros 官方谱面格式的 JSON（formatVersion 1 / 3）：
            可以是单独一个 .json，也可以是把它和音频一起打成的 zip。

            字段语义参考：
              · Phira 的官谱解析器 prpr/src/parse/pgr.rs（GPL-3.0）；
              · Phigros 自制谱 wiki「官谱JSON」条目；
              · Phira 文档 chart-standard/chart-format/phi 章节。
            本项目按其语义用 Kotlin 重写，适配到 FRPHI 的 RPE 编辑器模型
            （官谱 type 1 Tap / 2 Drag / 3 Hold / 4 Flick 映射到 FRPHI 的 1 / 4 / 2 / 3）。
            """.trimIndent()
        ))

        rightPanelBody.addView(head("GNU GPL-3.0 许可证全文"))
        rightPanelBody.addView(body(gplText(), 9.5f))

        rightPanelBody.addView(head("MIT 许可证全文（Re:PhiEdit）"))
        rightPanelBody.addView(body(
            """
            Copyright © 2025 程序小袁_2573（Re:PhiEdit）

            Permission is hereby granted, free of charge, to any person obtaining a copy
            of this software and associated documentation files (the "Software"), to deal
            in the Software without restriction, including without limitation the rights
            to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
            copies of the Software, and to permit persons to whom the Software is
            furnished to do so, subject to the following conditions:

            The above copyright notice and this permission notice shall be included in all
            copies or substantial portions of the Software.

            THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
            IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
            FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
            AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
            LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
            OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
            SOFTWARE.
            """.trimIndent(),
            9.5f
        ))

        rightPanelBody.addView(TextView(this).apply {
            text = "点空白处关闭"
            setTextColor(0x66FFFFFF.toInt())
            textSize = 10f
            includeFontPadding = false
            setPadding(dp(2), dp(14), dp(2), dp(6))
        })
    }

    /** 改密码位数（0~8；0 = 无密码） */
    private fun changePwLen(delta: Int) {
        coopLen = (coopLen + delta).coerceIn(0, 8)
        if (coopPw.length > coopLen) coopPw = coopPw.take(coopLen)
        coopLenView?.text = coopLen.toString()
        coopPwView?.text = pwText()
    }

    /** 右侧抽屉里的玩家列表（设备名 + ip），房间变化时实时刷新 */
    private fun renderCoopPlayers() {
        val box = coopPlayersBox ?: return
        box.removeAllViews()
        if (!Coop.isInRoom() || Coop.players.isEmpty()) {
            box.addView(TextView(this).apply {
                text = "未联机"
                setTextColor(0x66FFFFFF.toInt()); textSize = 11f
                setPadding(dp(2), dp(4), 0, 0)
            })
            return
        }
        val ordered = Coop.orderedPlayers()
        for ((idx, p) in ordered.withIndex()) {
            box.addView(TextView(this).apply {
                text = (idx + 1).toString() + ". " + p.name + "  " + p.ip + when (p.color) {
                    Coop.COLOR_BLUE -> "  [蓝]"
                    Coop.COLOR_GREEN -> "  [绿]"
                    else -> ""
                } + if (p.id == Coop.myId) "  (我)" else ""
                setTextColor(
                    when (p.color) {
                        Coop.COLOR_BLUE -> 0xFF7FB6FF.toInt()
                        Coop.COLOR_GREEN -> 0xFF7CFF9B.toInt()
                        else -> 0xCCFFFFFF.toInt()
                    }
                )
                textSize = 11f
                setPadding(dp(2), dp(3), 0, dp(3))
            })
        }
    }

    /** 抽屉里的「日志」按钮：一键导出全部日志（联机日志 + 最近操作日志） */
    private var pendingLogText: String? = null

    private fun exportAllLogs() {
        val df = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
        val sb = StringBuilder(8192)
        sb.append("FRPHI 日志\n")
        sb.append("时间: ").append(df.format(java.util.Date())).append('\n')
        sb.append("设备: ").append(Coop.deviceName()).append('\n')
        sb.append("本机 IP: ").append(Coop.localIp()).append('\n')
        sb.append("网卡: ").append(Coop.ipCandidates().joinToString("，")).append('\n')
        sb.append("房间: ").append(
            if (Coop.isInRoom())
                (if (Coop.role == Coop.ROLE_HOST) "服务端" else "客户端") + " " + Coop.hostIp + ":" + Coop.port
            else "未联机"
        ).append('\n')
        sb.append("项目: ").append(tabs.getOrNull(current)?.name?.ifEmpty { "未命名" } ?: "-")
            .append("（共 ").append(tabs.size).append(" 个）\n")
        sb.append("\n==== 联机日志 ====\n").append(Coop.logText()).append('\n')
        sb.append("\n==== 最近操作日志 ====\n").append(DebugLog.dump()).append('\n')
        // 上次崩溃的堆栈（内存日志会随进程重启丢失，这份是落盘的）
        val crash = CrashLog.take(applicationContext)
        if (crash.isNotEmpty()) sb.append('\n').append(crash)
        pendingLogText = sb.toString()
        // 文件名：frclog_20260505_120303.log（和编辑页原来的导出格式一致）
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
            .format(java.util.Date())
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, "frclog_$stamp.log")
        }
        startActivityForResult(intent, REQ_MAIN_LOG)
    }

    private fun onCoopKey(k: String) {
        when (k) {
            "清空" -> coopPw = ""
            "⌫" -> if (coopPw.isNotEmpty()) coopPw = coopPw.dropLast(1)
            else -> if (coopPw.length < coopLen) coopPw += k
        }
        coopPwView?.text = pwText()
    }

    /** 读 ip / 端口（不合法就提示并返回 null） */
    private fun coopInputs(): Pair<String, Int>? {
        var ip = coopIpBox?.text.toString().trim()
        var p = coopPortBox?.text.toString().trim().toIntOrNull()
        if (ip.isEmpty()) { toast("请填写 IP"); return null }
        // IP 框可以直接填 "域名:端口"（如 openfrp 公网地址 cfcxxx.ofalias.net:63285），自动拆分，端口以它为准
        val ci = ip.lastIndexOf(':')
        if (ci > 0) {
            val host = ip.substring(0, ci).trim()
            val portPart = ip.substring(ci + 1).trim().toIntOrNull()
            if (host.isNotEmpty() && portPart != null) {
                ip = host
                p = portPart
            }
        }
        if (p == null || p !in 1..65535) { toast("端口要填 1~65535"); return null }
        return ip to p
    }

    // ---------------------------------------------------------------- 开房 / 加入
    private fun doHostRoom() {
        if (coopPw.isNotEmpty() && coopPw.length != coopLen) { toast("先输入 $coopLen 位密码（留空=无密码）"); return }
        val src = tabs.firstOrNull { it.id == framedTab } ?: boundSourceTab()
        if (src == null) { toast("先在抽屉里点一下要联机的谱子（红框）"); return }
        val inp = coopInputs() ?: return
        val (ip, p) = inp
        // 同一个 ip/端口/密码 再开一次 = 通道被占；改任意一个就能继续
        if (Coop.isInRoom() && Coop.hostIp == ip && Coop.port == p && Coop.password == coopPw) {
            toast("此通道已被占用"); return
        }
        if (hostWith(src, p, coopPw)) toast("房间已开启：$ip:$p")
    }

    // ---------------------------------------------------------------- MC传谱（伪房主）
    /**
     * 右滑谱子后的「谱面操作」弹窗。
     * 用户点名：**「取消」要一直保留**，房主是 MC 时「MC传谱」放在「复制」的**左边**。
     * 系统 AlertDialog 只有 3 个按钮位，装不下 4 个，所以这里自绘底部一排按钮。
     */
    /**
     * 右滑项目的「谱面操作」弹窗。
     * ★ 用户点名：**必须是安卓原生样式**，和左滑删除那类弹窗一模一样。
     *   以前这里是自绘的 LinearLayout + 青色文字按钮，弹窗明显偏小、按钮颜色也不对。
     *   原生 AlertDialog 只有 positive/negative/neutral 三个位，而这里是三个动作 + 取消，
     *   所以用 setItems（原生列表项，字体/颜色/宽度全跟系统走）+ 一个「取消」按钮。
     */
    private fun showChartOpsDialog(index: Int) {
        val t = tabs.getOrNull(index) ?: return
        val mc = mcSendChartAvailable(t)
        // ★ 按钮**横着排**，排版和左滑删除那个弹窗一模一样（用户点名，之前是竖着的列表项）。
        //   原生 AlertDialog 的按钮位只有 3 个（取消/复制/导出谱面），需要「MC传谱」时
        //   往系统那排按钮里再插一个同款按钮，样式直接从原生按钮上抄。
        val dlg = KbAlertBuilder(this)
            .setTitle("谱面操作")
            .setMessage("「" + t.name.ifEmpty { "未命名" } + "」")
            .setNegativeButton("取消", null)
            .setNeutralButton("复制") { _, _ -> duplicateTab(index) }
            .setPositiveButton("导出谱面") { _, _ ->
                if (!exportTabPez(t)) toast("缺少图片/音频或还没有草稿，无法导出")
            }
            .create()
        dlg.show()
        if (!mc) return
        try {
            val cancel = dlg.getButton(android.content.DialogInterface.BUTTON_NEGATIVE) ?: return
            val panel = cancel.parent as? LinearLayout ?: return
            val b = android.widget.Button(this).apply {
                text = "MC传谱"
                isAllCaps = true
                textSize = 14f
                setTextColor(cancel.textColors)
                background = cancel.background
                minWidth = 0
                minimumWidth = 0
                setPadding(cancel.paddingLeft, cancel.paddingTop, cancel.paddingRight, cancel.paddingBottom)
                (cancel.layoutParams as? LinearLayout.LayoutParams)?.let { src ->
                    layoutParams = LinearLayout.LayoutParams(src)
                }
                setOnClickListener { dlg.dismiss(); doMcSendChart(index) }
            }
            panel.addView(b, 0)
        } catch (_: Exception) { }
    }

    /**
     * 能不能「MC传谱」：房主是 MC（我是客户端）+ 房间里还没有谱子 + 这个项目不是联机项目 +
     * 这一局还没人传过（一次联机只能有一个伪房主、只能传一次）。
     */
    private fun mcSendChartAvailable(t: TabData): Boolean =
        Coop.role == Coop.ROLE_CLIENT && !Coop.pseudoHost &&
            Coop.currentChart.isEmpty() && t.roomRole == null

    /**
     * MC传谱：把自己的项目传给这个房间 —— 这个玩家变成「伪房主」：
     * 项目变紫框、正下方出现一个蓝色联机副本，谱面立刻发给房间里的人。
     * MC 关房 / 伪房主退出房间 = 这一局结束（和关房同一个结果）。
     */
    private fun doMcSendChart(index: Int) {
        val src = tabs.getOrNull(index) ?: return
        if (Coop.pseudoHost) { toast("这一局已经传过谱了"); return }
        val chart = draftTextOf(src.id)
        if (chart.isNullOrEmpty()) { toast("这个项目还没进过编辑页，没有谱面"); return }
        saveCurrent()
        Coop.pseudoHost = true
        Coop.pseudoHostId = Coop.myId      // 我自己就是伪房主（服务端广播 ph 之前也先按这个显示）
        src.roomRole = "pseudo"            // 紫框：我传的谱
        src.roomSource = null
        val copy = copyOfTab(src)          // 蓝色联机副本（和"作为服务端"那个一样）
        copy.roomRole = "host"
        copy.roomSource = src.id
        val at = tabs.indexOfFirst { it.id == src.id }
        if (at < 0) { toast("找不到这个项目"); return }
        val keepId = tabs.getOrNull(current)?.id
        tabs.add(at + 1, copy)
        rebindCurrent(keepId)
        writeDraft(copy.id, chart)
        Coop.roomTabId = copy.id
        Coop.roomSourceTabId = src.id
        framedTab = src.id
        Coop.sendChart(chart)              // 发给房间（MC 端会转给其他 FRPHI 玩家）
        saveTabs(); renderTabs(); renderProjectDrawer()
        coopStatus?.text = roomStatusText()
        renderCoopPlayers()
        toast("已传谱：你成为伪房主（紫框）")
    }

    /** 真正开房 + 造蓝框副本（服务端 / 快速服务端都走这里）；成功返回 true */
    private fun hostWith(src: TabData, p: Int, pw: String): Boolean {        // 先把界面上正在编辑的内容落回当前项目：刚选完素材就开房时，src.music/image 才是最新的
        saveCurrent()
        if (Coop.isInRoom()) { demoteRoomTabs(); leaveRoomSilently() }
        val chart = draftTextOf(src.id).orEmpty()
        val err = Coop.host(
            pw, p, chart, metaJsonOf(src),
            src.music ?: "", src.image ?: ""
        )
        if (err != null) { toast(err); return false }
        // 副本：紧跟在被点击的谱子下面（不是末尾）
        val copy = copyOfTab(src)
        copy.roomRole = "host"
        copy.roomSource = src.id
        val srcIdx = tabs.indexOfFirst { it.id == src.id }
        if (srcIdx < 0) {                 // 素材/草稿都按 id 走：源不在列表里宁可报错，也别开错房间
            toast("找不到要联机的项目，重新在抽屉里长按它一下再开房")
            Coop.leave(notify = false)
            return false
        }
        val prevCurId = tabs.getOrNull(current)?.id
        tabs.add(srcIdx + 1, copy)
        rebindCurrent(prevCurId)          // 插入点在当前项目上面时，current 已经指错人了
        current = tabs.indexOfFirst { it.id == copy.id }.coerceAtLeast(0)
        restore(copy)                     // 主界面跟着房间副本走，不再停在原来那个项目上
        Coop.roomTabId = copy.id
        Coop.roomSourceTabId = src.id
        writeDraft(copy.id, chart)
        framedTab = src.id                 // 红框和蓝框绑定，红框不再消失
        saveTabs(); renderTabs(); renderProjectDrawer()
        coopStatus?.text = roomStatusText()
        renderCoopPlayers()
        return true
    }

    // ---------------------------------------------------------------- 快速客户端：60 秒找房窗口
    /**
     * 只有「快速客户端」是 60 秒窗口：按一下开始倒计时（按钮上显示秒数），
     * 期间每秒在局域网里搜一次；**再按一下 = 立刻结束**，60 秒到也结束。
     * 「作为客户端」是手填 IP 直连，只连一次，不是搜索。
     */
    @Volatile
    private var quickJoining = false
    private var quickJoinLeft = 0
    /** 每次开始/结束都 +1：后台循环靠它判断"这一轮是不是已经被取消或超时了" */
    @Volatile
    private var quickJoinSeq = 0

    private val quickJoinTick = object : Runnable {
        override fun run() {
            if (!quickJoining) return
            quickJoinLeft--
            if (quickJoinLeft <= 0) { endQuickJoin(); return }
            quickJoinBtn?.text = "快速客户端 " + quickJoinLeft + "s"
            ui.postDelayed(this, 1000)
        }
    }

    private fun beginQuickJoin() {
        quickJoinSeq++
        quickJoining = true
        quickJoinLeft = JOIN_WINDOW_SEC
        quickJoinBtn?.text = "快速客户端 " + quickJoinLeft + "s"
        ui.removeCallbacks(quickJoinTick)
        ui.postDelayed(quickJoinTick, 1000)
    }

    private fun endQuickJoin() {
        quickJoinSeq++
        quickJoining = false
        ui.removeCallbacks(quickJoinTick)
        quickJoinBtn?.text = "快速客户端"
    }

    private fun quickJoinAlive(seq: Int): Boolean = quickJoining && quickJoinSeq == seq

    /** 快速客户端：60 秒内不停找快速房间；找不到就静默结束 */
    private fun doQuickJoin() {
        if (Coop.isInRoom()) { toast("已经在房间里了，先退出"); return }
        if (quickJoining) { endQuickJoin(); return }        // 再点 = 结束
        beginQuickJoin()
        val seq = quickJoinSeq
        Thread {
            var room: Coop.QuickRoom? = null
            val deadline = System.currentTimeMillis() + JOIN_WINDOW_SEC * 1000L
            while (System.currentTimeMillis() < deadline) {
                if (!quickJoinAlive(seq)) break
                room = Coop.quickDiscover(1000)
                if (room != null) break
            }
            val found = room
            runOnUiThread {
                if (!quickJoinAlive(seq)) return@runOnUiThread    // 已取消 / 已超时
                endQuickJoin()
                if (found == null) return@runOnUiThread            // 搜不到：就这么结束
                coopIpBox?.setText(found.ip)
                coopPortBox?.setText(found.port.toString())
                coopPw = found.pw
                coopPwView?.text = pwText()
                joinWith(found.ip, found.port, found.pw)
            }
        }.start()
    }

    /** 作为客户端：手填 IP 直连，只连一次（连不上就结束，不占 60 秒） */
    private fun doJoinRoom() {
        if (coopPw.isNotEmpty() && coopPw.length != coopLen) { toast("先输入 $coopLen 位密码（留空=无密码）"); return }
        val inp = coopInputs() ?: return
        val ip = inp.first
        if (ip == Coop.localIp() || ip == "127.0.0.1" || ip == "localhost") {
            toast("这是本机 IP，要填「服务端设备」上显示的 IP")
            return
        }
        joinWith(ip, inp.second, coopPw)
    }

    /** 手动 / 快速 都只是"连上之后"共用这一段 */
    private fun joinWith(ip: String, p: Int, pw: String) {
        if (Coop.isInRoom()) { demoteRoomTabs(); leaveRoomSilently() }
        clientJoinBtn?.text = "连接中…"
        Thread {
            val err = Coop.join(ip, p, pw)
            runOnUiThread {
                clientJoinBtn?.text = "作为客户端"
                if (err != null) toast(err) else onJoinedOk()
            }
        }.start()
    }

    /** 连上了：建一个绿框临时项目并切过去 */
    private fun onJoinedOk() {
        saveCurrent()             // 先把界面上的内容落回原项目，再在最前面插新项
        val t = TabData()
        t.roomRole = "client"
        t.lastMod = System.currentTimeMillis()
        applyMetaJson(t, Coop.metaJson)
        t.name = t.name.ifEmpty { "联机房间" }
        tabs.add(0, t)
        current = 0
        restore(t); renderTabs()
        // 房间里已经有谱面（房主传过 / 伪房主传过）→ 直接落到这个绿框项目的草稿里
        if (Coop.currentChart.isNotEmpty()) writeDraft(t.id, Coop.currentChart)
        Coop.roomTabId = t.id
        renderProjectDrawer()
        coopStatus?.text = roomStatusText()
        renderCoopPlayers()
        toast(if (Coop.currentChart.isEmpty()) "已加入房间 · 房主无谱：右滑谱子选「MC传谱」" else "已加入房间")
    }

    // ---------------------------------------------------------------- 房间退出
    /**
     * 房间操作用弹窗：普通安卓弹窗，选项放在**底部一排按钮**上（主题默认的青绿色）。
     * 2 项：负 = options[0]，正 = options[1]；3 项：负 = options[0]，正 = options[1]，中 = options[2]。
     */
    private fun showRoomDialog(title: String, options: List<String>, onPick: (Int) -> Unit) {
        val b = KbAlertBuilder(this).setTitle(title)
        when (options.size) {
            0 -> return
            1 -> b.setPositiveButton(options[0]) { _, _ -> onPick(0) }
            2 -> b.setNegativeButton(options[0]) { _, _ -> onPick(0) }
                .setPositiveButton(options[1]) { _, _ -> onPick(1) }
            else -> b.setNeutralButton(options[2]) { _, _ -> onPick(2) }
                .setNegativeButton(options[0]) { _, _ -> onPick(0) }
                .setPositiveButton(options[1]) { _, _ -> onPick(1) }
        }
        b.show()
    }

    private fun askExitHostRoom() {
        // 大退（划掉后台）之后 Coop 状态是空的，但项目上还留着蓝框 → 用 tab 兜底
        val copy = tabs.firstOrNull { it.id == Coop.roomTabId && it.roomRole == "host" }
            ?: tabs.firstOrNull { it.roomRole == "host" }
            ?: run { toast("没有可退出的房间副本"); return }
        showRoomDialog("关闭房间", listOf("不保存副本", "存到项目", "存到副本")) { which ->
            val chart = Coop.currentChart.ifEmpty { draftTextOf(copy.id).orEmpty() }
            // ★ 关蓝框 = 关房间：先广播，其他 FRPHI 客户端和 MC 端都会退出房间（用户点名，伪房主同理）
            Coop.closeRoomAsPseudoHost()
            when (which) {
                0 -> { leaveRoomSilently(); removeTabById(copy.id) }
                1 -> {
                    Coop.roomSourceTabId.takeIf { it.isNotEmpty() }
                        ?.let { src -> writeDraft(src, chart) }
                    leaveRoomSilently(); removeTabById(copy.id)
                }
                else -> {
                    // 存到副本：把这个副本就地变成普通项目（谱面写最新的一份）
                    writeDraft(copy.id, chart)
                    leaveRoomSilently()
                    copy.roomRole = null
                    copy.roomSource = null
                    copy.lastMod = System.currentTimeMillis()
                    saveTabs()
                }
            }
            // 伪房主关房：紫框（传谱源）也不再有房间了 → 一并还原成普通项目
            for (x in tabs) if (x.roomRole == "pseudo") { x.roomRole = null; x.roomSource = null }
            saveTabs()
            renderTabs(); renderProjectDrawer()
            toast("已退出房间")
        }
    }

    /** 右滑蓝框：把房间副本的内容写回它绑定的那个项目（红框） */
    private fun askSaveRoomCopyToSource() {
        val copy = tabs.firstOrNull { it.id == Coop.roomTabId && it.roomRole == "host" }
            ?: tabs.firstOrNull { it.roomRole == "host" } ?: run {
            toast("房间副本不存在"); return
        }
        val srcId = copy.roomSource ?: return
        val src = tabs.firstOrNull { it.id == srcId } ?: return
        KbAlertBuilder(this)
            .setTitle("保存至项目")
            .setPositiveButton("保存") { _, _ ->
                // 内存里的房间快照才是最新的（服务端没开编辑页时，草稿文件可能是旧的）
                val chart = Coop.currentChart.ifEmpty { draftTextOf(copy.id) ?: "" }
                if (chart.isEmpty()) { toast("副本还没有内容"); return@setPositiveButton }
                writeDraft(srcId, chart)
                refreshLastMod(src)
                renderProjectDrawer()
                toast("已保存到项目")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun askExitClientRoom() {
        val t = tabs.firstOrNull { it.id == Coop.roomTabId && it.roomRole == "client" }
            ?: tabs.firstOrNull { it.roomRole == "client" }
            ?: tabs.firstOrNull { it.roomRole == "host" }          // 伪房主的蓝框副本
            ?: run { toast("没有可退出的房间"); return }
        // 弹窗标题不带任何后缀（用户点名）；关房入口只有蓝色框项目
        val wasPseudo = Coop.pseudoHost
        val title = if (wasPseudo) "关闭房间" else "退出房间"
        showRoomDialog(title, listOf("不保存副本", "保存副本")) { which ->
            val chart = Coop.currentChart
            if (which == 1) adoptRoomMedia(t)     // 先搬媒体，再退房（退房会删 roommedia/）
            // ★ 伪房主退出 = 关房：先广播，其他 FRPHI 客户端和 MC 端一起退出（用户点名）
            if (wasPseudo) Coop.closeRoomAsPseudoHost()
            leaveRoomSilently()
            if (which == 0) {
                removeTabById(t.id)
            } else {
                t.roomRole = null; t.roomSource = null
                t.lastMod = System.currentTimeMillis()
                writeDraft(t.id, chart)
                saveTabs()
            }
            if (wasPseudo) {
                // 房间没了：紫框（传谱源）和蓝框副本一起还原成普通项目
                for (x in tabs) if (x.roomRole == "host" || x.roomRole == "pseudo") {
                    x.roomRole = null; x.roomSource = null
                }
                saveTabs()
            }
            renderTabs(); renderProjectDrawer()
            toast("已退出房间")
        }
    }

    /** 右滑绿框：把服务端当前谱面拷一份到本地（放最后，不覆盖同名项目） */
    private fun copyRoomChartToLocal() {
        val t = TabData()
        applyMetaJson(t, Coop.metaJson)
        t.name = t.name.ifEmpty { "联机房间" }
        t.roomRole = null
        t.lastMod = System.currentTimeMillis()
        adoptRoomMedia(t)
        writeDraft(t.id, Coop.currentChart)
        tabs.add(t)
        saveTabs(); renderTabs(); renderProjectDrawer()
        toast("已把服务端谱面复制到本地")
    }

    /** 蓝框副本绑定的那个项目 id（红框要一直留着） */
    private fun boundSourceId(): String? =
        (tabs.firstOrNull { it.id == Coop.roomTabId } ?: tabs.firstOrNull { it.roomRole == "host" })
            ?.roomSource

    private fun boundSourceTab(): TabData? =
        boundSourceId()?.let { id -> tabs.firstOrNull { it.id == id } }

    // ---------------------------------------------------------------- 快速联机
    /** 按一下开始 60s 倒计时开房；再按一下取消 */
    private fun toggleQuickHost() {
        if (quickHosting) { stopQuickHost(cancelRoom = true); return }
        val src = tabs.firstOrNull { it.id == framedTab } ?: boundSourceTab()
        if (src == null) { toast("先在抽屉里点一下要联机的谱子（红框）"); return }
        if (Coop.isInRoom()) { toast("已经在房间里了，先退出"); return }
        val p = coopPortBox?.text.toString().trim().toIntOrNull() ?: Coop.DEFAULT_PORT
        // 先听一下局域网里有没有别人已经开了快速房间 —— 有就"此通道已被占用"
        quickHostBtn?.text = "检查中…"
        Thread {
            val busy = Coop.quickDiscover(700) != null
            runOnUiThread {
                quickHostBtn?.text = "快速服务端"
                if (busy) { toast("此通道已被占用"); return@runOnUiThread }
                startQuickHostNow(src, p)
            }
        }.start()
    }

    private fun startQuickHostNow(src: TabData, p: Int) {
        // 快速模式不用手输密码：内部随机一个（**不写进输入框**，输入框保持空）
        val qpw = if (coopPw.length == coopLen) coopPw
        else (1..coopLen).map { (0..9).random() }.joinToString("")
        if (!hostWith(src, p, qpw)) return
        quickHosting = true
        quickLeft = 60
        // 广播里只放一次性令牌：真密码不上网（同网段抓包也拿不到房间密码）
        val token = (1..10).map { "abcdefghijkmnpqrstuvwxyz23456789".random() }.joinToString("")
        Coop.quickBeaconStart(p, token)
        tickQuick()
        toast("快速房间已开启，60 秒内让另一台设备点「快速客户端」")
    }

    private fun tickQuick() {
        if (!quickHosting) return
        quickHostBtn?.text = "快速服务端 ${quickLeft}s"
        if (Coop.players.size > 1) { stopQuickHost(cancelRoom = false); return }   // 有人进来了 → 停
        if (quickLeft <= 0) { stopQuickHost(cancelRoom = true); return }
        ui.postDelayed({ if (quickHosting) { quickLeft--; tickQuick() } }, 1000)
    }

    private fun stopQuickHost(cancelRoom: Boolean) {
        val wasHosting = quickHosting
        quickHosting = false
        Coop.quickBeaconStop()
        quickHostBtn?.text = "快速服务端"
        if (cancelRoom && Coop.isInRoom()) {
            val copyId = Coop.roomTabId
            leaveRoomSilently()
            if (copyId.isNotEmpty()) removeTabById(copyId)
            renderTabs(); renderProjectDrawer()
        }
        if (wasHosting) {
            coopStatus?.text = if (Coop.isInRoom()) roomStatusText() else "未联机"
            renderCoopPlayers()
        }
    }

    /** 换房间前清理上一间房的标记：服务端副本变回普通项目，客户端临时项删掉 */
    /**
     * 房间里残留的蓝/绿/紫框全部降级成普通项目。
     * ★ 用户点名：**绿框（客户端）副本默认保留**，不再直接删掉（杀掉后台回来也还在）。
     */
    private fun demoteRoomTabs() {
        val keepId = tabs.getOrNull(current)?.id
        for (t in tabs) {
            if (t.roomRole == null) continue
            if (t.roomRole == "client") {
                // 房间媒体搬进项目自己的目录，否则丢掉 roommedia 之后副本就没声音/没背景
                t.music = localizeMedia(t, t.music)
                t.image = localizeMedia(t, t.image)
                t.lastMod = System.currentTimeMillis()
            }
            t.roomRole = null
            t.roomSource = null
        }
        rebindCurrent(keepId)
        saveTabs()
    }

    /** 把指向 roommedia 的 file:// 素材复制进项目目录，返回新的 uri */
    private fun localizeMedia(t: TabData, uriStr: String?): String? {
        if (uriStr.isNullOrEmpty() || !uriStr.startsWith("file://")) return uriStr
        return try {
            val src = File(Uri.parse(uriStr).path ?: return uriStr)
            if (!src.isFile) return uriStr
            val dir = ProjectStorage.importedDir(t.id).apply { mkdirs() }
            val dst = File(dir, src.name)
            if (dst.absolutePath != src.absolutePath) {
                src.inputStream().use { i -> dst.outputStream().use { o -> i.copyTo(o) } }
            }
            Uri.fromFile(dst).toString()
        } catch (_: Exception) {
            uriStr
        }
    }

    /** 客户端保留副本时：把房间里的音频/背景图搬进这个项目自己的目录（否则退房会一起删掉） */
    private fun adoptRoomMedia(t: TabData) {
        val dir = ProjectStorage.importedDir(t.id)
        dir.mkdirs()
        fun adopt(path: String?): String? {
            if (path.isNullOrEmpty()) return null
            val src = File(path)
            if (!src.exists()) return null
            val dst = File(dir, src.name)
            return try {
                src.inputStream().use { i -> dst.outputStream().use { o -> i.copyTo(o) } }
                android.net.Uri.fromFile(dst).toString()
            } catch (_: Exception) {
                null
            }
        }
        adopt(Coop.mediaMusicPath)?.let { t.music = it }
        adopt(Coop.mediaImagePath)?.let { t.image = it }
    }

    private fun leaveRoomSilently() {
        Coop.leave(notify = false)
        Coop.purgeRoomMedia()             // 主动退房：临时媒体用完了（保留副本的在调用前已经搬走）
        coopStatus?.text = "未联机"
        coopPw = ""                       // 密码默认空
        coopPwView?.text = pwText()
        renderCoopPlayers()
    }

    /**
     * 房间**被动**关闭（断网 / 杀后台 / 被踢 / 房主关房）：
     * 默认把房间谱面副本留在项目列表里（用户点名），除非自己点过「不保存副本」。
     */
    private fun keepRoomOnForceExit() {
        val chart = Coop.currentChart
        val keepId = tabs.getOrNull(current)?.id
        var touched = false
        for (t in tabs) {
            if (t.roomRole == null) continue
            if (t.roomRole == "client") {
                adoptRoomMedia(t)
                if (chart.isNotEmpty()) writeDraft(t.id, chart)
                t.lastMod = System.currentTimeMillis()
                touched = true
            } else if (t.roomRole == "host") {
                if (chart.isNotEmpty()) writeDraft(t.id, chart)
                t.lastMod = System.currentTimeMillis()
                touched = true
            }
            t.roomRole = null
            t.roomSource = null
        }
        Coop.purgeRoomMedia()
        coopStatus?.text = if (Coop.isInRoom()) roomStatusText() else "未联机"
        renderCoopPlayers()
        if (touched) {
            rebindCurrent(keepId)          // 不重读界面内容，避免盖掉用户正在填的东西
            saveTabs()
            renderTabs()
        }
        renderProjectDrawer()
    }

    private fun removeTabById(id: String) {
        val i = tabs.indexOfFirst { it.id == id }
        if (i < 0) return
        val keepId = tabs.getOrNull(current)?.id
        tabs.removeAt(i)
        if (tabs.isEmpty()) { current = 0; clearInputs() }
        else {
            rebindCurrent(keepId)
            restore(tabs[current])
        }
        drawerThumbs.remove(id)          // 删掉缩略图缓存，避免"幽灵图标"
        purgeTabFiles(id)                // 草稿 / 导入素材 / 项目素材副本一起清掉
        renderProjectDrawer()            // 抽屉立刻刷新
        saveTabs(); renderTabs()
    }
    private fun draftTextOf(id: String): String? = try {
        val f = ProjectStorage.draftFile(id)
        if (f.exists()) f.readText() else null
    } catch (_: Exception) { null }

    private fun writeDraft(id: String, text: String) {
        if (!TabOps.isSafeId(id)) return
        try {
            val f = ProjectStorage.draftFile(id)
            f.parentFile?.mkdirs()
            f.writeText(text)
        } catch (_: Exception) {}
    }

    /** 只做数据副本（不插进列表），草稿一起复制 */
    private fun copyOfTab(src: TabData): TabData {
        val t = TabData()
        t.name = src.name; t.composer = src.composer; t.charter = src.charter; t.level = src.level
        t.bpm = src.bpm; t.speed = src.speed; t.linePos = src.linePos; t.delay = src.delay
        t.bpmOffset = src.bpmOffset
        t.hLines = src.hLines; t.vLines = src.vLines
        t.music = src.music; t.image = src.image
        t.lastMod = System.currentTimeMillis()
        draftTextOf(src.id)?.let { writeDraft(t.id, it) }
        return t
    }

    /** 房间元信息（bpm/流速/判定线位置/横竖线…）：客户端要靠它才能正确渲染 */
    private fun metaJsonOf(t: TabData): String = org.json.JSONObject().apply {
        put("name", t.name); put("composer", t.composer); put("charter", t.charter)
        put("level", t.level); put("bpm", t.bpm); put("speed", t.speed)
        put("linePos", t.linePos); put("delay", t.delay)
        put("hLines", t.hLines); put("vLines", t.vLines)
    }.toString()

    private fun applyMetaJson(t: TabData, json: String) {
        if (json.isBlank()) return
        try {
            val o = org.json.JSONObject(json)
            t.name = o.optString("name", t.name)
            t.composer = o.optString("composer", t.composer)
            t.charter = o.optString("charter", t.charter)
            t.level = o.optString("level", t.level)
            t.bpm = o.optString("bpm", t.bpm)
            t.speed = o.optString("speed", t.speed)
            t.linePos = o.optString("linePos", t.linePos)
            t.delay = o.optString("delay", t.delay)
            t.bpmOffset = o.optString("bpmOffset", t.bpmOffset)
            t.hLines = o.optString("hLines", t.hLines)
            t.vLines = o.optString("vLines", t.vLines)
        } catch (_: Exception) {}
    }

    /** 打开某个项目的编辑页（联机项目也走这里） */
    private fun openRecordAt(index: Int) {
        if (index !in tabs.indices) return
        val tab = tabs[index]
        if (tab.roomRole == "client" && tab.music == null && Coop.mediaPending) {
            toast("正在接收音频，稍等一下…")
            return
        }
        saveCurrent()
        current = index
        restore(tabs[index])
        renderTabs()
        startRecordAt(index)
    }

    private fun startRecord() {
        if (tabs.isEmpty() || current !in tabs.indices) {
            toast("先点上面的 ＋ 新建一个项目")
            return
        }
        startRecordAt(current)
    }

    private fun startRecordAt(index: Int, autoManualPlay: Boolean = false) {
        if (index !in tabs.indices) return
        current = index
        saveCurrent()
        val t = tabs[index]
        saveTabs()
        startActivity(
            Intent(this, RecordActivity::class.java)
                .putExtra("meta", metaOf(t))
                .putExtra("autoManualPlay", autoManualPlay)
        )
    }

    /** 一份项目数据 → 编辑/打歌页要的 ChartMeta（主界面和选曲页两条入口共用） */
    private fun metaOf(t: TabData): ChartMeta {
        val name = t.name.ifEmpty { "未命名" }
        val bpm = t.bpm.toDoubleOrNull()?.takeIf { it > 0 } ?: 120.0
        val speed = t.speed.toDoubleOrNull()?.takeIf { it > 0 } ?: 1.0
        val linePos = t.linePos.toIntOrNull()?.coerceIn(0, 100) ?: 60
        val delay = t.delay.toIntOrNull() ?: 0
        val bpmOffset = round3(t.bpmOffset.toDoubleOrNull() ?: 0.0)
        val h = t.hLines.toIntOrNull()?.coerceAtLeast(1) ?: 4
        val v = t.vLines.toIntOrNull()?.coerceAtLeast(1) ?: 8
        // 素材可空：音频空 → 进入但无播放；背景空 → 纯色底
        val mu = t.music?.let { runCatching { Uri.parse(it) }.getOrNull() } ?: Uri.EMPTY
        val iu = t.image?.let { runCatching { Uri.parse(it) }.getOrNull() } ?: Uri.EMPTY
        val segs = BpmTimeline.decode(t.bpmSegments)
        return ChartMeta(
            name, t.composer, t.charter, t.level, bpm, speed, linePos, delay, h, v, mu, iu,
            0f, 0f, 0f, t.id, bpmOffset, segs
        )
    }

    /**
     * 编辑页可能改过 BPM / BPM 偏移 / 难度（「检测 BPM → 一键应用」或编辑页 AI），
     * 这里按项目 id 从落盘里同步回来，主界面输入框跟着变。
     */
    private fun syncMetaFromPrefs() {
        val t = tabs.getOrNull(current) ?: return
        if (t.id.isEmpty()) return
        try {
            val raw = getSharedPreferences("frphi_tabs", 0).getString("tabs", null) ?: return
            val arr = org.json.JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optString("id") != t.id) continue
                // 11 个字段全同步（编辑页 AI 改过曲名/曲师/难度等都要带回来）
                val name = o.optString("name", t.name)
                val composer = o.optString("composer", t.composer)
                val charter = o.optString("charter", t.charter)
                val lv = o.optString("level", t.level)
                val bpm = o.optString("bpm", t.bpm)
                val off = o.optString("bpmOffset", t.bpmOffset)
                val sp = o.optString("speed", t.speed)
                val pos = o.optString("linePos", t.linePos)
                val delay = o.optString("delay", t.delay)
                val h = o.optString("hLines", t.hLines)
                val v = o.optString("vLines", t.vLines)
                if (name != t.name || composer != t.composer || charter != t.charter ||
                    lv != t.level || bpm != t.bpm || off != t.bpmOffset || sp != t.speed ||
                    pos != t.linePos || delay != t.delay || h != t.hLines || v != t.vLines
                ) {
                    t.name = name
                    t.composer = composer
                    t.charter = charter
                    t.level = lv
                    t.bpm = bpm
                    t.bpmOffset = off
                    t.speed = sp
                    t.linePos = pos
                    t.delay = delay
                    t.hLines = h
                    t.vLines = v
                    restore(t)
                    saveTabs()
                    renderTabs()
                    renderProjectDrawer()
                }
                return
            }
        } catch (_: Exception) {}
    }

    /** 离开界面时落盘，避免被系统回收后丢失编辑内容与素材选择 */
    /** 隐藏系统通知栏（和录制页同一套沉浸式设置） */
    private fun applyFullscreen() {
        // 状态栏 + 底部三大金刚键一起隐藏；上滑底部会临时唤出（IMMERSIVE_STICKY 会自动再收起）
        window.decorView.systemUiVisibility =
            android.view.View.SYSTEM_UI_FLAG_FULLSCREEN or
            android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyFullscreen()   // 下拉通知栏 / 从别的界面回来后重新隐藏
    }

    /** 联机回调：从编辑页回来后要重新绑（编辑页会覆盖同名回调） */
    private fun bindCoopCallbacks() {
        Coop.onChart = { text -> applyRoomChartFromHost(text) }
        Coop.onStart = null
        Coop.onAskStart = null       // 主界面不弹「你写我打」的开始请求（在编辑页里才有意义）
        Coop.onPlayers = {
            coopStatus?.text = if (Coop.isInRoom()) roomStatusText() else "未联机"
            renderCoopPlayers()
            // 有人进房间了 → 快速服务端的倒计时停掉
            if (quickHosting && Coop.players.size > 1) stopQuickHost(cancelRoom = false)
            renderProjectDrawer()
        }
        Coop.onMedia = { kind, path ->
            val t = tabs.firstOrNull { it.roomRole == "client" }
            if (t != null) {
                val uri = android.net.Uri.fromFile(File(path)).toString()
                if (kind == "image") {
                    t.image = uri
                    drawerThumbs.remove(t.id)      // 缩略图缓存要清掉，否则还是之前的占位图
                    toast("已接收背景图")
                } else {
                    t.music = uri
                    toast("已接收音频")
                }
                if (tabs.getOrNull(current)?.id == t.id) restore(t)
                renderProjectDrawer()
            }
        }
        Coop.onClosed = { msg ->
            toast(msg)
            // ★ 断网 / 被杀 / 房主关了房间：**默认保留房间谱面副本**（用户点名），
            //   只有自己在退出弹窗里点「不保存副本」才丢。
            keepRoomOnForceExit()
        }
    }

    /**
     * 客户端收到谱面（房主传谱 / MC 房里的伪房主传谱）：**立刻把房间里的谱面换成这一份**。
     * 用户点名：「伪房主传谱之后所有客户端谱子立即同步为这个谱子而不是什么都不做」。
     * 编辑页里由 RecordActivity 自己接（那边会把草稿直接套进画布），这里只管主界面。
     */
    private fun applyRoomChartFromHost(text: String) {
        if (text.isEmpty()) return
        val t = tabs.firstOrNull { it.roomRole == "client" }
            ?: tabs.firstOrNull { it.id == Coop.roomTabId && it.roomRole != "host" }
            ?: return
        writeDraft(t.id, text)
        refreshLastMod(t)
        if (tabs.getOrNull(current)?.id == t.id) restore(t)
        renderTabs()
        renderProjectDrawer()
        toast("已接收谱面")
    }

    override fun onResume() {
        super.onResume()
        // 房间在别处被关掉（比如房主被踢）→ 回来时把残留的蓝/绿框项目降级成普通项目
        if (!Coop.isInRoom() && tabs.any { it.roomRole != null }) {
            demoteRoomTabs()
            saveTabs(); renderTabs()
        }
        bindCoopCallbacks()
        applySideBarTouchArea()      // 编辑页里改过"触摸兼容" → 回来重新算灰条判定区
        applySideBarVisibility()     // 「隐藏灰条」开关：回主界面应用最新状态
        syncMetaFromPrefs()          // 编辑页里 AI 一键应用过 BPM → 回来同步
        coopStatus?.text = if (Coop.isInRoom()) roomStatusText() else "未联机"
        if (tabs.isNotEmpty() && current in tabs.indices) {
            refreshLastMod(tabs[current])
            renderProjectDrawer()
        }
        renderPlayList()             // 从编辑页回来 / 导入谱面之后刷新选曲页列表
    }

    /**
     * 快捷操作（主界面）：Tab = 左侧抽屉，右Alt = 切换到新界面（选曲页）。
     * Enter：选曲页 = 按下 START；抽屉有焦点 = 选中框住的项目；否则 = 进入编辑界面。
     * 方向键：选曲页上下切换曲子；抽屉打开时上下移动白色虚线框（贴边滚动）。
     * ESC = 返回（先收抽屉，再走系统返回）。
     * 与编辑页共用 frphi_rec/quickOp：0 关闭（完全不接管）、1 开启、2 快速（按住开、松开关）。
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val mode = try {
            getSharedPreferences("frphi_rec", 0).getInt("quickOp", 0).coerceIn(0, 2)
        } catch (_: Exception) { 0 }
        val kc = event.keyCode
        // 回车 / ESC 是主界面基础键：即使「快捷操作」三态点回了「关闭」也接管。
        // （用户报「主界面按回车完全没变化、也没提示」= 整个分发被 mode==0 一票否决了）
        val baseKey = KbNavUtil.isEnter(kc) || kc == KeyEvent.KEYCODE_ESCAPE
        if (mode == 0 && !baseKey) return super.dispatchKeyEvent(event)
        val down = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        val up = event.action == KeyEvent.ACTION_UP
        val atPlay = ::slideStage.isInitialized && slideStage.atPlayPage
        // Shift 单独按 = 导入谱面；作为 "<" / ">" 组合键的一部分时不算
        if (event.isShiftPressed && kc != KeyEvent.KEYCODE_SHIFT_LEFT &&
            kc != KeyEvent.KEYCODE_SHIFT_RIGHT) kbShiftUsed = true
        // 某些键盘发 "<"/">" 时 meta 里不带 Shift；按 keyCode 兜底，别误触发导入谱面
        if (kc == KeyEvent.KEYCODE_COMMA || kc == KeyEvent.KEYCODE_PERIOD) kbShiftUsed = true

        // ---- ESC：一次只关最上面一层，逐层往下；空白态连按 2 次才退出应用 ----
        if (kc == KeyEvent.KEYCODE_ESCAPE) {
            if (down) {
                focusOverlay?.clear()
                kbDrawerIndex = -1
                when {
                    atPlay -> { slideStage.animateTo(0f); lastEscAt = 0L }   // ① 选曲页 → 主界面
                    dismissOneLevel() -> lastEscAt = 0L                        // ② 右抽屉 / 框选
                    drawerOpen -> { openDrawer(false); lastEscAt = 0L }        // ③ 左抽屉
                    else -> {                                                   // ④ 空白态：双击退出
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - lastEscAt <= 2000L) { lastEscAt = 0L; finish() }
                        else lastEscAt = now
                    }
                }
            }
            return true
        }

        // ---- 抽屉里框住某项："<" 左滑 / ">" 右滑 / "/" 长按 / "<"+"/" 左滑 2 档 ----
        val drawerFocus = drawerOpen && focusOverlay?.isShowing == true
        if (drawerFocus) {
            val swipe = KbNavUtil.swipeOf(kc)
            val slash = kc == KeyEvent.KEYCODE_SLASH
            if (slash) {
                if (down) { kbSlashHeld = true; kbSlashUsed = false }
                else if (up) {
                    if (!kbSlashUsed) kbDrawerAct(KbAct.LONG)
                    kbSlashHeld = false
                }
                return true
            }
            if (swipe >= 0) {
                if (down) {
                    val act = if (kbSlashHeld) {
                        kbSlashUsed = true
                        if (swipe == KbAct.SWIPE_LEFT) KbAct.SWIPE_LEFT2 else KbAct.SWIPE_RIGHT2
                    } else swipe
                    kbDrawerAct(act)
                }
                return true
            }
        }

        // ---- Enter：新界面 START / 抽屉打开框住的项目 / 主界面开始录制 ----
        if (KbNavUtil.isEnter(kc)) {
            if (down) {
                when {
                    framedTab != null -> clearFrameSel()
                    atPlay -> startSelectedChart()
                    drawerFocus -> kbDrawerAct(KbAct.CLICK)
                    else -> {
                        // 等同点「开始录制」按钮（不直接调 startRecord，行为完全一致）
                        val b = findViewById<View>(R.id.btnStart)
                        if (b != null) b.performClick() else startRecord()
                    }
                }
            }
            return true
        }

        // ---- 方向键 ----
        val dir = KbNavUtil.dirOf(kc)
        if (dir != 0) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (framedTab != null) clearFrameSel()
                when {
                    atPlay && (dir == -1 || dir == 1) -> movePlaySelection(if (dir == 1) 1 else -1)
                    drawerOpen -> moveDrawerFocus(kc)
                }
            }
            return true
        }

        // ---- Shift = 按下「导入谱面」按钮（组合键里的 Shift 不触发）----
        if (kc == KeyEvent.KEYCODE_SHIFT_LEFT || kc == KeyEvent.KEYCODE_SHIFT_RIGHT) {
            if (down) { kbShiftArmed = true; kbShiftUsed = false }
            else if (up) {
                if (kbShiftArmed && !kbShiftUsed) {
                    try { findViewById<View>(R.id.btnImport)?.performClick() } catch (_: Exception) {}
                }
                kbShiftArmed = false
            }
            return true
        }

        // ---- Tab：左侧抽屉（1 切换 / 2 按住开、松开关）----
        if (kc == KeyEvent.KEYCODE_TAB) {
            if (down) {
                if (mode == 2) {
                    if (!drawerOpen) { openDrawer(true); qHeldDrawer = true }
                } else openDrawer(!drawerOpen)
            } else if (up && mode == 2 && qHeldDrawer) {
                openDrawer(false); qHeldDrawer = false
            }
            return true
        }

        // ---- 右 Alt = 点一下灰条：切页并保持，快速模式松手也**不回退** ----
        if (kc == KeyEvent.KEYCODE_ALT_RIGHT) {
            if (down) {
                focusOverlay?.clear()
                kbDrawerIndex = -1
                clickPlayBar()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** 右 Alt 与手指点灰条走同一个入口：只有「点一下」的切换，没有跟手拖动 */
    private fun clickPlayBar(from: Float = if (::slideStage.isInitialized) slideStage.progress else 0f) {
        if (!::slideStage.isInitialized) return
        slideStage.animateTo(if (from < 0.5f) 1f else 0f)
    }

    /**
     * 左抽屉 + 右抽屉的**全部条目合成一个集合**：方向键像「其他」菜单一样上下左右
     * 按几何位置随便走，自然能从左边走到右边，右抽屉里的内容也就能用键盘点了。
     */
    private fun kbDrawerItems(): List<View> {
        val left = if (::drawerList.isInitialized) FocusNav.itemsOf(drawerList) else emptyList()
        val right = if (rightOpen && ::rightPanelBody.isInitialized)
            KbNavUtil.collect(rightPanelBody) else emptyList()
        return (left + right).distinct()
    }

    /** 条目属于哪个滚动容器，好让贴边时对应的 ScrollView 跟着滚 */
    private fun scrollHostOf(v: View): ScrollView? {
        var p: android.view.ViewParent? = v.parent
        while (p != null) {
            if (p === rightPanel) return rightPanel
            if (::drawerScroll.isInitialized && p === drawerScroll) return drawerScroll
            p = p.parent
        }
        return null
    }

    /** 取消「框住」：键盘上只有 ESC / 方向键 / 回车会用，"/" 不取消 */
    private fun clearFrameSel() {
        if (framedTab == null) return
        framedTab = null
        renderProjectDrawer()
        focusOverlay?.clear()
        kbDrawerIndex = -1
    }

    /** 抽屉：当前框住的项目执行单击 / 左右滑 / 长按（模拟触摸，复用原有手势） */
    private fun kbDrawerAct(act: Int) {
        val v = kbDrawerItems().getOrNull(kbDrawerIndex) ?: return
        if (act == KbAct.CLICK && v is EditText) { v.requestFocus(); v.selectAll(); return }
        KbGesture.send(v, act)
    }

    /** 焦点框懒加载：盖在 content 最上层，不拦截触摸 */
    private fun mainFocusBox(): KeyboardFocusOverlay {
        val old = focusOverlay
        if (old != null) return old
        val box = KeyboardFocusOverlay(this)
        findViewById<ViewGroup>(android.R.id.content)?.addView(
            box, android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        focusOverlay = box
        return box
    }

    /** 左右抽屉合成一套：方向键按几何位置找最近的一项，贴边时对应 ScrollView 跟着滚 */
    private fun moveDrawerFocus(kc: Int) {
        val items = kbDrawerItems()
        if (items.isEmpty()) return
        val next = KbNavUtil.nearest(KbNavUtil.rects(items), kbDrawerIndex, KbNavUtil.dirOf(kc))
        kbDrawerIndex = next
        val v = items.getOrNull(next) ?: return
        mainFocusBox().focus(v)
        FocusNav.ensureVisible(v, scrollHostOf(v))
    }

    /** 新界面：上下键切列表里的曲子（沿用吸附滚动，选中项自动放大 10%） */
    private fun movePlaySelection(delta: Int) {
        if (!::playListScroll.isInitialized || playTabs.isEmpty()) return
        val cur = selectedPlayIndex.coerceIn(0, playTabs.size - 1)
        val next = (cur + delta).coerceIn(0, playTabs.size - 1)
        // updateSelectedFromScroll(): anchor = scrollY/stride + 1, idx = anchor-1
        // ⇒ 曲子下标恰好 = scrollY/stride，所以目标滚动位置就是 next * stride
        playListScroll.smoothSnapTo(next * playItemStride)
        updateSelectedFromScroll()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // 选曲页：旁听触摸做「长按空白 = 换背景」，不消费事件，滚动/点击都不受影响
        handlePlayBgLongPress(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun onBackPressed() {
        // 在选曲页按返回：滑回主界面（和右侧灰条上滑一样）
        if (::slideStage.isInitialized && slideStage.atPlayPage) {
            slideStage.animateTo(0f)
            return
        }
        super.onBackPressed()
    }

    override fun onDestroy() {
        ui.removeCallbacks(quickJoinTick)
        quickJoining = false
        super.onDestroy()
        // 大退（从后台划掉 / 退出应用）→ 自动退出房间；服务端一退，所有客户端连接都会断
        if (isFinishing && Coop.isInRoom()) {
            if (quickHosting) { quickHosting = false }
            Coop.leave(notify = false)
        }
    }

    override fun onPause() {
        super.onPause()
        if (tabs.isNotEmpty()) {
            saveCurrent()
            saveTabs()
        }
    }

    // ---------------------------------------------------------------- 选曲页（右侧灰条 → 上下滑入）

    /** 选曲页自己的谱面库：和主界面左抽屉的 tabs **不是同一份**，只从「＋」导入时新增 */
    private lateinit var slideStage: VerticalSlideLayout
    private lateinit var playList: LinearLayout
    private lateinit var playListScroll: SnapScrollView
    private lateinit var playCover: ImageView
    private lateinit var playBg: ImageView
    /**
     * ★★ 选曲页**自己的谱面库**：和主界面 `tabs`（标签栏 / 左抽屉）**完全隔离**的两份数据
     * （用户点名：新界面导入的曲子不能出现在主界面，主界面导入的也不能出现在这里）。
     * 每项就是一份完整 [TabData]（曲名/难度/音频/背景都跟着走），存 `frphi_play/charts`。
     */
    private val playTabs = ArrayList<TabData>()
    /** 只装「曲子」的 item（不含「＋」）：下标 == playTabs 下标 */
    private val playItemViews = ArrayList<View>()
    /** 每项 88dp 高 + 12dp 间隔 = 100dp；选中锚点 = 可视区最顶上往下第 2 个 */
    private val playItemStride: Int get() = dp(100)
    private var selectedPlayIndex = -1
    private var playBarDownX = 0f
    private var playBarDownY = 0f
    private var playBarDownProgress = 0f
    private var playBarFollowDrag = false
    private var playBarNonFollow = false
    /** 这次导入是不是从选曲页「＋」发起的（决定要不要加进独立谱面库） */
    private var importForPlayPage = false
    /** 长按（0.5s）计时用：长方形 / 背景共用一个 handler */
    private val lpHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var lpRunnable: Runnable? = null

    private fun setupPlayPage() {
        slideStage = findViewById(R.id.slideStage)
        playList = findViewById(R.id.playList)
        playListScroll = findViewById(R.id.playListScroll)
        playCover = findViewById(R.id.playCover)
        playBg = findViewById(R.id.playBg)
        playList.clipChildren = false
        playList.clipToPadding = false
        playListScroll.clipChildren = false
        playListScroll.clipToPadding = false
        playListScroll.stride = playItemStride
        playListScroll.onSnapped = { updateSelectedFromScroll() }
        slideStage.setOnSettled { atPlay -> if (atPlay) renderPlayList() }
        bindPlayBarGesture(findViewById(R.id.sideBarRightTouch))
        bindPlayBarGesture(findViewById(R.id.sideBarRightPlayTouch))
        // ★ 滚动决定选中项：可视范围内最顶上的第二个
        playListScroll.setOnScrollChangeListener { _, _, _, _, _ -> updateSelectedFromScroll() }
        // ★ 只有右下角 START 才进打歌；点列表项只是滚到该位置
        findViewById<View>(R.id.btnPlayStart).setOnClickListener { startSelectedChart() }
        // ★ 长方形：单指长按 0.5s 换图、双指长按 0.5s 恢复默认（用户点名）
        bindLongPress(
            playCover,
            onSingle = { pickPlayImage(REQ_PLAY_COVER) },
            onTwoFinger = {
                getSharedPreferences("frphi_play", 0).edit().remove("cover").apply()
                deletePlayImage("cover")
                restorePlayCover()
            }
        )
        playCover.post { layoutPlayCover() }
        restorePlayCover()
        restorePlayBg()
        renderPlayList()
    }

    /**
     * 选定控件上的「长按 0.5 秒」：单指 = [onSingle]，双指 = [onTwoFinger]。
     * 不用 `setOnLongClickListener`（系统阈值各 ROM 不一样，用户要求就是 0.5s），
     * 自己计时：按下开始 500ms，手指移动超过 10dp 或抬起就取消。
     */
    private fun bindLongPress(v: View, onSingle: () -> Unit, onTwoFinger: () -> Unit) {
        var downX = 0f
        var downY = 0f
        var fired = false
        var twoFinger = false
        fun cancel() {
            lpRunnable?.let { lpHandler.removeCallbacks(it) }
            lpRunnable = null
        }
        v.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    fired = false
                    twoFinger = false
                    cancel()
                    lpRunnable = Runnable {
                        if (fired) return@Runnable
                        fired = true
                        if (twoFinger) onTwoFinger() else onSingle()
                    }.also { lpHandler.postDelayed(it, 500) }
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    twoFinger = true
                    // 双指：重新起算 0.5s（两根手指都要按满半秒）
                    cancel()
                    lpRunnable = Runnable {
                        if (fired) return@Runnable
                        fired = true
                        onTwoFinger()
                    }.also { lpHandler.postDelayed(it, 500) }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (Math.abs(ev.rawX - downX) > dp(10) || Math.abs(ev.rawY - downY) > dp(10)) {
                        cancel()
                    }
                }
                MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    cancel()
                }
            }
            false
        }
    }

    // ---------------------------------------------------------------- 选曲页「长按背景换背景 / 双指恢复」
    /** 手指落点是否在某个控件上（换算成屏幕坐标；控件可以是被平移过的页） */
    private fun hitIn(v: View, x: Float, y: Float): Boolean {
        if (!v.isShown || v.width <= 0) return false
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return x >= loc[0] && x <= loc[0] + v.width && y >= loc[1] && y <= loc[1] + v.height
    }

    private var bgDownX = 0f
    private var bgDownY = 0f
    private var bgArmed = false
    private var bgTwoFinger = false
    private val bgLongPress = Runnable {
        if (bgArmed) {
            bgArmed = false
            if (bgTwoFinger) {
                getSharedPreferences("frphi_play", 0).edit().remove("bg").apply()
                deletePlayImage("bg")
                restorePlayBg()
            } else {
                pickPlayImage(REQ_PLAY_BG)
            }
        }
    }

    /**
     * 选曲页长按空白 = 换背景；**双指长按 0.5s = 恢复默认背景**（用户点名）。
     * 列表的 ScrollView 会吃掉空白处的触摸，所以在 Activity 这一层旁听（不拦截、不影响滚动）：
     * 落点不在长方形 / START / 列表项 / 灰条 上，按住 500ms 不动就触发。
     */
    private fun handlePlayBgLongPress(ev: MotionEvent) {
        if (!::slideStage.isInitialized || !slideStage.atPlayPage) {
            bgArmed = false
            ui.removeCallbacks(bgLongPress)
            return
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                bgDownX = ev.rawX
                bgDownY = ev.rawY
                bgTwoFinger = false
                var blocked = false
                if (::playCover.isInitialized) {
                    blocked = hitIn(playCover, bgDownX, bgDownY) ||
                        hitIn(findViewById(R.id.btnPlayStart), bgDownX, bgDownY) ||
                        hitIn(findViewById(R.id.sideBarRightPlayTouch), bgDownX, bgDownY) ||
                        // 列表里任何一项（含「＋」）都算列表，不算背景
                        (0 until playList.childCount).any { hitIn(playList.getChildAt(it), bgDownX, bgDownY) }
                }
                bgArmed = !blocked
                ui.removeCallbacks(bgLongPress)
                if (bgArmed) ui.postDelayed(bgLongPress, 500)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (!bgArmed) return
                bgTwoFinger = true
                ui.removeCallbacks(bgLongPress)
                ui.postDelayed(bgLongPress, 500)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!bgArmed) return
                if (Math.abs(ev.rawX - bgDownX) > dp(10) || Math.abs(ev.rawY - bgDownY) > dp(10)) {
                    bgArmed = false
                    ui.removeCallbacks(bgLongPress)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                bgArmed = false
                ui.removeCallbacks(bgLongPress)
            }
        }
    }

    /** 选一张图（封面 / 背景共用） */
    private fun pickPlayImage(req: Int) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        try { startActivityForResult(i, req) } catch (_: Exception) {}
    }

    /** 灰色长方形固定 9:16（竖着）：宽度吃满这一列，高度按比例，超高就按高度反推 */
    private fun layoutPlayCover() {
        val col = playCover.parent as? View ?: return
        if (col.width <= 0 || col.height <= 0) return
        val availW = (col.width - dp(12)).coerceAtLeast(dp(40))
        val availH = (col.height - dp(40)).coerceAtLeast(dp(60))
        var h = availH
        var w2 = h * 9 / 16
        if (w2 > availW) { w2 = availW; h = w2 * 16 / 9 }
        val lp = playCover.layoutParams as? android.widget.FrameLayout.LayoutParams ?: return
        if (lp.width == w2 && lp.height == h) return
        lp.width = w2
        lp.height = h
        lp.gravity = Gravity.CENTER
        playCover.layoutParams = lp
    }

    // ---------------------------------------------------------------- 选曲页图片：存进 App 私有目录
    /** 选曲页封面/背景的私有目录（`filesDir/playimg`） */
    private fun playImgDir(): java.io.File = java.io.File(filesDir, "playimg").apply {
        if (!exists()) mkdirs()
    }

    /**
     * 把选好的照片**复制一份进 App 私有目录**，返回长期可用的 `file://` 地址。
     * 用户点名：本地相册里的照片删了也不能丢；**导入新照片就删掉之前那份**（同名前缀先清）。
     * 顺带按显示需要的尺寸下采样 + 抠透明边，控制体积。
     */
    private fun savePlayImage(u: Uri, name: String): String? {
        return try {
            val dir = playImgDir()
            dir.listFiles()?.forEach { if (it.name.startsWith(name + ".")) it.delete() }
            val bmp = ImgFit.loadTrimmed(this, u, 1440, 2560) ?: return null
            val f = java.io.File(dir, name + ".img")
            java.io.FileOutputStream(f).use { out ->
                // 统一存 PNG：保留透明像素（背景图也可能是带透明边的 PNG），
                // 尺寸已下采样到 1440×2560 以内，一份最多几 MB
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            }
            Uri.fromFile(f).toString()
        } catch (_: Exception) {
            null
        }
    }

    /** 删掉私有目录里那份图（恢复默认时用） */
    private fun deletePlayImage(name: String) {
        try {
            playImgDir().listFiles()?.forEach { if (it.name.startsWith(name + ".")) it.delete() }
        } catch (_: Exception) { }
    }

    /**
     * 老版本存的是相册的 `content://` 地址：启动时顺手搬进私有目录并改写 prefs，
     * 这样「照片被删」的老用户也不会突然丢图。搬不动就继续用原地址。
     */
    private fun migratePlayImage(s: String?, name: String): String? {
        if (s.isNullOrEmpty() || !s.startsWith("content:")) return s
        val saved = savePlayImage(Uri.parse(s), name) ?: return s
        getSharedPreferences("frphi_play", 0).edit().putString(name, saved).apply()
        return saved
    }

    /** 加载长方形里的图：有透明边先抠掉（`ImgFit`），没有图就灰底 */
    private fun restorePlayCover() {
        val u = migratePlayImage(getSharedPreferences("frphi_play", 0).getString("cover", null), "cover")
        if (u.isNullOrEmpty()) {
            playCover.setImageDrawable(null)
            playCover.setBackgroundColor(0xFFC8CDD6.toInt())
            return
        }
        val bmp = try {
            ImgFit.loadTrimmed(this, Uri.parse(u), 1440, 2560)
        } catch (_: Exception) { null }
        if (bmp == null) {
            playCover.setImageDrawable(null)
            playCover.setBackgroundColor(0xFFC8CDD6.toInt())
            return
        }
        playCover.setBackgroundColor(0x00000000)
        playCover.setImageBitmap(bmp)
    }

    private fun restorePlayBg() {
        val u = migratePlayImage(getSharedPreferences("frphi_play", 0).getString("bg", null), "bg")
        if (u.isNullOrEmpty()) {
            playBg.setImageDrawable(null)
            return
        }
        val bmp = try {
            ImgFit.loadTrimmed(this, Uri.parse(u), 1440, 2560)
        } catch (_: Exception) { null }
        if (bmp == null) {
            playBg.setImageDrawable(null)
            return
        }
        playBg.setImageBitmap(bmp)
    }

    /**
     * 右灰条手势（用户点名）：
     * - **正常跟手滑动**（滑动方向 = 页面相对位置：主界面在下方 ⇒ 往下滑进选曲页；
     *   选曲页在上方 ⇒ 往上滑回主界面）⇒ 要滑过 **60%** 才算触发，否则弹回。
     * - **不跟手**：点一下灰条、左右横滑、反方向滑 ⇒ **直接触发**切换，不看滑了多少。
     */
    private fun bindPlayBarGesture(v: View) {
        v.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    playBarDownX = ev.rawX
                    playBarDownY = ev.rawY
                    playBarDownProgress = slideStage.progress
                    playBarFollowDrag = false
                    playBarNonFollow = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - playBarDownX
                    val dy = ev.rawY - playBarDownY
                    val onMainPage = playBarDownProgress < 0.5f
                    val rightDirection = if (onMainPage) dy > 0 else dy < 0
                    val vertical = kotlin.math.abs(dy) > kotlin.math.abs(dx)
                    val moved = kotlin.math.abs(dx) > dp(8) || kotlin.math.abs(dy) > dp(8)
                    if (moved && (!rightDirection || !vertical)) playBarNonFollow = true
                    if (rightDirection && vertical && !playBarNonFollow) {
                        playBarFollowDrag = true
                        val h = slideStage.height.coerceAtLeast(1)
                        slideStage.dragTo(playBarDownProgress + dy / h)
                    } else {
                        // 不跟手：页面停在起点，松手直接切页
                        slideStage.dragTo(playBarDownProgress)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val other = if (playBarDownProgress < 0.5f) 1f else 0f
                    if (!playBarFollowDrag || playBarNonFollow) {
                        clickPlayBar(playBarDownProgress)                // 点击 / 横滑 / 反向 ⇒ 直接触发
                    } else {
                        val p = slideStage.progress
                        val crossed = if (playBarDownProgress < 0.5f) p >= 0.6f else p <= 0.4f
                        slideStage.animateTo(if (crossed) other else playBarDownProgress)
                    }
                    playBarFollowDrag = false
                    playBarNonFollow = false
                    true
                }
                else -> false
            }
        }
    }

    /**
     * 可视区最顶上那个人是 `scrollY/stride`，选中它下面一个（第 2 个）。
     * ★ 列表第 0 项是「＋」⇒ 曲子下标 = 锚点下标 - 1。
     * ★ 「＋」永远不放大（只有它一项时也不放大）。
     */
    private fun updateSelectedFromScroll() {
        if (playItemViews.isEmpty()) { selectedPlayIndex = -1; return }
        val n = playTabs.size
        val stride = playItemStride.coerceAtLeast(1)
        // ★ 吸附动画期间按**目标位置**算（settledScrollY），不按正在滚的 scrollY：
        //   否则向下切时会「先放大旧项目、滚到再放大新项目」双跳，看起来就是卡一下。
        val anchor = playListScroll.settledScrollY / stride + 1
        val idx = if (n <= 0) -1 else (anchor - 1).coerceIn(0, n - 1)
        if (idx == selectedPlayIndex) return
        selectedPlayIndex = idx
        for ((i, view) in playItemViews.withIndex()) {
            val s = if (i == idx) 1.1f else 1f       // 被选中的项目放大 10%
            // 已经在这个比例上的不要再 animate（重复 start 会把动画时间重新计时，看着像卡了一下）
            if (view.scaleX == s && view.scaleY == s) continue
            view.animate().scaleX(s).scaleY(s).setDuration(140).start()
        }
    }

    private fun renderPlayList() {
        if (!::playList.isInitialized) return
        playList.removeAllViews()
        playItemViews.clear()
        // ① 「＋」永远在列表**最上面**（用户点名）
        val plus = playItem("", "", -1, plus = true)
        plus.setOnClickListener { openImportChart() }
        playList.addView(plus)
        // ② 曲子按导入顺序跟在后面：左边曲名+难度 · 中间空白 · 右边最高评级+最高分（用户点名）
        val scorePrefs = getSharedPreferences("frphi_scores", 0)
        for ((i, c) in playTabs.withIndex()) {
            val item = playItem(
                c.name.ifEmpty { "未命名" },
                c.level,
                scorePrefs.getInt(c.id, -1),
                plus = false
            )
            item.setOnClickListener {
                // 点列表项：带动画滚到「可视区第 2 个」的位置（= 它的选中位）
                // 走 smoothSnapTo，滚动期间选中项直接按目标算，不会先放大中间某一项
                playListScroll.smoothSnapTo(i * playItemStride)
            }
            // 长按 = 删除这首曲子（原生弹窗，措辞「曲子」）
            item.setOnLongClickListener {
                confirmDeletePlayChart(i)
                true
            }
            playList.addView(item)
            playItemViews.add(item)
        }
        playList.post { layoutPlayItems() }
    }

    /** 列表项宽度 = 可视宽 × 0.90：放大 10% 后正好 0.99，**任何情况下都不会被切边** */
    private fun layoutPlayItems() {
        val w = playListScroll.width
        if (w <= 0) return
        val itemW = (w * 0.90f).toInt()
        for (i in 0 until playList.childCount) {
            val c = playList.getChildAt(i)
            val lp = c.layoutParams as? LinearLayout.LayoutParams ?: continue
            if (lp.width == itemW) continue
            lp.width = itemW
            c.layoutParams = lp
        }
        val need = (playListScroll.height - 2 * playItemStride).coerceAtLeast(dp(140))
        playList.setPadding(0, 0, 0, need)
        playListScroll.clearSnapTarget()   // 重新排版：残留的吸附目标作废
        playListScroll.scrollTo(0, 0)
        selectedPlayIndex = -1
        updateSelectedFromScroll()
        layoutPlayCover()          // 列表列宽变过之后再算一次 9:16 长方形
    }

    /**
     * 长按列表项：删掉这首曲子。
     * ★ 选曲页的曲子**不在主界面**（两边隔离）⇒ 删了就是真删：草稿 + 导入素材一起清掉。
     */
    private fun confirmDeletePlayChart(index: Int) {
        val c = playTabs.getOrNull(index) ?: return
        KbAlertBuilder(this)
            .setTitle("删除曲子")
            .setMessage("删除「" + c.name.ifEmpty { "未命名" } + "」？")
            .setPositiveButton("删除") { _, _ ->
                val i = playTabs.indexOfFirst { it.id == c.id }
                if (i >= 0) playTabs.removeAt(i)
                savePlayCharts()
                purgeTabFiles(c.id)
                selectedPlayIndex = -1
                renderPlayList()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /**
     * 选曲页的列表项（用户点名排版）：
     *   **左**＝曲名（粗）+ 难度（小字，在曲名下面）；
     *   **中**＝空白（weight 撑开，永远不塞东西）；
     *   **右**＝玩家在这首曲子上的**最高评级** + **最高分数**。
     * 三段用 weight 0.50 / 0.26 / 0.24 分配：曲名过长在左段里省略号，中间永远是空的。
     */
    private fun playItem(name: String, level: String, bestScore: Int, plus: Boolean): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
            // 高度 = 步距 - 间隔：和 playItemStride 严格相等，吸附才不会越滚越偏
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, playItemStride - dp(12)
            ).apply {
                bottomMargin = dp(12)
            }
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(0xFFFFFFFF.toInt())
                setStroke(dp(1), 0xFFD5DAE3.toInt())
            }
            isClickable = true
            isFocusable = true
        }
        // 「＋」：整个项目居中一个大加号
        if (plus) {
            row.gravity = Gravity.CENTER
            row.addView(TextView(this).apply {
                text = "＋"
                textSize = 28f
                setTextColor(0xFF2B3240.toInt())
                includeFontPadding = false
            })
            return row
        }
        // ---- 左：曲名 + 难度
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.50f)
        }
        left.addView(TextView(this).apply {
            text = name
            textSize = 16f
            setTextColor(0xFF2B3240.toInt())
            setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            includeFontPadding = false
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        if (level.isNotEmpty()) {
            left.addView(TextView(this).apply {
                text = level
                textSize = 12f
                setTextColor(0xFF7A8394.toInt())
                includeFontPadding = false
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(3), 0, 0)
            })
        }
        row.addView(left)
        // ---- 中：空白（只有这一块会随宽度伸缩，所以左右两块永远贴边）
        row.addView(View(this), LinearLayout.LayoutParams(0, 1, 0.26f))
        // ---- 右：最高评级 + 最高分数（没打过就空着）
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.24f)
        }
        if (bestScore >= 0) {
            val (grade, color) = playGrade(bestScore)
            right.addView(TextView(this).apply {
                text = grade
                textSize = 18f
                setTextColor(color)
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                includeFontPadding = false
                gravity = Gravity.END
            })
            right.addView(TextView(this).apply {
                text = bestScore.toString().padStart(7, '0')
                textSize = 11f
                typeface = android.graphics.Typeface.MONOSPACE
                setTextColor(0xFF8A93A3.toInt())
                includeFontPadding = false
                gravity = Gravity.END
                setPadding(0, dp(2), 0, 0)
            })
        }
        row.addView(right)
        return row
    }

    /**
     * 最高分 → 评级字母（阈值和结算界面 `EndingOverlay.gradeOf` 同一套）。
     * 列表里只有分数、没有 FC 信息，所以 960000 以上一律记 S（结算里能判 V 的会显示 V）。
     */
    private fun playGrade(score: Int): Pair<String, Int> = when {
        score >= 1_000_000 -> "φ" to 0xFFFFD54F.toInt()
        score < 700_000 -> "F" to 0xFF9AA0A6.toInt()
        score < 820_000 -> "C" to 0xFFFF8A65.toInt()
        score < 880_000 -> "B" to 0xFF81C784.toInt()
        score < 920_000 -> "A" to 0xFF64B5F6.toInt()
        score < 960_000 -> "S-" to 0xFFBA68C8.toInt()
        else -> "S" to 0xFFBA68C8.toInt()
    }

    /**
     * 读回选曲页自己的谱面库（`frphi_play/charts`，整份 TabData）。
     * ★ 迁移：旧版这里只存 `{id,name}`、而项目本体还躺在主界面 `tabs` 里（所以两边会互通）。
     *   这种条目在 `tabs` 里找得到 ⇒ **搬**进 playTabs 并从 `tabs` 摘掉，主界面立刻不再显示。
     */
    private fun loadPlayCharts() {
        playTabs.clear()
        val raw = getSharedPreferences("frphi_play", 0).getString("charts", null) ?: return
        try {
            val arr = org.json.JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                val inMain = tabs.firstOrNull { it.id == id }
                if (inMain != null && !o.has("music") && !o.has("bpm")) {
                    // 旧格式：完整数据在主界面那份里，整条搬过来
                    tabs.remove(inMain)
                    playTabs.add(inMain)
                } else {
                    val t = TabData.fromJson(o)
                    if (t.id.isEmpty() || playTabs.any { it.id == t.id }) continue
                    playTabs.add(t)
                }
            }
            if (current !in tabs.indices) current = 0
            savePlayCharts()
            saveTabs()
        } catch (_: Exception) {}
    }

    private fun savePlayCharts() {
        val arr = org.json.JSONArray()
        for (t in playTabs) arr.put(t.toJson())
        getSharedPreferences("frphi_play", 0).edit().putString("charts", arr.toString()).apply()
    }

    /** 选曲页「＋」导入完成：只登记进选曲页自己的库，**不进主界面**（用户点名：两边隔离） */
    private fun addPlayTab(t: TabData) {
        if (t.id.isEmpty() || playTabs.any { it.id == t.id }) return
        playTabs.add(t)
        savePlayCharts()
        renderPlayList()
    }

    /** START：打的是当前选中的那一项（＋ 不算谱面） */
    private fun startSelectedChart() {
        val c = playTabs.getOrNull(selectedPlayIndex)
        if (c == null) { toast("先点「＋」导入一首曲子"); return }
        // 先把主界面编辑器存回它自己的标签（current 不动，绝不把输入框内容写到这首曲子上）
        saveCurrent()
        saveTabs()
        startActivity(
            Intent(this, RecordActivity::class.java)
                .putExtra("meta", metaOf(c))
                .putExtra("autoManualPlay", true)
        )
    }

    private fun openImportChart(forPlayPage: Boolean = true) {
        importForPlayPage = forPlayPage
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        try { startActivityForResult(i, REQ_IMPORT) } catch (_: Exception) { importForPlayPage = false }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    /**
     * 用户要求：**不要底部 toast 弹窗**。
     * 提示改成写进右侧抽屉的状态行 + 联机日志（导出日志时能看到）。
     */
    private fun toast(msg: String) {
        Coop.log("提示：" + msg)
        try { coopStatus?.text = msg } catch (_: Exception) {}
    }
}