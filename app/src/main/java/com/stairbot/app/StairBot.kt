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
            if (dx < 4f || dy < 4f || Config.blockW < 2f || Config.blockH < 2f)
                return Trace(emptyList(), "보정값 이상 — 다시 보정하세요")
            val min = Config.minMatchPct / 100f
            val dirs = ArrayList<Boolean>()
            val sb = StringBuilder()
            var x = Config.curX
            var y = Config.curY
            for (i in 0 until limit) {
                val ny = y - dy
                if (ny + Config.blockOfsY - Config.blockH * 2 < 0) break
                val r = blockScore(f, x + dx, ny)
                val l = blockScore(f, x - dx, ny)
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

        private fun close(a: Int, b: Int, tol: Int) =
            abs(((a shr 16) and 0xff) - ((b shr 16) and 0xff)) <= tol &&
            abs(((a shr 8) and 0xff) - ((b shr 8) and 0xff)) <= tol &&
            abs((a and 0xff) - (b and 0xff)) <= tol

        /**
         * 블록 판정 (색을 미리 정해 두지 않음).
         * 1) 블록 안쪽이 고르게 한 덩어리인가 (균일도)
         * 2) 블록 경계 바로 바깥 네 변이 안쪽과 확실히 다른가 (경계 대비)
         * 둘 다 높아야 블록. 빈 하늘처럼 고르지만 경계가 없는 곳, 건물처럼
         * 얼룩덜룩한 곳은 점수가 낮다. 배경 색 자체는 판정에 쓰지 않는다.
         */
        fun blockScore(f: Frame, px: Float, py: Float): Float {
            val cx = (px + Config.blockOfsX).roundToInt()
            val cy = (py + Config.blockOfsY).roundToInt()
            val bw = Config.blockW; val bh = Config.blockH
            val tol = Config.tolerance

            // 1) 안쪽 (블록 크기의 60%)
            val iw = max(1, (bw * 0.6f).roundToInt())
            val ih = max(1, (bh * 0.6f).roundToInt())
            val inner = ArrayList<Int>(64)
            val sx = max(1, iw / 4); val sy = max(1, ih / 3)
            var y = cy - ih
            while (y <= cy + ih) {
                var x = cx - iw
                while (x <= cx + iw) { if (f.inBounds(x, y)) inner += f.rgb(x, y); x += sx }
                y += sy
            }
            if (inner.size < 6) return 0f
            val m = median(inner)
            val uniform = inner.count { close(it, m, tol) }.toFloat() / inner.size

            // 2) 경계 바깥 네 변
            val gx = max(2, (bw * 0.35f).roundToInt())
            val gy = max(2, (bh * 0.35f).roundToInt())
            val top = cy - bh.roundToInt() - gy
            val bot = cy + bh.roundToInt() + gy
            val lef = cx - bw.roundToInt() - gx
            val rig = cx + bw.roundToInt() + gx
            var diff = 0; var tot = 0
            fun probe(x: Int, y: Int) {
                if (!f.inBounds(x, y)) return
                tot++
                if (!close(f.rgb(x, y), m, tol)) diff++
            }
            var x = cx - iw
            while (x <= cx + iw) { probe(x, top); probe(x, bot); x += sx }
            y = cy - ih
            while (y <= cy + ih) { probe(lef, y); probe(rig, y); y += sy }
            if (tot < 4) return 0f
            val contrast = diff.toFloat() / tot

            return minOf(uniform, contrast)
        }

        private fun median(cs: List<Int>): Int {
            val r = cs.map { (it shr 16) and 0xff }.sorted()
            val g = cs.map { (it shr 8) and 0xff }.sorted()
            val b = cs.map { it and 0xff }.sorted()
            val k = cs.size / 2
            return (r[k] shl 16) or (g[k] shl 8) or b[k]
        }

        /**
         * 보정용: 마커가 찍힌 블록의 실제 크기를 잰다.
         * 마커 지점 색에서 상하좌우로 같은 덩어리가 끝나는 곳까지 넓혀 간다.
         * 반환: [중심 x 오프셋, 중심 y 오프셋, 반폭, 반높이] 또는 null
         */
        fun measureBlock(f: Frame, mx: Int, my: Int, maxReach: Int): FloatArray? {
            if (!f.inBounds(mx, my)) return null
            val seedSamples = ArrayList<Int>()
            for (yy in my - 2..my + 2) for (xx in mx - 2..mx + 2)
                if (f.inBounds(xx, yy)) seedSamples += f.rgb(xx, yy)
            val seed = median(seedSamples)
            val tol = Config.tolerance

            // 잡음 1~2px 은 건너뛰며 덩어리 끝까지 간다
            fun reach(stepX: Int, stepY: Int): Int {
                var d = 0; var miss = 0; var last = 0
                while (d < maxReach) {
                    d++
                    val x = mx + stepX * d; val y = my + stepY * d
                    if (!f.inBounds(x, y)) break
                    if (close(f.rgb(x, y), seed, tol)) { miss = 0; last = d }
                    else if (++miss > 2) break
                }
                return last
            }
            val up = reach(0, -1); val down = reach(0, 1)
            val left = reach(-1, 0); val right = reach(1, 0)
            val bw = (left + right) / 2f
            val bh = (up + down) / 2f
            if (bw < 3f || bh < 2f) return null
            return floatArrayOf((right - left) / 2f, (down - up) / 2f, bw, bh)
        }
    }
}
