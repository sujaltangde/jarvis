# JNI: native code looks these up by name, so R8 must not rename or strip them.
-keep class com.jarvis.assistant.llm.LlamaBridge { *; }
-keep interface com.jarvis.assistant.llm.TokenCallback { *; }
-keepclassmembers class * implements com.jarvis.assistant.llm.TokenCallback {
    public boolean onToken(byte[]);
}

# sherpa-onnx reads Kotlin config fields from native code via reflection-style JNI lookups.
-keep class com.k2fsa.sherpa.onnx.** { *; }

-keepclasseswithmembernames class * {
    native <methods>;
}
