package com.halo.sleepchime.detect

/**
 * 勿扰监听里的纯逻辑，刻意不依赖 Android API，便于 JVM 单元测试
 * （见 app/src/test/java/com/halo/sleepchime/detect/DndLogicTest.kt）。
 */
internal object ZenMode {

    /**
     * `Settings.Global.ZEN_MODE` 的键名。
     *
     * 这是普通 App 可以直接读的 global setting（只读一般设置不需要权限），
     * 也是 HyperOS「检测到入睡自动打开勿扰」最终落到的系统状态。
     */
    const val SETTING_NAME = "zen_mode"

    /** 0 = 关闭；1 = 仅重要/优先；2 = 完全静音；3 = 仅闹钟。非 0 都算「勿扰开启」。 */
    fun isActive(raw: Int): Boolean = raw != 0
}

/**
 * 勿扰状态边沿检测（去抖）。
 *
 * ContentObserver 可能对同一次设置写回触发多次、10s 轮询也会重复读到同一个值；
 * 产品只关心「真正翻转」的时刻（翻转才意味着可能入睡/醒来），所以：
 * - 状态没变 → 返回 null（不回调，避免上游把重复信号当成新事件）；
 * - 状态翻转 → 返回新状态（true=开启，false=关闭）。
 *
 * [initial] 为已知的当前状态；监听开始时用它初始化，这样轮询不会在启动瞬间
 * 补发一次“没变化”的事件。null 表示未知，第一次 update 一定回调。
 */
internal class DndEdgeDetector(initial: Boolean? = null) {

    var lastKnown: Boolean? = initial
        private set

    /** @return 翻转后的新状态；没有变化时返回 null。 */
    fun update(active: Boolean): Boolean? {
        if (lastKnown == active) return null
        lastKnown = active
        return active
    }

    /** 不触发回调地重置当前状态（例如监听重启、读取系统状态初始化）。 */
    fun reset(active: Boolean?) {
        lastKnown = active
    }
}
