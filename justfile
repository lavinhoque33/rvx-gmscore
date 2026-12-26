# Modified by lavin33, 2026-12-04
gradle := "flock --close ~/.rvx-build.lock ./gradlew --no-daemon -Dorg.gradle.jvmargs=-Xmx3g"

check:
    {{ gradle }} :play-services-core:assembleMapboxUserDebug :play-services-core:assembleMapboxLiteDebug

# Local unsigned APKs. Use arm or intel for mixed 32/64-bit clients, split for individual ABIs plus universal.
release profile="universal":
    {{ gradle }} :play-services-core:assembleMapboxUserRelease -PrvxNative={{quote(profile)}}

# Same package and signing key; keeps QR/barcode scanning without face detection or document scanning.
lite profile="universal":
    {{ gradle }} :play-services-core:assembleMapboxLiteRelease -PrvxNative={{quote(profile)}}
