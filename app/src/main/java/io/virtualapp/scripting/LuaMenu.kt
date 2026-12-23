package io.virtualapp.scripting

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import org.luaj.vm2.LuaValue
import org.luaj.vm2.Varargs
import org.luaj.vm2.lib.VarArgFunction
import org.luaj.vm2.lib.jse.JsePlatform
import java.io.File
import java.util.concurrent.Executors

object LuaMenu {
    private data class Item(
        val type: String,
        val id: String,
        var text: String,
        val callback: LuaValue = LuaValue.NIL
    )

    private const val TAG = "LuaMenu"
    private const val TARGET_PACKAGE = "com.fingersoft.hillclimb"
    private val items = mutableListOf<Item>()
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var container: LinearLayout? = null
    private var appContext: Context? = null

    fun autoRun(context: Context, packageName: String) {
        if (packageName != TARGET_PACKAGE) return
        if (!context.getSharedPreferences("lua_script_settings", Context.MODE_PRIVATE)
                .getBoolean("game_overlay_enabled", false)) return
        if (!android.provider.Settings.canDrawOverlays(context)) return
        try {
            val file = File(context.filesDir, "scripts/$packageName.lua")
            if (!file.isFile || file.length() > 65536L) return
            run(context.applicationContext, file.readText(Charsets.UTF_8))
        } catch (error: Throwable) {
            Log.e(TAG, "Unable to load auto-run script", error)
        }
    }

    fun run(context: Context, script: String) {
        appContext = context.applicationContext
        synchronized(items) { items.clear() }
        refresh()
        executor.execute {
            try {
                val globals = JsePlatform.standardGlobals()
                listOf("io", "os", "package", "luajava", "dofile", "loadfile", "require").forEach {
                    globals.set(it, LuaValue.NIL)
                }
                val hook = globals.load("return function() error('instruction limit exceeded') end").call()
                globals.get("debug").get("sethook").call(
                    hook, LuaValue.valueOf(""), LuaValue.valueOf(100000)
                )
                globals.set("debug", LuaValue.NIL)

                globals.set("log", object : VarArgFunction() {
                    override fun invoke(args: Varargs): Varargs {
                        Log.i(TAG, args.arg1().tojstring())
                        return LuaValue.NONE
                    }
                })
                globals.set("getToggle", object : VarArgFunction() {
                    override fun invoke(args: Varargs): Varargs {
                        val key = checkedId(args.arg1().checkjstring())
                        return LuaValue.valueOf(preferences().getBoolean(key, false))
                    }
                })
                globals.set("setToggle", object : VarArgFunction() {
                    override fun invoke(args: Varargs): Varargs {
                        val key = checkedId(args.arg1().checkjstring())
                        val value = args.arg(2).toboolean()
                        preferences().edit().putBoolean(key, value).apply()
                        return LuaValue.valueOf(value)
                    }
                })
                globals.set("section", object : VarArgFunction() {
                    override fun invoke(args: Varargs): Varargs {
                        add(Item("section", "", args.arg1().checkjstring()))
                        return LuaValue.NONE
                    }
                })
                globals.set("button", object : VarArgFunction() {
                    override fun invoke(args: Varargs): Varargs {
                        add(Item("button", "", args.arg1().checkjstring(), args.arg(2).checkfunction()))
                        return LuaValue.NONE
                    }
                })
                globals.set("switch", object : VarArgFunction() {
                    override fun invoke(args: Varargs): Varargs {
                        val id = checkedId(args.arg1().checkjstring())
                        val callback = if (args.arg(3).isfunction()) args.arg(3) else LuaValue.NIL
                        add(Item("switch", id, args.arg(2).checkjstring(), callback))
                        return LuaValue.NONE
                    }
                })
                globals.set("label", object : VarArgFunction() {
                    override fun invoke(args: Varargs): Varargs {
                        add(Item("label", checkedId(args.arg1().checkjstring()), args.arg(2).checkjstring()))
                        return LuaValue.NONE
                    }
                })
                globals.set("setLabel", object : VarArgFunction() {
                    override fun invoke(args: Varargs): Varargs {
                        val id = checkedId(args.arg1().checkjstring())
                        val value = args.arg(2).checkjstring()
                        synchronized(items) {
                            items.find { it.type == "label" && it.id == id }?.text = value
                        }
                        refresh()
                        return LuaValue.NONE
                    }
                })

                globals.load(script, "auto-run-script").call()
                refresh()
            } catch (error: Throwable) {
                Log.e(TAG, "Script execution failed", error)
                refresh()
            }
        }
    }

    fun attach(layout: LinearLayout?) {
        container = layout
        refresh()
    }

    fun hasItems(): Boolean = synchronized(items) { items.isNotEmpty() }

    fun clear() {
        synchronized(items) { items.clear() }
        refresh()
    }

    private fun preferences() =
        requireNotNull(appContext).getSharedPreferences("lua_script_settings", Context.MODE_PRIVATE)

    private fun checkedId(value: String): String {
        require(value.matches(Regex("[A-Za-z0-9_.-]{1,64}"))) { "Invalid menu item ID" }
        return value
    }

    private fun add(item: Item) {
        synchronized(items) { items.add(item) }
        refresh()
    }

    private fun invokeCallback(callback: LuaValue, value: LuaValue? = null) {
        if (!callback.isfunction()) return
        executor.execute {
            try {
                if (value == null) callback.call() else callback.call(value)
            } catch (error: Throwable) {
                Log.e(TAG, "Menu callback failed", error)
            }
        }
    }

    private fun refresh() {
        val target = container ?: return
        mainHandler.post {
            if (container !== target) return@post
            val snapshot = synchronized(items) { items.toList() }
            if (snapshot.isEmpty()) return@post
            target.removeAllViews()
            for (item in snapshot) {
                when (item.type) {
                    "section" -> target.addView(TextView(target.context).apply {
                        text = item.text
                        textSize = 14f
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                    })
                    "button" -> target.addView(Button(target.context).apply {
                        text = item.text
                        setOnClickListener { invokeCallback(item.callback) }
                    })
                    "switch" -> target.addView(Switch(target.context).apply {
                        text = item.text
                        isChecked = preferences().getBoolean(item.id, false)
                        setOnCheckedChangeListener { _, checked ->
                            preferences().edit().putBoolean(item.id, checked).apply()
                            invokeCallback(item.callback, LuaValue.valueOf(checked))
                        }
                    })
                    "label" -> target.addView(TextView(target.context).apply {
                        text = item.text
                        textSize = 13f
                    })
                }
            }
        }
    }
}
