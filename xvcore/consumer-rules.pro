# Called from xvcore_ffmpeg.c by name.
-keep class dev.xvcore.XvNative { *; }

# libVLC looks up its Java classes, fields and methods from native code.
-keep class org.videolan.libvlc.** { *; }
