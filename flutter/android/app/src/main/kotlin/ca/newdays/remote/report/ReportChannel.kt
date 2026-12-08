// NEWDAYS: the report screen's platform channel (spec PHASE5 s14.4). Registered on the Flutter engine by a
// `// NEWDAYS` hook in MainActivity.configureFlutterEngine (both flavors). Our own channel: upstream's channel and
// its pos guard are untouched. Methods:
//  - reportText.check(text) -> {cleaned, length, lines, result}: the Kotlin ReportText (the one implementation) for the
//    live counter, the field limits and Send; raw input over ReportText.MAX_RAW_INPUT is reject:too_long uncleaned;
//  - report.send(text) -> "sent" | "saved" | "invalid" | "failed" (NewdaysReports.send, off the main thread);
//  - report.retry() -> retry pending reports (the Support screen / report screen opened).
// The text is never logged.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.report

import android.content.Context
import android.os.Handler
import android.os.Looper
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodChannel

object ReportChannel {
    const val NAME = "ca.newdays.remote/report"

    fun register(context: Context, messenger: BinaryMessenger) {
        val app = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        MethodChannel(messenger, NAME).setMethodCallHandler { call, result ->
            when (call.method) {
                "reportText.check" -> {
                    val r = ReportText.check(call.arguments as? String ?: "")
                    result.success(
                        mapOf("cleaned" to r.cleaned, "length" to r.length, "lines" to r.lines, "result" to r.check.wire),
                    )
                }
                "report.send" -> {
                    val text = call.arguments as? String ?: ""
                    NewdaysReports.send(app, text) { shown -> main.post { result.success(shown) } }
                }
                "report.retry" -> {
                    NewdaysReports.onScreenOpened(app)
                    result.success(null)
                }
                else -> result.notImplemented()
            }
        }
    }
}
