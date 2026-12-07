package app.mobilemoe.chat

import app.mobilemoe.chat.engine.BenchCase
import app.mobilemoe.chat.engine.BenchRun
import app.mobilemoe.chat.engine.BenchmarkMath
import app.mobilemoe.chat.engine.BenchmarkPlans
import app.mobilemoe.chat.engine.BenchmarkPrompt
import app.mobilemoe.chat.engine.BenchmarkReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkTest {
    private val spec = BenchCase("t", 64, 64, 4)

    private fun good(prefill: Double, decode: Double, ttft: Double = 0.5) =
        BenchRun(spec, true, null, 64, 64, prefill, decode, ttft, 3.0)

    private fun bad(error: String) = BenchRun(spec, false, error, 0, 0, 0.0, 0.0, 0.0, 0.0)

    @Test
    fun medianOfOddAndEvenLists() {
        assertEquals(0.0, BenchmarkMath.median(emptyList()), 1e-9)
        assertEquals(3.0, BenchmarkMath.median(listOf(5.0, 1.0, 3.0)), 1e-9)
        assertEquals(2.5, BenchmarkMath.median(listOf(4.0, 1.0, 3.0, 2.0)), 1e-9)
    }

    @Test
    fun firstRunIsDroppedWhenThereAreEnough() {
        val runs = listOf(good(50.0, 5.0), good(100.0, 10.0), good(110.0, 12.0), good(120.0, 11.0))
        val s = BenchmarkMath.summarize(spec, runs)
        assertEquals(110.0, s.prefillTps, 1e-9)
        assertEquals(11.0, s.decodeTps, 1e-9)
        assertEquals(12.0, s.bestDecodeTps, 1e-9)
        assertEquals(4, s.runs)
        assertEquals(4, s.okRuns)
    }

    @Test
    fun fewRunsAreAllKept() {
        val s = BenchmarkMath.summarize(spec, listOf(good(100.0, 10.0), good(120.0, 14.0)))
        assertEquals(110.0, s.prefillTps, 1e-9)
        assertEquals(12.0, s.decodeTps, 1e-9)
    }

    @Test
    fun failuresAreReportedAndIgnoredForTheNumbers() {
        val mixed = BenchmarkMath.summarize(spec, listOf(good(100.0, 10.0), bad("x")))
        assertEquals(1, mixed.okRuns)
        assertEquals(100.0, mixed.prefillTps, 1e-9)

        val allBad = BenchmarkMath.summarize(spec, listOf(bad("first"), bad("boom")))
        assertEquals(0, allBad.okRuns)
        assertEquals("boom", allBad.error)
        assertEquals(0.0, allBad.decodeTps, 1e-9)
    }

    @Test
    fun plansAndThreadCandidates() {
        assertEquals(1, BenchmarkPlans.quick(4).size)
        val std = BenchmarkPlans.standard(4)
        assertEquals(3, std.size)
        assertTrue(std[0].promptTokens < std[1].promptTokens && std[1].promptTokens < std[2].promptTokens)
        assertTrue(std.all { it.threads == 4 })
        assertEquals(listOf(2, 3, 4), BenchmarkPlans.threadCandidates(4))
        assertEquals(listOf(2, 3, 4, 6, 8), BenchmarkPlans.threadCandidates(12))
        assertEquals(listOf(1), BenchmarkPlans.threadCandidates(1))
        assertEquals(listOf(2, 3, 4, 6), BenchmarkPlans.threadSweep(6).map { it.threads })
    }

    @Test
    fun recommendationFavorsFewerThreadsOnlyForComparableSuccessfulRuns() {
        fun measured(threads: Int, seconds: Double) =
            BenchmarkMath.summarize(spec.copy(threads = threads), List(3) {
                good(100.0, 60.0).copy(totalSec = seconds, firstTextSec = 0.8)
            })
        val four = measured(4, 1.62)
        val six = measured(6, 1.60)
        assertEquals(4, BenchmarkMath.recommendedThreads(listOf(four, six)))
        assertEquals(0.8, six.firstTextSec ?: 0.0, 1e-9)
        assertEquals(null, BenchmarkMath.recommendedThreads(listOf(four, six.copy(promptTokens = 512))))
        assertEquals(null, BenchmarkMath.recommendedThreads(listOf(four, six.copy(okRuns = 2))))
    }

    @Test
    fun fillerHasRoughlyTheRequestedSize() {
        val f = BenchmarkPrompt.filler(10)
        assertTrue(f.length in 36..40)
        assertTrue(BenchmarkPrompt.filler(1000).length in 3996..4000)
        assertTrue(BenchmarkPrompt.filler(0).isNotEmpty())
    }

    @Test
    fun reportListsNumbersAndFailures() {
        val ok = BenchmarkMath.summarize(spec, listOf(good(123.45, 9.87, 0.456)))
        val failed = BenchmarkMath.summarize(BenchCase("fail", 64, 64, 2), listOf(bad("没有拿到统计行")))
        val text = BenchmarkReport.format("Pixel 9", "mobilemoe-s-pte", "llama_main", listOf(ok, failed))
        assertTrue(text.startsWith("MobileMoE Chat 性能测试"))
        assertTrue(text.contains("设备：Pixel 9"))
        assertTrue(text.contains("prefill 123.5 tok/s"))
        assertTrue(text.contains("decode  9.9 tok/s"))
        assertTrue(text.contains("引擎首字 0.46 s"))
        assertTrue(text.contains("失败：没有拿到统计行"))
    }
}
