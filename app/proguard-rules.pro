# Consolidate obfuscated classes; JNI entry points retain their names below.
-repackageclasses

# libtorrent's generated JNI bridge and directors resolve SWIG classes/members
# by name from native code. Its JAR does not ship consumer keep rules.
-keep class org.libtorrent4j.swig.** { *; }

# The app-owned JNI entry point uses the Java class and method names.
-keep class app.mybooks.data.NativeGrabCut {
    public static native byte[] segment(int, int, int[], byte[], int);
}
