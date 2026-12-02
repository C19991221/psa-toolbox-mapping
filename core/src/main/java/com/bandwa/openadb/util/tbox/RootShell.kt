package com.bandwa.openadb.util.tbox

/** root shell 纯函数：本车唯一提权方式是 `su 0 sh -c '<script>'`；探测须取 sentinel 之间的 `uid=0`。 */
object RootShell {

    const val MARK_BEGIN = "__psa_probe_begin__"
    const val MARK_END = "__psa_probe_end__"

    fun isRoot(idOutput: String): Boolean = idOutput.contains("uid=0")

    // 整段脚本作为 sh -c 的单个参数：内部单引号按 POSIX 规则转义，避免被外层 shell 提前展开。
    fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    fun wrap(script: String): String = "su 0 sh -c " + quote(script)

    // 输出只取 sentinel 之间的内容：用于识别上一通道残留包造成的串线。
    fun probeScript(body: String): String =
        wrap("echo $MARK_BEGIN; $body; echo $MARK_END")

    fun extractBetween(
        output: String,
        begin: String = MARK_BEGIN,
        end: String = MARK_END,
    ): String? {
        val startIndex = output.indexOf(begin)
        if (startIndex < 0) return null
        val contentStart = startIndex + begin.length
        val endIndex = output.indexOf(end, contentStart)
        if (endIndex < 0) return null
        return output.substring(contentStart, endIndex)
    }
}
