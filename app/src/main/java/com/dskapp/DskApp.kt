package com.dskapp

import android.app.Application
import com.dskapp.data.attachment.AttachmentStore
import com.dskapp.data.export.ExportImages
import com.dskapp.data.log.ErrorLog
import com.dskapp.di.ServiceLocator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

class DskApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        // First thing: crashes from here on end up in Settings > 오류 기록.
        ErrorLog.init(this)
        ExportImages.dir = File(filesDir, "library")

        appScope.launch {
            // First launch: give the history one thread so the drawer is never empty.
            runCatching { ServiceLocator.chats(this@DskApp).ensureWelcomeConversation() }
            runCatching { AttachmentStore.cleanCaches(this@DskApp) }
            runCatching { ServiceLocator.usage(this@DskApp).trim() }
            runCatching { ServiceLocator.work(this@DskApp).restore() }
        }
    }
}
