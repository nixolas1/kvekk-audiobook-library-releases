package app.mybooks.assistant

/** Availability of on-device Gemini Nano for the book assistant. */
enum class NanoStatus {
    /** The model is downloaded and prompts can run. */
    READY,
    /** The device supports Gemini Nano but the model is not downloaded; only [NanoEngine.download] starts it. */
    DOWNLOADABLE,
    /** The system is currently downloading the model. */
    DOWNLOADING,
    /** The device or system cannot run Gemini Nano. */
    UNAVAILABLE,
    /** The engine is already running another request. */
    BUSY,
}
