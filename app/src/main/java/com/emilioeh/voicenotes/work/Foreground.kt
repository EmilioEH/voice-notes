package com.emilioeh.voicenotes.work

import android.app.Notification
import android.app.Service
import com.emilioeh.voicenotes.diag.CrashReporter

/**
 * Promotes a service to the foreground, trying each allowed type in turn. Android versions and
 * phone makers differ in which types they accept, and a refusal throws, so every attempt is
 * guarded. Returns false if none worked; the service then keeps running as an ordinary one,
 * which is fine while the app is on screen.
 */
object Foreground {
    fun start(service: Service, id: Int, notification: Notification, types: List<Int>): Boolean {
        for (t in types) {
            try {
                service.startForeground(id, notification, t)
                CrashReporter.crumb("${service.javaClass.simpleName} foreground with type $t")
                return true
            } catch (e: Exception) {
                CrashReporter.crumb("${service.javaClass.simpleName} type $t refused: ${e.javaClass.simpleName} ${e.message}")
            }
        }
        return try {
            // Let Android use every type declared in the manifest.
            service.startForeground(id, notification)
            true
        } catch (e: Exception) {
            CrashReporter.crumb("${service.javaClass.simpleName} foreground refused: ${e.javaClass.simpleName} ${e.message}")
            false
        }
    }
}
