package com.omnisync.app

import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
        }

        val title = TextView(this).apply {
            text = "OmniSync Player v0.1"
            textSize = 24f
        }

        val status = TextView(this).apply {
            text = "Modes: TV Sender (Media3 + UDP) | Phone Receiver (Bluetooth Audio)\nNetwork: Local Hotspot / UDP :50005"
            textSize = 15f
        }

        layout.addView(title)
        layout.addView(status)
        setContentView(layout)
    }
}
