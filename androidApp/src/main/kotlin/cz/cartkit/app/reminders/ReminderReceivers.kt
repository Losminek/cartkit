package cz.cartkit.app.reminders

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == REMINDER_DUE) dispatch(context)
    }
}

class ReminderSystemReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action in systemActions) dispatch(context)
    }

    private companion object {
        val systemActions = setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED)
    }
}

private fun BroadcastReceiver.dispatch(context: Context) {
    val app = context.applicationContext as Application
    val pending = goAsync()
    ReminderRuntime.dispatch(app, pending::finish)
}
