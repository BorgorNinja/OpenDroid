package dev.opendroid.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import dev.opendroid.app.domain.DiffFile
import dev.opendroid.app.domain.DiffParser
import dev.opendroid.app.ui.theme.LocalOcPalette
import dev.opendroid.app.ui.theme.MonoStyle

/**
 * Unified-diff rendering with upstream diff tokens
 * (theme.css: diff add `#e3fae1`/`#1a2919`, delete `#feefeb`/`#42120b`).
 * Split diffs are impractical on a phone, so this is unified-only.
 */
@Composable
fun DiffFileView(file: DiffFile, modifier: Modifier = Modifier) {
    val palette = LocalOcPalette.current
    val lines = remember(file) { DiffParser.unifiedLines(file) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(palette.layer1),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.layer2)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(
                text = file.path,
                style = MonoStyle,
                color = palette.textBase,
                modifier = Modifier.weight(1f),
                maxLines = 1,
            )
            if (file.additions > 0 || file.deletions > 0) {
                Text(
                    text = "+${file.additions} −${file.deletions}",
                    style = MonoStyle,
                    color = palette.textFaint,
                )
            }
        }
        if (lines.isEmpty()) {
            Text(
                text = "(binary or empty diff)",
                style = MonoStyle,
                color = palette.textFaint,
                modifier = Modifier.padding(12.dp),
            )
        } else {
            Column(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                lines.take(400).forEach { line ->
                    val bg = when {
                        line.startsWith("+++") || line.startsWith("---") -> palette.layer2
                        line.startsWith("+") -> palette.diffAddBg
                        line.startsWith("-") -> palette.diffDelBg
                        line.startsWith("@@") -> palette.layer2
                        else -> palette.codeBg
                    }
                    val fg = when {
                        line.startsWith("+") && !line.startsWith("+++") -> palette.diffAddText
                        line.startsWith("-") && !line.startsWith("---") -> palette.diffDelText
                        else -> palette.textMuted
                    }
                    Text(
                        text = line.ifEmpty { " " },
                        style = MonoStyle,
                        color = fg,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(bg)
                            .padding(horizontal = 12.dp, vertical = 2.dp),
                        maxLines = 1,
                    )
                }
                if (lines.size > 400) {
                    Text(
                        text = "… (${lines.size - 400} more lines)",
                        style = MonoStyle,
                        color = palette.textFaint,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }
    }
}
