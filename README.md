# MultiTool

Android-native bootable media and recovery toolkit.

## Current capabilities
- Android USB host discovery and permission flow.
- USB Mass Storage Bulk-Only Transport (BOT) writer.
- SCSI READ CAPACITY, WRITE(10)/WRITE(16), READ(10)/READ(16), and SYNCHRONIZE CACHE.
- Bounded streaming writes with capacity and sector-alignment checks; the selected USB target identity and freshly queried capacity/sector size are revalidated immediately before writing. After image inspection, MultiTool records an exact-size SHA-256 fingerprint and rechecks the entire source immediately before flashing, blocking changed, truncated or extended files.
- Read-only image inspection validates primary and backup GPT headers, CRC32 checksums and partition-array consistency through seekable file access, decodes legacy MBR primary partitions with bounds checks, detects Android sparse images (which require expansion before raw flashing), and identifies ISO 9660 volume descriptors without assuming an ISO is bootable.
- Automatic pre-flash inspection blocks malformed GPT/MBR layouts. Android sparse v1 images are streamed into an app-private raw-image cache, with RAW/FILL/DONT_CARE/CRC32 chunk handling, expanded-size limits, checksum validation, and cooperative cancellation checks throughout bounded reads/writes; the expanded image is then inspected, flashed, and read-back verified. Unknown raw formats remain warning-only.
- Read-back verification with source/device SHA-256 comparison.
- SCSI REQUEST SENSE diagnostics for failed commands, including fixed/descriptor sense decoding and explicit BOT phase-error reporting.
- Seekable ISO9660/El Torito inspection validates the boot catalog and probes bounded ISO directory metadata for Windows setup payloads (BOOT.WIM, INSTALL.WIM/ESD, BOOTMGR and EFI boot files). Windows inspection reports whether a validated hybrid MBR exists and warns when raw image writing alone is unlikely to produce bootable Windows USB media. It flags install.wim/install.esd payloads above FAT32's per-file limit and identifies the need for valid .swm splitting. It also identifies common Linux boot-file layouts and checks for a valid hybrid MBR before recommending raw USB use. UDF Type 1 partition maps, file-set/root-directory metadata, file entries, allocation descriptors, AED continuations, and indirect entries are traversed, including cross-partition references. Type 2 virtual/sparable/metadata maps are identified and reported but are not traversed. Actual Windows FAT32 splitting and NTFS media creation are not implemented yet. The in-app inspector opens images through a seekable file descriptor so ISO-specific Windows/Linux analysis is used from the actual UI, not just from tests.
- Official Google ChromeOS and ChromeOS Flex recovery catalog search by model, manufacturer, board, and version.
- Recovery ZIP download, extraction, catalog-size validation, and SHA-1 verification before the image is selected for flashing.
- Official Brunch latest-release discovery, CPU-generation-to-recovery-board guidance, and SHA-256-verified framework archive download.
- GitHub Actions unit-test and debug APK build.

## Android sparse image expansion

Android sparse v1 images are expanded automatically before flashing. The expander streams RAW, FILL, and DONT_CARE chunks, validates optional per-chunk and final CRC32 checksums, rejects malformed/truncated layouts and unexpected trailing data, and enforces a 64 GiB expanded-size ceiling. DONT_CARE regions are materialized as zero-filled bytes so the output is a complete raw image. The expanded image is stored temporarily in app-private cache, then goes through the normal GPT/MBR preflight and USB read-back SHA-256 verification. Temporary expanded files are deleted after success or failure. This is a streaming conversion; it does not require the expanded image to fit in memory.

## Project roadmap

See [ROADMAP.md](ROADMAP.md) for the full multi-OS completion checklist and per-commit progress log. The roadmap is updated in the same commit as each implementation change.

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


## Brunch preparation

MultiTool retrieves the latest Brunch release metadata from the official sebanc/brunch GitHub repository, selects the framework archive, and verifies its published GitHub SHA-256 digest after download. The archive is large; the app checks available cache storage before downloading.

The built-in board suggestions follow Brunch's published guidance: Intel 10th generation -> jinlon; Intel 11th-13th generation -> voxel; Intel 14th generation/Core Ultra -> kanix; AMD Ryzen -> gumboz. Confirm compatibility against the upstream project before proceeding.

**This is preparation only.** Brunch's installer creates a partitioned ChromeOS disk image using Linux tools and root privileges. Android does not currently run that installer in MultiTool, so downloading the framework does not produce a bootable Brunch image and does not flash a USB. Brunch targets compatible x86-64 UEFI computers; ARM devices and virtual machines are unsupported by upstream guidance.

Upstream: https://github.com/sebanc/brunch


### Brunch framework archive preparation

After verifying the official release archive digest, MultiTool can inspect the gzip-compressed tar archive and extract the four expected installer components into an app-private preparation folder: \`chromeos-install.sh\`, \`efi_legacy.img\`, \`efi_secure.img\`, and \`rootc.img\`. It rejects missing/duplicate required files, non-regular entries, invalid declared sizes, truncated entries, and excessive entry counts; unrelated archive entries are not extracted. The archive itself is verified before this step.

This still does not create a ChromeOS disk image. Upstream's installer performs partition-table creation and copies ChromeOS recovery partitions, ROOTC and EFI content. The documented workflow expects Linux and tools such as \`cgpt\` and \`pv\`; Android's normal app sandbox does not provide the privileged loop-device, mount and block-device environment assumed by that script. See the [upstream build/installation notes](https://github.com/sebanc/brunch/blob/main/Readme/Building.md) and [Windows installation guide](https://github.com/sebanc/brunch/blob/main/Readme/install-with-windows.md).


### Exporting prepared Brunch files

After MultiTool verifies and prepares the Brunch framework, use **Export Brunch bundle (ZIP)** to save the four installer files and a SHA-256 manifest through Android’s system save-file picker. The export is a portable framework bundle; it is not a completed ChromeOS disk image.


### Brunch Linux image build kit

When a ChromeOS recovery `.bin` is selected and the framework is prepared, MultiTool can export a self-contained Linux build-kit ZIP. It contains the four Brunch framework files, the selected recovery image, SHA-256 checksums, and a helper that invokes the official `chromeos-install.sh` to create a 16 GiB image file on an x86_64 Linux host. The helper refuses `/dev` targets and existing output files; it creates an image file only. Extract the ZIP and run `sudo bash build-brunch-image.sh [output.img]` on a compatible Linux host with `cgpt`, `pv`, `sha256sum`, root access and at least 20 GiB free. The recovery SHA-256 records integrity, not independent proof of Google origin. See the [upstream Linux guide](https://github.com/sebanc/brunch/blob/main/Readme/install-with-linux.md).


## Windows media planning foundation

MultiTool now has a pure, unit-tested Windows media layout planner. It calculates a 1 MiB-aligned single-partition GPT layout for UEFI/FAT32 and MBR layout for legacy BIOS/FAT32 or NTFS, checks logical-sector alignment and partition bounds, and enforces the MBR 32-bit partition-size limit. It rejects UEFI/NTFS until a validated EFI-NTFS bootloader path exists. For FAT32 it identifies when a large `install.wim` requires genuine WIM-aware `.swm` segmentation and rejects oversized `install.esd` rather than incorrectly splitting arbitrary bytes.

**Planning only:** the planner does not write a partition table, format FAT32/NTFS, install boot code, split WIM files, or copy Windows setup files. Those remain separate implementation and validation steps.
