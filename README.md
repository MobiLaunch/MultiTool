# MultiTool

Android-native bootable media and recovery toolkit.

## Initial foundation
- Android USB host discovery starter UI.
- USB Mass Storage Bulk-Only Transport (BOT) foundation.
- SCSI READ CAPACITY, WRITE(10)/WRITE(16), and SYNCHRONIZE CACHE.
- Bounded streaming writes with capacity and sector-alignment checks.
- Compose app and GitHub Actions CI.

## Build
Requires JDK 17 and Android SDK 35.
`gradle testDebugUnitTest`
`gradle assembleDebug`

## Safety
Flashing overwrites the selected USB device. Confirm the target carefully. Android USB host support and device compatibility vary. Read-back verification and interrupted-write recovery are hardening priorities.
