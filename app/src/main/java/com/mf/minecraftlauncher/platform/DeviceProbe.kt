package com.mf.minecraftlauncher.platform

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.Process
import com.mf.minecraftlauncher.core.DeviceInfo
import java.util.Locale
import java.util.TimeZone

/** Reads facts about this phone from Android. */
object DeviceProbe {
    fun info(): DeviceInfo {
        val locale = Locale.getDefault()
        return DeviceInfo(
            androidRelease = Build.VERSION.RELEASE ?: "",
            is64Bit = Process.is64Bit(),
            language = locale.language ?: "en",
            country = locale.country ?: "",
            timezone = TimeZone.getDefault().id,
            socName = socName(),
            processors = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        )
    }

    private fun socName(): String {
        if (Build.VERSION.SDK_INT >= 31) {
            val model = Build.SOC_MODEL
            if (!model.isNullOrBlank() && model != Build.UNKNOWN) return model
        }
        return Build.HARDWARE ?: "unknown"
    }

    /** The phone's total memory in megabytes (what Android reports, which is a little less than the chip's size). */
    fun totalRamMb(context: Context): Int {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        return (info.totalMem / (1024L * 1024L)).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
    }

    /** The DNS servers of the network the phone is using, as text; empty when there is no network or Android does not say. */
    fun dnsServers(context: Context): List<String> = try {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = manager.activeNetwork
        val properties = if (network == null) null else manager.getLinkProperties(network)
        properties?.dnsServers?.mapNotNull { it.hostAddress } ?: emptyList()
    } catch (e: SecurityException) {
        emptyList()
    }
}
