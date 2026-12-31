# Shrink, do not optimise: the optimisation passes are what take minutes on this
# machine and nothing in this app is hot enough for them to matter.
-dontoptimize

# JNI. libdroidspaces.so and libvirglserver.so call into Kotlin by name, so the
# classes that declare native methods keep their names, and so do the methods.
-keepclasseswithmembernames class * {
    native <methods>;
}

# The app's own code stays whole. It is small next to the libraries, and a class
# reached by reflection that R8 renamed would be a launch that fails on the phone
# with nothing in the build to show for it.
-keep class dev.auroxion.distros.** { *; }

# What Compose and the AndroidX libraries need is already in their own consumer
# rules; these are the two that are still reached by name at runtime here.
-keep class androidx.compose.runtime.** { *; }
-dontwarn org.jetbrains.annotations.**
