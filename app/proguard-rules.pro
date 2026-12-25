# R8 only shrinks the bundled ZXing core; the app's own code is kept untouched and
# nothing is obfuscated.
-dontobfuscate
-keep class com.localsend.nativeclient.** { *; }
-keepattributes *
