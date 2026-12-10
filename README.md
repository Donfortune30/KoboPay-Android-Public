# KoboPay Android

Android application source and build automation.

## Build requirements
- JDK 17
- Android SDK 35
- Included Gradle wrapper

## Build
./gradlew testDebugUnitTest assembleDebug --no-daemon

## APK output
app/build/outputs/apk/debug/app-debug.apk

## Security boundary
This repository contains Android client source only.
Backend services, database infrastructure, production credentials,
operator secrets and production signing keys must remain private.
Never commit real credentials or signing material.
