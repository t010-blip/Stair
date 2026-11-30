package com.stairbot.app

import android.content.Context

/** 보정값과 속도 설정. SharedPreferences에 저장된다. */
object Config {
    // 화면 좌표(px)
    var curX = 0f; var curY = 0f        // 캐릭터가 서 있는 계단 중심
    var nextX = 0f; var nextY = 0f      // 바로 다음 계단 중심 (좌/우 어느 쪽이든)
    var climbX = 0f; var climbY = 0f    // '오르기' 버튼
    var turnX = 0f; var turnY = 0f      // '방향전환' 버튼
    var refColor = 0                    // 계단 윗면 색 (RGB)
    var calibrated = false

    var startFacingRight = false        // 게임 시작 시 캐릭터가 보는 방향
    var tapIntervalMs = 35L             // 탭 사이 간격
    var settleMs = 140L                 // 탭 묶음 후 화면이 멈출 때까지 대기
    var lookahead = 4                   // 한 프레임에서 미리 읽을 계단 수
    var tolerance = 40                  // 색 허용 오차 (채널별 최대 차)
    var minMatchPct = 50                // 계단으로 판정할 최소 일치율(%)

    val dx get() = kotlin.math.abs(nextX - curX)
    val dy get() = curY - nextY

    private const val P = "stairbot"

    fun load(ctx: Context) {
        val p = ctx.getSharedPreferences(P, Context.MODE_PRIVATE)
        curX = p.getFloat("curX", 0f); curY = p.getFloat("curY", 0f)
        nextX = p.getFloat("nextX", 0f); nextY = p.getFloat("nextY", 0f)
        climbX = p.getFloat("climbX", 0f); climbY = p.getFloat("climbY", 0f)
        turnX = p.getFloat("turnX", 0f); turnY = p.getFloat("turnY", 0f)
        refColor = p.getInt("refColor", 0)
        calibrated = p.getBoolean("calibrated", false)
        startFacingRight = p.getBoolean("startFacingRight", false)
        tapIntervalMs = p.getLong("tapIntervalMs", 35L)
        settleMs = p.getLong("settleMs", 140L)
        lookahead = p.getInt("lookahead", 4)
        tolerance = p.getInt("tolerance", 40)
        minMatchPct = p.getInt("minMatchPct", 50)
    }

    fun save(ctx: Context) {
        ctx.getSharedPreferences(P, Context.MODE_PRIVATE).edit()
            .putFloat("curX", curX).putFloat("curY", curY)
            .putFloat("nextX", nextX).putFloat("nextY", nextY)
            .putFloat("climbX", climbX).putFloat("climbY", climbY)
            .putFloat("turnX", turnX).putFloat("turnY", turnY)
            .putInt("refColor", refColor)
            .putBoolean("calibrated", calibrated)
            .putBoolean("startFacingRight", startFacingRight)
            .putLong("tapIntervalMs", tapIntervalMs)
            .putLong("settleMs", settleMs)
            .putInt("lookahead", lookahead)
            .putInt("tolerance", tolerance)
            .putInt("minMatchPct", minMatchPct)
            .apply()
    }
}
