// NEWDAYS: the harness's one screen. Wave 5.9: pick the fake issue provider's answer, see the reports it received
// (reportId, createdAtMs, rustdeskId and the exact text: checklist row 26a). Wave 5.3: call the app's ControlProvider
// (every method, a rotationId field) and see the reply (rows 6, 7, 17, 23). A test tool for the dev build only.
// Licence: AGPL-3.0, as the rest of this repository.
package ca.newdays.fleet.remote.harness

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import java.util.UUID
import java.util.concurrent.Executors

class HarnessActivity : Activity() {
    private lateinit var outbox: FakeOutbox
    private lateinit var list: TextView
    private lateinit var control: ControlClient
    private lateinit var rotationId: EditText
    private lateinit var controlReply: TextView
    private val calls = Executors.newSingleThreadExecutor()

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
        addControlSection(root)
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    // Wave 5.3: the control client (the updater's side of PHASE5 s4.5).
    private fun addControlSection(root: LinearLayout) {
        control = ControlClient(this)
        root.addView(TextView(this).apply {
            text = "\nControlProvider (ca.newdays.fleet.remote.control)"
            textSize = 18f
        })
        rotationId = EditText(this).apply {
            hint = "rotationId [A-Za-z0-9-]{1,64}"
            setText(UUID.randomUUID().toString())
            setSingleLine()
        }
        root.addView(rotationId)
        root.addView(Button(this).apply {
            text = "New rotationId"
            setOnClickListener { rotationId.setText(UUID.randomUUID().toString()) }
        })
        for (method in ControlClient.METHODS) {
            root.addView(Button(this).apply {
                text = method
                isAllCaps = false
                setOnClickListener { callControl(method) }
            })
        }
        controlReply = TextView(this).apply { setTextIsSelectable(true) }
        root.addView(controlReply)
    }

    private fun callControl(method: String) {
        val arg = if (method in ControlClient.ROTATION_METHODS) rotationId.text.toString() else null
        controlReply.text = "$method ..."
        calls.execute {
            val reply = control.call(method, arg)
            runOnUiThread { controlReply.text = "$method${arg?.let { "($it)" } ?: ""}\n$reply" }
        }
    }

    private fun refresh() {
        val received = outbox.all()
        list.text = if (received.isEmpty()) "No reports received." else received.reversed().joinToString("\n\n") { r ->
            "reportId: ${r.reportId}\ncreatedAtMs: ${r.createdAtMs}\nrustdeskId: ${r.rustdeskId}\nstatus: ${r.status}\n" +
                "message (${r.message.length} UTF-16 units):\n${r.message}"
        }
    }
}
