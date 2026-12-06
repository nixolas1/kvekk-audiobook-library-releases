package app.mybooks.ui

import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.downloads.AudioPreparationStep
import app.mybooks.downloads.LibbyAudioConverter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Opt-in real-part regression; fixture audio stays outside the repository. */
class LibbyNativePreparationTest {
    @Test fun compatiblePartsJoinAndDecodeWithoutTranscoding() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(instrumentation.targetContext.packageName == "app.mybooks.redesignqa")
        val root = InstrumentationRegistry.getArguments().getString("libbyParts")?.let(::File)
        assumeTrue("Supply an app-readable task-owned real-part fixture", root?.isDirectory == true)
        val parts = root!!.listFiles()!!.filter { it.extension == "mp3" }.sortedBy { it.name }
        assertTrue(parts.isNotEmpty())
        val output = File(instrumentation.targetContext.cacheDir, "libby-real-parts.m4b")
        val steps = mutableListOf<AudioPreparationStep>()
        LibbyAudioConverter().convert(parts, emptyList(), "Native preparation regression", "", output) { progress ->
            if (steps.lastOrNull() != progress.step) {
                steps += progress.step
                android.util.Log.i("LibbyNativeTest", "phase=${progress.step}")
            }
        }
        assertTrue(output.length() > 0)
        assertEquals(listOf(AudioPreparationStep.JOINING, AudioPreparationStep.VERIFYING), steps)
        output.delete()
        Unit
    }
}
