package app.mybooks.media

import kotlinx.coroutines.sync.Mutex

/** FFmpegKit log and retained-session state is process-wide. All probes/conversions share this lock. */
internal object NativeAudio {
    val lock = Mutex()
}
