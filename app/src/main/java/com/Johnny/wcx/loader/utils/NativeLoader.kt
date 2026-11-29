package com.Johnny.wcx.loader.utils

import android.content.Context
import com.tencent.mmkv.MMKV
import com.Johnny.wcx.preferences.WePrefs
import com.Johnny.wcx.utils.fs.createDirsSafe
import kotlin.io.path.div
import kotlin.io.path.exists

object NativeLoader {

    @Volatile
    private var dexKitLoaded = false

    @Volatile
    private var wekitNativeLoaded = false

    fun ensureDexKitLoaded() {
        if (dexKitLoaded) return
        synchronized(this) {
            if (dexKitLoaded) return
            System.loadLibrary("dexkit")
            dexKitLoaded = true
        }
    }

    fun ensureWekitNativeLoaded() {
        if (wekitNativeLoaded) return
        synchronized(this) {
            if (wekitNativeLoaded) return
            System.loadLibrary("wekit_native")
            wekitNativeLoaded = true
        }
    }

    fun init(hostCtx: Context, loadWekitNative: Boolean = true) {
        if (loadWekitNative) {
            ensureWekitNativeLoaded()
        }

        val mmkvDir = hostCtx.filesDir.toPath() / "mmkv"
        if (!mmkvDir.exists()) {
            mmkvDir.createDirsSafe()
        }

        MMKV.initialize(hostCtx, mmkvDir.toString())

        MMKV.mmkvWithID(WePrefs.PREFS_NAME, MMKV.MULTI_PROCESS_MODE)
    }
}
