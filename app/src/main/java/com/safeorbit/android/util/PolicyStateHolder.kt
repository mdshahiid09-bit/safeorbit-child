package com.safeorbit.android.util

data class AppRule(
    val packageName: String = "",
    val appName: String = "",
    val blocked: Boolean = false,
    val dailyLimitMinutes: Int = 0,
    val usedTodayMinutes: Int = 0
)

object PolicyStateHolder {
    @Volatile
    var kioskFreezeActive: Boolean = false

    @Volatile
    var kioskMessage: String = "Device is locked by your Parent. Complete your tasks to unlock."

    @Volatile
    var appRules: Map<String, AppRule> = emptyMap()

    @Volatile
    var scheduleEnabled: Boolean = false

    @Volatile
    var scheduleStartMinutes: Int = 22 * 60

    @Volatile
    var scheduleEndMinutes: Int = 7 * 60

    @Volatile
    var notificationMirrorEnabled: Boolean = false

    @Volatile
    var antiTamperEnabled: Boolean = true

    @Volatile
    var airplaneAntiTamperEnabled: Boolean = false

    fun isPackageBlockedNow(packageName: String): Pair<Boolean, String> {
        if (packageName == "com.safeorbit.android" || packageName.contains("launcher") || packageName.contains("systemui")) {
            return Pair(false, "")
        }
        val rule = appRules[packageName]
        if (rule != null) {
            if (rule.blocked) {
                return Pair(true, "${rule.appName} is blocked by your Parent.")
            }
            if (rule.dailyLimitMinutes > 0 && rule.usedTodayMinutes >= rule.dailyLimitMinutes) {
                return Pair(true, "Daily limit (${rule.dailyLimitMinutes}m) reached for ${rule.appName}.")
            }
        }
        if (scheduleEnabled && isWithinSchedule()) {
            return Pair(true, "Study / Bedtime schedule is active right now.")
        }
        return Pair(false, "")
    }

    private fun isWithinSchedule(): Boolean {
        val cal = java.util.Calendar.getInstance()
        val nowMins = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
        return if (scheduleStartMinutes <= scheduleEndMinutes) {
            nowMins in scheduleStartMinutes..scheduleEndMinutes
        } else {
            nowMins >= scheduleStartMinutes || nowMins <= scheduleEndMinutes
        }
    }
}
