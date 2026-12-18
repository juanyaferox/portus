# Shrink and optimise only: keeps class names so crash stack traces from the phone stay readable.
-dontobfuscate

# JSch instantiates ciphers, key exchanges, MACs and signatures by class name from its config table.
-keep class com.jcraft.jsch.** { *; }
-dontwarn com.jcraft.jsch.**
