package io.github.hagosalema.lazycanvas.benchmark

import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val SAMPLE_PACKAGE = "io.github.hagosalema.lazycanvas.sample"

/**
 * Proves the macrobenchmark harness works end to end before there is anything
 * interesting to measure. The frame-timing benchmarks that back LazyCanvas's
 * performance claims (10k nodes, P90 under 16ms) land in M1.
 */
@RunWith(AndroidJUnit4::class)
class StartupBenchmark {

    @get:Rule
    val benchmarkRule: MacrobenchmarkRule = MacrobenchmarkRule()

    @Test
    fun startupCold() = benchmarkRule.measureRepeated(
        packageName = SAMPLE_PACKAGE,
        metrics = listOf(StartupTimingMetric()),
        iterations = 5,
        startupMode = StartupMode.COLD,
    ) {
        pressHome()
        startActivityAndWait()
    }
}
