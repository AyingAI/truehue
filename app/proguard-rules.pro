-keep class com.truehue.camera.MainActivity { *; }
-keep class com.truehue.camera.RawKernels { *; }
-keep class com.truehue.camera.PrintShareProvider { *; }
-keepclassmembers enum com.truehue.camera.* {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers class com.truehue.camera.CameraScreen { *; }
-keepclassmembers class com.truehue.camera.PhotoViewer { *; }
-keepclassmembers class com.truehue.camera.CameraPanels { *; }
