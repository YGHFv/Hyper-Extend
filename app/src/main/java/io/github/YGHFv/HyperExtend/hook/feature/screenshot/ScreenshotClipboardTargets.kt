/* Copyright (C) 2026 YGHFv; SPDX-License-Identifier: AGPL-3.0-or-later */
package io.github.YGHFv.HyperExtend.hook.feature.screenshot

import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** 只接受已取证的复制禁用判断，避免把同名无参方法当成剪贴板门禁。 */
internal object ScreenshotClipboardTargets {
    fun resolve(util: Class<*>, context: Class<*>): Method? = util.declaredMethods.singleOrNull {
        it.name in setOf("o", "p") && Modifier.isStatic(it.modifiers) &&
            it.returnType == Boolean::class.javaPrimitiveType &&
            it.parameterTypes.contentEquals(arrayOf(context))
    }
}
