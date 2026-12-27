# Modified by lavin33, 2026-12-04
# Zipflinger compresses the native libraries of both editions in memory.
gradle := "flock --close ~/.rvx-build.lock ./gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx6g"

check:
    {{ gradle }} :play-services-core:assembleMapboxUserDebug :play-services-core:assembleMapboxLiteDebug

# Local unsigned APKs. Use arm or intel for mixed 32/64-bit clients, split for individual ABIs plus universal.
release profile="universal":
    {{ gradle }} :play-services-core:assembleMapboxUserRelease -PrvxRelease -PrvxNative={{quote(profile)}}

# Same package and signing key; keeps QR/barcode scanning without face detection or document scanning.
lite profile="universal":
    {{ gradle }} :play-services-core:assembleMapboxLiteRelease -PrvxRelease -PrvxNative={{quote(profile)}}

# Produce the unsigned inputs for offline signing. No keys are passed to Gradle.
artifacts:
    #!/usr/bin/env bash
    set -euo pipefail
    root=play-services-core/build/outputs/apk
    mkdir -p dist
    mkdir dist/unsigned
    for profile in arm intel universal; do
        {{ gradle }} -PrvxRelease -PrvxNative="$profile" \
            :play-services-core:assembleMapboxUserRelease :play-services-core:assembleMapboxLiteRelease
        # Gradle replaces the same output directory on the next profile.
        cp "$root"/mapboxUser/release/*.apk "dist/unsigned/full-$profile.apk"
        cp "$root"/mapboxLite/release/*.apk "dist/unsigned/lite-$profile.apk"
    done
