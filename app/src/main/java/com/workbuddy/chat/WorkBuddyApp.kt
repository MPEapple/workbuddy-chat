package com.workbuddy.chat

import android.app.Application
import com.tencent.mmkv.MMKV

class WorkBuddyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // MMKV 需要一次全局初始化，之后各处直接用 mmkvWithID
        MMKV.initialize(this)
    }
}
