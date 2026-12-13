package com.sosbeacon.evai

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.core.app.NotificationCompat
import org.json.JSONObject

/** SEND LATER on the phone: a WhatsApp message, email or SMS that waits for its time, even when the computer is off. */
class SendLaterReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pr = goAsync()                               // sending (SMS, or email through Gmail) needs a moment and may use the network
        val id = intent.getIntExtra("id", 0)
        Thread { try { SendLater.fire(context.applicationContext, id) } finally { pr.finish() } }.start()
    }
}

/** Opens over the lock screen at the scheduled time, runs the send, and closes itself. */
class SendLaterActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        SendLater.run(applicationContext, intent.getIntExtra("id", 0))
        finish()
    }
}

object SendLater {
    private const val CH = "evai_send_later"

    private fun pending(c: Context, id: Int, flags: Int = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) =
        PendingIntent.getBroadcast(c, 700_000 + id % 200_000, Intent(c, SendLaterReceiver::class.java).putExtra("id", id), flags)

    private fun arm(c: Context, id: Int, at: Long) {
        val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(c, id))
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(c, id))
    }

    fun schedule(c: Context, at: Long, kind: String, to: String, subject: String, body: String): Int {
        val id = (System.currentTimeMillis() % 1_000_000).toInt()
        Store.addSend(Store.Send(id, at, kind, to, subject, body))
        arm(c, id, at)
        return id
    }

    fun cancel(c: Context, id: Int) {
        (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pending(c, id))
        Store.removeSend(id)
    }

    /** After a restart: put the waiting messages back on the alarm clock. A message whose time passed while the phone was off goes out now. */
    fun restoreAll(c: Context) {
        val now = System.currentTimeMillis()
        for (x in Store.sends()) arm(c, x.id, if (x.at <= now) now + 5000 else x.at)
    }

    /** The alarm went off. SMS can be sent quietly; WhatsApp and email need their app on the screen, so a notification opens it. */
    fun fire(c: Context, id: Int) {
        val x = Store.sends().firstOrNull { it.id == id } ?: return
        if (x.kind == "sms" || (x.kind == "email" && Google.signedIn())) { run(c, id); return }   // SMS, and email once signed in with Google, go out without opening anything
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CH, "Scheduled messages", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(c, id, Intent(c, SendLaterActivity::class.java).putExtra("id", id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(c, CH)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle("EV AI: time to send")
            .setContentText("${x.kind} to ${x.to}: ${x.body.take(60)}")
            .setContentIntent(open).setFullScreenIntent(open, true).setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_ALARM).build()
        try { nm.notify(id, n) } catch (_: SecurityException) { }
    }

    fun run(c: Context, id: Int): String {
        val x = Store.sends().firstOrNull { it.id == id } ?: return "That message is no longer scheduled."
        Store.removeSend(id)
        (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(id)
        val a = JSONObject()
        return when (x.kind) {
            "whatsapp" -> Tools.runApproved("send_whatsapp_message", a.put("to", x.to).put("message", x.body))
            "email" -> Tools.runApproved("send_email", a.put("to", x.to).put("subject", x.subject.ifBlank { "(no subject)" }).put("body", x.body))
            else -> Tools.runApproved("send_sms", a.put("to", x.to).put("message", x.body))
        }
    }
}
