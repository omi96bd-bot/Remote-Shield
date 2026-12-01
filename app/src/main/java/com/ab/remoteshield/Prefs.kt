package com.ab.remoteshield

import android.content.Context
import kotlin.random.Random

object Prefs {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("p", Context.MODE_PRIVATE)

    fun pin(ctx: Context): String {
        var p = sp(ctx).getString("pin", null)
        if (p == null) {
            p = Random.nextInt(100000, 999999).toString()
            sp(ctx).edit().putString("pin", p).apply()
        }
        return p
    }
    fun resetPin(ctx: Context) { sp(ctx).edit().remove("pin").apply() }
    fun get(ctx: Context, k: String): String = sp(ctx).getString(k, "") ?: ""
    fun set(ctx: Context, k: String, v: String) { sp(ctx).edit().putString(k, v.trim()).apply() }
}
