package com.mobilaunch.multitool.image

import java.io.File
import java.io.FileOutputStream

/**
 * Stages and inspects the actual Windows setup WIMs from an ISO before any USB writes.
 * EFI loader metadata is not treated as proof of setup/install image architecture.
 */
object WindowsIsoWimPreflight {
    data class Verified(
        val boot: WindowsWimArchitectureDetector.Detection,
        val install: WindowsWimArchitectureDetector.Detection,
        val installPayloadPath: String
    )

    sealed class Result {
        data class Ready(val verified: Verified) : Result()
        data class Rejected(val reason: String) : Result()
    }

    fun validate(
        boot: WindowsWimArchitectureDetector.Detection?,
        install: WindowsWimArchitectureDetector.Detection?,
        installPayloadPath: String
    ): Result {
        if (boot == null) return Result.Rejected("Windows setup boot.wim architecture could not be read.")
        if (install == null) return Result.Rejected("Windows install.wim/install.esd architecture could not be read.")
        if (!boot.isX64Only) return Result.Rejected("boot.wim must contain only verified x64 setup images; detected ${boot.architecture}.")
        if (!install.isX64Only) return Result.Rejected("The Windows install payload must contain only verified x64 images; detected ${install.architecture}.")
        if (!installPayloadPath.equals("SOURCES/INSTALL.WIM", true) &&
            !installPayloadPath.equals("SOURCES/INSTALL.ESD", true)) {
            return Result.Rejected("The Windows install payload path is not a recognized WIM/ESD source.")
        }
        return Result.Ready(Verified(boot, install, installPayloadPath))
    }

    /**
     * Copies only the two required image files to private cache storage, then asks native
     * wimlib to inspect every image record. Source extents are bounded by the ISO catalog.
     */
    fun inspect(
        catalog: Iso9660FileCatalog,
        stagingDirectory: File,
        shouldCancel: () -> Boolean = { false },
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): Result {
        val sources = try { catalog.sourceFiles() } catch (failure: Exception) {
            return Result.Rejected("Windows ISO file catalog is incomplete: ${failure.message ?: failure.javaClass.simpleName}")
        }
        when (val chain = WindowsUefiBootChainValidator.validate(sources)) {
            is WindowsUefiBootChainValidator.Result.Ready -> Unit
            is WindowsUefiBootChainValidator.Result.Rejected -> return Result.Rejected(chain.reason)
        }
        val boot = sources.singleOrNull { it.path.equals("SOURCES/BOOT.WIM", true) }
            ?: return Result.Rejected("The ISO must contain one unambiguous SOURCES/BOOT.WIM.")
        val installCandidates = sources.filter {
            it.path.equals("SOURCES/INSTALL.WIM", true) || it.path.equals("SOURCES/INSTALL.ESD", true)
        }
        if (installCandidates.size != 1) {
            return Result.Rejected("The ISO must contain exactly one SOURCES/INSTALL.WIM or SOURCES/INSTALL.ESD payload.")
        }
        val install = installCandidates.single()
        val total = Math.addExact(boot.sizeBytes, install.sizeBytes)
        if (boot.sizeBytes <= 0L || install.sizeBytes <= 0L) {
            return Result.Rejected("Windows setup image files must have non-zero, verified sizes.")
        }
        if (!stagingDirectory.exists() && !stagingDirectory.mkdirs()) {
            return Result.Rejected("Could not create private Windows image inspection storage.")
        }
        if (stagingDirectory.usableSpace < total) {
            return Result.Rejected("Not enough free app storage to inspect boot.wim and the Windows install payload safely.")
        }
        var completed = 0L
        fun stage(path: String, size: Long, fileName: String): File {
            if (shouldCancel()) throw java.util.concurrent.CancellationException("Windows image inspection cancelled.")
            val destination = File(stagingDirectory, fileName)
            var copied = 0L
            catalog.open(path).use { input ->
                FileOutputStream(destination).buffered().use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        if (shouldCancel()) throw java.util.concurrent.CancellationException("Windows image inspection cancelled.")
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        copied = Math.addExact(copied, count.toLong())
                        require(copied <= size) { "ISO source exceeded its declared file size: $path." }
                        output.write(buffer, 0, count)
                        onProgress(Math.addExact(completed, copied), total)
                    }
                }
            }
            require(copied == size && destination.length() == size) {
                "Windows image staging was truncated or extended: $path."
            }
            completed = Math.addExact(completed, copied)
            return destination
        }

        return try {
            val bootFile = stage(boot.path, boot.sizeBytes, "boot.wim")
            val installFile = stage(install.path, install.sizeBytes,
                if (install.path.endsWith(".esd", true)) "install.esd" else "install.wim")
            val bootMetadata = WindowsWimArchitectureDetector.parseNativeOutput(
                NativeWimlib.inspectArchitectures(bootFile.absolutePath)
            )
            val installMetadata = WindowsWimArchitectureDetector.parseNativeOutput(
                NativeWimlib.inspectArchitectures(installFile.absolutePath)
            )
            validate(bootMetadata, installMetadata, install.path)
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.Rejected("Windows setup image metadata could not be verified: " +
                (failure.message ?: failure.javaClass.simpleName))
        }
    }
}
