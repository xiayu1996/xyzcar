package com.ryan.xyzcar.probe

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 固定的语音接收入口。小迪可能靠它来发现音乐应用，只在运行时登记的收不到 */
class VoiceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = BydVoice.onBroadcast(context.applicationContext, intent, fixed = true)
}
