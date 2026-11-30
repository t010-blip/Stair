package com.stairbot.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 계단 인식 + 자동 입력 엔진.
 *
 * 원리: 카메라가 캐릭터를 따라가므로 캐릭터가 선 계단은 항상 화면의 같은 자리(cur)에 있다.
 * 다음 계단은 cur 에서 (±dx, -dy) 위치에 있다. 각 후보 위치의 색이 보정 때 잡은
 * 계단 색과 얼마나 일치하는지로 좌/우를 판정하고, 이를 lookahead 개까지 이어 읽는다.
 * 판정된 방향이 현재 바라보는 방향과 같으면 '오르기', 다르면 '방향전환'을 누른다.
 */
class StairBot(
    private val tapper: (Float, Float) -> Boolean,
    private val onStatus: (String) -> Unit,
    private val onStopped: (String) -> Unit,
) {
    @Volatile var running = false
        private set
    private var worker: Thread? = null

    data class Trace(val dirs: List<Boolean>, val detail: String)

    fun start() {
        if (running) return
        running = true
        worker = Thread({ loop() }, "stairbot").also { it.start() }
    }

    fun stop() { running = false }

    private fun loop() {
        var reason = "정지됨"
        var facingRight = Config.startFacingRight
        var fails = 0
        var steps = 0
        var lastSeq = -1L
        try {
            while (running) {
                val cap = CaptureService.instance ?: run { reason = "화면 캡처가 꺼졌습니다"; return }
                // 탭 이후 렌더링된 새 프레임을 기다린다
                val frame = cap.grab(afterSeq = lastSeq, waitMs = 120) ?: run { Thread.sleep(30); null }
                lastSeq = cap.seq
                if (frame == null) continue

                val t = trace(frame)
                if (t.dirs.isEmpty()) {
                    fails++
                    if (fails > 60) { reason = "계단을 못 찾아 정지 (게임오버?) · ${steps}칸"; return }
                    Thread.sleep(25)
                    continue
                }
                fails = 0

                for (right in t.dirs) {
                    if (!running) return
                    val ok = if (right == facingRight) {
                        tapper(Config.climbX, Config.climbY)
                    } else {
                        facingRight = right
                        tapper(Config.turnX, Config.turnY)
                    }
                    if (!ok) { reason = "탭 전송 실패"; return }
                    steps++
                    Thread.sleep(Config.tapIntervalMs)
                }
                onStatus("진행 ${steps}칸 · 보는 방향 ${if (facingRight) "→" else "←"}")
                Thread.sleep(Config.settleMs)
                lastSeq = cap.seq
            }
        } catch (e: InterruptedException) {
            // 종료
        } catch (e: Exception) {
            reason = "오류: ${e.message}"
        } finally {
            running = false
            onStopped(reason)
        }
    }

    companion object {
        /** 프레임에서 앞으로 오를 계단 방향 목록을 읽는다. true = 오른쪽 */
        fun trace(f: Frame, limit: Int = Config.lookahead): Trace {
            val dx = Config.dx
            val dy = Config.dy
            if (dx < 4f || dy < 4f) return Trace(emptyList(), "보정값 이상 (dx/dy 너무 작음)")
            val half = max(2, (minOf(dx, dy) * 0.22f).roundToInt())
            val min = Config.minMatchPct / 100f
            val dirs = ArrayList<Boolean>()
            val sb = StringBuilder()
            var x = Config.curX
            var y = Config.curY
            for (i in 0 until limit) {
                val ny = y - dy
                if (ny - half < 0) break
                val r = score(f, (x + dx).roundToInt(), ny.roundToInt(), half)
                val l = score(f, (x - dx).roundToInt(), ny.roundToInt(), half)
                sb.append("L${(l * 100).roundToInt()}/R${(r * 100).roundToInt()} ")
                val right = when {
                    r >= min && l < min * 0.6f -> true
                    l >= min && r < min * 0.6f -> false
                    else -> null // 애매하면 여기서 끊는다
                } ?: break
                dirs += right
                x += if (right) dx else -dx
                y = ny
            }
            return Trace(dirs, sb.toString().trim())
        }

        /** (cx,cy) 주변 정사각형에서 계단색과 일치하는 픽셀 비율. 화면 밖이면 0 */
        fun score(f: Frame, cx: Int, cy: Int, half: Int): Float {
            val ref = Config.refColor
            val rr = (ref shr 16) and 0xff; val rg = (ref shr 8) and 0xff; val rb = ref and 0xff
            val tol = Config.tolerance
            val step = max(1, half / 3)
            var match = 0; var total = 0
            var y = cy - half
            while (y <= cy + half) {
                var x = cx - half
                while (x <= cx + half) {
                    if (f.inBounds(x, y)) {
                        total++
                        val c = f.rgb(x, y)
                        if (abs(((c shr 16) and 0xff) - rr) <= tol &&
                            abs(((c shr 8) and 0xff) - rg) <= tol &&
                            abs((c and 0xff) - rb) <= tol) match++
                    }
                    x += step
                }
                y += step
            }
            return if (total == 0) 0f else match.toFloat() / total
        }

        /** 보정용: (cx,cy) 주변의 채널별 중앙값 색 */
        fun medianColor(f: Frame, cx: Int, cy: Int, half: Int): Int {
            val rs = ArrayList<Int>(); val gs = ArrayList<Int>(); val bs = ArrayList<Int>()
            for (y in cy - half..cy + half) for (x in cx - half..cx + half) {
                if (!f.inBounds(x, y)) continue
                val c = f.rgb(x, y)
                rs += (c shr 16) and 0xff; gs += (c shr 8) and 0xff; bs += c and 0xff
            }
            if (rs.isEmpty()) return 0
            rs.sort(); gs.sort(); bs.sort()
            val m = rs.size / 2
            return (rs[m] shl 16) or (gs[m] shl 8) or bs[m]
        }
    }
}
