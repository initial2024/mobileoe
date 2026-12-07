package app.mobilemoe.chat.engine

import android.app.ActivityManager
import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.StatFs
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** The only Android APIs exposed to the read-only inspection workflow. */
internal object AndroidInspection {
    fun read(context: Context, scope: LocalInspection.Scope, modelName: String?, toolsEnabled: Boolean, pythonInstalled: Boolean): LocalInspection.Snapshot {
        val readings = when (scope) {
            LocalInspection.Scope.BATTERY -> {
                val battery = context.getSystemService(BatteryManager::class.java)
                val percent = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
                mapOf("battery_percent" to LocalInspection.Reading("剩余电量", percent, "%"))
            }
            LocalInspection.Scope.MEMORY -> {
                val manager = context.getSystemService(ActivityManager::class.java)
                val memory = manager?.let { service -> ActivityManager.MemoryInfo().also(service::getMemoryInfo) }
                mapOf(
                    "memory_available_mib" to LocalInspection.Reading("系统可用内存", memory?.availMem?.div(MIB), "MiB"),
                    "memory_total_mib" to LocalInspection.Reading("系统总内存", memory?.totalMem?.div(MIB), "MiB")
                )
            }
            LocalInspection.Scope.STORAGE -> {
                val stats = StatFs(context.filesDir.absolutePath)
                mapOf(
                    "storage_available_mib" to LocalInspection.Reading("当前可用", stats.availableBytes / MIB, "MiB"),
                    "storage_total_mib" to LocalInspection.Reading("此分区总量", stats.totalBytes / MIB, "MiB")
                )
            }
            LocalInspection.Scope.DEVICE -> mapOf(
                "device_model" to LocalInspection.Reading("手机型号", Build.MODEL),
                "android_version" to LocalInspection.Reading("Android 版本", Build.VERSION.RELEASE),
                "android_api_level" to LocalInspection.Reading("API 级别", Build.VERSION.SDK_INT),
                "device_abi" to LocalInspection.Reading("首选 ABI", Build.SUPPORTED_ABIS.firstOrNull())
            )
            LocalInspection.Scope.MODEL -> mapOf(
                "selected_model" to LocalInspection.Reading("已选本地模型", modelName)
            )
            LocalInspection.Scope.TOOLS -> mapOf(
                "chat_calculator_enabled" to LocalInspection.Reading("聊天中的计算和换算", toolsEnabled),
                "python_installed" to LocalInspection.Reading("Python 运行时已安装", pythonInstalled),
                "local_tool_names" to LocalInspection.Reading("本机能力", "时钟、电池、内存、存储、计算器、JavaScript、SQL、附件文字提取")
            )
            LocalInspection.Scope.TIME -> {
                val now = ZonedDateTime.now()
                mapOf(
                    "local_time" to LocalInspection.Reading("手机系统时间", now.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)),
                    "timezone" to LocalInspection.Reading("时区", now.zone.id)
                )
            }
        }
        return LocalInspection.Snapshot(scope, readings)
    }

    private const val MIB = 1024L * 1024L
}
