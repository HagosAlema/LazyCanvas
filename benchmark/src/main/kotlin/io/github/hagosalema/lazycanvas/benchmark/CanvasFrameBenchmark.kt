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

/**
 * Frame timing while panning a 10,000-node canvas — the evidence behind the
 * performance claim, which is why it exists from M1 rather than at the end.
 *
 * Run it on a physical device; emulator frame timing is not evidence of anything.
 * The metric that matters is `frameOverrunMs`, which is measured against the
 * device's actual frame deadline and so does not silently assume 60Hz.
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
    fun pan() = benchmarkRule.measureRepeated(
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
