package com.stairbot.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 접근성 서비스: (1) 떠 있는 조작 패널과 보정 마커를 띄우고 (2) 탭 제스처를 주입한다.
 */
class BotAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: BotAccessibilityService? = null
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager

    private var panel: View? = null
    private lateinit var statusView: TextView
    private lateinit var runBtn: TextView
    private lateinit var calibBtn: TextView
    private lateinit var dirBtn: TextView

    private val markers = mutableListOf<Marker>()
    private var bot: StairBot? = null

    private class Marker(val key: String, val view: TextView, val params: WindowManager.LayoutParams)

    // ───────────────────────── lifecycle ─────────────────────────

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        Config.load(this)
        showPanel()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        bot?.stop()
        removeMarkers()
        panel?.let { runCatching { wm.removeView(it) } }
        panel = null
        instance = null
        super.onDestroy()
    }

    // ───────────────────────── tap injection ─────────────────────────

    /** 백그라운드 스레드에서 호출. 탭이 끝날 때까지 기다린다. */
    fun tap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 8))
            .build()
        val latch = CountDownLatch(1)
        var ok = false
        main.post {
            val sent = dispatchGesture(g, object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) { ok = true; latch.countDown() }
                override fun onCancelled(d: GestureDescription?) { latch.countDown() }
            }, main)
            if (!sent) latch.countDown()
        }
        latch.await(500, TimeUnit.MILLISECONDS)
        return ok
    }

    // ───────────────────────── UI helpers ─────────────────────────

    private fun dp(v: Float) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics
    ).roundToInt()

    private fun overlayParams(w: Int, h: Int, x: Int, y: Int) = WindowManager.LayoutParams(
        w, h,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        this.x = x; this.y = y
        if (Build.VERSION.SDK_INT >= 28) {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun chip(text: String, color: Int, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        setTextColor(Color.WHITE)
        textSize = 13f
        gravity = Gravity.CENTER
        setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
        background = GradientDrawable().apply { cornerRadius = dp(8f).toFloat(); setColor(color) }
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(4f) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeDraggable(handle: View, target: View, p: WindowManager.LayoutParams, onMoved: () -> Unit = {}) {
        var sx = 0f; var sy = 0f; var px = 0; var py = 0
        handle.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; px = p.x; py = p.y; true }
                MotionEvent.ACTION_MOVE -> {
                    p.x = px + (e.rawX - sx).roundToInt()
                    p.y = py + (e.rawY - sy).roundToInt()
                    runCatching { wm.updateViewLayout(target, p) }
                    onMoved(); true
                }
                else -> true
            }
        }
    }

    // ───────────────────────── control panel ─────────────────────────

    private fun showPanel() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
            background = GradientDrawable().apply {
                cornerRadius = dp(12f).toFloat(); setColor(Color.argb(200, 20, 20, 24))
            }
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val handle = chip("≡", Color.argb(255, 70, 70, 80)) {}
        runBtn = chip("▶ 시작", Color.rgb(46, 125, 50)) { toggleRun() }
        calibBtn = chip("보정", Color.rgb(25, 118, 210)) { toggleCalibration() }
        val testBtn = chip("분석", Color.rgb(96, 96, 110)) { analyzeOnce() }
        dirBtn = chip(dirLabel(), Color.rgb(123, 31, 162)) {
            Config.startFacingRight = !Config.startFacingRight
            Config.save(this); dirBtn.text = dirLabel()
        }
        row.addView(handle); row.addView(runBtn); row.addView(calibBtn); row.addView(testBtn); row.addView(dirBtn)
        statusView = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 11f
            setPadding(dp(2f), dp(4f), dp(2f), 0)
            text = if (Config.calibrated) "준비됨" else "먼저 '보정'을 하세요"
        }
        root.addView(row); root.addView(statusView)

        val p = overlayParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            dp(8f), dp(40f)
        )
        wm.addView(root, p)
        makeDraggable(handle, root, p)
        makeDraggable(statusView, root, p)
        panel = root
    }

    private fun dirLabel() = if (Config.startFacingRight) "시작 →" else "시작 ←"

    private fun setStatus(s: String) = main.post { if (::statusView.isInitialized) statusView.text = s }

    // ───────────────────────── run / stop ─────────────────────────

    private fun toggleRun() {
        bot?.let { if (it.running) { it.stop(); return } }
        if (markers.isNotEmpty()) { setStatus("보정을 먼저 저장하세요"); return }
        if (!Config.calibrated) { setStatus("먼저 '보정'을 하세요"); return }
        if (CaptureService.instance == null) { setStatus("앱에서 '화면 캡처 시작'을 누르세요"); return }

        val b = StairBot(
            tapper = { x, y -> tap(x, y) },
            onStatus = { setStatus(it) },
            onStopped = { reason ->
                main.post {
                    runBtn.text = "▶ 시작"
                    (runBtn.background as GradientDrawable).setColor(Color.rgb(46, 125, 50))
                    statusView.text = reason
                }
            }
        )
        bot = b
        runBtn.text = "■ 정지"
        (runBtn.background as GradientDrawable).setColor(Color.rgb(198, 40, 40))
        setStatus("실행 중…")
        b.start()
    }

    private fun analyzeOnce() {
        val cap = CaptureService.instance ?: run { setStatus("앱에서 '화면 캡처 시작'을 누르세요"); return }
        if (!Config.calibrated) { setStatus("먼저 '보정'을 하세요"); return }
        Thread {
            val f = cap.grab(cap.seq - 1, 50) ?: run { setStatus("프레임 없음"); return@Thread }
            val t = StairBot.trace(f, 8)
            val arrows = t.dirs.joinToString("") { if (it) "→" else "←" }.ifEmpty { "(인식 실패)" }
            setStatus("인식: $arrows\n${t.detail}")
        }.start()
    }

    // ───────────────────────── calibration ─────────────────────────

    private fun toggleCalibration() {
        if (bot?.running == true) { setStatus("정지 후 보정하세요"); return }
        if (markers.isEmpty()) showMarkers() else saveCalibration()
    }

    private fun showMarkers() {
        val dm = resources.displayMetrics
        val w = max(dm.widthPixels, 1).toFloat()
        val h = max(dm.heightPixels, 1).toFloat()
        val has = Config.calibrated
        addMarker("cur", "현재", Color.rgb(249, 168, 37),
            if (has) Config.curX else w * 0.5f, if (has) Config.curY else h * 0.60f)
        addMarker("next", "다음", Color.rgb(67, 160, 71),
            if (has) Config.nextX else w * 0.62f, if (has) Config.nextY else h * 0.55f)
        addMarker("turn", "전환", Color.rgb(30, 136, 229),
            if (has) Config.turnX else w * 0.22f, if (has) Config.turnY else h * 0.88f)
        addMarker("climb", "오르기", Color.rgb(229, 57, 53),
            if (has) Config.climbX else w * 0.78f, if (has) Config.climbY else h * 0.88f)
        calibBtn.text = "저장"
        setStatus("현재=캐릭터가 선 계단, 다음=바로 다음 계단\n전환/오르기=게임 버튼 위에 끌어다 놓고 '저장'")
    }

    private fun addMarker(key: String, label: String, color: Int, cx: Float, cy: Float) {
        val size = dp(46f)
        val v = TextView(this).apply {
            text = label; textSize = 10f; gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(150, Color.red(color), Color.green(color), Color.blue(color)))
                setStroke(dp(2f), Color.WHITE)
            }
        }
        val p = overlayParams(size, size, (cx - size / 2f).roundToInt(), (cy - size / 2f).roundToInt())
        wm.addView(v, p)
        makeDraggable(v, v, p)
        markers += Marker(key, v, p)
    }

    /** 마커 중심의 실제 화면 좌표 */
    private fun centerOf(m: Marker): Pair<Float, Float> {
        val loc = IntArray(2)
        m.view.getLocationOnScreen(loc)
        return Pair(loc[0] + m.view.width / 2f, loc[1] + m.view.height / 2f)
    }

    private fun saveCalibration() {
        val pos = markers.associate { it.key to centerOf(it) }
        val cur = pos["cur"]!!; val next = pos["next"]!!
        if (next.second >= cur.second - 4) {
            setStatus("'다음' 마커는 '현재'보다 위에 있어야 합니다"); return
        }
        Config.curX = cur.first; Config.curY = cur.second
        Config.nextX = next.first; Config.nextY = next.second
        pos["turn"]!!.let { Config.turnX = it.first; Config.turnY = it.second }
        pos["climb"]!!.let { Config.climbX = it.first; Config.climbY = it.second }

        val cap = CaptureService.instance
        if (cap == null) {
            Config.save(this)
            setStatus("위치는 저장됨. 블록 크기는 화면 캡처를 켠 뒤 다시 '보정'→'저장' 하세요")
            removeMarkers(); return
        }
        // 마커가 캡처에 찍히지 않도록 숨긴 뒤 색을 샘플링
        markers.forEach { it.view.visibility = View.INVISIBLE }
        setStatus("블록 크기 재는 중…")
        main.postDelayed({
            Thread {
                val f = cap.grab(cap.seq, 300)
                if (f == null) {
                    setStatus("프레임을 못 받았습니다. 다시 시도하세요")
                    main.post { markers.forEach { it.view.visibility = View.VISIBLE } }
                    return@Thread
                }
                val reach = (maxOf(Config.dx, Config.dy) * 1.5f).roundToInt()
                val g = StairBot.measureBlock(
                    f, Config.nextX.roundToInt(), Config.nextY.roundToInt(), reach
                )
                if (g == null || g[2] > Config.dx * 1.6f || g[3] > Config.dy * 1.6f) {
                    setStatus("블록 크기를 못 쟀습니다.\n'다음' 마커를 블록 윗면 한가운데에 놓고 다시 저장하세요")
                    main.post { markers.forEach { it.view.visibility = View.VISIBLE } }
                    return@Thread
                }
                Config.blockOfsX = g[0]; Config.blockOfsY = g[1]
                Config.blockW = g[2]; Config.blockH = g[3]
                Config.calibrated = true
                Config.save(this)
                val t = StairBot.trace(f, 8)
                val arrows = t.dirs.joinToString("") { if (it) "→" else "←" }.ifEmpty { "(인식 실패)" }
                main.post { removeMarkers() }
                setStatus(String.format("저장 완료 · 블록 %.0f×%.0fpx\n인식: %s", Config.blockW * 2, Config.blockH * 2, arrows))
            }.start()
        }, 250)
    }

    private fun removeMarkers() {
        markers.forEach { runCatching { wm.removeView(it.view) } }
        markers.clear()
        if (::calibBtn.isInitialized) calibBtn.text = "보정"
    }
}
