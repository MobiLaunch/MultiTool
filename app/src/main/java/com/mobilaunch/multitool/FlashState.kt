package com.mobilaunch.multitool

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** The active write lives with the process (held by FlashService), not with a screen. */
internal object FlashState {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val cancel = AtomicBoolean(false)
    var isWriting by mutableStateOf(false)
    var status by mutableStateOf("Choose an image and connect a USB drive.")
    var progress by mutableStateOf(0f)
    var startedAtMs by mutableStateOf(0L)
    var bytesDone by mutableStateOf(0L)
    var bytesPerSecond by mutableStateOf(0L)
}
