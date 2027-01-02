package com.mobilaunch.multitool.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val Dark = darkColorScheme(
    primary = Color(0xFFB8C5FF), onPrimary = Color(0xFF18285C),
    secondary = Color(0xFFB8DCCF), secondaryContainer = Color(0xFF254E42),
    onSecondaryContainer = Color(0xFFD4F8E9), background = Color(0xFF0E111A),
    surface = Color(0xFF0E111A)
)
private val Light = lightColorScheme(
    primary = Color(0xFF3F53A0), secondary = Color(0xFF2F6655),
    secondaryContainer = Color(0xFFC9EFDF), onSecondaryContainer = Color(0xFF0B2F23)
)

@Composable
fun MultiToolTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)

@Composable
fun SectionCard(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        content()
        HorizontalDivider(Modifier.padding(top = 8.dp))
    }
}

@Composable
fun StepTitle(number: Int, title: String, done: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(
            shape = CircleShape,
            color = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer
        ) {
            Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) { Text(if (done) "✓" else number.toString()) }
        }
        Text(title, Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
fun Expandable(title: String, content: @Composable ColumnScope.() -> Unit) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = !open }) { Text((if (open) "Hide " else "Show ") + title) }
    if (open) Column(verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
fun <T> ChoiceRow(title: String, choices: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            choices.forEach { (value, label) ->
                FilterChip(selected = value == selected, onClick = { onSelect(value) }, label = { Text(label) })
            }
        }
    }
}
