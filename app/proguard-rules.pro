# Messages between the map page and the app are kotlinx.serialization classes;
# the serialization plugin keeps what it needs. Every other library brings its
# own rules. A missing one doesn't fail the build, in CI or anywhere: R8 strips
# what a library reaches by reflection, and the app crashes when it runs. So
# install a release build and try what changed (AGENTS.md, "Test the release
# build").

# The markdown renderer's lexer (intellij-markdown's _GFMLexer, made by JFlex)
# unpacks its tables as it starts, each from a long string constant: the
# transition table's is 15,818 characters, a 31 KB string. The library hands
# each string once to a function that unpacks it in a loop, holding it in a
# register throughout. R8 inlined those functions into the lexer's static setup
# and loaded the string afresh, with const-string, on every turn of the loop.
# Android 15's ART (and phones on Android 12 to 14 that got it as an update)
# keeps what a const-string loaded in its interpreter's per-thread cache, and
# its mark-compact collector sweeps that cache, leaving an entry it can't mark
# as it was. So a collection during the loop can lose the string while the loop
# reloads it, and the next turn calls charAt on null, or crashes in native code.
# The lexer's class then stays failed for the rest of the process, and every
# note and answer shows blank. (Android 16's ART empties that cache at each
# collection instead.) Kept as they are, these functions get the string as an
# argument and hold it for the whole loop. Don't add allowoptimization: it lets
# R8 inline them, or move the constant into them, again.
# scripts/long-strings.py fails CI's release builds if this shape comes back,
# here or in any other library.
-keepclassmembers,allowobfuscation class org.intellij.markdown.**Lexer$Companion {
    int zzUnpack*(java.lang.String, int, int[]);
}
