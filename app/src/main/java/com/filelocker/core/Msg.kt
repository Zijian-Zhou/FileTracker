package com.filelocker.core

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/** In-app language: 0 = follow system, 1 = Chinese, 2 = English. */
object Lang {
    fun wrap(base: Context): Context {
        val loc = when (Prefs.language(base)) {
            1 -> Locale.SIMPLIFIED_CHINESE
            2 -> Locale.ENGLISH
            else -> return base
        }
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(loc)
        return base.createConfigurationContext(cfg)
    }
}

/**
 * Notes, errors and results are stored / passed around as language-neutral codes
 * ("CODE" or "CODE|argument") and only turned into text when shown, so switching language
 * also translates old records.
 */
object Msg {
    fun text(ctx: Context, raw: String?): String {
        if (raw == null) return ""
        val code = raw.substringBefore('|')
        val arg = if (raw.contains('|')) raw.substringAfter('|') else null
        if (code.isEmpty() || !code.all { it.isUpperCase() || it == '_' }) return raw
        val c = Lang.wrap(ctx)
        val id = c.resources.getIdentifier(code.lowercase(), "string", c.packageName)
        if (id == 0) return raw
        return if (arg == null) c.getString(id) else c.getString(id, text(ctx, arg))
    }

    fun code(code: String, arg: Any? = null) = if (arg == null) code else "$code|$arg"
}
