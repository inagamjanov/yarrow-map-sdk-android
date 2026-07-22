package uz.yarrow.sample

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * One runnable demo in the catalog. A non-null [checked] renders the row with a Switch that
 * reflects the demo's on/off state; [run] then toggles it.
 */
data class DemoItem(
    val id: String,
    val title: String,
    val description: String,
    val icon: ImageVector? = null,
    val checked: Boolean? = null,
    val run: () -> Unit,
)

/** A titled group of demos, one section per catalog header and filter chip. */
data class DemoSection(
    val title: String,
    val items: List<DemoItem>,
)

/**
 * Bottom-sheet body: title, a chip row that filters the list to one section (tap again to show
 * all), the grouped demo list, and a pinned footer item (clear all).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DemoCatalogSheet(
    sections: List<DemoSection>,
    selectedSection: String?,
    onChipClick: (String) -> Unit,
    footer: DemoItem,
    modifier: Modifier = Modifier,
) {
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Column(modifier.fillMaxWidth()) {
        Text(
            text = "Yarrow SDK feature catalog",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Spacer(Modifier.height(8.dp))
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(sections, key = { it.title }) { section ->
                FilterChip(
                    selected = section.title == selectedSection,
                    onClick = { onChipClick(section.title) },
                    label = { Text(section.title) },
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        val visible = if (selectedSection == null) sections else sections.filter { it.title == selectedSection }
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(bottom = bottomInset + 12.dp),
        ) {
            visible.forEach { section ->
                item(key = "header-${section.title}") { SectionHeader(section.title) }
                items(section.items, key = { it.id }) { item -> DemoRow(item) }
            }
            item(key = "footer-divider") {
                HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            }
            item(key = "footer") { DemoRow(footer) }
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp),
    )
}

@Composable
private fun DemoRow(item: DemoItem) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = item.run)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Fixed slot so titles line up whether or not the row has an icon.
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            val icon = item.icon
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(item.title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = item.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val checked = item.checked
        if (checked != null) {
            Spacer(Modifier.width(8.dp))
            Switch(checked = checked, onCheckedChange = { item.run() })
        }
    }
}
