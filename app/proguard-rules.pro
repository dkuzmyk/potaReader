# commonmark loads entity data from a resource; keep the resource-bearing class.
-keep class org.commonmark.internal.util.Html5Entities { *; }
-dontwarn org.commonmark.**
