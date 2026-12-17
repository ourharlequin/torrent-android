# JNI-код libtorrent обращается к Java-классам по именам
-keep class org.libtorrent4j.swig.** { *; }
-dontwarn org.libtorrent4j.**
