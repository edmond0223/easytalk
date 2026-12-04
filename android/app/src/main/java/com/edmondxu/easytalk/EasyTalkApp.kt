package com.edmondxu.easytalk

import android.app.Application

class EasyTalkApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        Langs.load(this)
        Speaker.init(this)
        MeetingStore.init(this)
        Session.init(this)
        PlanStore.init(this)
    }
}
