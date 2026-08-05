package io.github.hagosalema.lazycanvas.sample

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** The demos, in the order they appear in the switcher. */
private enum class Demo(val label: String) {
    /**
     * First, and deliberately so: the macrobenchmark launches this activity cold and
     * drives this screen by button label, so it has to be what comes up.
     */
    Stress("Stress"),
    Editor("Editor"),
    MindMap("Mind map"),
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    SampleApp()
                }
            }
        }
    }
}

@Composable
private fun SampleApp() {
    var demo by remember { mutableStateOf(Demo.Stress) }

    // Android 15+ draws apps edge-to-edge by default, so without this the header slides
    // under the status bar.
    Column(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Demo.entries.forEach { entry ->
                FilterChip(
                    selected = demo == entry,
                    onClick = { demo = entry },
                    label = { Text(entry.label) },
                )
            }
        }

        when (demo) {
            Demo.Stress -> StressDemo()
            Demo.Editor -> NodeEditorDemo()
            Demo.MindMap -> MindMapDemo()
        }
    }
}
