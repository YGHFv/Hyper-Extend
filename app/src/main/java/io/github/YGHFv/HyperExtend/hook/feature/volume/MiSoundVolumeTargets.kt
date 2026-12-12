/* Copyright (C) 2026 YGHFv; SPDX-License-Identifier: AGPL-3.0-or-later */
package io.github.YGHFv.HyperExtend.hook.feature.volume

import java.lang.reflect.Field
import java.lang.reflect.Modifier

/** 经过宿主指令取证的名称映射；联合验证字段与方法签名，不按版本号放行。 */
internal object MiSoundVolumeTargets {
    data class Layout(
        val serviceController: String,
        val postureClass: String,
        val postureMethod: String,
        val adapterPages: String,
        val adapterController: String,
        val holderItem: String,
        val start: String = "B",
        val update: String = "t",
        val addWindow: String = "C",
        val removeWindow: String = "D",
        val persist: String = "w",
        val showBall: String = "z",
        val initCard: String = "m",
        val initBall: String = "n",
        val showCard: String = "y",
        val dismissCard: String = "g",
        val cleanupCard: String = "p",
    )

    val current = Layout("e", "z.m", "m", "e", "g", "e")
    val os3 = Layout("d", "H.j", "j", "d", "f", "d")
    val updated = current.copy(start = "C", update = "u", addWindow = "D", removeWindow = "E",
        persist = "x", showBall = "A", initCard = "n", initBall = "o", showCard = "z",
        dismissCard = "h", cleanupCard = "q")

    fun resolve(service: Class<*>, controller: Class<*>): Pair<Layout, Field> {
        val candidates = listOf(current, os3, updated).mapNotNull { layout ->
            runCatching { service.getDeclaredField(layout.serviceController) }.getOrNull()
                ?.takeIf { it.type == controller && !Modifier.isStatic(it.modifiers) }
                ?.takeIf {
                    // 新宿主的 B(ImageView) 已是图标动画，不能继续当作 B() 启动入口。
                    runCatching { controller.getDeclaredMethod(layout.start) }.getOrNull()?.let { method ->
                        method.returnType == Void.TYPE && !Modifier.isStatic(method.modifiers)
                    } == true && runCatching {
                        controller.getDeclaredMethod(layout.persist, String::class.java, Float::class.javaPrimitiveType)
                    }.getOrNull()?.returnType == Void.TYPE
                }
                ?.let { layout to it }
        }
        require(candidates.size == 1) { "音质音效服务控制器结构不唯一或不匹配" }
        return candidates.single().also { it.second.isAccessible = true }
    }
}
