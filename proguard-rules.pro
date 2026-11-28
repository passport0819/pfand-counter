# Shrinking keeps the download small now that AppCompat and Material Components are inside.
# The optional local classes are loaded by name (ExtraSource loads LocalSource, Addon loads LocalAddon
# with Class.forName), so R8 must keep them (17.11.2026). In the public build they do not exist; the
# -dontwarn lines keep R8 quiet about the missing classes.
-keep class app.pfandcounter.LocalSource { <init>(); *; }
-keep class app.pfandcounter.LocalAddon { <init>(); *; }
-dontwarn app.pfandcounter.LocalSource
-dontwarn app.pfandcounter.LocalAddon
# No renaming: crash reports and logcat stay readable, and the app has nothing to hide.
-dontobfuscate
