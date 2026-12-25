# Shrink and rename, but do not run R8's optimisation passes.
# The optimisation is what takes minutes on this machine; shrinking is what
# makes the APK fit through a chat or Drive, and nothing here is hot enough
# for the optimiser to matter.
-dontoptimize
