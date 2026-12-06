package com.rahcare.autoreply

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// কল আসার সময় চেনা ব্যক্তির তথ্যের কার্ড: অন্য অ্যাপের ওপরে ভাসে (অনুমতি থাকলে), নইলে বড় নোটিফিকেশন। কল শেষ হলে সরে যায়।
object CallCard {
    private const val CH = "call_info"
    private const val NID = 7301
    private val main = Handler(Looper.getMainLooper())
    private var view: View? = null
    private var lastId = "" // ব্যক্তি + নম্বর
    private var lastT = 0L

    // একই কলের জন্য দুবার সিস্টেম-সংকেত আসে: ৩০ সেকেন্ডের মধ্যে একই ব্যক্তির জন্য সংখ্যা একবারই বাড়ে
    // phone = যে নম্বরে কল এসেছে (জানা থাকলে); কার্ডে শুধু সেই নম্বরই দেখায়, ব্যক্তির বাকি নম্বর নয়
    fun incoming(c: Context, id: String, via: String, phone: String? = null) {
        val app = c.applicationContext
        main.post {
            try {
                val now = System.currentTimeMillis()
                val key = id + "|" + (phone?.let { ContactsParse.phoneKey(it) } ?: "")
                if (!(key == lastId && now - lastT < 30000L)) {
                    if (phone != null) Contacts.addNumCall(app, id, phone) // আগে, যাতে পুরনো গোনা থেকে শুরু করা যায়
                    Contacts.addCall(app, id)
                }
                lastId = key
                lastT = now
                if (!Store.callInfoOn(app)) return@post // সাইডবারে বন্ধ: কার্ড দেখায় না (গোনা চলে)
                val p = Contacts.byId(app, id) ?: return@post
                show(app, p, via, phone)
            } catch (e: Exception) {
                Store.ev(app, "কল-কার্ড ব্যর্থ: ${e.javaClass.simpleName} ${e.message}")
            }
        }
    }

    fun hide(c: Context) {
        val app = c.applicationContext
        main.post {
            autoHideTask?.let { main.removeCallbacks(it) }
            autoHideTask = null
            try {
                view?.let { v -> app.getSystemService(WindowManager::class.java).removeView(v) }
            } catch (e: Exception) {}
            view = null
            try { app.getSystemService(NotificationManager::class.java).cancel(NID) } catch (e: Exception) {}
        }
    }

    private fun lines(c: Context, p: Person, phone: String?): Triple<String, String, String> {
        val name = if (p.name.isNotBlank()) p.name else (p.aliases.firstOrNull()?.substringAfter("|") ?: "নাম নেই")
        // শুধু যে নম্বরে কল এসেছে সেটা (সংরক্ষিত রূপে); নম্বর জানা না থাকলে (অ্যাপ কলে নাম ধরে মিললে) কোনো নম্বর দেখায় না
        val ph = if (phone == null) "অ্যাপ কল (নম্বর জানা নেই)"
        else (p.phones.firstOrNull { ContactsParse.phoneKey(it) == ContactsParse.phoneKey(phone) } ?: phone)
        val ad = if (p.addr.isBlank()) "ঠিকানা নেই" else p.addr
        return Triple(name, ph, ad)
    }

    private fun stats(c: Context, p: Person, phone: String?): String {
        val lm = Contacts.lastMsg(c, p)
        val t = if (lm > 0) " · শেষ মেসেজ " + SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()).format(Date(lm)) else ""
        val calls = if (phone != null) Contacts.numCalls(c, phone).takeIf { it > 0 } ?: p.calls else p.calls // এই নম্বরের নিজের গোনা
        return "এবারসহ এই নম্বরে ফোন " + calls + " বার · মেসেজ " + Contacts.msgCount(c, p) + " বার" + t
    }

    private fun show(c: Context, p: Person, via: String, phone: String?) {
        val (name, ph, ad) = lines(c, p, phone)
        render(c, name, ph, ad, via + " · " + stats(c, p, phone), 0L)
    }

    // অ্যাপের (WhatsApp, Messenger, Business Suite…) বা অচেনা ফোন-নম্বরের কল: নাম আসে কলের নিজের আইডি/নোটিফিকেশন থেকে,
    // নম্বর জানা গেলে শুধু সেটাই; ব্যক্তি আগে থেকে জমা থাকলে তার ঠিকানা ও গোনাও
    fun incomingApp(c: Context, p: Person?, callerName: String, phone: String?, via: String) {
        val app = c.applicationContext
        main.post {
            try {
                if (phone != null) Contacts.addNumCall(app, p?.id ?: "", phone)
                if (p != null) Contacts.addCall(app, p.id)
                if (!Store.callInfoOn(app)) return@post
                val cur = p?.let { Contacts.byId(app, it.id) }
                val ph = phone ?: "নম্বর জানা নেই"
                val calls = if (phone != null) Contacts.numCalls(app, phone) else 0
                val callTxt = if (phone != null && calls > 0) " · এবারসহ এই নম্বরে ফোন $calls বার" else ""
                if (cur != null) {
                    val ad = if (cur.addr.isBlank()) "ঠিকানা নেই" else cur.addr
                    val lm = Contacts.lastMsg(app, cur)
                    val t = if (lm > 0) " · শেষ মেসেজ " + SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()).format(Date(lm)) else ""
                    render(app, callerName, ph, ad, via + callTxt + " · মেসেজ " + Contacts.msgCount(app, cur) + " বার" + t, 120000L)
                } else {
                    render(app, callerName, ph, null, via + callTxt + " · যোগাযোগে জমা নেই", 120000L)
                }
            } catch (e: Exception) {
                Store.ev(app, "কল-কার্ড ব্যর্থ: ${e.javaClass.simpleName} ${e.message}")
            }
        }
    }

    private var autoHideTask: Runnable? = null
    private fun scheduleHide(c: Context, ms: Long) {
        autoHideTask?.let { main.removeCallbacks(it) }
        autoHideTask = null
        if (ms <= 0L) return
        val app = c.applicationContext
        val t = Runnable { hide(app) }
        autoHideTask = t
        main.postDelayed(t, ms)
    }

    private fun render(c: Context, name: String, ph: String, ad: String?, st: String, autoHideMs: Long) {
        scheduleHide(c, autoHideMs)
        if (Settings.canDrawOverlays(c)) {
            hideViewOnly(c)
            val dm = c.resources.displayMetrics
            fun d(v: Int) = (v * dm.density).toInt()
            val card = LinearLayout(c)
            card.orientation = LinearLayout.VERTICAL
            val bg = GradientDrawable()
            bg.setColor(Color.parseColor("#121A1F"))
            bg.cornerRadius = d(18).toFloat()
            bg.setStroke(d(2), Color.parseColor("#5CC9BC"))
            card.background = bg
            card.setPadding(d(16), d(12), d(16), d(14))
            val top = LinearLayout(c)
            top.orientation = LinearLayout.HORIZONTAL
            top.gravity = Gravity.CENTER_VERTICAL
            fun tv(t: String, sp: Float, col: Int, bold: Boolean = false): TextView {
                val v = TextView(c)
                v.text = t
                v.textSize = sp
                v.setTextColor(col)
                if (bold) v.setTypeface(v.typeface, Typeface.BOLD)
                return v
            }
            top.addView(tv(name, 22f, Color.WHITE, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val x = tv("✕", 20f, Color.parseColor("#8FA3A8"))
            x.setPadding(d(14), d(4), d(2), d(4))
            x.setOnClickListener { hide(c) }
            top.addView(x)
            card.addView(top)
            card.addView(tv("📞 $ph", 16f, Color.parseColor("#5CC9BC"), true), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = d(6) })
            if (ad != null) card.addView(tv("📍 $ad", 16f, Color.parseColor("#EAF2F3")), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = d(4) })
            card.addView(tv(st, 13f, Color.parseColor("#8FA3A8")), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = d(8) })
            val wrap = FrameLayout(c)
            wrap.setPadding(d(10), 0, d(10), 0)
            wrap.addView(card)
            val lp = WindowManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )
            lp.gravity = Gravity.TOP
            lp.y = d(40)
            c.getSystemService(WindowManager::class.java).addView(wrap, lp)
            view = wrap
            return
        }
        // ভেসে ওঠার অনুমতি নেই: বড় নোটিফিকেশন
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "কলের সময় যোগাযোগের তথ্য", NotificationManager.IMPORTANCE_HIGH))
        val body = "📞 $ph" + (if (ad != null) "\n📍 $ad" else "") + "\n$st"
        val n = android.app.Notification.Builder(c, CH)
            .setSmallIcon(android.R.drawable.stat_sys_phone_call)
            .setContentTitle(name)
            .setContentText("📞 $ph")
            .setStyle(android.app.Notification.BigTextStyle().bigText(body))
            .setCategory(android.app.Notification.CATEGORY_CALL)
            .setOnlyAlertOnce(true)
            .build()
        nm.notify(NID, n)
    }

    private fun hideViewOnly(c: Context) {
        try { view?.let { v -> c.getSystemService(WindowManager::class.java).removeView(v) } } catch (e: Exception) {}
        view = null
    }
}
