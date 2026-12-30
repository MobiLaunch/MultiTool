# MultiTool

Android-native bootable media and recovery toolkit.

## Current capabilities
- Android USB host discovery and permission flow.
- USB Mass Storage Bulk-Only Transport (BOT) writer.
- SCSI READ CAPACITY, WRITE(10)/WRITE(16), READ(10)/READ(16), and SYNCHRONIZE CACHE.
- Bounded streaming writes with capacity and sector-alignment checks.
- Read-back verification with source/device SHA-256 comparison.
- Official Google ChromeOS and ChromeOS Flex recovery catalog search by model, manufacturer, board, and version.
- Recovery ZIP download, extraction, catalog-size validation, and SHA-1 verification before the image is selected for flashing.
- GitHub Actions unit-test and debug APK build.

## Build
Requires JDK 17 and Android SDK 35.

```bash
gradle testDebugUnitTest
gradle assembleDebug
```

## ChromeOS recovery sources
MultiTool loads Google's public recovery inventory from:
https://dl.google.com/dl/edgedl/chromeos/recovery/recovery2.json

ChromeOS Flex inventory: https://dl.google.com/dl/edgedl/chromeos/recovery/cloudready_recovery2.json

The catalog is fetched at runtime; no recovery images are bundled in the app. Downloads are restricted to HTTPS on the exact `dl.google.com` host; redirects are rejected rather than followed to an unverified host. ZIP extraction selects the catalog-named image and enforces its expected size to reduce archive-confusion and oversized-entry risks. MultiTool verifies the extracted image against the catalog's expected image size and SHA-1 before selecting it.

## Safety and limitations
Flashing permanently overwrites the selected USB device. Confirm the target carefully. Keep the phone powered and the USB drive connected throughout writing and verification. A failed or interrupted flash can leave the drive incomplete.

Android USB host support and individual USB bridge compatibility vary. CI validates compilation and unit tests; physical OTG testing is still required. ChromeOS recovery images are device-specific. Use the exact model/board recovery image and follow Google's recovery instructions.
