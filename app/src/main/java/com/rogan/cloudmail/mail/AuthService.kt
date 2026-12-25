package com.rogan.cloudmail.mail

import android.app.Service
import android.content.Intent
import android.os.IBinder

/** 承接系统账户框架的 Service（AndroidManifest 里已挂 AccountAuthenticator 过滤器） */
class AuthService : Service() {
    private val authenticator by lazy { YyAuthenticator(this) }

    override fun onCreate() {
        super.onCreate()
        authenticator
    }

    override fun onBind(intent: Intent?): IBinder =
        authenticator.iBinder

    override fun onUnbind(intent: Intent?): Boolean = super.onUnbind(intent)
}
