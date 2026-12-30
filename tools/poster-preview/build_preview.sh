#!/bin/bash
# Kompilasi gaya poster + penyangga android.graphics lalu render PNG. Pakai: build_preview.sh [argumen PosterPreview]
set -e
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
KC=${KC:-kotlinc}
OUT=${OUT:-/tmp/poster-build}
SRC=$ROOT/app/src/main/java/com/turing/rider/ui/poster
mkdir -p $OUT
EXTRA=""
[ -f "$ROOT/tools/poster-preview/stub_rest.kt" ] && [ -z "$NOSTUB" ] && EXTRA="$ROOT/tools/poster-preview/stub_rest.kt"
$KC $ROOT/tools/poster-preview/fake/FakeAndroidGraphics.kt $SRC/PosterStylesCore.kt $SRC/PosterStyles[A-Z].kt $ROOT/tools/poster-preview/PosterPreview.kt $EXTRA -d $OUT 2>&1 | grep -v "^warning" || true
java -Djava.awt.headless=true -cp "$OUT:${STDLIB:-/tmp/kt/kotlinc/lib/kotlin-stdlib.jar}" com.turing.rider.ui.poster.PosterPreviewKt "$@"
