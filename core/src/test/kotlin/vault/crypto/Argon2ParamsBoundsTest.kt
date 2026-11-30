package vault.crypto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Argon2 参数的边界校验。
 *
 * 重点是**上限**：这三个值从文件头读出来，攻击者可以随便写。
 * 没有上限的话，构造一个 `memoryKib = 2^31-1` 的文件就能让程序 OOM。
 */
class Argon2ParamsBoundsTest {

    // ---------------------------------------------------- 下限

    @Test
    fun `内存低于下限要拒绝`() {
        assertFailsWith<IllegalArgumentException> {
            Argon2Params(memoryKib = 4096)
        }
    }

    @Test
    fun `迭代次数为零要拒绝`() {
        assertFailsWith<IllegalArgumentException> {
            Argon2Params(iterations = 0)
        }
    }

    // ---------------------------------------------------- 上限（核心）

    @Test
    fun `超大内存参数要拒绝而不是 OOM`() {
        // 这就是攻击者会写进恶意文件头的值
        assertFailsWith<IllegalArgumentException> {
            Argon2Params(memoryKib = Int.MAX_VALUE)
        }
        assertFailsWith<IllegalArgumentException> {
            Argon2Params(memoryKib = Argon2Params.MAX_MEMORY_KIB + 1)
        }
    }

    @Test
    fun `超大迭代次数要拒绝`() {
        assertFailsWith<IllegalArgumentException> {
            Argon2Params(iterations = Int.MAX_VALUE)
        }
        assertFailsWith<IllegalArgumentException> {
            Argon2Params(iterations = Argon2Params.MAX_ITERATIONS + 1)
        }
    }

    @Test
    fun `超大并行度要拒绝`() {
        assertFailsWith<IllegalArgumentException> {
            Argon2Params(parallelism = Argon2Params.MAX_PARALLELISM + 1)
        }
    }

    @Test
    fun `边界值本身是允许的`() {
        // 上限值不该被拒——否则就等于「上限比实际允许值小一」
        val p = Argon2Params(
            memoryKib = Argon2Params.MAX_MEMORY_KIB,
            iterations = Argon2Params.MAX_ITERATIONS,
            parallelism = Argon2Params.MAX_PARALLELISM,
        )
        assertEquals(Argon2Params.MAX_MEMORY_KIB, p.memoryKib)
    }

    @Test
    fun `上限必须落在实际可分配内存之内`() {
        // ---- 这条是 P4 的核心 ----
        //
        // 原来的测试只断言「1 GiB 参数对象能构造出来」，
        // 等于把 1 GiB 钉成了规格——但那个值一执行就会 OOM。
        // **参数对象能构造，不等于这个参数能安全执行。**
        //
        // 这里用运行时堆上限做真实约束：
        // Argon2 需要在堆里分配 memoryKib KiB，留一半余量给程序本身。
        val maxHeapKib = Runtime.getRuntime().maxMemory() / 1024
        assertTrue(
            Argon2Params.MAX_MEMORY_KIB <= maxHeapKib / 2,
            "Argon2 内存上限 ${Argon2Params.MAX_MEMORY_KIB} KiB " +
                "超过了堆上限的一半（堆 ${maxHeapKib} KiB）。" +
                "攻击者只要写这样一个库头就能让进程 OOM。",
        )
    }

    @Test
    fun `默认参数远低于上限，有余量`() {
        // 默认 64 MiB / 3 轮 / 并行 4 —— 上限要给它留够空间，
        // 但不能留到「一按就崩」的程度
        assertTrue(
            Argon2Params.MAX_MEMORY_KIB >= Argon2Params.DEFAULT_MEMORY_KIB * 2,
            "上限至少要是默认值的 2 倍，否则用户想调高都没有余量",
        )
        assertTrue(
            Argon2Params.MAX_MEMORY_KIB <= Argon2Params.DEFAULT_MEMORY_KIB * 8,
            "上限不该超过默认值的 8 倍——那个量级已经会 OOM 了",
        )
    }

    @Test
    fun `16 轮 16 并行这种极端组合会被拒`() {
        // 报告里举的攻击样本：头部写 0x00100000 / 0x10 / 0x10
        assertFailsWith<IllegalArgumentException> {
            Argon2Params(memoryKib = 1_048_576)
        }
        assertFailsWith<IllegalArgumentException> {
            Argon2Params(iterations = 16)
        }
        assertFailsWith<IllegalArgumentException> {
            Argon2Params(parallelism = 16)
        }
    }

    // ---------------------------------------------------- 从头部反序列化

    @Test
    fun `恶意头部在解析阶段就被拒绝`() {
        // 构造一个头部：memoryKib = 0x7FFFFFFF，其余正常
        val b = ByteArray(12)
        b[0] = 0x7F; b[1] = 0xFF.toByte(); b[2] = 0xFF.toByte(); b[3] = 0xFF.toByte()
        b[4] = 0; b[5] = 0; b[6] = 0; b[7] = 3
        b[8] = 0; b[9] = 0; b[10] = 0; b[11] = 4

        // 关键：异常在**参数校验**阶段就抛，不会走到分配内存
        assertFailsWith<IllegalArgumentException> {
            Argon2Params.fromHeaderBytes(b, saltLength = 16, hashLength = 32)
        }
    }

    @Test
    fun `正常头部能解析`() {
        val p = Argon2Params()   // 默认参数
        val b = p.toHeaderBytes()
        val back = Argon2Params.fromHeaderBytes(b, saltLength = 16, hashLength = 32)

        assertEquals(p.memoryKib, back.memoryKib)
        assertEquals(p.iterations, back.iterations)
        assertEquals(p.parallelism, back.parallelism)
    }

    // ---------------------------------------------------- 常量自洽

    @Test
    fun `上限必须大于下限`() {
        assertTrue(
            Argon2Params.MAX_MEMORY_KIB > Argon2Params.MIN_MEMORY_KIB,
            "上限 ${Argon2Params.MAX_MEMORY_KIB} 不大于下限 ${Argon2Params.MIN_MEMORY_KIB}，" +
                "会导致任何参数都不合法",
        )
    }

    @Test
    fun `默认值必须在上下限之内`() {
        val d = Argon2Params()
        assertTrue(d.memoryKib in Argon2Params.MIN_MEMORY_KIB..Argon2Params.MAX_MEMORY_KIB)
        assertTrue(d.iterations <= Argon2Params.MAX_ITERATIONS)
        assertTrue(d.parallelism <= Argon2Params.MAX_PARALLELISM)
    }
}
