package app.mybooks.data;
/** Minimal on-device OpenCV GrabCut bridge. Input ARGB and mask are not changed. */
public final class NativeGrabCut {
    static { System.loadLibrary("kvekk_grabcut"); }
    private NativeGrabCut() {}
    /** Labels: 0=background, 1=foreground, 2=probable background, 3=probable foreground. */
    public static native byte[] segment(int width, int height, int[] argb, byte[] labels, int iterations);
}
