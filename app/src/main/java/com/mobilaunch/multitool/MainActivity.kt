package com.mobilaunch.multitool

import android.content.Context
import android.hardware.usb.UsbManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val manager = getSystemService(Context.USB_SERVICE) as UsbManager
            var imageName by remember { mutableStateOf("No image selected") }
            var deviceSummary by remember { mutableStateOf("USB devices: " + manager.deviceList.size) }
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) imageName = uri.lastPathSegment ?: "Selected image"
            }
            MaterialTheme(colorScheme = darkColorScheme()) {
                Scaffold { padding ->
                    Column(
                        Modifier.fillMaxSize().padding(padding).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp)
                    ) {
                        Text("MultiTool", style = MaterialTheme.typography.headlineLarge)
                        Text("Your Android bootable-media workshop", style = MaterialTheme.typography.titleMedium)
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("USB image writer", style = MaterialTheme.typography.titleLarge)
                                Text(imageName)
                                OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text("Choose image") }
                                Button(onClick = {
                                    deviceSummary = "USB devices detected: " + manager.deviceList.size +
                                        ". USB transport foundation is in place; guided flash flow is next."
                                }) { Text("Scan USB devices") }
                                Text(deviceSummary, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Text("Coming online", style = MaterialTheme.typography.titleLarge)
                        listOf(
                            "ChromeOS recovery + Brunch preparation",
                            "macOS recovery media",
                            "OpenCore / Hackintosh EFI builder",
                            "Multiboot and drive backup"
                        ).forEach { label ->
                            Card(Modifier.fillMaxWidth()) { Text(label, Modifier.padding(16.dp)) }
                        }
                        Text(
                            "USB flashing erases the target drive. Always verify the selected device before writing.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
    }
}
