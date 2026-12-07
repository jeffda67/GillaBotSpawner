package com.sans.gillabot

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Gilla Bot Spawner — one screen, no libraries.
 *
 * Injects the bot script into the running Gilla game with frida-inject
 * (root). The game APK is never touched.
 *
 * v1 is RECON: the script reads the live Photon state out of the game
 * (which Photon assemblies/classes exist, connected or not, current
 * room, player count) and logs it. The real bot-spawn logic (v2) is
 * written against what v1 finds, plus the APK dump.
 */
class MainActivity : Activity() {

    private lateinit var rootStatus: TextView
    private lateinit var packageEdit: EditText
    private lateinit var roomEdit: EditText
    private lateinit var countEdit: EditText
    private lateinit var prefixEdit: EditText
    private lateinit var spawnButton: Button
    private lateinit var logView: TextView
    private lateinit var scrollView: ScrollView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        checkRoot()
    }

    // ---------- UI ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val pad = dp(16)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        root.addView(TextView(this).apply {
            text = "Gilla Bot Spawner"
            textSize = 26f
            setPadding(0, 0, 0, dp(4))
        })
        root.addView(TextView(this).apply {
            text = "v1 RECON — reads the live Photon state out of Gilla so the real spawner can be built for it. Bots spawn in v2."
            setPadding(0, 0, 0, dp(12))
        })

        rootStatus = TextView(this).apply {
            text = "Root: checking..."
            textSize = 16f
            setPadding(0, 0, 0, dp(12))
        }
        root.addView(rootStatus)

        root.addView(TextView(this).apply { text = "Game package" })
        packageEdit = EditText(this).apply {
            hint = "tap DETECT GAME"
            setSingleLine(true)
        }
        root.addView(packageEdit, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val detectButton = Button(this).apply {
            text = "DETECT GAME"
            setOnClickListener { onDetect() }
        }
        root.addView(detectButton)

        root.addView(TextView(this).apply { text = "Room code (blank = the room already open)" })
        roomEdit = EditText(this).apply { setSingleLine(true) }
        root.addView(roomEdit, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(TextView(this).apply { text = "Bot count" })
        countEdit = EditText(this).apply {
            setText("3")
            setSingleLine(true)
        }
        root.addView(countEdit, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(TextView(this).apply { text = "Bot name prefix" })
        prefixEdit = EditText(this).apply {
            setText("Bot")
            setSingleLine(true)
        }
        root.addView(prefixEdit, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        spawnButton = Button(this).apply {
            text = "SPAWN BOTS"
            textSize = 22f
            gravity = Gravity.CENTER
            setOnClickListener { onSpawn() }
        }
        val spawnParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        spawnParams.topMargin = dp(12)
        spawnParams.bottomMargin = dp(12)
        root.addView(spawnButton, spawnParams)

        val stopButton = Button(this).apply {
            text = "STOP BOTS"
            textSize = 18f
            gravity = Gravity.CENTER
            setOnClickListener {
                Thread { Injector.stopBots { log(it) } }.start()
            }
        }
        root.addView(stopButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val verifyButton = Button(this).apply {
            text = "VERIFY"
            textSize = 18f
            gravity = Gravity.CENTER
            setOnClickListener { onVerify() }
        }
        val verifyParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        verifyParams.topMargin = dp(12)
        root.addView(verifyButton, verifyParams)

        root.addView(TextView(this).apply { text = "Log" })
        logView = TextView(this).apply {
            textSize = 13f
            setTextIsSelectable(true)
        }
        root.addView(logView)

        scrollView = ScrollView(this).apply { addView(root) }
        setContentView(scrollView)
    }

    // ---------- Log ----------

    private fun log(msg: String) {
        runOnUiThread {
            logView.append(msg + "\n")
            scrollView.post { scrollView.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    // ---------- Root ----------

    private fun checkRoot() {
        Thread {
            val (code, out) = Injector.runSu("id")
            runOnUiThread {
                rootStatus.text = if (code == 0 && out.contains("uid=0")) {
                    "Root: OK"
                } else {
                    "Root: not available — the spawner needs root"
                }
            }
        }.start()
    }

    // ---------- Actions ----------

    private fun pkg(): String {
        val p = packageEdit.text.toString().trim()
        if (p.isEmpty()) log("Tap DETECT GAME first — no package set")
        return p
    }

    private fun onDetect() {
        Thread {
            val found = Injector.detectGamePackage()
            runOnUiThread {
                if (found != null) {
                    packageEdit.setText(found)
                    log("Game detected: $found")
                } else {
                    log("No Gilla package found — is Gilla installed?")
                }
            }
        }.start()
    }

    private fun onSpawn() {
        val pkg = pkg()
        if (pkg.isEmpty()) return
        val count = countEdit.text.toString().trim().toIntOrNull() ?: 3
        val prefix = prefixEdit.text.toString().trim().ifEmpty { "Bot" }
        val room = roomEdit.text.toString().trim()
        spawnButton.isEnabled = false
        Thread {
            try {
                val template = assets.open("gilla-bots.js").bufferedReader().readText()
                val script = template
                    .replace("__BOT_COUNT__", count.toString())
                    .replace("__BOT_PREFIX__", prefix.replace("'", ""))
                    .replace("__ROOM__", room.replace("'", ""))
                Injector.inject(this, pkg, script) { log(it) }
                Injector.verify(pkg) { log(it) }
            } catch (e: Throwable) {
                log("Spawn failed: $e")
            } finally {
                runOnUiThread { spawnButton.isEnabled = true }
            }
        }.start()
    }

    private fun onVerify() {
        val pkg = pkg()
        if (pkg.isEmpty()) return
        Thread {
            try {
                Injector.verify(pkg) { log(it) }
            } catch (e: Throwable) {
                log("Verify failed: $e")
            }
        }.start()
    }
}
