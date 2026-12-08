package com.remoteview.lite

import android.content.Context

data class TrustedDevice(val address: String, val label: String)

/** Small local settings store. Trusted devices are kept only on this phone. */
object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("remoteview", Context.MODE_PRIVATE)

    fun address(c: Context): String? = sp(c).getString("address", null)
    fun setAddress(c: Context, a: String) = sp(c).edit().putString("address", a).apply()

    /** Allow trusted devices to connect without the in-app Accept step. */
    fun unattended(c: Context): Boolean = sp(c).getBoolean("unattended", false)
    fun setUnattended(c: Context, on: Boolean) = sp(c).edit().putBoolean("unattended", on).apply()

    /** Keep listening for requests in the background. */
    fun standby(c: Context): Boolean = sp(c).getBoolean("standby", true)
    fun setStandby(c: Context, on: Boolean) = sp(c).edit().putBoolean("standby", on).apply()

    fun trusted(c: Context): List<TrustedDevice> =
        (sp(c).getStringSet("trusted", emptySet()) ?: emptySet())
            .map { val p = it.split("|", limit = 2); TrustedDevice(p[0], p.getOrElse(1) { "" }) }
            .sortedBy { it.label.ifBlank { it.address } }

    fun isTrusted(c: Context, address: String) = trusted(c).any { it.address == address }

    fun addTrusted(c: Context, address: String, label: String) {
        val set = trusted(c).filter { it.address != address }
            .map { "${it.address}|${it.label}" }.toMutableSet()
        set += "$address|${label.replace("|", " ").trim()}"
        sp(c).edit().putStringSet("trusted", set).apply()
    }

    fun removeTrusted(c: Context, address: String) {
        val set = trusted(c).filter { it.address != address }
            .map { "${it.address}|${it.label}" }.toSet()
        sp(c).edit().putStringSet("trusted", set).apply()
    }
}
