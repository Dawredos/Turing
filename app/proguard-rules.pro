# OSMdroid
-dontwarn org.osmdroid.**
-keep class org.osmdroid.** { *; }

# WebRTC (Interkom Internet): R8 tidak boleh mengganti nama; ada pemanggilan refleksi untuk jitter buffer
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**
