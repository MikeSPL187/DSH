package com.dsh.plugin.nativehost

/**
 * Версия ABI нативного SDK. Компаньон APK собирается под определённую версию; она растёт, когда
 * обновление SDK в приложении ломает контракт. Проверка: `apiVersion` компаньона выше — не загружаем (нужно обновление),
 * ниже или равна — работаем с проверкой возможностей.
 */
object NativeAbi {
    /** Минимально поддерживаемая версия ABI (v2: legacy v1 in-process APKs отклоняются как INCOMPATIBLE_V1). */
    const val MIN_SUPPORTED: Int = 2

    /** Версия ABI нативного SDK в приложении (v2: строго IPC Bound Service + DshUiSpec). */
    const val CURRENT: Int = 2
}
