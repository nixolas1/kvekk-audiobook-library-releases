package app.mybooks

import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.CoverBackgroundRemoval as Cutout
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Executes the packaged JNI implementation, with real artwork and no model needed for manual edits. */
class NativeCoverEditingTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as AudiobookApp
    private val cases = listOf("cover-3.jpg" to Cutout.Point(.51f, .44f), "pick-5.jpg" to Cutout.Point(.50f, .48f))
    private fun source(name: String): Bitmap {
        val original = instrumentation.context.assets.open("website-fixtures/$name").use { BitmapFactory.decodeStream(it) }!!
        val scale = minOf(1f, 1024f / maxOf(original.width, original.height))
        val result = Bitmap.createScaledBitmap(original, (original.width * scale).toInt(), (original.height * scale).toInt(), true)
        if (result !== original) original.recycle()
        return result
    }
    private fun pixels(bitmap: Bitmap) = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }
    private fun alpha(bitmap: Bitmap, point: Cutout.Point): Int = Color.alpha(bitmap.getPixel(
        (point.x * (bitmap.width - 1)).toInt(), (point.y * (bitmap.height - 1)).toInt()))
    private fun save(bitmap: Bitmap, name: String) {
        val directory = File(app.getExternalFilesDir(null), "cutout-native-tests").apply { mkdirs() }
        File(directory, name).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test fun realCoversUseOfflineNativeKeepRemoveWithoutChangingOriginal() = runBlocking {
        assumeTrue(app.packageName == "app.mybooks.coverqa")
        for ((name, keep) in cases) {
            val source = source(name)
            val before = pixels(source)
            val background = Cutout.Point(.05f, .05f)
            val marks = listOf(Cutout.Stroke(Cutout.Brush.Keep, listOf(keep), .035f),
                Cutout.Stroke(Cutout.Brush.Remove, listOf(background), .035f))
            val selected = Cutout.refine(source, null, marks)
            try {
                assertEquals("$name hard Keep mark", 255, alpha(selected, keep))
                assertEquals("$name hard Remove mark", 0, alpha(selected, background))
                val output = pixels(selected)
                assertTrue("$name must contain real transparent background", output.count { Color.alpha(it) == 0 } > output.size / 20)
                assertTrue("$name must retain artwork", output.count { Color.alpha(it) > 128 } > output.size / 1000)
                assertArrayEquals("$name original pixels", before, pixels(source))
                save(selected, "$name-manual.png")
                val removed = Cutout.refine(source, selected, marks + Cutout.Stroke(Cutout.Brush.Remove, listOf(keep), .025f))
                try {
                    assertEquals("$name later Remove must change kept subject pixels", 0, alpha(removed, keep))
                    assertArrayEquals(before, pixels(source))
                    save(removed, "$name-remove-correction.png")
                } finally { removed.recycle() }
            } finally { selected.recycle(); source.recycle() }
        }
    }

    @Test fun retiredModelCleanupPreservesSavedArtworkAndCanRepeat() {
        val root = File(instrumentation.targetContext.cacheDir, "retired-cover-model-test").apply { mkdirs() }
        val context = object : ContextWrapper(instrumentation.targetContext) {
            override fun getFilesDir(): File = root
        }
        try {
            val models = File(root, "cover-cutout-model").apply { mkdirs() }
            File(models, "magic-touch-old.tflite").writeText("retired model")
            File(models, "magic-touch-pending.part").writeText("partial download")
            val saved = File(root, "player-cover-cutouts/saved.png").apply { parentFile!!.mkdirs(); writeText("saved artwork") }
            Cutout.removeRetiredModels(context)
            Cutout.removeRetiredModels(context)
            assertFalse(models.exists())
            assertEquals("saved artwork", saved.readText())
        } finally { root.deleteRecursively() }
    }

    @Test fun flatTypographyPreviewStillNeedsNoSelection() {
        assumeTrue(app.packageName == "app.mybooks.coverqa")
        val source = source("cover-0.jpg")
        val before = pixels(source)
        val preview = requireNotNull(Cutout.flatPreview(source))
        try {
            assertTrue(pixels(preview).count { Color.alpha(it) == 0 } > preview.width * preview.height / 5)
            assertArrayEquals(before, pixels(source))
        } finally { source.recycle(); preview.recycle() }
    }
}
