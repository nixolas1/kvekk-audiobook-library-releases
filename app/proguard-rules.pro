# Consolidate obfuscated classes; JNI entry points retain their names below.
-repackageclasses

# libtorrent's generated JNI bridge and directors resolve SWIG classes/members
# by name from native code. Its JAR does not ship consumer keep rules.
-keep class org.libtorrent4j.swig.** { *; }

# ML Kit discovers this registrar from the manifest and constructs it reflectively.
# Firebase's class-only keep rule lets R8 strip the constructor, breaking Gemini Nano startup.
-keep class com.google.mlkit.common.internal.CommonComponentRegistrar {
    public <init>();
}
