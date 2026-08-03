package io.github.hagosalema.lazycanvas.benchmark

import android.content.Intent
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val SamplePackage = "io.github.hagosalema.lazycanvas.sample"
private const val SampleActivity = "$SamplePackage.MainActivity"
private const val ExtraImplementation = "impl"

/**
 * The M1 decision gate: frame timing while panning a 10,000-node canvas, measured
 * for both candidate implementations.
 *
 * This is the evidence behind the performance claim, which is why it exists in M1
 * rather than at the end. Run it on a physical mid-range device — emulator frame
 * timing is not evidence of anything.
 *
 * ```
 * ./gradlew :benchmark:connectedBenchmarkAndroidTest
 * ```
 */
@RunWith(AndroidJUnit4::class)
class CanvasFrameBenchmark {

    @get:Rule
    val benchmarkRule: MacrobenchmarkRule = MacrobenchmarkRule()

    @Test
    fun panSubcomposeLayout() = measurePan(implementation = "subcompose")

    @Test
    fun panLazyLayout() = measurePan(implementation = "lazylayout")

    private fun measurePan(implementation: String) = benchmarkRule.measureRepeated(
        packageName = SamplePackage,
        metrics = listOf(FrameTimingMetric()),
        iterations = 10,
        // WARM keeps process start out of the frame data: we are measuring
        // panning, not launching.
        startupMode = StartupMode.WARM,
        setupBlock = {
            startActivityAndWait(
                Intent(Intent.ACTION_MAIN).apply {
                    setClassName(SamplePackage, SampleActivity)
                    putExtra(ExtraImplementation, implementation)
                },
            )
        },
    ) {
        val width = device.displayWidth
        val height = device.displayHeight
        // Diagonal drags, so culling churns on both axes at once. 10 steps keeps
        // each swipe long enough to produce a useful number of frames.
        repeat(6) {
            device.swipe(
                (width * 0.8f).toInt(),
                (height * 0.75f).toInt(),
                (width * 0.2f).toInt(),
                (height * 0.35f).toInt(),
                10,
            )
        }
        device.waitForIdle()
    }
}
