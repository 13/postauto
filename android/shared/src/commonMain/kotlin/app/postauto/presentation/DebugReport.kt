package app.postauto.presentation

import app.postauto.core.Log

/**
 * The text "Send debug log" shares: app and device facts, then the buffered log lines (see [Log]),
 * oldest first. Holds no favourites, searches or positions: those are never logged.
 */
fun debugReport(app: String, device: String, lines: List<String>): String = buildString {
    appendLine("postauto debug log")
    appendLine("App: $app")
    appendLine("Device: $device")
    appendLine()
    if (lines.isEmpty()) appendLine("(no log lines)") else lines.forEach(::appendLine)
}

/** For the apps: the report with the current log. */
fun currentDebugReport(app: String, device: String): String = debugReport(app, device, Log.lines())
