# MultiTool completion roadmap

This is the source-of-truth progress tracker for reaching a dependable, usable Android app that can prepare and write bootable/recovery media for the supported OS families. Update this file in the same commit as every implementation commit. A check mark means implemented and covered by automated tests where practical; it does **not** imply physical-device validation unless explicitly stated.

## Status key
- [x] Implemented in the repository (CI-tested unless noted).
- [~] Partially implemented; remaining work is listed.
- [ ] Not implemented yet.

## Current checkpoint

- Design direction: adopt the public [Material 3 Expressive guide](https://github.com/Ivorisnoob/Material-3-Expressive-Guide-For-you-AI) as the visual reference. The app uses stable Material 3 1.4.0 with the Compose 2025.09.00 BOM, preserving the expressive visual language through a high-contrast indigo/jade palette, rounded tonal surfaces, a scrollable layout, strong hero hierarchy and clear progress feedback. The library's newest expressive APIs were deliberately avoided because their Compose 1.12 dependency requires AGP 9.1 / compileSdk 37.
- PR #4 merged to main at [c2c6b64](https://github.com/MobiLaunch/MultiTool/commit/c2c6b6493b26ffeaa6567eb4574c5007478bab80); Material 3 redesign, bounded flash history and privacy-safe diagnostics passed Android CI run [#237](https://github.com/MobiLaunch/MultiTool/actions/runs/52907364481). PR #5 merged at [f9d3bb7](https://github.com/MobiLaunch/MultiTool/commit/f9d3bb717f360fe7b430bf56513a5bd8e5ba806e); independent ChromeOS/ChromeOS Flex catalog caches, atomic writes, 24-hour freshness, stale/offline fallback and cache provenance passed the WIM smoke, JVM, APK and native instrumentation checks. PR #6 merged at [9c0adf6](https://github.com/MobiLaunch/MultiTool/commit/9c0adf61f5cf9df22357dd4c10a4254fc98d591e); exact, case-insensitive target-board matching now disables Chromebook recovery downloads until the user confirms the target board, and ChromeOS Flex is clearly distinguished. Android CI run [#244](https://github.com/MobiLaunch/MultiTool/actions/runs/52914368646) passed the WIM smoke, JVM, APK and native instrumentation checks. ChromeOS and ChromeOS Flex recovery downloads now preflight space for the ZIP and extracted image coexisting plus a 64 MiB reserve; the check is covered by JVM tests. The next milestone hardens GPT metadata integrity (unique partition GUIDs, reserved fields and protective-MBR consistency).

- Latest verified CI before current GPT hardening: **Run #280 — PASS**. GPT hardening commit [7185637](https://github.com/MobiLaunch/MultiTool/commit/7185637aa6aa789a63d618798be7612d755dd06b) compiled and passed the real WIM smoke test, but CI run [#284](https://github.com/MobiLaunch/MultiTool/actions/runs/53020371364) failed in GPT unit fixtures: the test incorrectly treated bytes inside the unique partition GUID as a reserved field, and legacy synthetic fixtures omitted the newly required disk GUID. Correcting the standards mismatch and fixtures in the follow-up. (GPT/MBR partition-overlap validation and Brunch layout regression checks; unit tests, debug APK and native instrumentation). (real WIM capture/split/verify/rejoin/apply smoke test + unit tests + debug APK build) (unit tests + debug APK build). The Windows UEFI Flash action is connected to the FAT32/GPT creation pipeline. Pinned wimlib 1.14.5 now builds into the Android APK, and streamed WIM staging plus staged-SWM USB-plan integration are implemented; the SAF/UI Flash path invokes the native splitter using UDF-backed streams, and the pinned host wimlib smoke test has now captured, split, verified, rejoined and applied a real WIM fixture; physical USB/Windows setup validation remains. When UDF provides a verified size above FAT32's limit, the catalog path now returns an explicit split-required result before rejecting ISO9660's ambiguous 32-bit length. Runs #158 and #159 caught a malformed test assertion insertion; corrected in [b419d5b](https://github.com/MobiLaunch/MultiTool/commit/b419d5bc5e9f5291c748d02d23b0905235587f23), verified by run #160.
- Latest verified implementation: [505071e](https://github.com/MobiLaunch/MultiTool/commit/505071e6770f4a2dfb2352679d9b2d6121a1343a) — persist flash-session state and recover interrupted operations; Android CI run [#226](https://github.com/MobiLaunch/MultiTool/actions/runs/52903211632) PASS. Previous: [6f3440c](https://github.com/MobiLaunch/MultiTool/commit/6f3440cb864d52bcd3a0ae87acc1e5e5b9d1fe66) — active-operation throughput telemetry; CI #225 PASS. Previous verified implementation: [271ff13](https://github.com/MobiLaunch/MultiTool/commit/271ff13025c8596b5cbba25709450aa368ec51bb) — cancel an active flash when its USB target is detached; CI pending. Previous verified implementation: [c8301de](https://github.com/MobiLaunch/MultiTool/commit/c8301de15e2fc2da2b08b025f5213bd3282be25e) — update Windows UEFI test fixtures for the required EFI BCD store; CI run [#154](https://github.com/MobiLaunch/MultiTool/actions/runs/52851417645) PASS.
- Latest feature implementation: FAT32 file streaming, VFAT directory entries, directory-tree planning, mirrored FAT commit, ordered Windows FAT32 pipeline, exact-size source preflight, ISO9660 catalog streaming and Windows ISO-to-FAT32 payload preparation are CI-tested. Target-level GPT/MBR + FAT32 metadata planning is CI-tested. A unified USB operation now writes and verifies the filesystem payload before committing the partition table. The UEFI USB path uses the dedicated WindowsUsbMediaPreparer; GPT tests verify EFI type, partition GUID and disk GUID. The Flash confirmation routes Windows ISOs through the UEFI FAT32/GPT pipeline; UDF file sizes are cross-checked against ISO9660 before copying; malformed UDF metadata is converted into a safe preflight rejection rather than escaping into the flash flow. Linux ISO raw writing is allowed only for validated hybrid MBR images; non-hybrid optical-only ISOs are blocked before opening the USB target. Windows UEFI preflight now requires an EFI fallback loader (x64 or ARM64) and the EFI BCD store rather than accepting BIOS BOOTMGR alone. Run #153 exposed older test fixtures missing the newly required BCD file; those fixtures are updated in this follow-up. Physical USB boot validation remains. Oversized install.wim files are now transformed into validated SWM parts through the pinned wimlib engine; the host smoke test verifies split/rejoin/apply on a real WIM fixture. A new bounded ISO9660 file catalog now exposes direct per-file streams for supported contiguous extents and refuses incomplete manifests when unsupported multi-extent/interleaved files are present. The Windows write pipeline fingerprints every source before formatting and verifies that copied source hashes still match. ISO9660 source catalog streams ordinary contiguous files; unsupported multi-extent/interleaved records are rejected. Every UDF path overlapping the ISO manifest is size-checked case-insensitively; duplicate UDF paths and size disagreements block destructive writes. CI run #133 validates the current tree.
- Serializer validation runs #89, #90 and #91 failed on the same incorrect backup GPT entry-array LBA test expectation; corrected in [9cfa817](https://github.com/MobiLaunch/MultiTool/commit/9cfa817fe2b3dce6aeac682b4ec46e04d7f19340), verified by run [#92](https://github.com/MobiLaunch/MultiTool/actions/runs/52832359282).
- Latest verified feature commit: [82c8e19](https://github.com/MobiLaunch/MultiTool/commit/82c8e19d2c486fa2af832e4a3fce0ed8f431b730) — FAT32 test geometry aligned to the declared cluster count; CI run [#141](https://github.com/MobiLaunch/MultiTool/actions/runs/52846127357) PASS.
- Latest implementation commit before current work: [9e9d02d](https://github.com/MobiLaunch/MultiTool/commit/9e9d02d638e72e2f14fbcc2cc648d9a03e755606) — reject overlapping GPT and MBR partition layouts; CI run [#280](https://github.com/MobiLaunch/MultiTool/actions/runs/53014675680) PASS.
- Physical USB/OTG validation: **not yet performed**.
- “Usable for all remaining OSes” means the app can create or write valid media for each listed target, verify the result, and explain any host/device compatibility limitation. A downloaded archive or exported helper bundle alone does not count as completed media creation.

## 1. Core USB and destructive-operation foundation

- [x] Android USB-host discovery and permission request flow.
- [x] USB Mass Storage Bulk-Only Transport (BOT) command path.
- [x] SCSI capacity discovery and READ/WRITE(10)/(16), cache sync.
- [x] Bounded streaming writes, sector alignment, and cancellation checks.
- [x] Read-back SHA-256 verification.
- [x] SCSI REQUEST SENSE diagnostics and BOT phase-error reporting.
- [x] Pre-flash image inspection and GPT/MBR bounds/CRC validation.
- [x] Read selected target capacity/sector size before enabling Flash; reject oversized images.
- [x] Revalidate the selected USB device ID/vendor/product and freshly queried capacity/sector size immediately before the destructive write.
- [~] USB detach during an active flash now requests cancellation for the matching device; the bounded writer path performs best-effort flush and connection cleanup. Re-attach refresh, permission revocation, timeout/reset recovery, and physical detach testing remain.
- [~] Cancellation and failure cleanup now best-effort flush completed sectors on every interrupted write, preserve the original error if flushing fails, always close the USB connection even if interface release fails, and request cancellation when the activity is destroyed. Physical detach/timeout testing and more complete operation-state recovery remain.
- [~] Active flash UI reports elapsed time, stage-specific processed bytes and average throughput. Atomic latest-session persistence, interrupted-operation recovery and bounded 20-entry operation history are implemented; exportable diagnostic reports and guided retry actions remain.
- [ ] Add physical-device validation for common USB-A/USB-C OTG adapters, flash drives, SSD enclosures, sector sizes, and large-capacity media.
- [~] Material 3 Expressive visual refresh: expressive theme/motion, custom color system, scroll-safe layout, high-emphasis hero and tonal rounded cards are implemented; adaptive navigation, workflow-specific screens and accessibility/visual regression review remain.

## 2. Image intake, validation, and storage

- [x] SAF image selection and seekable file-descriptor inspection.
- [x] Raw image, ISO9660/El Torito, GPT/MBR, UDF and Android sparse image inspection.
- [x] Android sparse v1 RAW/FILL/DONT_CARE/CRC32 expansion with limits and cancellation.
- [x] Bounded ISO directory traversal for Windows/Linux boot payload detection.
- [x] Capture a full-content SHA-256 fingerprint after inspection; re-read and compare exact size + digest immediately before flashing, blocking changed/truncated/extended sources.
- [x] Archive/image format support: ChromeOS ZIP extraction and Brunch TAR.GZ preparation are bounded and path-safe; GZIP/XZ raw-image selection now stages privately, expands with output caps/cancellation/integrity checks, inspects the expanded disk image before USB access, fingerprints the original compressed source, writes the expanded bytes, verifies USB read-back, and deletes staging on success/failure. Additional disk-container formats remain.
- [~] Add low-storage preflight, cache budgeting, cleanup after process death, and safe handling of Android storage permission loss. ChromeOS recovery download preflight now accounts for the ZIP and extracted image coexisting plus a 64 MiB reserve; broader cache budgeting and cleanup after process death remain.
- [ ] Add checksum/signature metadata display and provenance warnings; distinguish integrity hashes from authenticated publisher signatures.
- [ ] Expand malformed/truncated/hostile image test fixtures and fuzz/property tests for parsers.

## 3. Windows installation USB

- [~] Inspect Windows ISO9660/UDF layout, El Torito boot catalog, EFI/BIOS boot files, BOOT.WIM and INSTALL.WIM/ESD.
- [~] Detect install.wim/esd files exceeding FAT32's 4 GiB per-file limit and report that splitting is needed. A tested staged-.swm manifest validator checks Windows Setup naming/order and bounds. Prepared USB plans now accept exact staged SWM stream providers and route them through source preflight, hashing, copying and read-back verification; a pinned wimlib 1.14.5 native split engine, UDF extent streaming, SAF/UI Flash integration, cancellation/progress reporting and SWM signature validation are implemented; the host real-WIM smoke test passes, while physical USB and real Windows installer boot validation remain.
- [~] Add a tested pure-Kotlin Windows media planner for GPT/UEFI FAT32 and MBR/legacy BIOS FAT32/NTFS, 1 MiB alignment, target bounds, MBR size limits, and WIM/ESD large-file decisions. Partition-table writing is implemented; FAT32 initialization, WIM-aware splitting and file copy remain.
- [ ] Implement a supported NTFS path for large Windows payloads, including a clearly validated UEFI boot strategy rather than assuming every firmware boots NTFS.
- [~] Generate FAT32 BPB/boot sectors, FSInfo and backup copies, calculate FAT32 geometry, emit reserved FAT entries, and initialize both complete FAT copies plus the root-directory cluster through bounded USB writes with read-back checks. Windows file-manifest preflight, contiguous cluster allocation, mirrored FAT-sector updates, bounded per-file streaming, directory-tree planning, directory/FAT commit, ISO9660 source streams and Windows ISO payload planning are implemented. Target-level orchestration now emits GPT/MBR and FAT32 metadata plans; WIM transformation is implemented and host-smoke-tested; physical OTG validation remains.
- [x] Plan GPT/MBR partition layouts for UEFI and legacy BIOS targets with alignment and partition-bound checks.
- [x] Serialize MBR and GPT structures and write sparse metadata sectors through USB BOT; commit backup GPT first, protective MBR last, flush, then read every metadata sector back for byte-for-byte verification. CI-tested; physical OTG validation remains.
- [ ] Validate Windows 10/11 x64 media layouts and setup bootability in automated fixtures and virtual-machine tests where available.
- [~] Guided Windows installer profile now offers Windows 10/11, x64/ARM64, UEFI/Legacy BIOS, and FAT32/NTFS choices. Only the validated x64 UEFI/GPT/FAT32 path can proceed; ARM64, Legacy BIOS and NTFS selections are explicitly blocked with reasons instead of silently falling through to the UEFI writer. The selected release/architecture are labeled as target intent, not falsely inferred from an ISO filename. End-to-end architecture detection, NTFS/Legacy BIOS writers, and physical/VM boot validation remain.
- [~] Validate Windows file manifests before destination modification: normalize paths, block traversal/Windows device names, detect case-insensitive collisions and file/directory conflicts, enforce FAT32 file-size rules, flag oversized install.wim for WIM-aware splitting, reject oversized install.esd, and preflight capacity with a safety reserve. FAT32 cluster allocation, mirrored FAT-sector metadata generation, bounded per-file data streaming with read-back verification, and VFAT LFN/short-name entry encoding are implemented; directory-tree planning and FAT-sector merge/commit are implemented; UDF-backed source extraction/orchestration and WIM splitting are implemented; real-device/boot validation remains.

## 4. Linux installer and rescue media

- [~] Detect common Linux boot-file layouts and whether an ISO has a valid hybrid MBR. The conservative signature catalogue now distinguishes Ubuntu-family, Debian Live, Fedora-family, Arch Linux, openSUSE and SystemRescue; reports kernel/initrd/root-filesystem, UEFI x64/ARM64, legacy BIOS and boot-configuration evidence; and explicitly leaves bootability unconfirmed when signatures are incomplete. These are path-signature heuristics, not certification.
- [x] Add deterministic tests for Ubuntu, Debian Live, Fedora, Arch, openSUSE and SystemRescue signatures; partial payloads; UEFI x64/ARM64 and legacy BIOS evidence; path normalization; and traversal rejection.
- [x] Support direct raw writing for validated hybrid ISOs and clearly explain when it is the correct method.
- [~] Add a separate file-copy/partition workflow for selected non-hybrid distributions where the bootloader/layout can be reproduced reliably. Initial x64 UEFI/FAT32 manifest and readiness preflight validates loader/config/payload evidence, safe destination paths, FAT32 per-file limits, case-insensitive collisions, directory conflicts, target capacity, and reserved space. A conservative GRUB config auditor now requires supplied config text and confirms literal kernel/initrd references exist in the copy manifest. It also rejects unresolved variables/device expressions and indirect boot dependencies it cannot resolve (root/prefix selection, search, module loading, included configs, loopback and related commands). This still does not reproduce/install the bootloader or write media.
- [~] Add optional checksum verification. A streaming Linux source verifier now fingerprints each manifest file with SHA-256, checks exact byte counts against inspected sizes, and compares caller-supplied expected digests; this does not authenticate an image unless a trusted expected digest is provided. UEFI/legacy BIOS boot-file coverage and documented persistence layouts remain.
- [ ] Build a tested compatibility catalogue (major distributions, rescue tools, architecture, boot mode, raw-vs-extracted method).
- [ ] Test representative Ubuntu/Debian/Fedora/Arch and rescue images; do not label an untested ISO as bootable.

### Linux non-hybrid file-copy preflight — current implementation

- Added a Linux-specific FAT32 manifest planner with traversal/path checks, case-insensitive collision detection, file/directory conflict rejection, per-file FAT32 bounds, overflow-safe capacity accounting, and explicit metadata/safety reserves.
- Added an x64 UEFI readiness gate that requires recognized distribution payload, boot configuration and fallback EFI loader evidence, and blocks legacy BIOS, ARM64, generic layouts, incomplete payloads, or a manifest missing its loader. A conservative GRUB auditor checks literal kernel/initrd references against the manifest and rejects unresolved variables/device expressions plus unsupported indirect dependencies (device/root selection, module loading, included configs and loopback); only `boot/grub/grub.cfg` is accepted in this initial path. This is preflight only; no non-hybrid USB writer is enabled yet.
- Added deterministic planner and readiness regression tests.
- Added a streaming per-file SHA-256 verifier with exact-size checks, optional expected-digest comparisons, and rejection of unsafe/duplicate/unlisted checksum paths. A computed fingerprint detects later changes only when persisted and rechecked; it is not source authenticity by itself.

### Linux compatibility expansion — current implementation

- Added conservative openSUSE installer and SystemRescue payload signatures.
- Added explicit UEFI x64, UEFI ARM64 and legacy BIOS loader evidence to the profile summary.
- Added regression fixtures for each new signature family and boot-mode evidence. No real-world ISO bootability is claimed until representative images are exercised on hardware.

## 5. ChromeOS and ChromeOS Flex recovery

- [x] Search official Google ChromeOS recovery catalog by model, manufacturer, board and version.
- [x] Search ChromeOS Flex recovery catalog.
- [x] Download recovery ZIP, extract the catalog-named image safely, and validate catalog size/SHA-1.
- [x] Select the verified recovery image for the existing raw flash + read-back verification path.
- [x] Extract only one exact root-level catalog-named ZIP entry into a unique temporary file; reject nested basename matches, unsafe catalog filenames, duplicate matching entries, size mismatches, and SHA-1 mismatches before selecting the image.
- [~] Add stronger catalog refresh/cache/offline behavior and clear device-board matching warnings. Independent versioned caches, 24-hour freshness, forced refresh, atomic persistence, clearly labeled stale-cache fallback, and exact target-board matching with a download gate are implemented; physical USB and target-device validation remain.
- [ ] Test current ChromeOS and Flex recovery images end-to-end on physical USB media and target Chromebook hardware.

## 6. Brunch (ChromeOS on compatible x86-64 PCs)

- [x] Discover official Brunch release metadata and verify the published archive SHA-256.
- [x] Inspect and extract the expected Brunch framework components safely.
- [x] Export a checksummed framework bundle.
- [x] Export a Linux build-kit ZIP containing recovery image, framework, manifest and a guarded helper that creates an image file.
- [~] The app does **not** yet build a Brunch disk image itself or flash a completed Brunch image directly.
- [x] Brunch image preflight now requires each expected EFI/STATE/KERN/ROOT label exactly once and rejects overlapping partition extents before classifying an image as raw-flash compatible; duplicate-label and overlap fixtures are covered by unit tests.
- [ ] Decide and implement the supported build execution path: Android-compatible userspace builder where technically viable, or a reliable companion Linux build handoff with clear prerequisites.
- [ ] Generate and validate the partitioned Brunch image, including ChromeOS/ROOTC/EFI layout and checksum manifest.
- [ ] Add compatibility checks for supported Intel/AMD generations and recovery-board selection; keep unsupported hardware clearly blocked.
- [ ] Add direct USB flash and read-back verification of a completed Brunch image.
- [ ] Test the produced image on representative compatible x86-64 UEFI hardware.

## 7. macOS recovery and installer media

- [~] UDF inspection exists, but a complete macOS media creation workflow is not implemented.
- [ ] Define supported inputs precisely: user-provided official macOS installer packages, supported restore images, or existing disk images. Do not assume arbitrary .dmg/.pkg/.ipsw files can be raw-flashed into a bootable installer.
- [ ] Implement safe inspection of supported Apple image/package formats and identify Intel vs Apple-silicon restore/install workflows.
- [ ] Implement a valid macOS installer-media path. Where Apple's createinstallmedia or host-only tooling is required, provide a companion Mac handoff instead of falsely claiming Android created a bootable installer.
- [ ] Support supported recovery/restore image writing only when its format and target hardware requirements are validated.
- [ ] Add checksums, source/provenance display, compatibility warnings and clear Apple hardware requirements.
- [ ] Test supported workflows on actual Intel/T2 and Apple-silicon Mac hardware; document what cannot be created directly from Android.

## 8. Hackintosh / OpenCore boot media

- [~] The app currently advertises OpenCore EFI as a target, but a complete EFI builder/installer is not implemented.
- [ ] Define user-supplied OpenCore payload workflow; do not bundle third-party kexts, firmware files or proprietary macOS installers without permission.
- [ ] Create/format a standards-compliant EFI System Partition (FAT32) and safely install a supplied OpenCore EFI tree.
- [ ] Validate OpenCore directory structure, required BOOTx64.efi/OpenCore.efi files, config.plist syntax and required drivers/kext references.
- [ ] Add architecture/firmware mode checks (UEFI x64 first; document unsupported legacy/ARM paths).
- [ ] Add optional config validation against a pinned compatible ocvalidate release and explain warnings without silently rewriting user configs.
- [ ] Provide a separate workflow to combine a user-supplied macOS installer with OpenCore only where the installer media creation path is supported.
- [ ] Test boot-menu visibility and OpenCore loading on a hardware compatibility matrix; never claim that generic EFI media guarantees macOS hardware compatibility.

## 9. App experience and operational reliability

- [~] Existing Compose workflow covers image selection, USB target selection, progress and destructive confirmation.
- [ ] Split the large activity into testable UI, view-model, storage, catalog and writer components.
- [ ] Add dedicated OS workflow cards/wizards with readiness checks and plain-language explanations.
- [~] Persist the latest flash-session state and a bounded 20-entry operation history, including stage, processed bytes, throughput, result and recovery warning. The UI shows recent operations and can share a plain-text diagnostic report; guided retry actions remain.
- [ ] Add download queue/progress, pause/cancel where safe, retry/backoff and resumable catalog downloads.
- [ ] Add accessibility checks, large touch targets, screen-reader labels, dark/light themes and rotation/process-death handling.
- [ ] Add privacy/security review for downloads, archive extraction, URI handling, temporary files and external helper execution.

- [~] Write/Download/History tabs, auto-inspection, USB auto-refresh, clear history. Fixed USB permission mutability, activity recreation cancelling writes, compressed sparse/Windows handling and stale staging files. CI and device checks pending.

- [~] Optional expected SHA-256 check that blocks writing on mismatch, download cleanup, download cancel, finish notification. CI and device checks pending.

- [~] Active write no longer owned by the Activity; added ready-wait for new drives and tolerance for unsupported cache flush. Untested on hardware; CI pending.

## 10. Release readiness

- [ ] Complete automated unit/instrumentation coverage and CI APK build for every merge.
- [ ] Add emulator tests for UI state, permissions, process recreation and failure handling.
- [ ] Complete physical OTG write + verify test matrix on Android devices and USB media.
- [ ] Complete per-OS media boot tests on real target hardware or supported VMs; record exact versions and limitations.
- [ ] Add user-facing quick-start guides, supported-format matrix, troubleshooting and data-loss warnings.
- [ ] Configure versioning, signing, release APK/AAB, reproducible build notes and release artifact retention.
- [ ] Publish a first usable release only when every OS workflow marked “supported” has a verified creation/write path and documented limitations.

## Recent reliability work

| Commit | Change | CI / validation |
|---|---|---|
| [271ff13](https://github.com/MobiLaunch/MultiTool/commit/271ff13025c8596b5cbba25709450aa368ec51bb) | Cancel an active flash when its matching USB target is detached; unregister the receiver on activity teardown | CI pending |
| [83cd1f4](https://github.com/MobiLaunch/MultiTool/commit/83cd1f49ee17e63178c983b7887fa33d7f4148f9) | Invoke Android emulator instrumentation through a standalone bash script | PASS — Android CI run [#221](https://github.com/MobiLaunch/MultiTool/actions/runs/52897019486) |
| [f9d3bb7](https://github.com/MobiLaunch/MultiTool/commit/f9d3bb717f360fe7b430bf56513a5bd8e5ba806e) | Add independent ChromeOS / ChromeOS Flex catalog caching, refresh and offline fallback; surface cache provenance in the recovery UI | PASS — Android CI run [#241](https://github.com/MobiLaunch/MultiTool/actions/runs/52911221600) |

## Commit tracking rule

Every implementation commit must update the relevant checkboxes above in the **same commit**, add a dated entry below with the short SHA, summary, and CI result, and keep the “Current checkpoint” accurate. If a commit is awaiting CI, label it **CI pending** until tests and APK build complete. If a feature is only an exported helper or preparation bundle, keep its task partial rather than marking the OS workflow complete.

## Commit log

| Commit | Change | CI / validation |
|---|---|---|
| [e62d4c3](https://github.com/MobiLaunch/MultiTool/commit/e62d4c34db4eb850069fa110a10171d41ee29d45) | Add host-side real WIM capture/split/verify/rejoin/apply smoke test and preserve cancellation through native WIM preparation | PASS — Android CI run [#204](https://github.com/MobiLaunch/MultiTool/actions/runs/52871723920); real WIM smoke test, 192 unit tests and debug APK build passed |\| [6f3440c](https://github.com/MobiLaunch/MultiTool/commit/6f3440cb864d52bcd3a0ae87acc1e5e5b9d1fe66) | Show elapsed time, processed bytes and average transfer rate during active USB operations | CI pending |
n| [e6042f0](https://github.com/MobiLaunch/MultiTool/commit/e6042f01c2767da2d3c722d82fea78d445755fdd) | Assert real SWM parts carry the MSWIM signature used by the Android engine | PASS — Android CI run [#207](https://github.com/MobiLaunch/MultiTool/actions/runs/52872191836); host real-WIM smoke test, 192 unit tests and debug APK passed |\n| Pending | Run the actual NDK-built JNI splitter against the real WIM fixture inside an Android x86_64 emulator | CI pending |

| Commit | Change | CI / validation |
|---|---|---|
| Pending | Wire UDF-backed WIM streams into native splitting and the Windows USB preparation UI; clean staged files after writing | CI pending |

| Commit | Change | CI / validation |
|---|---|---|
| Pending | Qualify the remaining staged-source test constructors and verify the full UDF-to-SWM preparation path | CI pending |
| [7c8f214](https://github.com/MobiLaunch/MultiTool/commit/7c8f21479c7e18753c8bc12dc9867b2ad3a1a522) | Resolve ambiguous ISO file sizes through exact UDF allocation extents and stream those extents without loading the file into memory | CI pending |
| [a4afd17](https://github.com/MobiLaunch/MultiTool/commit/a4afd1743ee86354800c67c32164fa03db33125a) | Add short/long UDF allocation extent parser and bounded stream implementation | CI pending |

| [dda7224](https://github.com/MobiLaunch/MultiTool/commit/dda7224a8424d67914d413f81d660031264ab8bb) | Add end-to-end staged SWM manifest/source tests, including saturated ISO size resolved by UDF 64-bit metadata | FAIL — Android CI run [#187](https://github.com/MobiLaunch/MultiTool/actions/runs/52869167224); nested StagedSource test constructors needed qualification |
| [bd706fa](https://github.com/MobiLaunch/MultiTool/commit/bd706fad460e0440052a456bf8ca11c1208d33ec) | Correct Windows path normalization in staged split preparation | CI pending |
| [bb7f541](https://github.com/MobiLaunch/MultiTool/commit/bb7f5414fda8f3237fa323178516da4c854d5bb1) | Connect staged SWM parts to Windows USB media planning and original ISO streams | CI pending |
| [8ff7fb0](https://github.com/MobiLaunch/MultiTool/commit/8ff7fb01f03c0d4598d5e8e36ecf25d66fdc110a) | Add streamed WIM input staging, exact declared-length validation and temporary-file cleanup | CI run [#184](https://github.com/MobiLaunch/MultiTool/actions/runs/52868882353): unit tests and APK build passed; workflow cleanup completing |

| Commit | Change | CI / validation |
|---|---|---|
| Pending | Add bounded InputStream-to-cache staging for large UDF WIMs, with exact-size checks and cleanup | CI pending |
| [f2c6cce](https://github.com/MobiLaunch/MultiTool/commit/f2c6cce159e6edf90778148bbf4151752c1be464) | Replace patch utility with deterministic Android API 26 source rewrite for optional glob references | PASS — Android CI run [#183](https://github.com/MobiLaunch/MultiTool/actions/runs/52868162956); unit tests and debug APK including native libwim build passed |
| [b8c8718](https://github.com/MobiLaunch/MultiTool/commit/b8c8718dcbc48dc4aa3d2f675415c9183153e38d) | Add line-numbered Android compatibility patch hunks | FAIL — Android CI run [#182](https://github.com/MobiLaunch/MultiTool/actions/runs/52867875939); superseded by deterministic source rewrite |

| Commit | Change | CI / validation |
|---|---|---|
| Pending | Explicitly identify the native build/host triplets and surface configure/make logs; retry the Android cross-compile | CI pending |
| [6762329](https://github.com/MobiLaunch/MultiTool/commit/6762329bce90a374dd9c75703d082db690f038cf) | Remove the premature imported-target include path so CMake generation can proceed | FAIL — Android CI run [#175](https://github.com/MobiLaunch/MultiTool/actions/runs/52866146452); wimlib cross-compile build failed, diagnostics added in follow-up |
| [f19cdec](https://github.com/MobiLaunch/MultiTool/commit/f19cdec38fe871c6db174feb13f443b954c9daa2) | Add pinned wimlib 1.14.5 Android JNI split engine, isolated staging validation, native ABI build and LGPL notice | FAIL — Android CI run [#174](https://github.com/MobiLaunch/MultiTool/actions/runs/52865808974); CMake imported include path corrected in follow-up |
| [4ed8abf](https://github.com/MobiLaunch/MultiTool/commit/4ed8abf04f6d08c7bf16490d0bc5fad18be10aa0) | Expose staged SWM source descriptors at the preparer scope after integration test visibility failure | PASS — Android CI run [#173](https://github.com/MobiLaunch/MultiTool/actions/runs/52865026497) |
| [a2256ea](https://github.com/MobiLaunch/MultiTool/commit/a2256ea66824983b0fc45346aa8bd5918ca36d7c) | Route staged SWM streams through the prepared Windows USB source opener; exact manifest/size matching tests | FAIL — Android CI run [#172](https://github.com/MobiLaunch/MultiTool/actions/runs/52864988968); corrected in [4ed8abf](https://github.com/MobiLaunch/MultiTool/commit/4ed8abf04f6d08c7bf16490d0bc5fad18be10aa0) |

| Commit | Change | CI / validation |
|---|---|---|
| Pending | Route staged SWM part streams through the prepared Windows USB source opener; exact manifest/size matching tests | CI pending |

| Commit | Change | CI / validation |
|---|---|---|
| [38ee1bf](https://github.com/MobiLaunch/MultiTool/commit/38ee1bf864b4dbb3a6f276a7a6691f8971bef128) | Fix source-preflight test callback arguments after API integration | FAIL — Android CI run [#131](https://github.com/MobiLaunch/MultiTool/actions/runs/52844318918); ISO fixtures corrected in follow-up |
| [11cd0f6](https://github.com/MobiLaunch/MultiTool/commit/11cd0f6956cb96c054da899bc46c2ab955307914) | Rename ISO file catalog local to avoid collision with El Torito catalog buffer | FAIL — Android CI run [#128](https://github.com/MobiLaunch/MultiTool/actions/runs/52843848774); test callback signatures corrected in follow-up |
| [53923ec](https://github.com/MobiLaunch/MultiTool/commit/53923ec6f4c2f1f4a7327dc325b0d97b9f8f9754) | Refuse incomplete ISO manifests when unsupported extents are present; inspector local-name collision surfaced | FAIL — Android CI run [#126](https://github.com/MobiLaunch/MultiTool/actions/runs/52843635358); rename fix in follow-up, CI pending |
| [180050f](https://github.com/MobiLaunch/MultiTool/commit/180050f8579ea8e0428cc0e52f43a79f3e048fe3) | Preflight Windows sources before destructive FAT32 formatting; inherited ISO inspector naming collision | CI pending; inspector rename in follow-up |
| [0da1eed](https://github.com/MobiLaunch/MultiTool/commit/0da1eed74a466645eb99d885bf02d8c9c0f98966) | Fix ISO file-catalog variable collision; source-preflight test call sites needed named opener args | FAIL — Android CI run [#129](https://github.com/MobiLaunch/MultiTool/actions/runs/52843919803); test arguments fixed in follow-up, CI pending |
| [2a18267](https://github.com/MobiLaunch/MultiTool/commit/2a18267a4e9752b963775bbc453a19231878bf08) | Add ISO9660 file catalog and source streams; inspector variable collided with El Torito catalog buffer | FAIL — Android CI run [#125](https://github.com/MobiLaunch/MultiTool/actions/runs/52843517585); corrected in follow-up, CI pending |
| [080ba05](https://github.com/MobiLaunch/MultiTool/commit/080ba057d8d69adbf9b3e0ad173fd3d21294cc4d) | Consolidate Windows writer on UEFI-specific preparer; update GPT tests to EFI System partition GUID | CI pending |
| [03016f6](https://github.com/MobiLaunch/MultiTool/commit/03016f6a2e1dee57c24ac25c7976b3a8b9180b40) | Replace collection extension calls in UEFI preparer tests with explicit iteration | FAIL — Android CI run [#147](https://github.com/MobiLaunch/MultiTool/actions/runs/52847480933); run exposed stale GPT type GUID assertion, corrected in follow-up, CI pending |
| [c611a3b](https://github.com/MobiLaunch/MultiTool/commit/c611a3bd73b960e2a3debd62e6369b0dae8eb35a) | Add ordered Windows USB commit pipeline; run #145 exposed unresolved collection extension calls in a parallel preparer test | FAIL — Android CI run [#145](https://github.com/MobiLaunch/MultiTool/actions/runs/52847005617); test fixed in follow-up, CI pending |
| [d2946cb](https://github.com/MobiLaunch/MultiTool/commit/d2946cb19923fe6c0e7c912cbf2cf3e5f2b87254) | Plan target-level Windows GPT/MBR partition table and FAT32 boot/FSInfo metadata | PASS — Android CI run [#142](https://github.com/MobiLaunch/MultiTool/actions/runs/52846535504) |
| [82c8e19](https://github.com/MobiLaunch/MultiTool/commit/82c8e19d2c486fa2af832e4a3fce0ed8f431b730) | Align Windows ISO preparer test volume with FAT32 cluster geometry | PASS — Android CI run [#141](https://github.com/MobiLaunch/MultiTool/actions/runs/52846127357) |
| [c45912f](https://github.com/MobiLaunch/MultiTool/commit/c45912f05a0df30a536211209a765137231aec94) | Preserve ISO metadata while rejecting out-of-bounds extents; Windows ISO media preparer test geometry was invalid | FAIL — Android CI run [#137](https://github.com/MobiLaunch/MultiTool/actions/runs/52845378109); FAT/cluster geometry now validated and fixture corrected, CI pending | Mark out-of-bounds ISO file extents as non-streamable; Windows ISO preparer tests exposed a partition fixture 96 sectors too small | FAIL — Android CI run [#137](https://github.com/MobiLaunch/MultiTool/actions/runs/52845378109); fixture corrected in follow-up, CI pending |
| [3b7c00f](https://github.com/MobiLaunch/MultiTool/commit/3b7c00f7c0a0dba42e9291227338de04b736890f) | Correct ISO9660 inspector test volume and payload extents; standards-compliant test fixtures | PASS — Android CI run [#133](https://github.com/MobiLaunch/MultiTool/actions/runs/52844753045) |
| [2f195af](https://github.com/MobiLaunch/MultiTool/commit/2f195aff286bf0b5009cb22ff4b08acdf90149ad) | Correct both-endian ISO directory fixtures and sparse oversized-WIM test; PVD root record still lacked directory flag | FAIL — Android CI run [#132](https://github.com/MobiLaunch/MultiTool/actions/runs/52844611068); corrected in follow-up |
| [a94880b](https://github.com/MobiLaunch/MultiTool/commit/a94880bfdd97be30d9958ab399fee0c5798e53b2) | Fix source-preflight test opener argument syntax; ISO catalog integration exposed non-compliant legacy test fixtures | FAIL — Android CI run [#130](https://github.com/MobiLaunch/MultiTool/actions/runs/52844203027); ISO fixtures corrected in follow-up, CI pending |
| [180050f](https://github.com/MobiLaunch/MultiTool/commit/180050f8579ea8e0428cc0e52f43a79f3e048fe3) | Add exact-size Windows source preflight and SHA-256 fingerprint checks before target formatting | PASS on descendant tree — Android CI run [#133](https://github.com/MobiLaunch/MultiTool/actions/runs/52844753045) |
| [918e39f](https://github.com/MobiLaunch/MultiTool/commit/918e39f2f8f63de5b3ad25be7dcea28247b6fc75) | Correct directory-data cancellation test fixture; verified full FAT32 pipeline and APK | PASS — Android CI run [#124](https://github.com/MobiLaunch/MultiTool/actions/runs/52842912760) |
| [918e39f](https://github.com/MobiLaunch/MultiTool/commit/918e39f2f8f63de5b3ad25be7dcea28247b6fc75) | Correct directory writer cancellation test; ordered pipeline CI passed; source preflight follows | PASS — Android CI run [#124](https://github.com/MobiLaunch/MultiTool/actions/runs/52842912760) |
| [4bd80b7](https://github.com/MobiLaunch/MultiTool/commit/4bd80b7debe817e2dcd844c8512b3f81e0c5a68f) | Correct FAT32 directory writer test partition geometry; cancellation test exposed a separate zero-filled read-back fixture | FAIL — Android CI run [#122](https://github.com/MobiLaunch/MultiTool/actions/runs/52842530675); cancellation fixture corrected in follow-up, CI pending |
| [f17a9fd](https://github.com/MobiLaunch/MultiTool/commit/f17a9fd41ae1617f76f915a4422dc230782243f0) | Remove duplicate planner import; directory writer test revealed inconsistent partition geometry | FAIL — Android CI run [#118](https://github.com/MobiLaunch/MultiTool/actions/runs/52842158805); fixture corrected in follow-up, CI pending |
| [78400c9](https://github.com/MobiLaunch/MultiTool/commit/78400c95f66a79b4ff7e55aa8d6f30cc386f6f87) | Add bounded directory-data and FAT-sector helper writers alongside combined commit path | PASS — Android CI run [#116](https://github.com/MobiLaunch/MultiTool/actions/runs/52841700643) |
| [78400c9](https://github.com/MobiLaunch/MultiTool/commit/78400c95f66a79b4ff7e55aa8d6f30cc386f6f87) | Add bounded directory-data and mirrored FAT write helpers; duplicate import with combined committer caused compilation failure | FAIL — Android CI run [#117](https://github.com/MobiLaunch/MultiTool/actions/runs/52841803703); duplicate removed in follow-up, CI pending |
| [bd11574](https://github.com/MobiLaunch/MultiTool/commit/bd115741bf1b5957a742923d8f166b953c3d7963) | Correct oversized-WIM safety test fixture so it reaches the pipeline guard | FAIL — Android CI run [#121](https://github.com/MobiLaunch/MultiTool/actions/runs/52842506567); unrelated cancellation fixture corrected in follow-up, CI pending |
| [0ba04a8](https://github.com/MobiLaunch/MultiTool/commit/0ba04a838120d2b5e5a84fb6e531df968a599095) | Add oversized-WIM refusal and pipeline test coverage | FAIL — Android CI run [#120](https://github.com/MobiLaunch/MultiTool/actions/runs/52842428145); WIM test fixture corrected in follow-up |
| [1dc2234](https://github.com/MobiLaunch/MultiTool/commit/1dc2234f381f2f9556146f5990407d825d32cade) | Add ordered Windows FAT32 write pipeline; oversized WIM safety gate and integration tests follow | CI pending |
| [99ed8f8](https://github.com/MobiLaunch/MultiTool/commit/99ed8f8c1840a785dfa34c63a1564e373fbc3b35) | Add bounded directory-data commit and mirrored FAT write/read-back verification | PASS — Android CI run [#116](https://github.com/MobiLaunch/MultiTool/actions/runs/52841700643) |
| [49deb44](https://github.com/MobiLaunch/MultiTool/commit/49deb443c044eeb0fd88064db96b1e5ceb2e58c9) | Correct root-directory expansion fixture; verify nested directory tree and FAT chains | PASS — Android CI run [#115](https://github.com/MobiLaunch/MultiTool/actions/runs/52841160626) |
| [f790eab](https://github.com/MobiLaunch/MultiTool/commit/f790eab76cda7c94b07265415f02a28cced06e7e) | Add FAT32 directory-tree planner; two test expectations corrected in follow-up | FAIL — Android CI run [#112](https://github.com/MobiLaunch/MultiTool/actions/runs/52840573108); tests corrected in follow-up, CI pending |
| [49deb44](https://github.com/MobiLaunch/MultiTool/commit/49deb443c044eeb0fd88064db96b1e5ceb2e58c9) | Correct root directory expansion fixture | PASS — Android CI run [#115](https://github.com/MobiLaunch/MultiTool/actions/runs/52841160626) |
| [525b8d9](https://github.com/MobiLaunch/MultiTool/commit/525b8d95217247f4f802f3e3a8ddc09dc32bb8dc) | Add FAT32 directory-tree planner and cluster allocation; one root-expansion test used nested paths | FAIL — Android CI run [#113](https://github.com/MobiLaunch/MultiTool/actions/runs/52840834163); test fixture corrected in follow-up, CI pending |
| [a93d995](https://github.com/MobiLaunch/MultiTool/commit/a93d995194292128615608b33eab333bbfbb82b7) | Correct LFN terminator-slot test; verify VFAT LFN/short-name encoder | PASS — Android CI run [#111](https://github.com/MobiLaunch/MultiTool/actions/runs/52839784714) |
| [a93d995](https://github.com/MobiLaunch/MultiTool/commit/a93d995194292128615608b33eab333bbfbb82b7) | Correct VFAT LFN terminator test offset | PASS — Android CI run [#111](https://github.com/MobiLaunch/MultiTool/actions/runs/52839784714) |
| [8cee82e](https://github.com/MobiLaunch/MultiTool/commit/8cee82e180bd6a7ddb205ff6aaed49a94e101008) | Add VFAT LFN and short-name directory-entry encoder; one test checked terminator at incorrect UTF-16 slot | FAIL — Android CI run [#110](https://github.com/MobiLaunch/MultiTool/actions/runs/52839415751); test offset corrected in follow-up, CI pending |
| [0bcf0f2](https://github.com/MobiLaunch/MultiTool/commit/0bcf0f203b586ee7301977c0bb245c02d28ae310) | Fix USB facade result type; bounded FAT32 file streaming now passes unit tests and APK build | PASS — Android CI run [#109](https://github.com/MobiLaunch/MultiTool/actions/runs/52838917194) |
| [0987e94](https://github.com/MobiLaunch/MultiTool/commit/0987e94cc3271402cc1cc3dd3d8510460ff56e6b) | Add missing FAT32 writer imports; next CI exposed facade/result type mismatch | FAIL — Android CI run [#108](https://github.com/MobiLaunch/MultiTool/actions/runs/52838644001); return type fixed in follow-up, CI pending |
| [00439bc](https://github.com/MobiLaunch/MultiTool/commit/00439bc0fe214a3d7c9d19e903ce8da06997d358) | Add bounded FAT32 file streaming and read-back verification; USB facade missing imports | FAIL — Android CI run [#107](https://github.com/MobiLaunch/MultiTool/actions/runs/52838416680); imports fixed in follow-up, CI pending |
| [fe1a433](https://github.com/MobiLaunch/MultiTool/commit/fe1a433e9df1719ffa9c35b967d34e810f0f9b00) | Correct FAT32 allocation test expectation; verified allocator and test suite | PASS — Android CI run [#106](https://github.com/MobiLaunch/MultiTool/actions/runs/52837139345) |
| [d7252a9](https://github.com/MobiLaunch/MultiTool/commit/d7252a9eb2990c546bf9f3e944585ec237c916b1) | Fix FAT32 allocator's `PlannedFile.destinationPath` reference; allocator compiles, but CI exposed an invalid test expectation for cluster 5 | FAIL — Android CI run [#105](https://github.com/MobiLaunch/MultiTool/actions/runs/52836870037); test corrected in follow-up commit, CI pending |
| [307362b](https://github.com/MobiLaunch/MultiTool/commit/307362bbea619b8c8f0b4e030e80e97218c60c67) | Correct FAT32 allocation chain test fixture; compile failure remained in allocator path reference | FAIL — Android CI run [#104](https://github.com/MobiLaunch/MultiTool/actions/runs/52836448513); fixed in follow-up commit (CI pending) |
| [a8a480f](https://github.com/MobiLaunch/MultiTool/commit/a8a480f483ee221709e25aafdf10808ce22ec8a6) | Correct large-LBA FAT32 initialization test expectation | PASS — Android CI run [#101](https://github.com/MobiLaunch/MultiTool/actions/runs/52835116289) |
| [b54f7bf](https://github.com/MobiLaunch/MultiTool/commit/b54f7bfa7cc0d9ad400249088f984388580f04f9) | Harden FAT32 geometry and record formatter foundation | PASS — Android CI run [#99](https://github.com/MobiLaunch/MultiTool/actions/runs/52833692219) |
| [5927117](https://github.com/MobiLaunch/MultiTool/commit/59271172b3e4d1c810bfc6d85757396dbdc3ac18) | Generate FAT32 boot-sector, FSInfo and initial FAT metadata | PASS — Android CI run [#98](https://github.com/MobiLaunch/MultiTool/actions/runs/52833612636) |
| [09a0ce3](https://github.com/MobiLaunch/MultiTool/commit/09a0ce38be47acc1e327bf691441effa2552d7cb) | Match generated partition metadata to the USB logical sector size; complete partition metadata write/read-back path | PASS — Android CI run [#96](https://github.com/MobiLaunch/MultiTool/actions/runs/52833092454) |
| [9cfa817](https://github.com/MobiLaunch/MultiTool/commit/9cfa817fe2b3dce6aeac682b4ec46e04d7f19340) | Correct GPT backup entry-array LBA expectation after repeated assertion failures | PASS — Android CI run [#92](https://github.com/MobiLaunch/MultiTool/actions/runs/52832359282) |
| Commit | Change | CI / validation |
|---|---|---|
| [0f670d8](https://github.com/MobiLaunch/MultiTool/commit/0f670d8b06eeb22cc045fad8405e44ab36266d56) | Recheck full source fingerprint at final pre-write boundary; wire utility into flash path | PASS — Android CI run [#85](https://github.com/MobiLaunch/MultiTool/actions/runs/52829962026) |
| [e66e69d](https://github.com/MobiLaunch/MultiTool/commit/e66e69d42dd9fa81fe2823197d749090ee9a0395) | Capture and compare exact-size source SHA-256; add mismatch/truncation/extension tests | PASS — Android CI run [#83](https://github.com/MobiLaunch/MultiTool/actions/runs/52829962026) |
| [97b01b3](https://github.com/MobiLaunch/MultiTool/commit/97b01b3372618c52d602181ab11dc21ff5cf0cb1) | Revalidate USB target identity and live capacity immediately before write | PASS — Android CI run [#82](https://github.com/MobiLaunch/MultiTool/actions/runs/52829195135) |
| [40a6b6e](https://github.com/MobiLaunch/MultiTool/commit/40a6b6ed434451456eb523c124cc86da32228fe2) | USB target capacity inspection and pre-flash size gate | PASS — Android CI run [#81](https://github.com/MobiLaunch/MultiTool/actions/runs/52828284264) |
| [b395584](https://github.com/MobiLaunch/MultiTool/commit/b3955843f38c607c5f3e406e31e3aec531af3ccf) | Added this completion checklist and per-commit tracking rule | Documentation-only; no app code changed |

| [d6e43e1](https://github.com/MobiLaunch/MultiTool/commit/d6e43e1b52b065d6367b2938729bd9a9d7a329b8) | Add FAT32 contiguous cluster allocation and mirrored FAT metadata; compile error at `file.path` | FAIL — Android CI run [#103](https://github.com/MobiLaunch/MultiTool/actions/runs/52836402234); corrected in follow-up commit, CI pending |
| [83064f6](https://github.com/MobiLaunch/MultiTool/commit/83064f6f7adb5cd1d208696a29892d2deb6566e6) | Add bounded FAT32 USB initialization and read-back checks; run #100 exposed an incorrect large-LBA test expectation | FAILED — Android CI run [#100](https://github.com/MobiLaunch/MultiTool/actions/runs/52834229935); test expectation corrected in [a8a480f](https://github.com/MobiLaunch/MultiTool/commit/a8a480f483ee221709e25aafdf10808ce22ec8a6), verified by run #101 |
| Next implementation | Complete UDF file streaming and add a genuine WIM-aware .swm splitter; then validate complete Windows boot media | In progress |


| Commit | Change | CI / validation |
|---|---|---|
| CI #164 | Fix Kotlin path-separator escaping in Windows ISO path normalization | PASS — unit tests + debug APK |
| Pending | Add strict Windows Setup SWM output-manifest validation and replacement tests | CI pending |


## Windows WIM split manifest integration

- [x] Added a Windows media preparation entry point that accepts completed, format-aware `.swm` output manifests, validates the canonical Windows Setup naming sequence, removes the oversized `sources/install.wim` from the destination manifest, and then runs the existing FAT32 capacity, allocation, and directory planning against the split files.
- [x] Added tests proving the generated `.swm` entries replace `install.wim` in the final media plan and that destination capacity is evaluated using the split payload sizes.
- [ ] Native WIM splitting is still not implemented. This integration accepts output from a future real WIM-aware engine; it does not create `.swm` data itself.


| Commit | Change | CI / validation |
|---|---|---|
| [9c0adf6](https://github.com/MobiLaunch/MultiTool/commit/9c0adf61f5cf9df22357dd4c10a4254fc98d591e) | Require exact target Chromebook board match before enabling recovery download | PASS — Android CI run [#244](https://github.com/MobiLaunch/MultiTool/actions/runs/52914368646) |
| Pending | Preflight ChromeOS recovery download storage for simultaneous ZIP and extracted image plus reserve | CI pending |


## Windows ISO architecture verification

- [x] Inspect the standard UEFI fallback paths `EFI/BOOT/BOOTX64.EFI` and `EFI/BOOT/BOOTAA64.EFI` independently.
- [x] Report x64, ARM64, multi-architecture, or unknown EFI-loader evidence without inferring architecture from the ISO filename or unrelated files.
- [x] Add deterministic tests for case-insensitive paths, slash normalization, multi-architecture media, unknown loaders, and unrelated EFI paths.
- [x] Connect the detected EFI-loader architecture to the guided Windows profile and repeat the match check at the destructive-write boundary; unknown, ARM64-only, and multi-architecture media are blocked pending deeper setup-image inspection.
- [x] Inspect Windows boot.wim and install.wim/install.esd metadata to confirm the actual setup image architecture; every image in both containers must be x64.
- [ ] Continue NTFS work only with a validated UEFI:NTFS bootloader asset, a real NTFS formatter/writer, and reproducible boot-chain tests. The current FAT32 workflow remains the only enabled Windows writer.


## Windows WIM/ESD metadata inspection foundation

- [x] Expose wimlib's per-image `WINDOWS/ARCH` metadata through the Android JNI bridge; image count is validated and missing values are preserved as unknown.
- [x] Parse x86 (0), x64/AMD64 (9), and ARM64 (12) per-image values; mixed, missing, malformed, and unsupported metadata fail closed.
- [x] Add deterministic unit tests for single/multi-image x64, ARM64, mixed architectures, x86, missing metadata, and malformed native output.
- [x] Extend the real WIM fixture and Android emulator instrumentation to exercise metadata inspection through the built native library before the split/rejoin test.
- [x] Stream and inspect both `sources/boot.wim` and `sources/install.wim`/`install.esd` from selected ISO media, then require setup and install image architecture compatibility at the final flash boundary.


## Windows ISO setup-image architecture preflight

- [x] Stage the actual `sources/boot.wim` plus exactly one `sources/install.wim` or `sources/install.esd` from the selected ISO into private app cache storage.
- [x] Inspect every image record in both files through native wimlib; require all setup and install images to be x64 before the USB writer proceeds.
- [x] Reject missing, ambiguous, truncated, mixed-architecture, ARM64, x86, and unreadable image metadata before destructive USB operations.
- [x] Add unit tests for x64 acceptance, ARM64/mixed rejection, missing metadata, and WIM/ESD payload naming.
- [ ] Add a reproducible end-to-end ISO fixture with real boot.wim/install.wim files and verify complete Windows USB media creation and boot behavior on physical UEFI hardware.


## Windows x64 UEFI boot-chain preflight

- [x] Require the exact x64 fallback loader `EFI/BOOT/BOOTX64.EFI` before the Windows FAT32 writer can proceed.
- [x] Require a non-empty `EFI/Microsoft/Boot/BCD` store; missing or empty BCD metadata fails before target formatting.
- [x] Normalize slash direction, case, and ISO version suffixes when validating boot-chain paths; reject duplicate normalized paths.
- [x] Add unit tests for complete, missing, empty, and duplicate boot-chain entries.
- [ ] Parse and validate the BCD store contents and referenced boot applications; current validation confirms the required file exists and has a non-zero extent, not that its internal records are semantically valid.
- [ ] Verify the complete media layout in a virtual machine and on physical x64 UEFI hardware.


## Partition extent integrity

- [x] Reject overlapping GPT partition extents after validating each entry against the usable-LBA range; entries are ordered by starting LBA for the overlap check.
- [x] Reject overlapping primary MBR partition extents instead of reporting a structurally conflicting layout as valid.
- [x] Add regression tests with valid GPT checksums and overlapping GPT/MBR entries, so the tests exercise semantic extent validation rather than checksum rejection.
- [~] Validate non-zero disk and unique partition GUIDs, the zeroed GPT header reserved field, and protective-MBR entry count/start/size consistency. Corrected the validator to avoid treating bytes within the unique partition GUID as a nonexistent reserved field; synthetic fixtures now populate disk GUIDs and cover zero/duplicate partition GUIDs, header reserved field and protective-MBR bounds. Follow-up run #286 isolated one stale checksum-corruption test that flipped the reserved-field byte rather than the CRC field; corrected to flip the stored header CRC. CI pending. Real-world compatibility fixtures remain.


## Linux GRUB static dependency audit

- [x] Add bounded recursive resolution of literal `source`/`configfile` includes, explicit x64 EFI `insmod` module files, and literal font/background assets against the ISO manifest.
- [x] Reject missing/ambiguous modules, missing included configurations/assets, dynamic paths, dynamic root/prefix selection, unsupported device-dependent commands, and excessive config recursion.
- [x] Surface the dependency audit summary or exact unresolved reason in Linux preparation warnings; this remains diagnostic and does not certify embedded GRUB module closure or firmware handoff.
- [x] Fail the audit explicitly when the ISO has more than 31 additional GRUB config candidates, instead of silently truncating the candidate set; cover the bounded-scan rejection with a regression test.
- [x] Parse bounded PE32/PE32+ EFI headers and report whether an Authenticode certificate-table entry is structurally present, absent, malformed, or unparsed; this is inventory only and does not validate signatures, trust, revocation, or shim-to-GRUB policy.
- [x] Read the COFF machine field and report x64, ARM64, x86, or other EFI executable architecture independently of the filename; flag non-x64 architecture evidence without treating certificate presence as trust or enabling bootability.
- [x] Bound aggregate EFI PE header preflight to 16 MiB and 32 executables (1 MiB per file); candidates beyond the deterministic scan budget are explicitly inventoried as unparsed.
- [ ] Add cryptographic signature verification, signed shim/GRUB pairing and embedded-module analysis from real distro fixtures; keep bootability disabled until a generated media layout is VM-boot-tested.

## Linux EFI/GRUB boot-chain inventory

- [x] Add a bounded, case-insensitive inventory of the x64 EFI fallback loader, EFI executables, shim/MokManager candidates, GRUB configuration files, GRUB modules, grubenv files, fonts, and locale assets.
- [x] Surface the inventory during Linux preflight and explicitly mark runtime dependencies unresolved; do not treat a copied EFI tree as an installed GRUB boot chain.
- [x] Add regression tests for shim/MokManager candidates, GRUB modules, grubenv, fonts, locale assets, and a missing fallback loader.
- [ ] Resolve distro-specific loader handoff, GRUB prefix/module search paths, signed shim/MokManager pairing, embedded-module dependencies, and configuration-relative asset references for each supported family.
- [ ] Implement reproducible boot-chain assembly for a narrowly scoped distro profile and test the generated layout in UEFI virtual machines before enabling it.

## Linux FAT32 media execution

- [x] Add Linux-manifest FAT32 cluster allocation without applying Windows-specific filename or WIM transformation rules.
- [x] Add a gated Linux FAT32 execution pipeline that accepts only the Linux readiness result, streams and size-checks every ISO file before formatting, then reopens each source during copy and compares it against the preflight SHA-256.
- [x] Require per-file USB read-back digest equality before directory records and mirrored FAT chains are committed; cancellation and expected trusted SHA-256 checksums are supported during source preflight.
- [x] Add an ISO-backed Linux media preparer that inspects the source catalog, audits the GRUB configuration, builds a GPT/FAT32 layout and directory/allocation plan, and opens only manifest-approved ISO extents.
- [x] Connect the prepared Linux plan to the USB mass-storage writer and main flash flow. The writer verifies source data before formatting, verifies copied data by USB read-back, and commits GPT only after the FAT32 payload and directory metadata are verified.
- [ ] Reproduce/install the distro-specific EFI GRUB bootloader and required configuration assets; static GRUB dependency auditing and copying the ISO's EFI files are not equivalent to running grub-install or reproducing the optical ISO boot chain.
- [ ] Validate the partition and boot chain on representative UEFI hardware or virtual machines. Current completion means verified GPT/FAT32 file-copy media, not certified bootability.

- CI run #297 caught a test-fixture issue: the synthetic USB target was smaller than the planner's default 4 MiB metadata reserve. The fixture now uses a 16 MiB target; production capacity checks are unchanged.

- [x] Add Linux-manifest FAT32 cluster allocation without applying Windows-specific filename or WIM transformation rules.
- [x] Add a gated Linux FAT32 execution pipeline that accepts only the Linux readiness result, streams and size-checks every ISO file before formatting, then reopens each source during copy and compares it against the preflight SHA-256.
- [x] Require per-file USB read-back digest equality before directory records and mirrored FAT chains are committed; cancellation and expected trusted SHA-256 checksums are supported during source preflight.
- [ ] Connect the execution pipeline to the app's Linux preparation UI and a live USB target session; verify partition metadata, formatter geometry, and target identity at the destructive-write boundary.
- [ ] Reproduce the distro-specific bootloader/configuration layout and validate real UEFI boot on representative hardware or virtual machines. The current static GRUB audit is not a GRUB installer and pipeline completion alone does not establish bootability.


## 2026-12-31 — UX beta / foreground flash groundwork

- [~] Add an adaptive light/dark Material 3 theme and reusable section/choice components. The existing single-screen workflow now uses the shared theme; the full Write / Download / History navigation redesign and screen-specific layouts remain.
- [~] Add a foreground data-sync service, persistent low-priority notification, and bounded partial wake lock during USB writes. MainActivity starts/stops the service around the current write coroutine. The USB writer is still Activity-owned and Activity destruction still requests cancellation; this is not yet a process-death-resilient background flash implementation.
- [~] Declare foreground-service, data-sync, wake-lock, and notification permissions and register the service. Runtime notification-permission prompting/denial UX and Android-version/device validation remain.
- [ ] Add the full UX beta workflow set: Write / Download / History tabs, image auto-inspection, USB auto-refresh, clear-history action, and lifecycle-safe write ownership in a dedicated service.
- [ ] Run Android CI and verify foreground-service behavior on Android 14+ and 15+ devices. Do not mark background-write support complete until the writer itself is service-owned and interruption/recovery tests pass.


## 2026-12-31 — 16 KB page-size compatibility

- [x] Configure both native WIM shared-library link steps (libwim.so and libmultitool_wim.so) with the Android-recommended 16 KB max-page-size and common-page-size linker flags. Add __BIONIC_NO_PAGE_SIZE_MACRO to expose accidental compile-time page-size assumptions.
- [x] Pin androidx.graphics:graphics-path to 1.0.1; CI run #312 confirmed that its packaged native library passes the final APK ELF alignment check.
- [x] Add a CI gate that inspects every packaged .so LOAD segment for 0x4000 alignment and validates APK ZIP alignment with zipalign -P 16. Run #312 passed this check.
- [x] Run the complete Android CI build, including WIM smoke tests, JVM tests, debug APK build, and native WIM JNI instrumentation; run #312 passed.
- [~] Add a dedicated 16 KB page-size emulator instrumentation run. The Android emulator runner's nested 16 KB boot under GitHub's software-emulated Linux runner repeatedly loses ADB and exceeds the practical boot window; moved to a separately dispatchable workflow so it cannot destabilize standard CI. Runtime validation remains unverified until that workflow passes or a physical 16 KB device is tested.
- [ ] Validate runtime behavior on a physical 16 KB page-size Android device. ELF alignment and emulator success do not replace physical-device validation.
