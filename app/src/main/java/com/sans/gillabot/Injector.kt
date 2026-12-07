package com.sans.gillabot

import android.content.Context
import java.io.File
import java.io.FileOutputStream

/**
 * Shared injector: stages the bundled frida-inject + the generated bot
 * script, injects them into the running Gilla game as root, and verifies.
 *
 * The game APK is NEVER touched — the original signature stays intact.
 *
 * v1 is RECON: the script reads the live Photon state out of the game
 * (which Photon assemblies/classes exist, connected or not, current
 * room, player count) and logs it. The real bot-spawn logic (v2) is
 * written against what v1 finds, plus the APK dump.
 */
object Injector {

    const val TMP = "/data/local/tmp"
    const val INJECT_LOG = "$TMP/gilla-inject.log"
    const val SCRIPT_NAME = "gilla-bots.js"

    /** Runs one command as root, returns (exitCode, combined output). */
    fun runSu(cmd: String): Pair<Int, String> {
        return try {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
            val out = p.inputStream.bufferedReader().readText() +
                p.errorStream.bufferedReader().readText()
            val code = p.waitFor()
            Pair(code, out)
        } catch (e: Exception) {
            Pair(-1, e.toString())
        }
    }

    /** Finds the Gilla package: first installed package matching "gilla". */
    fun detectGamePackage(): String? {
        val (_, out) = runSu("pm list packages | grep -i gilla")
        val line = out.lines().firstOrNull { it.startsWith("package:") } ?: return null
        return line.removePrefix("package:").trim().ifEmpty { null }
    }

    fun findPid(pkg: String): String? {
        val (code, out) = runSu("pidof $pkg")
        if (code != 0) return null
        val pid = out.trim().split("\\s+".toRegex()).firstOrNull().orEmpty()
        return if (pid.isNotEmpty() && pid.all { it.isDigit() }) pid else null
    }

    /** Launches any app by package (monkey works without knowing the activity). */
    fun launchGame(pkg: String): String? {
        runSu("monkey -p $pkg -c android.intent.category.LAUNCHER 1")
        repeat(10) {
            Thread.sleep(2000)
            findPid(pkg)?.let { return it }
        }
        return null
    }

    /** Logs the installed game version (no gate — no known-good version yet). */
    fun detectGame(ctx: Context, pkg: String, log: (String) -> Unit) {
        try {
            @Suppress("DEPRECATION")
            val info = ctx.packageManager.getPackageInfo(pkg, 0)
            log("Game detected: $pkg ${info.versionName ?: "?"} (versionCode ${info.versionCode})")
        } catch (e: Exception) {
            log("Game not installed? ($e)")
        }
    }

    /** Detects libil2cpp.so mapped inside the running game process. */
    fun detectLibrary(pid: String, log: (String) -> Unit) {
        val (_, out) = runSu("grep libil2cpp.so /proc/$pid/maps | head -2")
        if (out.isBlank()) {
            log("Library not detected: libil2cpp.so is not mapped in the game yet — launch the game first")
        } else {
            log("Library detected:\n" + out.trim())
        }
    }

    /**
     * Injects the generated bot script into the game. Launches the game
     * first if it is not running.
     */
    fun inject(ctx: Context, pkg: String, scriptText: String, log: (String) -> Unit): Boolean {
        log("== Gilla Bot Spawner (v1 RECON) ==")
        detectGame(ctx, pkg, log)

        // 1. Stage frida-inject + the generated script from assets/cache.
        val cacheInject = File(ctx.cacheDir, "frida-inject")
        val cacheJs = File(ctx.cacheDir, SCRIPT_NAME)
        try {
            ctx.assets.open("frida-inject").use { input ->
                FileOutputStream(cacheInject).use { output -> input.copyTo(output) }
            }
            FileOutputStream(cacheJs).use { it.write(scriptText.toByteArray(Charsets.UTF_8)) }
        } catch (e: Exception) {
            log("Missing bundled files in app assets: $e")
            return false
        }
        log("Staged frida-inject (${cacheInject.length()} bytes) + $SCRIPT_NAME")

        // 2. Copy them to /data/local/tmp as root.
        val (cpCode, cpOut) = runSu(
            "cp '${cacheInject.absolutePath}' $TMP/frida-inject && " +
                "cp '${cacheJs.absolutePath}' $TMP/$SCRIPT_NAME && " +
                "chmod 755 $TMP/frida-inject && chmod 644 $TMP/$SCRIPT_NAME && echo COPIED"
        )
        if (cpCode != 0 || !cpOut.contains("COPIED")) {
            log("Copy to $TMP failed: $cpOut")
            return false
        }

        // 3. Find the game PID, launching it if needed.
        var pid = findPid(pkg)
        if (pid == null) {
            log("Game isn't running — launching it...")
            pid = launchGame(pkg)
            if (pid == null) {
                log("Game did not start — launch Gilla yourself, then tap SPAWN")
                return false
            }
        }
        log("Game PID: $pid")
        detectLibrary(pid, log)

        // 4. Inject, detached — frida-inject stays attached in the
        // background; its output goes to gilla-inject.log.
        runSu("pkill -f 'frida-inject.*$SCRIPT_NAME'; nohup $TMP/frida-inject -p $pid -s $TMP/$SCRIPT_NAME > $INJECT_LOG 2>&1 &")
        Thread.sleep(5000)
        val (_, injectLog) = runSu("tail -5 $INJECT_LOG")
        if (injectLog.isNotBlank()) log(injectLog.trim()) else log("(no output from frida-inject yet)")
        return true
    }

    fun stopBots(log: (String) -> Unit) {
        runSu("pkill -f frida-inject")
        log("Bot injector stopped")
    }

    /**
     * One verdict line: frida-inject alive + [GILLA] recon lines flowing.
     */
    fun verify(pkg: String, log: (String) -> Unit) {
        val pid = findPid(pkg)
        if (pid == null) {
            log("VERDICT: Game isn't running")
            return
        }
        val (_, pgrepOut) = runSu("pgrep -f frida-inject")
        if (pgrepOut.trim().isEmpty()) {
            log("VERDICT: NOT LIVE — frida-inject is not running, tap SPAWN BOTS")
            return
        }
        val (_, tail) = runSu("grep '\\[GILLA\\]' $INJECT_LOG | tail -5")
        if (tail.isNotBlank()) log(tail.trim())
        val (_, recon) = runSu("grep -m1 'RECON:' $INJECT_LOG")
        if (recon.contains("RECON:")) {
            log("VERDICT: RECON LIVE — Photon state is being read. Join a room and tap VERIFY again to see the room line.")
        } else if (tail.contains("[GILLA]")) {
            log("VERDICT: LOADED — script is running, waiting on the game to load Photon. Wait 30s and tap VERIFY again.")
        } else {
            log("VERDICT: LOADED BUT NOT RUNNING — injector is in the game but no script output yet. Wait 30s and tap VERIFY again.")
        }
    }
}
