/* Copyright (C) 2026 YGHFv; SPDX-License-Identifier: AGPL-3.0-or-later */
package io.github.YGHFv.HyperExtend.hook.dex

import java.lang.reflect.Modifier

/** 从 DEX 读取的不可变证据；不持有 native 桥接，也不执行宿主方法。 */
internal data class SemanticMethod(
    val descriptor: String,
    val owner: String,
    val name: String,
    val parameters: List<String>,
    val returns: String,
    val modifiers: Int,
    val strings: Set<String>,
    val invokes: Set<String>,
) {
    fun reflect(loader: ClassLoader) = Class.forName(owner.replace('/', '.'), false, loader).declaredMethods.single {
        it.name == name && it.returnType.name == returns &&
            it.parameterTypes.map { type -> type.name } == parameters &&
            Modifier.isStatic(it.modifiers) == Modifier.isStatic(modifiers)
    }
}

internal object SemanticMethods {
    fun unique(candidates: List<SemanticMethod>, anchor: String, parameters: List<String>, returns: String,
        static: Boolean, owner: String? = null, invokes: Set<String> = emptySet()): SemanticMethod {
        val matches = candidates.filter {
            anchor in it.strings && it.parameters == parameters && it.returns == returns &&
                Modifier.isStatic(it.modifiers) == static && (owner == null || it.owner == owner) &&
                it.invokes.containsAll(invokes)
        }
        require(matches.size == 1) { "DexKit 语义定位不唯一：$anchor，候选=${matches.size}" }
        return matches.single()
    }
}
