/* Copyright (C) 2026 YGHFv; SPDX-License-Identifier: AGPL-3.0-or-later */
package io.github.YGHFv.HyperExtend.hook.feature.volume

import java.lang.reflect.Field
import java.lang.reflect.Modifier
import io.github.YGHFv.HyperExtend.hook.dex.HostDexQuery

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

    /** 用宿主日志字符串和完整参数重新定位方法名，名称变化时仍保持语义门禁。 */
    fun resolveDynamic(controller: Class<*>): Layout? = runCatching {
        HostDexQuery.open().use { query ->
            fun method(anchor: String, params: List<String>) = query.unique(anchor, params, "void", false) {
                it.isNotEmpty()
            }.also { require(it.owner.replace('/', '.') == controller.name) }.name
            current.copy(
                start = method("startMediaVolumeView mStatus ", emptyList()),
                update = method("onVolumeChange mStatus ", emptyList()),
                showBall = method("showFloatButtonView mStatus ", emptyList()),
                showCard = method("showExpandView mStatus ", emptyList()),
                initCard = method("initExpandView", emptyList()),
                initBall = method("initFloatButtonView", emptyList()),
                dismissCard = method("dismissExtendView mStatus ", emptyList()),
                cleanupCard = method("dismissExpandView removeView mExpandLayout", emptyList()),
                addWindow = method("tryAddViewToWindow exception: ",
                    listOf("android.view.View", "android.view.WindowManager${'$'}LayoutParams")),
                removeWindow = method("tryRemoveViewFromWindow exception: ", listOf("android.view.View")),
                persist = method("new insert, packageName : ", listOf("java.lang.String", "float")),
            )
        }
    }.getOrNull()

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

    /** 静态方法名全部变化时，先按服务持有的唯一控制器字段建立动态查询入口。 */
    fun resolveControllerField(service: Class<*>, controller: Class<*>): Field {
        val fields = service.declaredFields.filter {
            it.type == controller && !Modifier.isStatic(it.modifiers)
        }
        require(fields.size == 1) { "音质音效服务控制器字段不唯一" }
        return fields.single().also { it.isAccessible = true }
    }
}
