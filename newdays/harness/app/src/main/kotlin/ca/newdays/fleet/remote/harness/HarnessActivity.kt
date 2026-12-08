// NEWDAYS: the harness's one screen (wave 5.9): pick the fake issue provider's answer, see the reports it received
// (reportId, createdAtMs, rustdeskId and the exact text: checklist row 26a). A test tool for the dev build only.
// Licence: AGPL-3.0, as the rest of this repository.
package ca.newdays.fleet.remote.harness

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView

class HarnessActivity : Activity() {
    private lateinit var outbox: FakeOutbox
    private lateinit var list: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        outbox = FakeOutbox(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 32, 32, 32) }
        root.addView(TextView(this).apply { text = "Fake issue provider: answer to submitIssue"; textSize = 18f })
        val group = RadioGroup(this)
        for (mode in Mode.entries) {
            group.addView(RadioButton(this).apply {
                id = mode.ordinal + 1
                text = mode.label
                isChecked = mode == outbox.mode
                setOnClickListener { outbox.mode = mode }
            })
        }
        root.addView(group)
        root.addView(LinearLayout(this).apply {
            addView(Button(context).apply { text = "Refresh"; setOnClickListener { refresh() } })
            addView(Button(context).apply { text = "Clear"; setOnClickListener { outbox.clear(); refresh() } })
        })
        list = TextView(this).apply { setTextIsSelectable(true) }
        root.addView(list)
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val received = outbox.all()
        list.text = if (received.isEmpty()) "No reports received." else received.reversed().joinToString("\n\n") { r ->
            "reportId: ${r.reportId}\ncreatedAtMs: ${r.createdAtMs}\nrustdeskId: ${r.rustdeskId}\nstatus: ${r.status}\n" +
                "message (${r.message.length} UTF-16 units):\n${r.message}"
        }
    }
}
