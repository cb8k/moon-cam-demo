# OkHttp ships consumer rules. Keep Kotlin metadata for readable crash traces.
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod

# Existing background jobs resolve their persisted worker class by its previous name.
-keep class io.github.noisystyle.nxtcam.GenerationWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# MediaPipe Tasks 0.10.35 does not ship consumer keep rules; its native graph
# uses literal class/member names for Java callbacks as well as JNI entrypoints.
# Only isolated release builds ship this dependency.
# Retain exported JNI entrypoints, including descriptor types, without rooting
# unrelated Java wrappers. The .aar omits the protos used by Graph's optional
# template overload and GraphProfiler, neither used by Moon or TaskRunner.
-keepclasseswithmembers,includedescriptorclasses,allowshrinking class com.google.mediapipe.** {
    native <methods>;
}
-keep class com.google.mediapipe.framework.MediaPipeException {
    <init>(int, java.lang.String);
    <init>(int, byte[]);
}
-keep class com.google.mediapipe.framework.Packet {
    static com.google.mediapipe.framework.Packet create(long);
}
-keep class com.google.mediapipe.framework.ProtoUtil$SerializedMessage {
    <init>();
    java.lang.String typeName;
    byte[] value;
}
-keep interface com.google.mediapipe.framework.PacketListCallback {
    void process(java.util.List);
}
-keepclassmembers class * implements com.google.mediapipe.framework.PacketListCallback {
    void process(java.util.List);
}
-keep,includedescriptorclasses interface com.google.mediapipe.framework.TextureReleaseCallback {
    void release(com.google.mediapipe.framework.GlSyncToken);
}
-keepclassmembers class * implements com.google.mediapipe.framework.TextureReleaseCallback {
    void release(com.google.mediapipe.framework.GlSyncToken);
}
