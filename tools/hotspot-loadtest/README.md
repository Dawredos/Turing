# Uji protokol Hotspot (JVM, loopback)
Murni JVM; TIDAK menggantikan uji di perangkat Android.
```
KC=kotlinc   # Kotlin 2.0.x
SRC=app/src/main/java/com/turing/rider/hotspot
$KC $SRC/HotspotProtocol.kt $SRC/HotspotServer.kt $SRC/HotspotClient.kt -d out/core
$KC -cp out/core tools/hotspot-loadtest/FunctionalTest.kt -d out/func
java -cp out/core:out/func:kotlin-stdlib.jar FunctionalTestKt          # 34 pemeriksaan
$KC -cp out/core tools/hotspot-loadtest/LoadTest.kt -d out/load
# host di satu proses, klien di proses lain:  LoadTestKt host  |  LoadTestKt clients <port> <token> <N> <pembicara> <detik> [musik]
```
