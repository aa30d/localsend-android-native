# R8 is enabled only to strip the bundled BouncyCastle TLS library down to what is used
# (the app targets API 14, where a single dex is limited to 64K methods).
# The app's own code is kept untouched and nothing is obfuscated.
-dontobfuscate
-keep class com.localsend.nativeclient.** { *; }
-keepattributes *

# BouncyCastle references JDK-only packages (LDAP, JNDI, ...) in code paths we never use.
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**
-dontwarn java.awt.**
-dontwarn javax.annotation.**
