package com.vtoxi.streamqube

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton

/** Wi-Fi transfer: open the shown address in a computer's browser to download and upload files. */
class TransferActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // the server lives in the app, so the screen stays on while transferring
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val pad = (24 * resources.displayMetrics.density).toInt()
        val toolbar = MaterialToolbar(this).apply {
            title = "Wi-Fi transfer"
            setNavigationIcon(R.drawable.ic_back)
            navigationContentDescription = "Back"
            setNavigationOnClickListener { finish() }
        }
        LanServer.transferOn = true
        val address = LanServer.transferAddress(this)
        val big = TextView(this).apply {
            text = address ?: "Connect to Wi-Fi first"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTextIsSelectable(true)
            gravity = Gravity.CENTER
            setPadding(0, pad, 0, pad / 2)
        }
        val help = TextView(this).apply {
            gravity = Gravity.CENTER
            text = if (address == null) "The computer and the phone need to be on the same Wi-Fi network." else
                "On a computer on the same Wi-Fi, open this address in a browser. You can download any file " +
                    "from the phone and upload files to it. Keep this screen open while transferring." +
                    if (Storage.hasAccess(this@TransferActivity)) "" else "\n\nWithout access to all files, only Download/StreamQube is shared."
        }
        val copy = MaterialButton(this).apply {
            text = "Copy address"
            isEnabled = address != null
            setOnClickListener {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("address", address))
                Toast.makeText(this@TransferActivity, "Copied", Toast.LENGTH_SHORT).show()
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(toolbar)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, 0, pad, pad)
                addView(big)
                addView(help)
                addView(copy, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = pad })
            })
        })
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
            LanServer.transferOn = false
            LanServer.stopIfIdle()
        }
    }
}
