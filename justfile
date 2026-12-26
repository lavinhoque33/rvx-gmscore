# Modified by lavin33, 2026-12-04
gradle := "flock --close ~/.rvx-build.lock ./gradlew --no-daemon -Dorg.gradle.jvmargs=-Xmx3g"

check:
    {{ gradle }} :play-services-core:assembleMapboxUserDebug

# Local unsigned APK only. Signing and publication are outside this development fork.
release:
    {{ gradle }} :play-services-core:assembleMapboxUserRelease
