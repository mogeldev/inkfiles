# Keep the application bootstrap and the transport it registers: DavClient names
# HttpUrlTransport by reflection, so shrinkers would otherwise drop it.
-keep class com.dsh.inkfiles.InkfilesApp { *; }
-keep class com.dsh.inkfiles.android.HttpUrlTransport { *; }
-keep class * implements com.dsh.inkfiles.dav.Transport { *; }
-keep class com.dsh.inkfiles.FilesProvider { *; }

# Activities and the content provider are referenced from the manifest only.
-keep class * extends android.app.Activity { *; }
-keep class * extends android.content.ContentProvider { *; }

# MimeTypeMap is looked up reflectively, but only on Android where it always exists.
-dontwarn android.webkit.**
