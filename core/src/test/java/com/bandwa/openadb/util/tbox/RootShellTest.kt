package com.bandwa.openadb.util.tbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RootShellTest {

    @Test
    fun `isRoot accepts typical root id output`() {
        assertTrue(RootShell.isRoot("uid=0(root) gid=0(root) groups=0(root)\n"))
        assertTrue(RootShell.isRoot("uid=0(root) gid=0(root) context=u:r:su:s0\n"))
    }

    @Test
    fun `isRoot rejects shell and app users`() {
        assertFalse(RootShell.isRoot("uid=2000(shell) gid=2000(shell) groups=2000(shell)\n"))
        assertFalse(RootShell.isRoot("uid=1000(system) gid=1000(system)\n"))
        assertFalse(RootShell.isRoot("uid=10000(u0_a0) gid=10000(u0_a0)\n"))
        assertFalse(RootShell.isRoot(""))
    }

    @Test
    fun `quote keeps plain script as one single quoted argument`() {
        assertEquals("'id -u'", RootShell.quote("id -u"))
    }

    @Test
    fun `quote escapes embedded single quotes for posix sh`() {
        assertEquals("'echo '\\''hi'\\'''", RootShell.quote("echo 'hi'"))
    }

    @Test
    fun `wrap uses su 0 sh c and preserves the whole script`() {
        val script = "set -e\nBUS=''\npidof .tboxproxyd | xargs -r kill -9 || true\n"
        val wrapped = RootShell.wrap(script)

        assertEquals("su 0 sh -c " + RootShell.quote(script), wrapped)
        assertTrue(wrapped.startsWith("su 0 sh -c '"))
        assertTrue(wrapped.endsWith("\n'"))
        // 整段脚本是 su 的单个参数：换行、重定向与 $VAR 都原样保留
        assertTrue(wrapped.contains("set -e\nBUS="))
        assertTrue(wrapped.contains("kill -9 || true\n"))
    }

    @Test
    fun `wrap escapes quotes inside script`() {
        val script = "grep -a '@/tmp/dbus-' /proc/net/unix > /tmp/out 2>&1\n"
        val wrapped = RootShell.wrap(script)

        assertEquals(
            "su 0 sh -c 'grep -a '\\''@/tmp/dbus-'\\'' /proc/net/unix > /tmp/out 2>&1\n'",
            wrapped,
        )
    }

    @Test
    fun `wrap simple command`() {
        assertEquals("su 0 sh -c 'id'", RootShell.wrap("id"))
        assertEquals(
            "su 0 sh -c " + RootShell.quote("echo 'x'"),
            RootShell.wrap("echo 'x'"),
        )
    }

    @Test
    fun `probe script wraps the body between sentinels`() {
        assertEquals(
            "su 0 sh -c 'echo ${RootShell.MARK_BEGIN}; id 2>&1; echo ${RootShell.MARK_END}'",
            RootShell.probeScript("id 2>&1"),
        )
    }

    @Test
    fun `extractBetween returns content between markers`() {
        val output =
            "noise before\n${RootShell.MARK_BEGIN}\nuid=0(root) gid=0(root)\n" +
                "${RootShell.MARK_END}\nnoise after\n"
        assertEquals("\nuid=0(root) gid=0(root)\n", RootShell.extractBetween(output))
    }

    @Test
    fun `extractBetween returns null when markers are missing or misordered`() {
        assertEquals(null, RootShell.extractBetween("uid=0(root)\n"))
        assertEquals(null, RootShell.extractBetween("${RootShell.MARK_BEGIN}uid=0(root)\n"))
        assertEquals(
            null,
            RootShell.extractBetween("${RootShell.MARK_END}${RootShell.MARK_BEGIN}"),
        )
    }
}
