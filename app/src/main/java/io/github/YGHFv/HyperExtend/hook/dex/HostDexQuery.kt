/* Copyright (C) 2026 YGHFv; SPDX-License-Identifier: AGPL-3.0-or-later */
package io.github.YGHFv.HyperExtend.hook.dex

import io.github.YGHFv.HyperExtend.core.ModuleLog
import io.github.YGHFv.HyperExtend.hook.HookRuntime
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.FindClass
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.ClassMatcher
import org.luckypray.dexkit.query.matchers.MethodMatcher
import android.os.Build
import android.os.Process
import java.io.File
import java.util.zip.ZipFile

/** 只打开 ApplicationInfo 给出的宿主 APK；桥接和查询结果不跨进程、更新或热重载缓存。 */
internal class HostDexQuery private constructor(private val bridge: DexKitBridge) : AutoCloseable {
    fun find(anchor: String): List<SemanticMethod> = bridge.findMethod(
        FindMethod.create().matcher(MethodMatcher.create().usingEqStrings(anchor)),
    ).map { method ->
        SemanticMethod(method.descriptor, method.declaredClassName, method.name, method.paramTypeNames,
            method.returnTypeName, method.modifiers, method.usingStrings.toSet(),
            method.invokes.map { it.descriptor }.toSet())
    }

    fun unique(anchor: String, parameters: List<String>, returns: String, static: Boolean,
        invokes: (Set<String>) -> Boolean = { true }): SemanticMethod {
        val matches = find(anchor).filter {
            it.parameters == parameters && it.returns == returns &&
                java.lang.reflect.Modifier.isStatic(it.modifiers) == static && invokes(it.invokes)
        }
        require(matches.size == 1) { "DexKit 语义定位不唯一：$anchor，候选=${matches.size}" }
        return matches.single()
    }

    /**
     * 按类简单名、完整方法签名和静态属性解析宿主成员。
     *
     * 这是所有旧版 `SystemUiMethod` 靶点共用的动态入口：类的包名变化时，
     * DexKit 只接受唯一同名类和唯一完整签名，避免把同名方法误挂到别的组件。
     */
    fun resolveMethod(owner: String, name: String, parameters: List<String>, returns: String,
        static: Boolean, loader: ClassLoader): java.lang.reflect.Method? {
        val ownerClass = runCatching { Class.forName(owner, false, loader) }.getOrNull()
        val classNames = if (ownerClass != null) listOf(owner) else {
            val simple = owner.substringAfterLast('.')
            bridge.findClass(
                FindClass.create().matcher(ClassMatcher.create().className(simple)),
            ).map { it.name }.distinct()
        }
        val matches = classNames.flatMap { className ->
            runCatching {
                val data = bridge.getClassData(className) ?: return@runCatching emptyList()
                val signature = data.methods.filter {
                    it.isMethod && it.paramTypeNames == parameters && it.returnTypeName == returns &&
                        java.lang.reflect.Modifier.isStatic(it.modifiers) == static
                }
                // 优先保留已知名；名称变化时仅接受该类中唯一的同签名方法，避免误挂重载。
                val named = signature.filter { it.methodName == name }
                (if (named.size == 1) named else if (named.isEmpty() && signature.size == 1) signature else emptyList())
                    .map { it to className }
            }.getOrDefault(emptyList())
        }
        if (matches.size != 1) return null
        return runCatching { matches.single().first.getMethodInstance(loader).apply { isAccessible = true } }
            .getOrNull()
    }

    override fun close() = bridge.close()

    companion object {
        @Volatile private var loaded = false
        @Volatile private var cached: HostDexQuery? = null
        @Volatile private var cachedKey: List<String> = emptyList()

        @Synchronized private fun loadLibrary() {
            if (loaded) return
            val moduleApk = requireNotNull(HookRuntime.moduleApkPath) { "缺少模块 APK 路径" }
            val abi = Build.SUPPORTED_ABIS.firstOrNull { abi ->
                ZipFile(moduleApk).use { it.getEntry("jni/$abi/libdexkit.so") != null ||
                    it.getEntry("lib/$abi/libdexkit.so") != null }
            } ?: error("模块 APK 没有适合当前进程的 DexKit 原生库")
            val base = HookRuntime.dataDir?.let { File(it, "code_cache/hyperextend-dexkit") }
                ?: error("宿主数据目录尚未就绪")
            val target = File(base, "${Process.myPid()}-${System.nanoTime()}/libdexkit.so")
            requireNotNull(target.parentFile).mkdirs()
            ZipFile(moduleApk).use { zip ->
                val entry = zip.getEntry("lib/$abi/libdexkit.so") ?: zip.getEntry("jni/$abi/libdexkit.so")
                    ?: error("DexKit native entry missing")
                zip.getInputStream(entry).use { input -> target.outputStream().use { input.copyTo(it) } }
            }
            System.load(target.absolutePath)
            target.delete()
            loaded = true
        }

        fun open(): HostDexQuery {
            loadLibrary()
            val paths = HookRuntime.codePaths.distinct()
            require(paths.isNotEmpty()) { "缺少宿主 APK 路径" }
            require(paths.firstOrNull()?.endsWith(".apk") == true) { "宿主 code path 不是 APK" }
            val dexFiles = paths.flatMapIndexed { index, path ->
                ZipFile(path).use { zip ->
                    val entries = zip.entries().asSequence().filter {
                        it.name.matches(Regex("classes(?:[2-9]|[1-9][0-9]+)?\\.dex"))
                    }.toList()
                    require(index != 0 || entries.isNotEmpty()) { "宿主基础 APK 没有 DEX" }
                    entries.map { zip.getInputStream(it).use { input -> input.readBytes() } }
                }
            }.toTypedArray()
            // ClassLoader 模式会把模块 DEX 混进扫描范围；显式 DEX bytes 才能避免误命中。
            val bridge = DexKitBridge.create(dexFiles)
            try {
                check(bridge.isValid && bridge.getDexNum() > 0) { "宿主 DEX 不可读" }
                bridge.setThreadNum(Runtime.getRuntime().availableProcessors().coerceIn(1, 2))
                ModuleLog.info("DexKit：宿主桥接已打开，dex=${bridge.getDexNum()}")
                return HostDexQuery(bridge)
            } catch (failure: Throwable) {
                bridge.close()
                throw failure
            }
        }

        /** 进程内一次宿主分派共享桥接，避免每个静态靶点重复解析整个 SystemUI DEX。 */
        fun resolveMethod(owner: String, name: String, parameters: List<String>, returns: String,
            static: Boolean, loader: ClassLoader): java.lang.reflect.Method? {
            val key = HookRuntime.codePaths.distinct()
            val query = synchronized(this) {
                if (cached == null || cachedKey != key) {
                    cached?.close()
                    cached = runCatching { open() }.getOrNull()
                    cachedKey = key
                }
                cached
            } ?: return null
            return query.resolveMethod(owner, name, parameters, returns, static, loader)
        }
    }
}
