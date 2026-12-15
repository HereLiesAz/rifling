# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile
# Patch workspace: the Smali assembler (ANTLR-generated lexer/parser, dexlib2 writers) is reflective enough that
# shrinking it is not worth the risk; it is only reached from the smaliClass patch operation.
-keep class com.android.tools.smali.** { *; }
-keep class org.antlr.** { *; }
-dontwarn org.antlr.**
-dontwarn org.stringtemplate.**
-dontwarn javax.annotation.**
-dontwarn org.checkerframework.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn com.google.j2objc.annotations.**
-dontwarn com.beust.jcommander.**

# ARSCLib reads and rewrites binary manifests and resource tables chunk by chunk; it is only reached from
# the split-APK merge in the patch workspace, so shrinking it is not worth the risk.
-keep class com.reandroid.** { *; }
-dontwarn com.reandroid.**
