package com.mobilaunch.multitool.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val LightColors = lightColorScheme(
    primary = Color(0xFF3457A4),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE5FF),
    onPrimaryContainer = Color(0xFF071B49),
    secondary = Color(0xFF386B5B),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCDEBDD),
    onSecondaryContainer = Color(0xFF082018),
    background = Color(0xFFF7F8FC),
    onBackground = Color(0xFF171B24),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF171B24),
    surfaceVariant = Color(0xFFE8EAF2),
    onSurfaceVariant = Color(0xFF454957)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFB8C5FF),
    onPrimary = Color(0xFF18285C),
    primaryContainer = Color(0xFF33457D),
    onPrimaryContainer = Color(0xFFE0E5FF),
    secondary = Color(0xFFB8DCCF),
    onSecondary = Color(0xFF20372F),
    secondaryContainer = Color(0xFF365247),
    onSecondaryContainer = Color(0xFFD4F3E5),
    background = Color(0xFF10131A),
    onBackground = Color(0xFFE2E5EF),
    surface = Color(0xFF171B23),
    onSurface = Color(0xFFE2E5EF),
    surfaceVariant = Color(0xFF303541),
    onSurfaceVariant = Color(0xFFC2C7D6),
    error = Color(0xFFFFB4AB)
)

@Composable
fun MultiToolTheme(
    darkTheme: Boolean = androidx.compose.foundation.isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(colorScheme = if (darkTheme) DarkColors else LightColors, content = content)
}

@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content
        )
    }
}

@Composable
fun ChoiceRow(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = content
    )
}
