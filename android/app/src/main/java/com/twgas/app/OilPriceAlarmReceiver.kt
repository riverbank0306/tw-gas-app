package com.twgas.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class OilPriceAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        AlarmScheduler.scheduleDaily18(context)

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                checkAndNotify(context, forceTest = false)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val CHANNEL_ID = "oil_price_weekly_channel"
        private const val PREF_NAME = "tw_gas_prefs"
        private const val KEY_LAST_TITLE = "last_notified_news_title"

        fun checkAndNotify(context: Context, forceTest: Boolean): Boolean {
            val data = OilDataFetcher.fetchAllAsJson()
            val news = data.optJSONObject("news") ?: return false
            val title = news.optString("title", "").trim()
            if (title.isBlank()) return false

            val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            val lastTitle = prefs.getString(KEY_LAST_TITLE, "") ?: ""

            if (!forceTest && title == lastTitle) {
                return false
            }

            val n92 = news.optString("next92", "-")
            val n95 = news.optString("next95", "-")
            val n98 = news.optString("next98", "-")
            val nDiesel = news.optString("nextDiesel", "-")

            val detailLine = if (n92 != "-" || n95 != "-") {
                "\n下週參考價：92無鉛 ${n92}元｜95無鉛 ${n95}元｜98無鉛 ${n98}元｜超級柴油 ${nDiesel}元"
            } else {
                "\n點擊開啟 App 查看完整調價與本週對照表。"
            }

            showNotification(
                context = context,
                notifyTitle = if (forceTest) "【測試】下週油價公告通知" else "下週油價最新公告（18:00 推播）",
                notifyBody = "$title$detailLine"
            )

            if (!forceTest) {
                prefs.edit().putString(KEY_LAST_TITLE, title).apply()
            }
            return true
        }

        fun showNotification(context: Context, notifyTitle: String, notifyBody: String) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "每週油價公告通知",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "於油價新聞發布日 18:00 推播下週油價"
            }
            nm.createNotificationChannel(channel)

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val contentPi = PendingIntent.getActivity(
                context,
                1,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(notifyTitle)
                .setContentText(notifyBody)
                .setStyle(NotificationCompat.BigTextStyle().bigText(notifyBody))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(contentPi)
                .build()

            nm.notify(20261800, notification)
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            AlarmScheduler.scheduleDaily18(context)
        }
    }
}
