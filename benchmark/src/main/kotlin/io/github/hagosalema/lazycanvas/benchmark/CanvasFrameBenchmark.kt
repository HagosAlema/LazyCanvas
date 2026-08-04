package io.github.hagosalema.lazycanvas.benchmark

import android.content.Intent
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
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

    /**
     * The draw-only tier under maximum load: "Fit" puts all 10,000 nodes inside the
     * viewport at once, where every one of them is in the draw-only tier. Without
     * level-of-detail this case would try to compose 10,000 nodes.
     */
    @Test
    fun panZoomedOut() = benchmarkRule.measureRepeated(
        packageName = SamplePackage,
        metrics = listOf(FrameTimingMetric()),
        iterations = 10,
        startupMode = StartupMode.WARM,
        setupBlock = {
            startActivityAndWait(
                Intent(Intent.ACTION_MAIN).apply {
                    setClassName(SamplePackage, SampleActivity)
                },
            )
            device.findObject(By.text("Lock"))?.click()
            device.findObject(By.text("Fit"))?.click()
            device.waitForIdle()
        },
    ) {
        val width = device.displayWidth
        val height = device.displayHeight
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

    /**
     * Diagnostic: pans in the Simplified tier, where nodes still compose but render
     * no text. Comparing this against [pan] separates the canvas's own per-frame
     * cost from the cost of whatever the caller puts inside a node.
     */
    @Test
    fun panSimplified() = benchmarkRule.measureRepeated(
        packageName = SamplePackage,
        metrics = listOf(FrameTimingMetric()),
        iterations = 10,
        startupMode = StartupMode.WARM,
        setupBlock = {
            startActivityAndWait(
                Intent(Intent.ACTION_MAIN).apply {
                    setClassName(SamplePackage, SampleActivity)
                },
            )
            device.findObject(By.text("Lock"))?.click()
            device.findObject(By.text("Mid"))?.click()
            device.waitForIdle()
        },
    ) {
        val width = device.displayWidth
        val height = device.displayHeight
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
            // Node dragging would win over camera panning for any swipe starting on
            // a node, which would measure the wrong thing entirely.
            device.findObject(By.text("Lock"))?.click()
            device.waitForIdle()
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
