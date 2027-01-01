package com.mobilaunch.multitool

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mobilaunch.multitool.recovery.ChromeOsRecoveryCatalog
import com.mobilaunch.multitool.recovery.ChromeOsBoardMatch
import com.mobilaunch.multitool.recovery.assessChromeOsBoardMatch
import com.mobilaunch.multitool.recovery.ChromeOsRecoveryImage
import com.mobilaunch.multitool.recovery.BrunchFramework
import com.mobilaunch.multitool.recovery.BrunchArchivePreparer
import com.mobilaunch.multitool.recovery.BrunchBundleExporter
import com.mobilaunch.multitool.recovery.BrunchRelease
import com.mobilaunch.multitool.recovery.BrunchHardwareProfile
import com.mobilaunch.multitool.usb.UsbMassStorageWriter
import com.mobilaunch.multitool.image.DiskImageInspector
import com.mobilaunch.multitool.image.CompressedImageExpander
import com.mobilaunch.multitool.image.SparseImageExpander
import com.mobilaunch.multitool.image.SourceImageFingerprint
import com.mobilaunch.multitool.image.Iso9660FileCatalog
import com.mobilaunch.multitool.image.WindowsUsbMediaPreparer
import com.mobilaunch.multitool.image.LinuxUsbMediaPreparer
import com.mobilaunch.multitool.image.WindowsInstallerWorkflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.Locale
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : ComponentActivity() {
    private lateinit var usbManager: UsbManager
    private var permissionCallback: ((UsbDevice?) -> Unit)? = null
    private var activeOperationCancel: AtomicBoolean? = null
    private var activeOperationDeviceName: String? = null

    private val usbDetachReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != UsbManager.ACTION_USB_DEVICE_DETACHED) return
            val detached = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE) ?: return
            if (detached.deviceName == activeOperationDeviceName) {
                // The writer observes this between bounded transfers, flushes best-effort,
                // and closes its connection through use/finally.
                activeOperationCancel?.set(true)
            }
        }
    }

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_USB_PERMISSION) return
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            val requestedName = intent.getStringExtra(EXTRA_DEVICE_NAME)
            val device = usbManager.deviceList.values.firstOrNull { it.deviceName == requestedName }
            permissionCallback?.invoke(if (granted) device else null)
            permissionCallback = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        val filter = IntentFilter(ACTION_USB_PERMISSION)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            registerReceiver(permissionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(permissionReceiver, filter)
        }
        val detachFilter = IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            registerReceiver(usbDetachReceiver, detachFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(usbDetachReceiver, detachFilter)
        }

        setContent {
            val scope = rememberCoroutineScope()
            var imageUri by remember { mutableStateOf<Uri?>(null) }
            var imageName by remember { mutableStateOf("No image selected") }
            var imageSize by remember { mutableStateOf<Long?>(null) }
            var imageFingerprint by remember { mutableStateOf<SourceImageFingerprint.Value?>(null) }
            var imageInspection by remember { mutableStateOf<DiskImageInspector.Report?>(null) }
            var inspectingImage by remember { mutableStateOf(false) }
            var devices by remember { mutableStateOf(usbManager.deviceList.values.toList()) }
            var selectedDeviceName by remember { mutableStateOf<String?>(null) }
            var selectedDeviceId by remember { mutableStateOf<Int?>(null) }
            var selectedVendorId by remember { mutableStateOf<Int?>(null) }
            var selectedProductId by remember { mutableStateOf<Int?>(null) }
            var targetCapacity by remember { mutableStateOf<UsbMassStorageWriter.Capacity?>(null) }
            var inspectingTarget by remember { mutableStateOf(false) }
            var status by remember { mutableStateOf("Choose an image and connect a USB drive.") }
            var progress by remember { mutableStateOf(0f) }
            var operationStartedAtMs by remember { mutableStateOf(0L) }
            var operationBytesDone by remember { mutableStateOf(0L) }
            var operationBytesPerSecond by remember { mutableStateOf(0L) }
            var operationStartedAtEpochMs by remember { mutableStateOf(0L) }
            var operationStage by remember { mutableStateOf("Preparing") }
            var lastSessionPersistAtMs by remember { mutableStateOf(0L) }
            var lastPersistedStage by remember { mutableStateOf("") }
            val flashSessionStore = remember { FlashSessionStore(File(filesDir, "flash-session.properties")) }
            var lastFlashSession by remember { mutableStateOf(flashSessionStore.load()) }
            var flashHistory by remember { mutableStateOf(flashSessionStore.loadHistory()) }

            fun buildFlashDiagnosticReport(): String {
                val sessions = flashHistory
                return buildString {
                    appendLine("MultiTool USB operation diagnostics")
                    appendLine("App version: " + runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty())
                    appendLine("Android: " + android.os.Build.VERSION.RELEASE + " (API " + android.os.Build.VERSION.SDK_INT + ")")
                    appendLine("Generated: " + java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US).apply {
                        timeZone = java.util.TimeZone.getTimeZone("UTC")
                    }.format(java.util.Date()))
                    appendLine("Stored operations: " + sessions.size)
                    appendLine("USB serial numbers, document URIs and private file paths are not included.")
                    sessions.forEachIndexed { index, session ->
                        appendLine()
                        appendLine("Operation " + (index + 1))
                        appendLine("Started: " + session.startedAtEpochMs)
                        appendLine("Updated: " + session.updatedAtEpochMs)
                        appendLine("Result: " + session.state)
                        appendLine("Stage: " + session.stage)
                        appendLine("Source: " + session.sourceName)
                        appendLine("Target: " + session.targetName)
                        appendLine("Bytes processed: " + session.bytesProcessed)
                        appendLine("Average bytes/second: " + session.bytesPerSecond)
                        appendLine("Details: " + session.message)
                    }
                }
            }

            fun persistFlashSession(state: String, stage: String, message: String, force: Boolean = false) {
                val nowElapsed = SystemClock.elapsedRealtime()
                if (!force && stage == lastPersistedStage && nowElapsed - lastSessionPersistAtMs < 1000L) return
                val record = FlashSessionRecord(
                    startedAtEpochMs = operationStartedAtEpochMs,
                    updatedAtEpochMs = System.currentTimeMillis(),
                    sourceName = imageName,
                    targetName = selectedDeviceName ?: "Unknown USB device",
                    stage = stage,
                    state = state,
                    bytesProcessed = operationBytesDone,
                    bytesPerSecond = operationBytesPerSecond,
                    message = message
                )
                flashSessionStore.save(record)
                lastFlashSession = record
                flashHistory = flashSessionStore.loadHistory()
                lastSessionPersistAtMs = nowElapsed
                lastPersistedStage = stage
            }

            fun updateOperationMetrics(bytesDone: Long, stage: String = operationStage) {
                val stageChanged = stage != operationStage
                operationStage = stage
                val elapsedMs = (SystemClock.elapsedRealtime() - operationStartedAtMs).coerceAtLeast(1L)
                operationBytesDone = bytesDone.coerceAtLeast(0L)
                operationBytesPerSecond = (bytesDone.coerceAtLeast(0L) * 1000L / elapsedMs).coerceAtLeast(0L)
                persistFlashSession("running", stage, "Operation in progress", force = stageChanged)
            }
            var isWriting by remember { mutableStateOf(false) }
            val cancelRequested = remember { AtomicBoolean(false) }
            var confirmFlash by remember { mutableStateOf(false) }

            fun inspectTarget(device: UsbDevice, label: String) {
                selectedDeviceName = device.deviceName
                selectedDeviceId = device.deviceId
                selectedVendorId = device.vendorId
                selectedProductId = device.productId
                targetCapacity = null
                inspectingTarget = true
                status = "Checking USB media capacity and logical sector size…"
                scope.launch(Dispatchers.IO) {
                    try {
                        val connection = usbManager.openDevice(device)
                            ?: error("Android could not open the selected USB device.")
                        val capacity = UsbMassStorageWriter(connection, device).use { it.capacity }
                        runOnUiThread {
                            targetCapacity = capacity
                            inspectingTarget = false
                            status = "Target ready · " + label + " · " + formatBytes(capacity.bytes) +
                                " · " + capacity.blockSize + "-byte sectors"
                        }
                    } catch (t: Throwable) {
                        runOnUiThread {
                            targetCapacity = null
                            inspectingTarget = false
                            status = "Target inspection failed: " + (t.message ?: t.javaClass.simpleName)
                        }
                    }
                }
            }
            var recoveryImages by remember { mutableStateOf<List<ChromeOsRecoveryImage>>(emptyList()) }
            var recoverySearch by remember { mutableStateOf("") }
            var targetBoardCodename by remember { mutableStateOf("") }
            var flexCatalog by remember { mutableStateOf(false) }
            var recoveryStatus by remember { mutableStateOf("Official Google recovery images can be searched and downloaded here.") }
            var catalogLoading by remember { mutableStateOf(false) }
            var downloadingRecovery by remember { mutableStateOf(false) }
            var selectedBrunchProfile by remember { mutableStateOf(BrunchHardwareProfile.all.first()) }
            var brunchRelease by remember { mutableStateOf<BrunchRelease?>(null) }
            var brunchArchive by remember { mutableStateOf<File?>(null) }
            var preparedBrunchDirectory by remember { mutableStateOf<File?>(null) }
            var preparingBrunch by remember { mutableStateOf(false) }
            var exportingBrunch by remember { mutableStateOf(false) }
            var brunchStatus by remember { mutableStateOf("Select your PC processor family to find the matching Brunch recovery board.") }
            var brunchLoading by remember { mutableStateOf(false) }
            var downloadingBrunch by remember { mutableStateOf(false) }
            var windowsRelease by remember { mutableStateOf(WindowsInstallerWorkflow.Release.WINDOWS_11) }
            var windowsArchitecture by remember { mutableStateOf(WindowsInstallerWorkflow.Architecture.X64) }
            var windowsFirmware by remember { mutableStateOf(WindowsInstallerWorkflow.Firmware.UEFI) }
            var windowsFileSystem by remember { mutableStateOf(WindowsInstallerWorkflow.FileSystem.FAT32) }
            val windowsSelection = WindowsInstallerWorkflow.Selection(
                release = windowsRelease,
                architecture = windowsArchitecture,
                firmware = windowsFirmware,
                fileSystem = windowsFileSystem
            )
            val inspectedWindowsArchitecture = imageInspection
                ?.takeIf { it.format == "Windows ISO" }
                ?.windowsArchitecture
                ?: if (imageInspection?.format == "Windows ISO") {
                    com.mobilaunch.multitool.image.WindowsIsoArchitectureDetector.Architecture.UNKNOWN
                } else null
            val windowsReadiness = WindowsInstallerWorkflow.evaluate(windowsSelection, inspectedWindowsArchitecture)

            val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) {
                    try {
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: SecurityException) { }
                    imageUri = uri
                    imageInspection = null
                    imageFingerprint = null
                    imageName = queryDisplayName(uri) ?: uri.lastPathSegment ?: "Selected image"
                    imageSize = querySize(uri)
                    status = if (imageSize != null && imageSize!! > 0) {
                        "Image ready · " + formatBytes(imageSize!!)
                    } else {
                        "Could not determine image size. Choose a local file with a known size."
                    }
                }
            }

            val exportBrunchBundle = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { destinationUri ->
                if (destinationUri != null) {
                    val directory = preparedBrunchDirectory
                    val recoveryUri = imageUri
                    if (directory == null) brunchStatus = "Prepare the Brunch framework before exporting it."
                    else if (recoveryUri == null || imageSize == null || imageSize!! <= 0) brunchStatus = "Select a ChromeOS recovery .bin image before exporting the Linux build kit."
                    else {
                        exportingBrunch = true
                        brunchStatus = "Packaging Brunch framework, recovery image and Linux builder…"
                        val recoveryLabel = imageName
                        scope.launch(Dispatchers.IO) {
                            try {
                                val source = contentResolver.openInputStream(recoveryUri) ?: error("Could not open the selected recovery image.")
                                val output = contentResolver.openOutputStream(destinationUri, "w") ?: error("Android could not open the selected export destination.")
                                val result = source.use { input -> output.use { out -> BrunchBundleExporter.writeLinuxBuildKit(directory, input, out, recoveryLabel) } }
                                runOnUiThread { brunchStatus = "Linux build kit exported · " + result.fileCount + " files · " + formatBytes(result.totalBytes) + " recovery image · SHA-256 manifest included."; exportingBrunch = false }
                            } catch (t: Throwable) { runOnUiThread { brunchStatus = "Build kit export failed: " + (t.message ?: t.javaClass.simpleName); exportingBrunch = false } }
                        }
                    }
                }
            }
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFFB8C5FF),
                    onPrimary = Color(0xFF18285C),
                    primaryContainer = Color(0xFF33457D),
                    onPrimaryContainer = Color(0xFFE0E5FF),
                    secondary = Color(0xFFB8DCCF),
                    onSecondary = Color(0xFF15372D),
                    secondaryContainer = Color(0xFF254E42),
                    onSecondaryContainer = Color(0xFFD4F8E9),
                    tertiary = Color(0xFFFFB7A4),
                    onTertiary = Color(0xFF5A1A0B),
                    background = Color(0xFF0E111A),
                    surface = Color(0xFF151A25),
                    surfaceVariant = Color(0xFF282E3C),
                    onSurface = Color(0xFFE2E5F0),
                    onSurfaceVariant = Color(0xFFC2C7D6),
                    error = Color(0xFFFFB4AB)
                )
            ) {
                Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
                    Column(
                        Modifier.fillMaxSize()
                            .padding(padding)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp)
                    ) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(34.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ) {
                            Column(
                                Modifier.padding(horizontal = 24.dp, vertical = 26.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Surface(
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.12f),
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    shape = RoundedCornerShape(50)
                                ) {
                                    Text(
                                        "MULTITOOL  /  ANDROID USB STUDIO",
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                }
                                Text("Your pocket\nboot lab.", style = MaterialTheme.typography.headlineLarge)
                                Text(
                                    "Prepare, verify and write bootable media — without reaching for a desktop.",
                                    style = MaterialTheme.typography.bodyLarge
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.secondaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                        shape = RoundedCornerShape(50)
                                    ) {
                                        Text("IMAGE TOOLS", modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                            style = MaterialTheme.typography.labelSmall)
                                    }
                                    Surface(
                                        color = MaterialTheme.colorScheme.secondaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                        shape = RoundedCornerShape(50)
                                    ) {
                                        Text("USB VERIFY", modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                            style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }

                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(28.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.30f)
                            ),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                        ) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(if (imageInspection?.format == "Linux ISO") "Linux installer media" else "Windows installer workflow", style = MaterialTheme.typography.titleLarge)
                                Text(
                                    if (imageInspection?.format == "Linux ISO") {
                                        "Linux media is inspected independently of its filename. Hybrid-compatible images use the raw path; supported non-hybrid x64 UEFI images use verified GPT/FAT32 file-copy media. EFI/GRUB boot-chain reproduction and real boot validation are still in progress."
                                    } else {
                                        "Choose the intended Windows setup profile, then select and inspect an official Windows ISO below. MultiTool currently writes verified x64 UEFI/GPT/FAT32 media."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text("Windows release", style = MaterialTheme.typography.titleSmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { windowsRelease = WindowsInstallerWorkflow.Release.WINDOWS_11 }) {
                                        Text((if (windowsRelease == WindowsInstallerWorkflow.Release.WINDOWS_11) "✓ " else "") + "Windows 11")
                                    }
                                    OutlinedButton(onClick = { windowsRelease = WindowsInstallerWorkflow.Release.WINDOWS_10 }) {
                                        Text((if (windowsRelease == WindowsInstallerWorkflow.Release.WINDOWS_10) "✓ " else "") + "Windows 10")
                                    }
                                }
                                Text("Target architecture", style = MaterialTheme.typography.titleSmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { windowsArchitecture = WindowsInstallerWorkflow.Architecture.X64 }) {
                                        Text((if (windowsArchitecture == WindowsInstallerWorkflow.Architecture.X64) "✓ " else "") + "x64")
                                    }
                                    OutlinedButton(onClick = { windowsArchitecture = WindowsInstallerWorkflow.Architecture.ARM64 }) {
                                        Text((if (windowsArchitecture == WindowsInstallerWorkflow.Architecture.ARM64) "✓ " else "") + "ARM64")
                                    }
                                }
                                Text("Target firmware", style = MaterialTheme.typography.titleSmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { windowsFirmware = WindowsInstallerWorkflow.Firmware.UEFI }) {
                                        Text((if (windowsFirmware == WindowsInstallerWorkflow.Firmware.UEFI) "✓ " else "") + "UEFI")
                                    }
                                    OutlinedButton(onClick = { windowsFirmware = WindowsInstallerWorkflow.Firmware.LEGACY_BIOS }) {
                                        Text((if (windowsFirmware == WindowsInstallerWorkflow.Firmware.LEGACY_BIOS) "✓ " else "") + "Legacy BIOS")
                                    }
                                }
                                Text("USB file system", style = MaterialTheme.typography.titleSmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { windowsFileSystem = WindowsInstallerWorkflow.FileSystem.FAT32 }) {
                                        Text((if (windowsFileSystem == WindowsInstallerWorkflow.FileSystem.FAT32) "✓ " else "") + "FAT32")
                                    }
                                    OutlinedButton(onClick = { windowsFileSystem = WindowsInstallerWorkflow.FileSystem.NTFS }) {
                                        Text((if (windowsFileSystem == WindowsInstallerWorkflow.FileSystem.NTFS) "✓ " else "") + "NTFS")
                                    }
                                }
                                when (val readiness = windowsReadiness) {
                                    is WindowsInstallerWorkflow.Readiness.Ready -> Text(
                                        "Ready · " + readiness.summary,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                    is WindowsInstallerWorkflow.Readiness.Blocked -> Text(
                                        "Not available yet · " + readiness.reason,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                                OutlinedButton(
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = !isWriting && !inspectingImage,
                                    onClick = { picker.launch(arrayOf("application/x-iso9660-image", "application/octet-stream", "*/*")) }
                                ) { Text("Choose installer ISO") }
                                if (imageInspection?.format == "Windows ISO") {
                                    Text("Windows ISO inspected · " + imageName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                } else {
                                    Text("After choosing the ISO, use Inspect image in the image section below. The selected release and architecture are your target profile; the ISO is independently checked and its actual edition/architecture are not inferred from its filename.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }

                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(28.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f)
                            ),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                        ) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("1 · Select disk image", style = MaterialTheme.typography.titleLarge)
                                Text(imageName, style = MaterialTheme.typography.bodyMedium)
                                imageSize?.let { Text(formatBytes(it), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(enabled = !isWriting && !inspectingImage, onClick = { picker.launch(arrayOf("*/*")) }) {
                                        Text("Choose image")
                                    }
                                    OutlinedButton(enabled = imageUri != null && (imageSize ?: 0L) > 0L && !isWriting && !inspectingImage, onClick = {
                                        val sourceUri = imageUri
                                        val sourceSize = imageSize
                                        if (sourceUri != null && sourceSize != null) {
                                            inspectingImage = true
                                            imageInspection = null
                                            imageFingerprint = null
                                            scope.launch(Dispatchers.IO) {
                                                try {
                                                    val report = inspectImageUri(sourceUri, sourceSize)
                                                    val fingerprint = contentResolver.openInputStream(sourceUri)?.use { input ->
                                                        SourceImageFingerprint.compute(input, sourceSize)
                                                    } ?: error("Could not reopen the image to calculate its SHA-256 fingerprint.")
                                                    runOnUiThread { imageInspection = report; imageFingerprint = fingerprint; inspectingImage = false }
                                                } catch (t: Throwable) {
                                                    runOnUiThread {
                                                        imageInspection = DiskImageInspector.Report("Unknown", false, "Inspection failed: " + (t.message ?: t.javaClass.simpleName), emptyList(), emptyList())
                                                        inspectingImage = false
                                                    }
                                                }
                                            }
                                        }
                                    }) { Text(if (inspectingImage) "Inspecting…" else "Inspect image") }
                                }
                                imageFingerprint?.let { fingerprint ->
                                    Text("Source locked · SHA-256 " + fingerprint.sha256, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                }
                                imageInspection?.let { report ->
                                    Text(report.summary, style = MaterialTheme.typography.bodyMedium,
                                        color = if (report.valid) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                                    report.partitions.forEach { partition ->
                                        Text("P" + partition.index + " · " + partition.type + " · " +
                                            (partition.name.ifBlank { "Unnamed" }) + " · LBA " + partition.firstLba + "–" + partition.lastLba,
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    report.warnings.forEach { warning ->
                                        Text("Warning: " + warning, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }

                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(28.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f)
                            ),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                        ) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(if (flexCatalog) "ChromeOS Flex recovery catalog" else "ChromeOS recovery catalog", style = MaterialTheme.typography.titleLarge)
                                Text(if (flexCatalog) "Browse Google's ChromeOS Flex installer images. Downloads are checked against the published size and SHA-1 before use." else "Browse official Chromebook recovery images by model, board, or manufacturer. Downloads are checked against Google's published size and SHA-1 before use.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(enabled = !catalogLoading && !downloadingRecovery, onClick = { flexCatalog = false; recoveryImages = emptyList(); recoveryStatus = "Chromebook recovery catalog selected." }) { Text("ChromeOS") }
                                    OutlinedButton(enabled = !catalogLoading && !downloadingRecovery, onClick = { flexCatalog = true; recoveryImages = emptyList(); recoveryStatus = "ChromeOS Flex catalog selected." }) { Text("ChromeOS Flex") }
                                }
                                OutlinedTextField(value = recoverySearch, onValueChange = { recoverySearch = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text(if (flexCatalog) "Search Flex version or board" else "Search model, manufacturer, or board") })
                                if (!flexCatalog) {
                                    Text("Chromebook recovery images are board-specific. Confirm the exact board codename on the Chromebook before downloading; the phone cannot detect the target Chromebook.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                    OutlinedTextField(
                                        value = targetBoardCodename,
                                        onValueChange = { targetBoardCodename = it },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true,
                                        label = { Text("Target Chromebook board codename") },
                                        supportingText = { Text("Enter the board codename shown in Chromebook recovery information. Model name alone is not enough.") }
                                    )
                                } else {
                                    Text("ChromeOS Flex is a separate PC installer. Do not use Chromebook-specific recovery images for a Flex installation.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                OutlinedButton(enabled = !catalogLoading && !downloadingRecovery, onClick = {
                                    catalogLoading = true
                                    recoveryStatus = if (flexCatalog) "Loading Google's ChromeOS Flex catalog…" else "Loading Google's Chromebook recovery catalog…"
                                    val loadFlex = flexCatalog
                                    val forceRefresh = recoveryImages.isNotEmpty()
                                    scope.launch(Dispatchers.IO) {
                                        try {
                                            val snapshot = ChromeOsRecoveryCatalog.fetchCached(cacheDir, loadFlex, forceRefresh)
                                            val sourceLabel = if (loadFlex) " ChromeOS Flex entries." else " Chromebook recovery entries."
                                            val message = when {
                                                snapshot.stale -> "Offline: showing saved catalog (" + snapshot.images.size + " entries). Last refresh failed: " + (snapshot.refreshError ?: "network unavailable")
                                                snapshot.fromCache -> "Showing recent cached catalog · " + snapshot.images.size + sourceLabel
                                                else -> "Updated from Google · " + snapshot.images.size + sourceLabel
                                            }
                                            runOnUiThread { recoveryImages = snapshot.images; recoveryStatus = message; catalogLoading = false }
                                        } catch (t: Throwable) {
                                            runOnUiThread { recoveryStatus = "Catalog unavailable and no saved copy exists: " + (t.message ?: "network error"); catalogLoading = false }
                                        }
                                    }
                                }) { Text(if (catalogLoading) "Loading…" else if (recoveryImages.isEmpty()) "Load catalog" else "Refresh catalog") }
                                Text(recoveryStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                val filteredImages = recoveryImages.filter { entry ->
                                    val term = recoverySearch.trim()
                                    term.isEmpty() || listOf(entry.name, entry.model, entry.manufacturer, entry.board, entry.version).any { it.contains(term, ignoreCase = true) }
                                }.take(8)
                                filteredImages.forEach { entry ->
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(entry.name, style = MaterialTheme.typography.titleSmall)
                                        Text(listOf(entry.manufacturer, entry.board, entry.version, entry.channel).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        val boardMatch = if (flexCatalog) ChromeOsBoardMatch.MATCH else assessChromeOsBoardMatch(targetBoardCodename, entry.board)
                                        if (!flexCatalog) {
                                            val boardMessage = when (boardMatch) {
                                                ChromeOsBoardMatch.MATCH -> "Board match confirmed · " + entry.board
                                                ChromeOsBoardMatch.MISMATCH -> "Wrong board · this image is for " + entry.board + ". Download disabled."
                                                ChromeOsBoardMatch.UNKNOWN -> "Board not confirmed · enter the exact target board to enable download."
                                            }
                                            Text(boardMessage, style = MaterialTheme.typography.bodySmall, color = if (boardMatch == ChromeOsBoardMatch.MATCH) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error)
                                        }
                                        OutlinedButton(enabled = !catalogLoading && !downloadingRecovery && (flexCatalog || boardMatch == ChromeOsBoardMatch.MATCH), onClick = {
                                            downloadingRecovery = true
                                            recoveryStatus = "Downloading and verifying " + entry.name + "…"
                                            scope.launch(Dispatchers.IO) {
                                                try {
                                                    val file = ChromeOsRecoveryCatalog.downloadAndVerify(entry, cacheDir) { done, total ->
                                                        runOnUiThread { recoveryStatus = "Downloading " + formatBytes(done) + if (total > 0) " of " + formatBytes(total) else "" }
                                                    }
                                                    runOnUiThread {
                                                        imageUri = Uri.fromFile(file)
                                                        imageInspection = null
                                                        imageFingerprint = null
                                                        imageName = file.name
                                                        imageSize = file.length()
                                                        status = "Verified Google recovery image · " + formatBytes(file.length())
                                                        recoveryStatus = "Download verified. Recovery image is selected for flashing."
                                                        downloadingRecovery = false
                                                    }
                                                } catch (t: Throwable) {
                                                    runOnUiThread { recoveryStatus = "Download failed: " + (t.message ?: t.javaClass.simpleName); downloadingRecovery = false }
                                                }
                                            }
                                        }) { Text(if (downloadingRecovery) "Downloading…" else "Download & verify") }
                                    }
                                }
                                if (recoveryImages.isNotEmpty() && filteredImages.isEmpty()) Text("No matching recovery images. Try a board codename or shorter model name.")
                            }
                        }
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(28.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f)
                            ),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                        ) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Brunch framework", style = MaterialTheme.typography.titleLarge)
                                Text("Prepare the official Brunch framework and identify the recovery board that matches your PC. This downloads the framework archive only; image assembly is a separate Linux-based step.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("Processor compatibility", style = MaterialTheme.typography.titleSmall)
                                BrunchHardwareProfile.all.forEach { profile ->
                                    OutlinedButton(
                                        modifier = Modifier.fillMaxWidth(),
                                        enabled = !brunchLoading && !downloadingBrunch,
                                        onClick = {
                                            selectedBrunchProfile = profile
                                            recoverySearch = profile.recoveryBoard
                                            flexCatalog = false
                                            recoveryStatus = "Search the Chromebook recovery catalog for board " + profile.recoveryBoard + "."
                                        }
                                    ) { Text((if (selectedBrunchProfile == profile) "✓ " else "") + profile.label + " · " + profile.recoveryBoard) }
                                }
                                Text(selectedBrunchProfile.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                OutlinedButton(enabled = !brunchLoading && !downloadingBrunch, onClick = {
                                    brunchLoading = true
                                    brunchStatus = "Checking the official Brunch GitHub release…"
                                    scope.launch(Dispatchers.IO) {
                                        try {
                                            val latest = BrunchFramework.fetchLatest()
                                            runOnUiThread {
                                                brunchRelease = latest
                                                brunchStatus = latest.tag + " · " + formatBytes(latest.size) + " · SHA-256 available"
                                                brunchLoading = false
                                            }
                                        } catch (t: Throwable) {
                                            runOnUiThread { brunchStatus = "Release lookup failed: " + (t.message ?: "network error"); brunchLoading = false }
                                        }
                                    }
                                }) { Text(if (brunchLoading) "Checking…" else if (brunchRelease == null) "Check latest Brunch release" else "Refresh Brunch release") }
                                brunchRelease?.let { release ->
                                    Text(release.assetName, style = MaterialTheme.typography.bodyMedium)
                                    Text("Official release · " + formatBytes(release.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    OutlinedButton(enabled = !downloadingBrunch && !brunchLoading, onClick = {
                                        downloadingBrunch = true
                                        brunchArchive = null
                                        preparedBrunchDirectory = null
                                        brunchStatus = "Downloading and SHA-256 verifying Brunch…"
                                        scope.launch(Dispatchers.IO) {
                                            try {
                                                val archive = BrunchFramework.downloadAndVerify(release, cacheDir) { done, total ->
                                                    runOnUiThread { brunchStatus = "Downloading Brunch · " + formatBytes(done) + if (total > 0) " of " + formatBytes(total) else "" }
                                                }
                                                runOnUiThread {
                                                    brunchArchive = archive
                                                    brunchStatus = "Framework verified · " + archive.name + " · " + formatBytes(archive.length()) + ". Inspect and prepare its four installer files next."
                                                    downloadingBrunch = false
                                                }
                                            } catch (t: Throwable) {
                                                runOnUiThread { brunchStatus = "Brunch download failed: " + (t.message ?: t.javaClass.simpleName); downloadingBrunch = false }
                                            }
                                        }
                                    }) { Text(if (downloadingBrunch) "Downloading…" else "Download & verify framework") }
                                    brunchArchive?.let { archive ->
                                        OutlinedButton(enabled = !preparingBrunch && !downloadingBrunch, onClick = {
                                            preparingBrunch = true
                                            brunchStatus = "Inspecting archive and safely extracting installer files…"
                                            scope.launch(Dispatchers.IO) {
                                                try {
                                                    val prepared = BrunchArchivePreparer.prepare(archive, cacheDir, release.tag)
                                                    runOnUiThread {
                                                        preparedBrunchDirectory = prepared.directory
                                                        brunchStatus = "Prepared and checked 4 files · " + formatBytes(prepared.totalBytes) + ". Recovery image still required."
                                                        preparingBrunch = false
                                                    }
                                                } catch (t: Throwable) {
                                                    runOnUiThread {
                                                        brunchStatus = "Framework preparation failed: " + (t.message ?: t.javaClass.simpleName)
                                                        preparingBrunch = false
                                                    }
                                                }
                                            }
                                        }) { Text(if (preparingBrunch) "Preparing…" else "Inspect & prepare framework files") }
                                    }
                                    preparedBrunchDirectory?.let { directory ->
                                        Text("Prepared folder: " + directory.name, style = MaterialTheme.typography.bodySmall)
                                        Text("Contains chromeos-install.sh, efi_legacy.img, efi_secure.img and rootc.img.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text("Choose an official ChromeOS recovery .bin above before exporting. The build kit includes a Linux helper that creates a disk image file; it never selects or overwrites a physical disk.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Button(modifier = Modifier.fillMaxWidth(), enabled = !exportingBrunch && !preparingBrunch && imageUri != null && (imageSize ?: 0L) > 0L, onClick = {
                                            val tag = brunchRelease?.tag?.replace(Regex("[^A-Za-z0-9._-]"), "_") ?: "framework"
                                            exportBrunchBundle.launch("MultiTool-Brunch-" + tag + "-Build-Kit.zip")
                                        }) { Text(if (exportingBrunch) "Exporting build kit…" else "Export Linux image build kit (ZIP)") }
                                    }
                                }
                                Text(brunchStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("Brunch requires a compatible x86-64 UEFI PC and a Linux environment for its installer. It is not compatible with ARM Android devices or virtual machines. Preparing the framework does not create a bootable image or write a USB.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                        }
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(28.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f)
                            ),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                        ) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("2 · USB target", style = MaterialTheme.typography.titleLarge)
                                    OutlinedButton(enabled = !isWriting && !inspectingTarget, onClick = {
                                        devices = usbManager.deviceList.values.toList()
                                        if (selectedDeviceName !in devices.map { it.deviceName }) {
                                            selectedDeviceName = null
                                            selectedDeviceId = null
                                            selectedVendorId = null
                                            selectedProductId = null
                                            targetCapacity = null
                                        }
                                        status = if (devices.isEmpty()) "No USB devices detected. Connect a drive using an OTG adapter."
                                            else "Choose the USB mass-storage device to grant access."
                                    }) { Text("Refresh") }
                                }
                                if (devices.isEmpty()) {
                                    Text("No USB devices detected. Connect a drive with a USB-C/OTG adapter.")
                                } else {
                                    devices.forEach { device ->
                                        val productLabel = device.productName?.toString()?.takeIf { it.isNotBlank() }
                                            ?: "USB mass-storage device"
                                        val label = productLabel + " · VID:PID " +
                                            String.format(Locale.US, "%04X:%04X", device.vendorId, device.productId) +
                                            " · ID " + device.deviceId
                                        OutlinedButton(
                                            modifier = Modifier.fillMaxWidth(),
                                            enabled = !isWriting && !inspectingTarget,
                                            onClick = {
                                                targetCapacity = null
                                                if (usbManager.hasPermission(device)) {
                                                    selectedDeviceName = device.deviceName
                                                    inspectTarget(device, label)
                                                } else {
                                                    permissionCallback = { grantedDevice ->
                                                        if (grantedDevice != null) {
                                                            selectedDeviceName = grantedDevice.deviceName
                                                            inspectTarget(grantedDevice, label)
                                                        } else status = "USB permission was denied."
                                                    }
                                                    val request = Intent(ACTION_USB_PERMISSION).setPackage(packageName)
                                                        .putExtra(EXTRA_DEVICE_NAME, device.deviceName)
                                                    val pending = PendingIntent.getBroadcast(
                                                        this@MainActivity, device.deviceId, request,
                                                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                                                    )
                                                    usbManager.requestPermission(device, pending)
                                                    status = "Waiting for Android USB permission…"
                                                }
                                            }
                                        ) {
                                            Text(if (selectedDeviceName == device.deviceName) "✓ " + label + " · Selected" else label)
                                        }
                                    }
                                }
                                if (inspectingTarget) Text("Reading target capacity…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                targetCapacity?.let { capacity ->
                                    Text("Detected media · " + formatBytes(capacity.bytes) + " · " + capacity.blocks +
                                        " sectors × " + capacity.blockSize + " bytes", style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    val selectedSize = imageSize
                                    if (selectedSize != null && selectedSize > capacity.bytes) {
                                        Text("Image is larger than this USB drive. Choose a larger target.", color = MaterialTheme.colorScheme.error)
                                    } else if (selectedSize != null && selectedSize > 0L) {
                                        Text("Capacity check passed · " + formatBytes(capacity.bytes - selectedSize) + " free after the image.",
                                            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }

                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(28.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f)
                            ),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                        ) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("3 · Flash image", style = MaterialTheme.typography.titleLarge)
                                Text(status, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (!isWriting) {
                                    lastFlashSession?.let { session ->
                                        Text("Previous flash · " + session.state.uppercase(Locale.US),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(session.sourceName + " → " + session.targetName,
                                            style = MaterialTheme.typography.bodySmall)
                                        Text(session.stage + " · " + formatBytes(session.bytesProcessed) + " processed",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(session.message, style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                if (flashHistory.isNotEmpty()) {
                                    Text("Operation history · " + flashHistory.size + " saved",
                                        style = MaterialTheme.typography.titleSmall)
                                    flashHistory.take(5).forEach { session ->
                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(session.state.uppercase(Locale.US) + " · " + session.sourceName,
                                                style = MaterialTheme.typography.bodySmall)
                                            Text(session.targetName + " · " + session.stage + " · " +
                                                formatBytes(session.bytesProcessed),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                    OutlinedButton(
                                        enabled = !isWriting,
                                        onClick = {
                                            val report = buildFlashDiagnosticReport()
                                            startActivity(Intent.createChooser(
                                                Intent(Intent.ACTION_SEND).apply {
                                                    type = "text/plain"
                                                    putExtra(Intent.EXTRA_SUBJECT, "MultiTool USB diagnostics")
                                                    putExtra(Intent.EXTRA_TEXT, report)
                                                },
                                                "Share diagnostic report"
                                            ))
                                        }
                                    ) { Text("Share diagnostics") }
                                }
                                if (isWriting) {
                                    LinearProgressIndicator(progress = progress, modifier = Modifier.fillMaxWidth())
                                    Text((progress * 100).toInt().toString() + "%")
                                    val elapsedSeconds = ((SystemClock.elapsedRealtime() - operationStartedAtMs).coerceAtLeast(0L) / 1000L)
                                    Text("Elapsed " + (elapsedSeconds / 60L) + "m " + (elapsedSeconds % 60L) +
                                        "s · " + formatBytes(operationBytesPerSecond) + "/s · " +
                                        formatBytes(operationBytesDone) + " processed",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        modifier = Modifier.weight(1f),
                                        enabled = !isWriting && !inspectingTarget && imageUri != null && (imageSize ?: 0L) > 0L &&
                                            selectedDeviceName != null && targetCapacity != null && imageFingerprint != null &&
                                            (imageInspection?.format != "Windows ISO" || windowsReadiness is WindowsInstallerWorkflow.Readiness.Ready) &&
                                            (imageInspection?.format != "Linux ISO" || imageInspection?.rawUsbCompatible != null) &&
                                            ((imageInspection?.format == "Linux ISO" && imageInspection?.rawUsbCompatible == false) ||
                                                (imageSize ?: Long.MAX_VALUE) <= (targetCapacity?.bytes ?: 0L)),
                                        onClick = { confirmFlash = true }
                                    ) { Text(when {
                                        imageInspection?.format == "Windows ISO" -> "Create Windows installer"
                                        imageInspection?.format == "Linux ISO" && imageInspection?.rawUsbCompatible == false -> "Create Linux UEFI media"
                                        else -> "Flash USB drive"
                                    }) }
                                    if (isWriting) {
                                        OutlinedButton(onClick = {
                                            cancelRequested.set(true)
                                            status = "Cancellation requested · finishing the current USB transfer and flushing completed data…"
                                        }) { Text("Cancel") }
                                    }
                                }
                            }
                        }

                        Text(
                            "Flashing permanently overwrites the selected USB drive. Keep the phone connected to power and do not disconnect the drive during writing.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text("ChromeOS recovery · Brunch · macOS recovery · OpenCore EFI", style = MaterialTheme.typography.labelMedium)
                    }
                }

                if (confirmFlash) {
                    AlertDialog(
                        onDismissRequest = { confirmFlash = false },
                        title = { Text("Erase and flash USB drive?") },
                        text = {
                            if (imageInspection?.format == "Windows ISO") {
                                Text("This erases the selected USB drive and creates UEFI Windows installer media from " + imageName +
                                    ". The FAT32 payload is verified before the GPT partition table is committed. " +
                                    (when (val readiness = windowsReadiness) { is WindowsInstallerWorkflow.Readiness.Ready -> readiness.summary; is WindowsInstallerWorkflow.Readiness.Blocked -> readiness.reason }) + " " +
                                    "Detected target: " + (targetCapacity?.let { formatBytes(it.bytes) + " · " + it.blockSize + "-byte sectors" } ?: "not inspected") + ".")
                            } else if (imageInspection?.format == "Linux ISO" && imageInspection?.rawUsbCompatible == false) {
                                Text("This erases the selected USB drive and copies the inspected Linux ISO files to a GPT/FAT32 partition. The app verifies every source file before formatting, checks each copied file against its source SHA-256, reads data back from USB, and commits GPT last. The initial path is restricted to supported x64 UEFI layouts with an audited GRUB configuration. It does not install GRUB or guarantee that the USB will boot. Detected target: " +
                                    (targetCapacity?.let { formatBytes(it.bytes) + " · " + it.blockSize + "-byte sectors" } ?: "not inspected") + ".")
                            } else {
                                Text("This permanently overwrites the selected USB device with " + imageName +
                                    " (" + (imageSize?.let { formatBytes(it) } ?: "unknown size") + ").\n\n" +
                                    "Detected target capacity: " + (targetCapacity?.let { formatBytes(it.bytes) + " · " + it.blockSize + "-byte sectors" } ?: "not inspected") +
                                    ". Confirm that the target is the correct drive.")
                            }
                        },
                        confirmButton = {
                            Button(onClick = {
                                confirmFlash = false
                                val uri = imageUri
                                val targetName = selectedDeviceName
                                val expectedDeviceId = selectedDeviceId
                                val expectedVendorId = selectedVendorId
                                val expectedProductId = selectedProductId
                                val expectedCapacity = targetCapacity
                                val size = imageSize
                                val expectedFingerprint = imageFingerprint
                                if (uri == null || targetName == null || expectedDeviceId == null ||
                                    expectedVendorId == null || expectedProductId == null || expectedCapacity == null || size == null || expectedFingerprint == null) return@Button
                                cancelRequested.set(false)
                                operationStartedAtMs = SystemClock.elapsedRealtime()
                                operationStartedAtEpochMs = System.currentTimeMillis()
                                operationBytesDone = 0L
                                operationBytesPerSecond = 0L
                                operationStage = "Opening USB device"
                                lastSessionPersistAtMs = 0L
                                lastPersistedStage = ""
                                persistFlashSession("running", operationStage, "Preparing USB operation", force = true)
                                activeOperationCancel = cancelRequested
                                activeOperationDeviceName = targetName
                                FlashService.start(this@MainActivity)
                                isWriting = true
                                progress = 0f
                                status = "Opening USB device…"
                                scope.launch(Dispatchers.IO) {
                                    var expandedSparseFile: File? = null
                                    var expandedCompressedFile: File? = null
                                    try {
                                        val compressedFormat = detectCompressedImageFormat(uri)
                                        val initialInspection = if (compressedFormat != null) {
                                            DiskImageInspector.Report(
                                                "Compressed " + compressedFormat.name,
                                                true,
                                                "Compressed raw image · will be expanded and inspected before USB access.",
                                                emptyList(),
                                                listOf("The expanded image will be checked before any destructive USB operation.")
                                            )
                                        } else inspectImageUri(uri, size)
                                        if (compressedFormat != null) {
                                            runOnUiThread { status = "Expanding compressed image into private staging storage…" }
                                            val expanded = File.createTempFile("multitool-compressed-", ".img", cacheDir)
                                            try {
                                                val source = contentResolver.openInputStream(uri)
                                                    ?: error("Could not reopen compressed image.")
                                                val result = source.use { input ->
                                                    expanded.outputStream().buffered().use { out ->
                                                        CompressedImageExpander.expand(
                                                            input, out,
                                                            shouldCancel = { cancelRequested.get() },
                                                            onProgress = { done ->
                                                                runOnUiThread {
                                                                    updateOperationMetrics(done, "Expanding compressed image")
                                                                    status = "Expanding compressed image · " + formatBytes(done)
                                                                }
                                                            }
                                                        )
                                                    }
                                                }
                                                check(expanded.length() == result.expandedBytes) { "Expanded image size verification failed." }
                                                expandedCompressedFile = expanded
                                            } catch (t: Throwable) {
                                                expanded.delete()
                                                throw t
                                            }
                                        }
                                        if (initialInspection.format == "Android sparse") {
                                            runOnUiThread { status = "Expanding Android sparse image into a verified raw image…" }
                                            val expanded = File(cacheDir, "multitool-expanded-${System.currentTimeMillis()}.img")
                                            try {
                                                val source = contentResolver.openInputStream(uri) ?: error("Could not reopen sparse image.")
                                                val output = expanded.outputStream()
                                                val result = source.use { input ->
                                                    output.use { out ->
                                                        SparseImageExpander.expand(
                                                            input, out,
                                                            shouldCancel = { cancelRequested.get() },
                                                            onProgress = { done, total ->
                                                                runOnUiThread {
                                                                    updateOperationMetrics(done, "Expanding sparse image")
                                                                    progress = if (total > 0L) done.toFloat() / total.toFloat() else 0f
                                                                    status = "Expanding sparse image · " + formatBytes(done) + " of " + formatBytes(total)
                                                                }
                                                            }
                                                        )
                                                    }
                                                }
                                                check(expanded.length() == result.expandedBytes) { "Expanded image size verification failed." }
                                                expandedSparseFile = expanded
                                            } catch (t: Throwable) {
                                                expanded.delete()
                                                throw t
                                            }
                                        }
                                        val stagedRawImage = expandedCompressedFile ?: expandedSparseFile
                                        val preflight = stagedRawImage?.let { expanded ->
                                            FileInputStream(expanded).channel.use { channel ->
                                                DiskImageInspector.inspect(channel, expanded.length())
                                            }
                                        } ?: initialInspection
                                        if (!preflight.valid && preflight.format != "Unknown") {
                                            expandedSparseFile?.delete()
                                            expandedCompressedFile?.delete()
                                            error("Flash blocked by image safety check: " + preflight.summary)
                                        }
                                        if (preflight.format == "Unknown") {
                                            runOnUiThread { status = "Warning: image format is unknown; proceeding only after your confirmation." }
                                        } else {
                                            runOnUiThread { status = "Preflight passed · " + preflight.format + " · opening USB device…" }
                                        }
                                        val device = usbManager.deviceList[targetName]
                                            ?: error("The selected USB device was disconnected.")
                                        check(usbManager.hasPermission(device)) { "USB permission expired. Select the drive again." }
                                        check(device.deviceId == expectedDeviceId && device.vendorId == expectedVendorId &&
                                            device.productId == expectedProductId) {
                                            "The USB target identity changed after inspection. Select and inspect the drive again."
                                        }
                                        val connection = usbManager.openDevice(device)
                                            ?: error("Android could not open the USB device.")
                                        val summary = UsbMassStorageWriter(connection, device).use { writer ->
                                            check(writer.capacity == expectedCapacity) {
                                                "The USB target capacity or sector size changed after inspection. Nothing was written; inspect the drive again."
                                            }
                                            val effectiveImageSize = stagedRawImage?.length() ?: size
                                            check(preflight.format != "Linux ISO" || preflight.rawUsbCompatible != null) {
                                                "Linux USB compatibility could not be determined safely; raw or partitioned writing is blocked."
                                            }
                                            val partitionedLinux = preflight.format == "Linux ISO" && preflight.rawUsbCompatible == false
                                            check(preflight.format == "Windows ISO" || partitionedLinux || effectiveImageSize <= writer.capacity.bytes) {
                                                "The selected image no longer fits the inspected USB target."
                                            }
                                            // Recheck after all preflight/expansion work and immediately before opening the write stream.
                                            val currentFingerprint = contentResolver.openInputStream(uri)?.use { input ->
                                                SourceImageFingerprint.compute(input, size)
                                            } ?: error("Could not reopen the selected image to verify its fingerprint.")
                                            check(SourceImageFingerprint.matches(expectedFingerprint, currentFingerprint)) {
                                                "The selected image changed after inspection. Nothing was written; inspect the image again."
                                            }
                                            if (preflight.format == "Windows ISO") {
                                                val detectedArchitecture = preflight.windowsArchitecture
                                                    ?: com.mobilaunch.multitool.image.WindowsIsoArchitectureDetector.Architecture.UNKNOWN
                                                val readiness = WindowsInstallerWorkflow.evaluate(windowsSelection, detectedArchitecture)
                                                check(readiness is WindowsInstallerWorkflow.Readiness.Ready) {
                                                    (readiness as? WindowsInstallerWorkflow.Readiness.Blocked)?.reason ?: "Selected Windows media profile is not supported."
                                                }
                                                val descriptor = contentResolver.openFileDescriptor(uri, "r")
                                                    ?: error("Could not reopen the Windows ISO for random-access streaming.")
                                                ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { source ->
                                                    val catalog = Iso9660FileCatalog.inspect(source.channel, size)
                                                    val stagingRoot = File(cacheDir, "multitool-wim-${System.nanoTime()}")
                                                    check(stagingRoot.mkdirs()) { "Could not create temporary Windows WIM staging storage." }
                                                    try {
                                                        runOnUiThread { status = "Verifying Windows setup and install image architectures…" }
                                                        when (val verification = com.mobilaunch.multitool.image.WindowsIsoWimPreflight.inspect(
                                                            catalog, File(stagingRoot, "architecture"),
                                                            shouldCancel = { cancelRequested.get() },
                                                            onProgress = { done, total ->
                                                                runOnUiThread {
                                                                    val fraction = if (total > 0L) done.toFloat() / total.toFloat() else 0f
                                                                    progress = 0.01f + 0.04f * fraction.coerceIn(0f, 1f)
                                                                    status = "Inspecting Windows setup images · " + formatBytes(done) + " of " + formatBytes(total)
                                                                }
                                                            }
                                                        )) {
                                                            is com.mobilaunch.multitool.image.WindowsIsoWimPreflight.Result.Ready -> Unit
                                                            is com.mobilaunch.multitool.image.WindowsIsoWimPreflight.Result.Rejected -> error(verification.reason)
                                                        }
                                                        runOnUiThread { status = "Preparing Windows installer · splitting large install.wim if required…" }
                                                        val prepared = when (val plan = WindowsUsbMediaPreparer.prepareWithNativeWimSplit(
                                                            catalog, writer.capacity.bytes, writer.capacity.blockSize,
                                                            File(stagingRoot, "source"), File(stagingRoot, "split"),
                                                            shouldCancel = { cancelRequested.get() },
                                                            onProgress = { done, total ->
                                                                runOnUiThread {
                                                                    updateOperationMetrics(done, "Preparing Windows installer")
                                                                    val fraction = if (total > 0L) done.toFloat() / total.toFloat() else 0f
                                                                    progress = 0.02f + 0.08f * fraction.coerceIn(0f, 1f)
                                                                    status = if (done >= total) {
                                                                        "Splitting Windows install.wim with wimlib…"
                                                                    } else {
                                                                        "Staging install.wim · " + formatBytes(done) + " of " + formatBytes(total)
                                                                    }
                                                                }
                                                            }
                                                        )) {
                                                            is WindowsUsbMediaPreparer.Result.Ready -> plan
                                                            is WindowsUsbMediaPreparer.Result.RequiresWimSplit ->
                                                                error("install.wim still exceeds FAT32's per-file limit after native split preparation.")
                                                            is WindowsUsbMediaPreparer.Result.Rejected -> error(plan.reason)
                                                        }
                                                        val result = writer.writeWindowsIsoMedia(
                                                            prepared, shouldCancel = { cancelRequested.get() }
                                                        ) { stage, done, total ->
                                                        runOnUiThread {
                                                            updateOperationMetrics(done)
                                                            progress = if (total > 0L) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                                                            val label = when {
                                                                stage.startsWith("preflight:") -> "Checking ISO source"
                                                                stage == "format" -> "Formatting FAT32"
                                                                stage.startsWith("file:") -> "Copying " + stage.substringAfter("file:")
                                                                stage == "directories-and-FAT" -> "Writing directories and FAT"
                                                                stage == "partition-table" -> "Committing GPT"
                                                                else -> stage
                                                            }
                                                            updateOperationMetrics(done, label)
                                                            status = label + " · " + formatBytes(done) + " of " + formatBytes(total)
                                                        }
                                                    }
                                                    check(result.media.files.size == prepared.windowsFiles.manifest.files.size &&
                                                        result.media.files.all { it.sourceSha256 == it.deviceSha256 }) {
                                                        "One or more Windows files failed SHA-256 read-back verification."
                                                    }
                                                    check(result.media.format.bytesInitialized == result.media.format.bytesVerified &&
                                                        result.media.directoryCommit.bytesWritten == result.media.directoryCommit.bytesVerified &&
                                                        result.partitionTable.bytesWritten == result.partitionTable.bytesVerified) {
                                                        "Windows media metadata or directory read-back verification failed."
                                                    }
                                                    "Windows installer prepared and verified · " +
                                                        (prepared.partitionPlan.partitionTable.name + "/" + prepared.partitionPlan.partitions.first().fileSystem.name) + " · " +
                                                        result.media.files.size + " files · " +
                                                        formatBytes(result.media.sourceBytesWritten) + " copied · GPT metadata verified."
                                                    } finally {
                                                        stagingRoot.deleteRecursively()
                                                    }
                                                }
                                            } else if (partitionedLinux) {
                                                val linuxSource = stagedRawImage?.let { FileInputStream(it) }
                                                    ?: (contentResolver.openFileDescriptor(uri, "r")?.let {
                                                        ParcelFileDescriptor.AutoCloseInputStream(it)
                                                    } ?: error("Could not reopen the Linux ISO for random-access streaming."))
                                                linuxSource.use { source ->
                                                    val catalog = Iso9660FileCatalog.inspect(source.channel, effectiveImageSize)
                                                    val prepared = when (val result = LinuxUsbMediaPreparer.prepare(
                                                        catalog, writer.capacity.bytes, writer.capacity.blockSize
                                                    )) {
                                                        is LinuxUsbMediaPreparer.Preparation.Ready -> result.media
                                                        is LinuxUsbMediaPreparer.Preparation.Rejected -> error(result.reason)
                                                    }
                                                    runOnUiThread {
                                                        status = "Linux preflight passed · " + prepared.profile.family.displayName +
                                                            " · x64 UEFI · " + prepared.efiBootInventory.summary + " · preparing FAT32 payload…"
                                                    }
                                                    val result = writer.writeLinuxIsoMedia(
                                                        prepared,
                                                        shouldCancel = { cancelRequested.get() }
                                                    ) { stage, done, total ->
                                                        runOnUiThread {
                                                            val label = when {
                                                                stage.startsWith("preflight:") -> "Verifying Linux ISO source"
                                                                stage == "format" -> "Formatting Linux FAT32 volume"
                                                                stage.startsWith("file:") -> "Copying " + stage.substringAfter("file:")
                                                                stage == "directories-and-FAT" -> "Writing Linux directories and FAT"
                                                                stage == "partition-table" -> "Committing GPT"
                                                                else -> stage
                                                            }
                                                            updateOperationMetrics(done, label)
                                                            progress = if (total > 0L) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                                                            status = label + " · " + formatBytes(done) + " of " + formatBytes(total)
                                                        }
                                                    }
                                                    check(result.media.files.size == prepared.readiness.plan.files.size &&
                                                        result.media.files.all { it.sourceSha256 == it.deviceSha256 }) {
                                                        "One or more Linux files failed SHA-256 read-back verification."
                                                    }
                                                    check(result.media.format.bytesInitialized == result.media.format.bytesVerified &&
                                                        result.media.directoryCommit.bytesWritten == result.media.directoryCommit.bytesVerified &&
                                                        result.partitionTable.bytesWritten == result.partitionTable.bytesVerified) {
                                                        "Linux FAT32 metadata, directory, or GPT read-back verification failed."
                                                    }
                                                    "Linux files copied and verified · " + prepared.profile.family.displayName +
                                                        " · GPT/FAT32 · " + result.media.files.size + " files · " +
                                                        formatBytes(result.media.sourceBytesWritten) +
                                                        " copied · GPT metadata verified. GRUB installation and real-media boot validation are not yet implemented."
                                                }
                                            } else {
                                                val writeInput = stagedRawImage?.let { FileInputStream(it) }
                                                    ?: contentResolver.openInputStream(uri)
                                                    ?: error("Could not reopen the selected image for writing.")
                                                val writeSize = effectiveImageSize
                                                val written = writeInput.use {
                                                    writer.writeImage(it, writeSize, shouldCancel = { cancelRequested.get() }) { done, total ->
                                                        runOnUiThread {
                                                            updateOperationMetrics(done, "Writing image")
                                                            progress = if (total > 0) (done.toFloat() / total.toFloat()) * 0.5f else 0f
                                                            status = "Writing image · " + formatBytes(done) + " of " + formatBytes(total)
                                                        }
                                                    }
                                                }
                                                val verifyInput = stagedRawImage?.let { FileInputStream(it) }
                                                    ?: contentResolver.openInputStream(uri)
                                                    ?: error("Could not reopen the selected image for verification.")
                                                val verified = verifyInput.use {
                                                    writer.verifyImage(it, writeSize, shouldCancel = { cancelRequested.get() }) { done, total ->
                                                        runOnUiThread {
                                                            updateOperationMetrics(done, "Verifying USB")
                                                            progress = 0.5f + if (total > 0) (done.toFloat() / total.toFloat()) * 0.5f else 0f
                                                            status = "Verifying USB · " + formatBytes(done) + " of " + formatBytes(total)
                                                        }
                                                    }
                                                }
                                                check(verified.matches) { "SHA-256 read-back hashes do not match." }
                                                "Verified · " + formatBytes(written.bytesWritten) +
                                                    " written and read back. SHA-256: " + verified.deviceSha256
                                            }
                                        }
                                        expandedSparseFile?.delete()
                                        expandedCompressedFile?.delete()
                                        runOnUiThread {
                                            progress = 1f
                                            persistFlashSession("completed", "Complete", summary, force = true)
                                            status = summary
                                            isWriting = false
                                        }
                                    } catch (t: Throwable) {
                                        expandedSparseFile?.delete()
                                        expandedCompressedFile?.delete()
                                        runOnUiThread {
                                            val cancelled = cancelRequested.get()
                                            val failureMessage = if (cancelled) {
                                                "Cancelled. Completed data was flushed where possible, but the USB drive contains an incomplete image. Do not boot from it; restart the flash from the beginning."
                                            } else {
                                                "Flash failed: " + (t.message ?: t.javaClass.simpleName) +
                                                    ". The drive may be incomplete; do not boot from it."
                                            }
                                            persistFlashSession(
                                                if (cancelled) "cancelled" else "failed",
                                                if (cancelled) "Cancelled" else "Failed",
                                                failureMessage,
                                                force = true
                                            )
                                            status = failureMessage
                                            isWriting = false
                                        }
                                    } finally {
                                        FlashService.stop(this@MainActivity)
                                        if (activeOperationCancel === cancelRequested) {
                                            activeOperationCancel = null
                                            activeOperationDeviceName = null
                                        }
                                    }
                                }
                            }) { Text(when {
                                imageInspection?.format == "Windows ISO" -> "Create UEFI installer"
                                imageInspection?.format == "Linux ISO" && imageInspection?.rawUsbCompatible == false -> "Create Linux UEFI media"
                                else -> "Erase and write"
                            }) }
                        },
                        dismissButton = {
                            OutlinedButton(onClick = { confirmFlash = false }) { Text("Cancel") }
                        }
                    )
                }
            }
        }
    }

    private fun detectCompressedImageFormat(uri: Uri): CompressedImageExpander.Format? {
        val signature = contentResolver.openInputStream(uri)?.use { input ->
            val bytes = ByteArray(6)
            var offset = 0
            while (offset < bytes.size) {
                val count = input.read(bytes, offset, bytes.size - offset)
                if (count < 0) break
                if (count > 0) offset += count
            }
            bytes.copyOf(offset)
        } ?: error("Could not read the selected image header.")
        return when {
            signature.size >= 2 && signature[0] == 0x1f.toByte() && signature[1] == 0x8b.toByte() ->
                CompressedImageExpander.Format.GZIP
            signature.contentEquals(byteArrayOf(0xfd.toByte(), 0x37, 0x7a, 0x58, 0x5a, 0x00)) ->
                CompressedImageExpander.Format.XZ
            else -> null
        }
    }

    private fun queryDisplayName(uri: Uri): String? =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }

    private fun querySize(uri: Uri): Long? {
        val queried = contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
        }
        if (queried != null && queried > 0) return queried
        return try {
            contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length.takeIf { length -> length > 0 } }
        } catch (_: Exception) { null }
    }

    override fun onDestroy() {
        // Activity teardown must request cancellation; the writer checks between bounded USB transfers.
        activeOperationCancel?.set(true)
        try { unregisterReceiver(permissionReceiver) } catch (_: IllegalArgumentException) { }
        try { unregisterReceiver(usbDetachReceiver) } catch (_: IllegalArgumentException) { }
        super.onDestroy()
    }

    companion object {
        private const val ACTION_USB_PERMISSION = "com.mobilaunch.multitool.USB_PERMISSION"
        private const val EXTRA_DEVICE_NAME = "usb_device_name"

        private fun formatBytes(bytes: Long): String {
            if (bytes < 1024) return bytes.toString() + " B"
            val units = arrayOf("KB", "MB", "GB", "TB")
            var value = bytes.toDouble()
            var unit = -1
            do {
                value /= 1024.0
                unit++
            } while (value >= 1024 && unit < units.lastIndex)
            return String.format(Locale.US, "%.1f %s", value, units[unit])
        }
    }

    /**
     * SAF providers may return non-seekable pipes for cloud/document URIs.
     * ISO9660/UDF/GPT inspection needs random access, so fall back to a
     * bounded-memory cache copy when positional FileChannel reads are unsupported.
     */
    private fun inspectImageUri(uri: Uri, expectedSize: Long): DiskImageInspector.Report {
        require(expectedSize > 0L) { "Image is empty." }
        detectCompressedImageFormat(uri)?.let { format ->
            return DiskImageInspector.Report(
                "Compressed " + format.name,
                true,
                "Compressed raw image · " + format.name + " stream detected. It will be expanded and the resulting disk layout inspected before USB access.",
                emptyList(),
                listOf("Compressed stream integrity and expanded image layout are checked during flash preflight.")
            )
        }
        require(expectedSize >= 512L) { "Image is too small to inspect." }
        val descriptor = contentResolver.openFileDescriptor(uri, "r")
            ?: error("Could not open the selected image.")
        val seekableResult = try {
            descriptor.use { parcel ->
                FileInputStream(parcel.fileDescriptor).use { stream ->
                    DiskImageInspector.inspect(stream.channel, expectedSize)
                }
            }
        } catch (failure: java.io.IOException) {
            null
        } catch (failure: UnsupportedOperationException) {
            null
        }
        if (seekableResult != null) return seekableResult

        val staged = File.createTempFile("multitool-inspect-", ".img", cacheDir)
        try {
            val input = contentResolver.openInputStream(uri)
                ?: error("Could not reopen the selected image for seekable inspection.")
            var copied = 0L
            input.use { source ->
                staged.outputStream().buffered().use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        output.write(buffer, 0, count)
                        copied += count.toLong()
                    }
                }
            }
            check(copied == expectedSize) {
                "Image staging was incomplete: expected $expectedSize bytes, received $copied."
            }
            return FileInputStream(staged).use { stream ->
                DiskImageInspector.inspect(stream.channel, copied)
            }
        } finally {
            staged.delete()
        }
    }

}
