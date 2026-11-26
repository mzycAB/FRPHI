package com.piezmaker

/**
 * 一次可撤销操作（纯逻辑，可单元测试）。
 *
 * 内部是**有序的操作列表**，撤销时逆序重放每个操作的逆操作：
 *  - [Op.Added]    追加了某个音符 → 逆操作：从末尾删掉
 *  - [Op.Removed]  在 index 处删了某个音符 → 逆操作：插回 index
 *  - [Op.Modified] index 处的音符被改写 → 逆操作：写回旧值
 *
 * 为什么不只记"加了几个 / 删了哪些下标 / 改了哪些下标"：同一步里既删又改时下标会互相错位
 * （随机对拍测试抓到过），逆序重放则天然正确。
 * 拖动产生的连续改写靠 [noteModified] 去重，每个下标只留第一次的旧值，
 * 所以一次拖动仍然只占一个音符的内存。
 *
 * 判定线（位置/姿态/关键帧/流速/增删线）整体很小（几十个关键帧），直接存整份旧值。
 */
class UndoEntry {

    sealed interface Op {
        class Added(val note: RecordedNote) : Op
        class Removed(val index: Int, val note: RecordedNote) : Op
        /** [newNote] 只在撤销时回填（重做要用），平时是 null */
        class Modified(val index: Int, val old: RecordedNote, var newNote: RecordedNote? = null) : Op
    }

    /** 一条判定线的完整快照 */
    class LineSnap(
        val id: Int,
        val posPct: Int,
        val moveX: Float,
        val moveY: Float,
        val rotate: Float,
        val speed: Float,
        val name: String,
        val keyframes: List<LineKeyframe>,
        val fatherId: Int = -1,
        val rotWithFather: Boolean = false,
        val ctrlY: List<CtrlEvent> = emptyList(),
        val ctrlPos: List<CtrlEvent> = emptyList(),
        val ctrlSize: List<CtrlEvent> = emptyList(),
        val ctrlAlpha: List<CtrlEvent> = emptyList(),
        val incline: List<InclineEvent> = emptyList(),
        /** 图片线贴图（文件名）/ 文字线内容 / 静态缩放 */
        val texture: String = "",
        val lineText: String = "",
        val scaleX: Float = 1f,
        val scaleY: Float = 1f,
        /** 图层序（RPE zOrder，绘制顺序） */
        val zOrder: Int = 0,
        /** 整线透明度（没关键帧时用它；面板「透明度」输入框改的就是这里，撤销必须能回退） */
        val alpha: Float = 1f,
        /**
         * 原始文字事件（图片线的副标题 / 文字线按时间换字）。
         * 以前没进快照 ⇒ 撤销一次涉及素材线的改动后，文字会停在"改后"的内容上。
         */
        val text: List<TextEvent> = emptyList(),
        /** 文字动画（撤销必须能回退）：入场/出场特效与时长 */
        val textEnterFx: Int = 0,
        val textExitFx: Int = 0,
        val textEnterMs: Long = 300L,
        val textExitMs: Long = 300L,
        /** 颜色事件（RPE colorEvents）：撤销必须能回退，否则改一次相关设置颜色就丢 */
        val colorEvents: List<ColorEvent> = emptyList(),
        /** isCover：判定线是否盖在音符上面 */
        val cover: Boolean = false
    )

    /**
     * 噪域整份快照：噪域列表 + 空噪域图层声明 + 图层显示顺序。
     * [NoiseArea] 是不可变对象（只有 [NoiseArea.raw] 是 var，编辑时也会换成新对象），
     * 所以列表只存引用，一万四千块也只占 ~110KB。
     */
    class NoiseSnap(
        val areas: List<NoiseArea>,
        val declaredLayers: Set<String> = emptySet(),
        val order: List<String> = emptyList()
    )

    /** 视频背景整份快照（新建/删除/复制/改属性都走它；条目很小，直接存副本） */
    class VideoSnap(val items: List<VideoBg>)

    /**
     * 谱面级参数快照（BPM / BPM 偏移 / 横线数 / 竖线数 / 多 BPM 分段）。
     *
     * 「其他」面板和 AI 都能改这几项，但改错了以前**撤不回来**（撤销栈只管音符/判定线/噪域/视频），
     * BPM 一改整个谱面的时间网格全变，是最该能撤的一类操作 ⇒ 现在一起进撤销步。
     */
    class MetaSnap(
        val bpm: Double,
        val bpmOffsetMs: Double,
        val hLines: Int,
        val vLines: Int,
        val bpmSegments: List<BpmSegment> = emptyList(),
        /**
         * 项目流速：「其他 → 编辑 → 流速」除了改当前判定线，还会写进项目设置
         * （下次进页面 / 导出都用它）。以前它不在快照里 ⇒ 撤销把线改回来了，
         * 一退出重进又被 meta.speed 按回去，等于没撤。
         */
        val speed: Float = 0f
    )

    val ops = ArrayList<Op>()
    private val modifiedIdx = HashSet<Int>()

    /** 判定线被改动前的整份快照（含增删线、打帧、拖线、改流速） */
    var linesBefore: List<LineSnap>? = null

    /** 空图层声明（左滑新建按钮加的层）——撤销要一起回退 */
    var layersBefore: Set<Int>? = null

    /** 噪域被改动前的整份快照（拖角/关键帧/显示/深浅/新建/复制/删除/图层） */
    var noiseBefore: NoiseSnap? = null

    /** 视频背景被改动前的整份快照 */
    var videosBefore: VideoSnap? = null

    /** 谱面级参数（BPM/偏移/横线/竖线）被改动前的快照 */
    var metaBefore: MetaSnap? = null

    /** 当前编辑的是哪条线（撤销后要切回它，避免指针悬空） */
    var activeLineBefore: Int = -1

    /** 剪贴板被改动前的整份内容（"清空剪贴板"要能撤销） */
    var clipBefore: List<RecordView.ClipEntry>? = null

    // ---- 以下是"重做"用的：撤销的那一刻把"撤销之后应该回到什么状态"记下来 ----
    /** 撤销前的判定线状态（= 重做后要恢复成的样子） */
    var linesAfter: List<LineSnap>? = null
    var layersAfter: Set<Int>? = null
    var activeLineAfter: Int = -1
    var clipAfter: List<RecordView.ClipEntry>? = null
    var noiseAfter: NoiseSnap? = null
    var videosAfter: VideoSnap? = null
    var metaAfter: MetaSnap? = null

    fun isEmpty(): Boolean =
        ops.isEmpty() && linesBefore == null && clipBefore == null && noiseBefore == null &&
            videosBefore == null && metaBefore == null

    /** 这一步的线快照总共占了多少关键帧引用（撤销栈的内存预算用，见 RecordView.trimHistoryBudget） */
    fun snapRefs(): Long =
        (linesBefore?.sumOf { it.keyframes.size.toLong() + it.text.size } ?: 0L) +
            (linesAfter?.sumOf { it.keyframes.size.toLong() + it.text.size } ?: 0L) +
            (noiseBefore?.areas?.size?.toLong() ?: 0L) +
            (noiseAfter?.areas?.size?.toLong() ?: 0L) +
            (videosBefore?.items?.size?.toLong() ?: 0L) +
            (videosAfter?.items?.size?.toLong() ?: 0L) +
            (clipBefore?.sumOf { it.notes.size.toLong() } ?: 0L) +
            (clipAfter?.sumOf { it.notes.size.toLong() } ?: 0L)

    fun noteAdded(n: RecordedNote) {
        ops.add(Op.Added(n))
    }

    fun noteRemoved(index: Int, n: RecordedNote) {
        ops.add(Op.Removed(index, n))
        modifiedIdx.remove(index)      // 这个下标换了别的音符，之后的改写要重新记
    }

    fun noteModified(index: Int, old: RecordedNote) {
        if (modifiedIdx.add(index)) ops.add(Op.Modified(index, old))
    }

    /** 撤销前先把"改写成了什么"记下来（重做用）。必须在 [undoNotes] 之前调用 */
    fun captureAfter(notes: List<RecordedNote>) {
        for (op in ops) {
            if (op is Op.Modified) op.newNote = notes.getOrNull(op.index)
        }
        modifiedIdx.clear()
    }

    /** 正向重放：把这一笔改动重新做一遍（撤销的逆操作） */
    fun redoNotes(notes: MutableList<RecordedNote>) {
        for (op in ops) {
            when (op) {
                is Op.Added -> notes.add(op.note)
                is Op.Removed -> if (op.index in notes.indices) notes.removeAt(op.index)
                is Op.Modified -> {
                    val n = op.newNote ?: continue
                    if (op.index in notes.indices) notes[op.index] = n
                }
            }
        }
    }

    /** 逆序重放，把音符列表还原到这一步之前 */
    fun undoNotes(notes: MutableList<RecordedNote>) {
        for (i in ops.indices.reversed()) {
            when (val op = ops[i]) {
                is Op.Added -> if (notes.isNotEmpty()) notes.removeAt(notes.lastIndex)
                is Op.Removed -> notes.add(op.index.coerceIn(0, notes.size), op.note)
                is Op.Modified -> if (op.index in notes.indices) notes[op.index] = op.old
            }
        }
    }
}
