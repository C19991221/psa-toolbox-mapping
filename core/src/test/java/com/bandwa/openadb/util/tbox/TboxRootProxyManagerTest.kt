package com.bandwa.openadb.util.tbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TboxRootProxyManagerTest {

    @Test
    fun `fresh state within max age is accepted`() {
        val now = 1_700_000_000_000L
        assertTrue(TboxRootProxyManager.isStateFresh(now, now))
        assertTrue(TboxRootProxyManager.isStateFresh(now - 1_000L, now))
        assertTrue(
            TboxRootProxyManager.isStateFresh(
                now - TboxRootProxyManager.STATE_FRESH_MAX_AGE_MS,
                now,
            ),
        )
    }

    @Test
    fun `stale state beyond max age is rejected`() {
        val now = 1_700_000_000_000L
        assertFalse(
            TboxRootProxyManager.isStateFresh(
                now - TboxRootProxyManager.STATE_FRESH_MAX_AGE_MS - 1L,
                now,
            ),
        )
        // 上一次会话残留的旧文件（例如 1 分钟前）：必须要求重新提权
        assertFalse(TboxRootProxyManager.isStateFresh(now - 60_000L, now))
    }

    @Test
    fun `missing or future timestamp is not fresh`() {
        val now = 1_700_000_000_000L
        assertFalse(TboxRootProxyManager.isStateFresh(0L, now))
        assertFalse(TboxRootProxyManager.isStateFresh(-1L, now))
        assertFalse(TboxRootProxyManager.isStateFresh(now + 1L, now))
    }

    @Test
    fun `retryable failure retries while attempts remain`() {
        val failure = TboxRootProxyManager.RootProxyFailure(
            "无线 ADB 端口 5555 在 8000ms 内未就绪",
            retryable = true,
            stage = "ADB",
        )
        assertTrue(TboxRootProxyManager.shouldRetry(failure, attempt = 1))
        assertFalse(TboxRootProxyManager.shouldRetry(failure, attempt = 2))
        assertFalse(TboxRootProxyManager.shouldRetry(failure, attempt = 2, maxAttempts = 2))
    }

    @Test
    fun `non retryable failure never retries`() {
        val failure = TboxRootProxyManager.RootProxyFailure(
            "root 提权失败：adb shell 非 root，su 提权失败",
            retryable = false,
            stage = "SU",
        )
        assertFalse(TboxRootProxyManager.shouldRetry(failure, attempt = 1))
        assertFalse(TboxRootProxyManager.shouldRetry(failure, attempt = 2))
    }

    @Test
    fun `failure defaults to non retryable with empty stage`() {
        val failure = TboxRootProxyManager.RootProxyFailure("boom")
        assertFalse(failure.retryable)
        assertEquals("", failure.stage)
    }

    @Test
    fun `wireless adb is closed only when opened by us`() {
        assertTrue(
            TboxRootProxyManager.shouldCloseWirelessAdb(
                openedByUs = true,
                autoCloseEnabled = true,
            ),
        )
        // openedByUs=false 时不能动，否则会打断人工调试。
        assertFalse(
            TboxRootProxyManager.shouldCloseWirelessAdb(
                openedByUs = false,
                autoCloseEnabled = true,
            ),
        )
    }

    @Test
    fun `auto close can be disabled by configuration`() {
        assertFalse(
            TboxRootProxyManager.shouldCloseWirelessAdb(
                openedByUs = true,
                autoCloseEnabled = false,
            ),
        )
    }

    @Test
    fun `pid probe reports alive when numeric pids are printed`() {
        assertEquals(
            TboxRootProxyManager.PidProbe.ALIVE,
            TboxRootProxyManager.parsePidProbe(0, "1234\n"),
        )
        assertEquals(
            TboxRootProxyManager.PidProbe.ALIVE,
            TboxRootProxyManager.parsePidProbe(0, "1234\n5678\n"),
        )
        // 末尾 true 之前某条 pidof 非 0 也不影响：有 pid 就是存活
        assertEquals(
            TboxRootProxyManager.PidProbe.ALIVE,
            TboxRootProxyManager.parsePidProbe(1, " 42 \n"),
        )
    }

    @Test
    fun `pid probe reports absent when the command ran without pids`() {
        assertEquals(
            TboxRootProxyManager.PidProbe.ABSENT,
            TboxRootProxyManager.parsePidProbe(0, ""),
        )
        assertEquals(
            TboxRootProxyManager.PidProbe.ABSENT,
            TboxRootProxyManager.parsePidProbe(0, "\n  \n"),
        )
    }

    @Test
    fun `pid probe reports unknown when the root channel fails`() {
        // su/pidof 不可用、权限拒绝、进程异常等：一律“未知”，不能判死
        assertEquals(
            TboxRootProxyManager.PidProbe.UNKNOWN,
            TboxRootProxyManager.parsePidProbe(127, "sh: pidof: not found"),
        )
        assertEquals(
            TboxRootProxyManager.PidProbe.UNKNOWN,
            TboxRootProxyManager.parsePidProbe(1, "su: permission denied"),
        )
        assertEquals(
            TboxRootProxyManager.PidProbe.UNKNOWN,
            TboxRootProxyManager.parsePidProbe(-1, ""),
        )
    }

    @Test
    fun `pid probe treats missing pidof as unknown`() {
        assertEquals(
            TboxRootProxyManager.PidProbe.UNKNOWN,
            TboxRootProxyManager.parsePidProbe(0, "__nopidof__\n"),
        )
    }

    @Test
    fun `adb probe output requires the done marker`() {
        // 通道截断/错位（没有结束哨兵）→ 未知，不能当成进程不存在
        assertEquals(
            TboxRootProxyManager.PidProbe.UNKNOWN,
            TboxRootProxyManager.parseProbeOutput(""),
        )
        assertEquals(
            TboxRootProxyManager.PidProbe.UNKNOWN,
            TboxRootProxyManager.parseProbeOutput("1234\n"),
        )
        // 完整输出：哨兵 + pid → 存活
        assertEquals(
            TboxRootProxyManager.PidProbe.ALIVE,
            TboxRootProxyManager.parseProbeOutput(
                "1234\n${TboxRootProxyManager.PROBE_DONE_MARK}\n",
            ),
        )
        // 完整输出：哨兵 + 无 pid → 不存在
        assertEquals(
            TboxRootProxyManager.PidProbe.ABSENT,
            TboxRootProxyManager.parseProbeOutput(
                "${TboxRootProxyManager.PROBE_DONE_MARK}\n",
            ),
        )
    }

    @Test
    fun `diagnostic state or unknown probe is never reported as gone`() {
        assertFalse(
            TboxRootProxyManager.shouldReportProxyGone(
                stateAlive = true,
                pidProbe = TboxRootProxyManager.PidProbe.ABSENT,
                consecutiveGoneChecks = 99,
            ),
        )
        // 进程探测明确存活：不报
        assertFalse(
            TboxRootProxyManager.shouldReportProxyGone(
                stateAlive = false,
                pidProbe = TboxRootProxyManager.PidProbe.ALIVE,
                consecutiveGoneChecks = 99,
            ),
        )
        assertFalse(
            TboxRootProxyManager.shouldReportProxyGone(
                stateAlive = false,
                pidProbe = TboxRootProxyManager.PidProbe.UNKNOWN,
                consecutiveGoneChecks = 99,
            ),
        )
    }

    @Test
    fun `stale state with absent process requires two consecutive checks`() {
        // 第 1 次确认不存在：仍不报（避免瞬时抖动）
        assertFalse(
            TboxRootProxyManager.shouldReportProxyGone(
                stateAlive = false,
                pidProbe = TboxRootProxyManager.PidProbe.ABSENT,
                consecutiveGoneChecks = 1,
            ),
        )
        // 连续 2 次（约 20s）确认不存在：报“无响应”
        assertTrue(
            TboxRootProxyManager.shouldReportProxyGone(
                stateAlive = false,
                pidProbe = TboxRootProxyManager.PidProbe.ABSENT,
                consecutiveGoneChecks = 2,
            ),
        )
        assertTrue(
            TboxRootProxyManager.shouldReportProxyGone(
                stateAlive = false,
                pidProbe = TboxRootProxyManager.PidProbe.ABSENT,
                consecutiveGoneChecks = 3,
            ),
        )
    }

    @Test
    fun `fresh ok state is connected and never reported gone`() {
        // 正例：state ok=1 且新鲜 → 轮询走 Connected；即使进程不可见也不判死
        val now = 1_700_000_000_000L
        val fresh = TboxRootProxyManager.isStateFresh(now - 1_000L, now)
        assertTrue(fresh)
        assertFalse(
            TboxRootProxyManager.shouldReportProxyGone(
                stateAlive = fresh,
                pidProbe = TboxRootProxyManager.PidProbe.UNKNOWN,
                consecutiveGoneChecks = 0,
            ),
        )
    }

    private fun reading(
        timestampMillis: Long,
        stateVersion: Int = 0,
        frameHex: String? = null,
    ) = TboxRootProxyManager.ProxyReading(
        timestampMillis = timestampMillis,
        ok = true,
        rawValue = 90,
        frameLength = 41,
        message = "oil hdr=2410",
        stateVersion = stateVersion,
        frameHex = frameHex,
    )

    @Test
    fun `parseStateText reads ver and hex`() {
        val line = "ts=1700000000000 ok=1 raw=90 len=41 sigs=26 comdata=23 ver=3 " +
            "hex=241011181f262d34 msg=oil hdr=2410"
        val parsed = TboxRootProxyManager.parseStateText(line)!!
        assertEquals(3, parsed.stateVersion)
        assertEquals(90, parsed.rawValue)
        assertEquals(41, parsed.frameLength)
        assertEquals("241011181f262d34", parsed.frameHex)
    }

    @Test
    fun `parseStateText defaults missing ver to 0`() {
        val line = "ts=1700000000000 ok=1 raw=90 len=41 sigs=1 comdata=1 hex=2410 msg=oil hdr=2410"
        val parsed = TboxRootProxyManager.parseStateText(line)!!
        assertEquals(0, parsed.stateVersion)
    }

    @Test
    fun `proxy state is unusable when version is missing or too old`() {
        val now = 1_700_000_000_000L
        assertFalse(TboxRootProxyManager.isProxyStateUsable(null, now))
        assertFalse(TboxRootProxyManager.isProxyStateUsable(reading(now, stateVersion = 0), now))
        assertFalse(TboxRootProxyManager.isProxyStateUsable(reading(now, stateVersion = 1), now))
        assertFalse(TboxRootProxyManager.isProxyStateUsable(reading(now, stateVersion = 2), now))
    }

    @Test
    fun `proxy state is usable when version is 2 and timestamp fresh`() {
        val now = 1_700_000_000_000L
        assertTrue(TboxRootProxyManager.isProxyStateUsable(reading(now, stateVersion = 3), now))
    }

    @Test
    fun `proxy state is unusable when version is 2 but timestamp stale`() {
        val now = 1_700_000_000_000L
        val staleTs = now - TboxRootProxyManager.STATE_FRESH_MAX_AGE_MS - 1L
        assertFalse(TboxRootProxyManager.isProxyStateUsable(reading(staleTs, stateVersion = 3), now))
    }
}
