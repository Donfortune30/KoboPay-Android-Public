# KoboPay Android

Public Android application source for KoboPay.

## Build

Requirements: JDK 17, Android SDK 35, Gradle wrapper.

Run `./gradlew :app:assembleDebug` to build a debug APK.

This repository is intended for Android client source and build automation only. Backend services, database migrations, operator infrastructure, production credentials, and signing keys remain in the private repository.

Debug APKs are for development and testing. A distributable release requires the privately managed signing identity and a reviewed release process.
