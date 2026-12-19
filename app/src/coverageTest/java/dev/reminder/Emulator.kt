package dev.reminder

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry

internal object Emulator {
    val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val app get() = instrumentation.targetContext.app
    const val PACKAGE = "dev.reminder.coverage"

    private fun shell(command: String): String {
        val result = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(result).bufferedReader().use { it.readText().trim() }
    }

    fun checkTarget() {
        check(app.packageName == PACKAGE && shell("getprop ro.boot.qemu") == "1") {
            "This suite requires an isolated Android emulator and -Pcoverage"
        }
    }

    fun configure(command: String) {
        checkTarget()
        check(command.contains(PACKAGE))
        shell(command)
    }

    fun allowNotifications() {
        checkTarget()
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(PACKAGE, android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
