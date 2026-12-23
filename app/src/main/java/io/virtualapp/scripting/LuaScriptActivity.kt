package io.virtualapp.scripting

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import org.luaj.vm2.LuaValue
import org.luaj.vm2.Varargs
import org.luaj.vm2.lib.VarArgFunction
import org.luaj.vm2.lib.jse.JsePlatform
import java.io.File
import java.util.concurrent.Executors

class LuaScriptActivity : ComponentActivity() {
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var scriptEditor: EditText
    private lateinit var logView: TextView
    private lateinit var overlaySwitch: Switch
    private lateinit var labelsSwitch: Switch
    private lateinit var gameOverlaySwitch: Switch
    private val preferences by lazy { getSharedPreferences("lua_script_settings", MODE_PRIVATE) }

    private val requestOverlayPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val granted = Settings.canDrawOverlays(this)
        preferences.edit().putBoolean("game_overlay_enabled", granted).apply()
        gameOverlaySwitch.isChecked = granted
        appendLog(if (granted) "Floating game menu enabled" else "Overlay permission was not granted")
    }

    private val openScript = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalStateException("Unable to read selected file")
                if (bytes.size > 65536) throw IllegalArgumentException("Script exceeds 64 KB")
                scriptEditor.setText(bytes.toString(Charsets.UTF_8))
                appendLog("Loaded script: ${uri.lastPathSegment ?: "file"}")
            } catch (error: Exception) {
                appendLog("Load error: ${error.message}")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 20, 20, 20)
        }
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(content)

        content.addView(TextView(this).apply {
            text = "Lua Script Lab"
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
        })

        content.addView(TextView(this).apply {
            text = "Standalone scripting test. Scripts cannot access Android APIs or game data."
            textSize = 13f
        })

        overlaySwitch = Switch(this).apply {
            text = "Demo overlay enabled"
            isChecked = preferences.getBoolean("demo_overlay", false)
            setOnCheckedChangeListener { _, checked ->
                preferences.edit().putBoolean("demo_overlay", checked).apply()
            }
        }
        labelsSwitch = Switch(this).apply {
            text = "Show demo labels"
            isChecked = preferences.getBoolean("show_labels", true)
            setOnCheckedChangeListener { _, checked ->
                preferences.edit().putBoolean("show_labels", checked).apply()
            }
        }
        gameOverlaySwitch = Switch(this).apply {
            text = "Auto-open floating menu for cloned games"
            isChecked = preferences.getBoolean("game_overlay_enabled", false) && Settings.canDrawOverlays(this@LuaScriptActivity)
            setOnCheckedChangeListener { _, checked ->
                if (checked && !Settings.canDrawOverlays(this@LuaScriptActivity)) {
                    isChecked = false
                    requestOverlayPermission.launch(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                    )
                } else {
                    preferences.edit().putBoolean("game_overlay_enabled", checked).apply()
                }
            }
        }
        content.addView(overlaySwitch)
        content.addView(labelsSwitch)
        content.addView(gameOverlaySwitch)

        scriptEditor = EditText(this).apply {
            minLines = 9
            gravity = android.view.Gravity.TOP
            typeface = Typeface.MONOSPACE
            setText("log(\"VirtuAndroid Lua test started\")\nlog(\"Demo overlay: \" .. tostring(getToggle(\"demo_overlay\")))")
        }
        content.addView(scriptEditor, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 320
        ))

        content.addView(Button(this).apply {
            text = "Save Hill Climb auto-run script"
            setOnClickListener {
                val script = scriptEditor.text.toString()
                if (script.toByteArray(Charsets.UTF_8).size > 65536) {
                    appendLog("Save error: script exceeds 64 KB")
                } else {
                    try {
                        val directory = File(filesDir, "scripts")
                        if (!directory.exists() && !directory.mkdirs()) {
                            throw IllegalStateException("Unable to create scripts directory")
                        }
                        File(directory, "com.fingersoft.hillclimb.lua").writeText(script, Charsets.UTF_8)
                        appendLog("Saved auto-run script for Hill Climb Racing")
                    } catch (error: Exception) {
                        appendLog("Save error: ${error.message}")
                    }
                }
            }
        })

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(Button(this).apply {
            text = "Load"
            setOnClickListener { openScript.launch(arrayOf("text/*", "application/octet-stream")) }
        })
        buttons.addView(Button(this).apply {
            text = "Run"
            setOnClickListener { runScript() }
        })
        buttons.addView(Button(this).apply {
            text = "Clear logs"
            setOnClickListener { logView.text = "" }
        })
        content.addView(buttons)

        content.addView(TextView(this).apply {
            text = "Execution log"
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
        })
        logView = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        content.addView(logView)

        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        setContentView(root)
    }

    private fun runScript() {
        val script = scriptEditor.text.toString()
        if (script.toByteArray(Charsets.UTF_8).size > 65536) {
            appendLog("Error: script exceeds 64 KB")
            return
        }
        appendLog("Running script...")
        executor.execute {
            try {
                val globals = JsePlatform.standardGlobals()
                globals.set("io", LuaValue.NIL)
                globals.set("os", LuaValue.NIL)
                globals.set("package", LuaValue.NIL)
                globals.set("luajava", LuaValue.NIL)
                globals.set("dofile", LuaValue.NIL)
                globals.set("loadfile", LuaValue.NIL)
                globals.set("require", LuaValue.NIL)

                val hook = globals.load("return function() error('instruction limit exceeded') end").call()
                globals.get("debug").get("sethook").call(
                    hook, LuaValue.valueOf(""), LuaValue.valueOf(100000)
                )
                globals.set("debug", LuaValue.NIL)

                globals.set("log", object : VarArgFunction() {
                    override fun invoke(args: Varargs): Varargs {
                        appendLog(args.arg1().tojstring())
                        return LuaValue.NONE
                    }
                })
                globals.set("getToggle", object : VarArgFunction() {
                    override fun invoke(args: Varargs): Varargs {
                        val key = args.arg1().checkjstring()
                        val enabled = when (key) {
                            "demo_overlay" -> preferences.getBoolean("demo_overlay", false)
                            "show_labels" -> preferences.getBoolean("show_labels", true)
                            else -> false
                        }
                        return LuaValue.valueOf(enabled)
                    }
                })
                globals.set("setToggle", object : VarArgFunction() {
                    override fun invoke(args: Varargs): Varargs {
                        val key = args.arg1().checkjstring()
                        if (key != "demo_overlay" && key != "show_labels") {
                            throw IllegalArgumentException("Unknown toggle: $key")
                        }
                        val enabled = args.arg(2).toboolean()
                        preferences.edit().putBoolean(key, enabled).apply()
                        runOnUiThread {
                            if (key == "demo_overlay") overlaySwitch.isChecked = enabled
                            else labelsSwitch.isChecked = enabled
                        }
                        return LuaValue.valueOf(enabled)
                    }
                })
                globals.load(script, "user-script").call()
                appendLog("Execution completed")
            } catch (error: Throwable) {
                appendLog("Script error: ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    private fun appendLog(message: String) {
        runOnUiThread {
            if (::logView.isInitialized) {
                logView.append(message + "\n")
            }
        }
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }
}
