package com.stairbot.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

class MainActivity : ComponentActivity() {

    private lateinit var stateView: TextView
    private lateinit var captureBtn: Button
    private val fields = LinkedHashMap<String, EditText>()

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            if (r.resultCode == Activity.RESULT_OK && r.data != null) {
                val i = Intent(this, CaptureService::class.java)
                    .putExtra(CaptureService.EXTRA_CODE, r.resultCode)
                    .putExtra(CaptureService.EXTRA_DATA, r.data)
                startForegroundService(i)
                Toast.makeText(this, "캡처 시작. 이제 무한의계단을 여세요", Toast.LENGTH_SHORT).show()
                window.decorView.postDelayed({ refresh() }, 500)
            } else {
                Toast.makeText(this, "화면 캡처가 거부되었습니다", Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Config.load(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }
        fun text(s: String, size: Float = 14f, bold: Boolean = false) = TextView(this).apply {
            text = s; textSize = size
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, pad / 2, 0, pad / 4)
        }.also { root.addView(it) }

        text("계단봇", 24f, true)
        text(
            "사용 순서\n" +
            "1) 접근성 서비스 켜기 (설치된 앱 → 계단봇 → 사용)\n" +
            "2) 화면 캡처 시작 → '전체 화면' 선택\n" +
            "3) 무한의계단 실행, 게임 화면에서 떠 있는 패널의 '보정'\n" +
            "   · 현재: 캐릭터가 서 있는 계단 가운데\n" +
            "   · 다음: 바로 다음 블록 윗면 한가운데\n" +
            "   · 전환/오르기: 게임의 두 버튼 위\n" +
            "   → '저장' (블록 크기 자동 측정)\n" +
            "4) '분석'으로 화살표가 실제 계단과 맞는지 확인\n" +
            "5) 캐릭터가 보는 방향에 맞게 '시작 ←/→' 설정 후 게임 시작과 함께 '▶ 시작'"
        )

        stateView = text("", 14f, true).apply { setTextColor(Color.rgb(25, 118, 210)) }

        Button(this).apply {
            text = "1. 접근성 설정 열기"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }.also { root.addView(it) }

        captureBtn = Button(this).apply {
            setOnClickListener {
                if (CaptureService.instance != null) {
                    stopService(Intent(this@MainActivity, CaptureService::class.java))
                    postDelayed({ refresh() }, 300)
                } else {
                    val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    projectionLauncher.launch(mpm.createScreenCaptureIntent())
                }
            }
        }.also { root.addView(it) }

        text("속도 / 인식 설정", 18f, true)
        fun field(key: String, label: String, value: Number) {
            text(label, 13f)
            val e = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(value.toString())
            }
            root.addView(e, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            fields[key] = e
        }
        field("tap", "탭 간격 ms (작을수록 빠름, 기본 35)", Config.tapIntervalMs)
        field("settle", "화면 안정 대기 ms (오인식 많으면 늘리기, 기본 140)", Config.settleMs)
        field("look", "한 번에 읽을 계단 수 (1~8, 기본 4)", Config.lookahead)
        field("tol", "블록 균일도 허용 오차 0~255 (기본 40)", Config.tolerance)
        field("min", "블록 판정 최소 점수 % (기본 55)", Config.minMatchPct)

        Button(this).apply {
            text = "설정 저장"
            setOnClickListener { saveFields() }
        }.also { root.addView(it) }

        text(
            "참고: 자동 입력으로 얻은 기록은 랭킹에 올리지 마세요. 게임 운영 정책에 따라 제재될 수 있습니다.",
            12f
        ).setTextColor(Color.GRAY)

        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val a11y = BotAccessibilityService.instance != null
        val cap = CaptureService.instance != null
        stateView.text = "접근성: ${if (a11y) "켜짐 ✅" else "꺼짐 ❌"}   캡처: ${if (cap) "켜짐 ✅" else "꺼짐 ❌"}\n" +
            "보정: ${if (Config.calibrated) "완료" else "안 됨"}"
        captureBtn.text = if (cap) "화면 캡처 중지" else "2. 화면 캡처 시작"
    }

    private fun saveFields() {
        fun v(k: String, d: Long) = fields[k]?.text?.toString()?.toLongOrNull() ?: d
        Config.load(this) // 오버레이에서 바뀐 보정값 유지
        Config.tapIntervalMs = v("tap", 35).coerceIn(5, 1000)
        Config.settleMs = v("settle", 140).coerceIn(0, 2000)
        Config.lookahead = v("look", 4).toInt().coerceIn(1, 8)
        Config.tolerance = v("tol", 40).toInt().coerceIn(0, 255)
        Config.minMatchPct = v("min", 55).toInt().coerceIn(5, 100)
        Config.save(this)
        Toast.makeText(this, "저장됨", Toast.LENGTH_SHORT).show()
    }
}
