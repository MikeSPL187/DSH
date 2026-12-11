package com.dsh.plugin.nativehost

/**
 * Версия ABI нативного SDK. Компаньон APK собирается под определённую версию; она растёт, когда
 * обновление SDK в приложении ломает контракт. Проверка: `apiVersion` компаньона выше — не загружаем (нужно обновление),
 * ниже или равна — работаем с проверкой возможностей.
 */
object NativeAbi {
    /** Версия ABI нативного SDK в приложении (v2: строго IPC Bound Service + DshUiSpec). */
    const val CURRENT: Int = 2
}
