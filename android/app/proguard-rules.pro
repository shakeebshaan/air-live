# 4.1 L2 band buzz: the Golden Gate native transport (libxp.so) finds these classes, fields and callbacks by their
# original JNI names, including callbacks with no Kotlin caller, so R8 must keep them as they are.
-keep class com.fitbit.goldengate.bindings.** { *; }

# 4.15.1: keep line numbers so a failed insights work-out shown on the dashboard (InsErr) can be traced with this build's mapping.txt.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
