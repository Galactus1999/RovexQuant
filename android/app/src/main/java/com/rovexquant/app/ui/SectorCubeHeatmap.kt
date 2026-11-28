package com.rovexquant.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.util.Locale

data class SectorHeatmapTile(
    val label: String,
    val benchmark: String,
    val changePercent: Double?,
    val lastPrice: Double?,
    val receivedAt: String?,
    val exchangeTimestamp: String?,
    val isFresh: Boolean
)

@Composable
fun SectorHeatmapDialog(
    sectors: List<SectorHeatmapTile>,
    liveCount: Int,
    observedCount: Int,
    onDismiss: () -> Unit,
    onSelectSector: (SectorHeatmapTile) -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                .testTag("market.sector.heatmap.dialog"),
            shape = RoundedCornerShape(22.dp),
            color = PanelRaised
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                horizontalAlignment = Alignment.Start
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(
                            "SECTOR HEATMAP",
                            color = MaterialTheme.colorScheme.onBackground,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "$liveCount live · $observedCount with last observed data / ${sectors.size}",
                            color = Muted,
                            fontSize = 10.sp
                        )
                    }
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Tiles retain the last observed index move when live quotes go stale. LAST OBSERVED is not a live price. Tap a tile to open its index chart; this is not constituent breadth or contribution data.",
                    color = Muted,
                    fontSize = 10.sp
                )
                Spacer(Modifier.height(12.dp))
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 104.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 520.dp)
                        .testTag("market.sector.heatmap.grid"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(sectors, key = { it.benchmark }) { sector ->
                        val hasObservation = sector.changePercent?.isFinite() == true &&
                            sector.lastPrice?.let { it.isFinite() && it > 0.0 } == true
                        val fresh = sector.isFresh && hasObservation
                        val positive = hasObservation && sector.changePercent!! >= 0.0
                        val baseTileColor = when {
                            !hasObservation -> Color(0xFF657386)
                            positive -> Color(0xFF16834F)
                            else -> Color(0xFFC33445)
                        }
                        // Preserve direction from the last real observation without
                        // presenting stale data with the same intensity as live data.
                        val tileColor = baseTileColor.copy(alpha = if (fresh) 1f else 0.58f)
                        Card(
                            onClick = { onSelectSector(sector) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 88.dp)
                                .testTag("sector.heatmap.${sector.benchmark}"),
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = tileColor),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 9.dp, vertical = 12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    sector.label.uppercase(),
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 2
                                )
                                Text(sector.benchmark, color = Color.White.copy(alpha = 0.82f), fontSize = 8.sp, maxLines = 1)
                                Spacer(Modifier.height(5.dp))
                                Text(
                                    if (hasObservation) String.format(Locale.US, "%+.2f%%", sector.changePercent)
                                    else "—",
                                    color = Color.White,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    if (hasObservation) String.format(Locale.US, "%.2f", sector.lastPrice)
                                    else "NO DATA",
                                    color = Color.White.copy(alpha = 0.86f),
                                    fontSize = 9.sp
                                )
                                Text(
                                    when {
                                        fresh -> "LIVE"
                                        hasObservation -> "LAST OBSERVED"
                                        else -> "UNAVAILABLE"
                                    },
                                    color = Color.White.copy(alpha = 0.9f),
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                if (hasObservation) Text(
                                    "Market time " + (sector.exchangeTimestamp?.take(19)?.replace("T", " ") ?: "unavailable"),
                                    color = Color.White.copy(alpha = 0.82f), fontSize = 7.sp, maxLines = 1
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("Full-strength tiles are live. Muted green/red tiles show the last received index move and exchange timestamp; they are not live. Grey means no usable observation. Constituent weights, advances/declines and index contribution require a separate validated constituent feed.", color = Muted, fontSize = 9.sp, lineHeight = 13.sp)
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HeatmapLegend(Color(0xFF16834F), "Positive")
                    Spacer(Modifier.width(12.dp))
                    HeatmapLegend(Color(0xFFC33445), "Negative")
                    Spacer(Modifier.width(12.dp))
                    HeatmapLegend(Color(0xFF657386), "Unavailable")
                }
            }
        }
    }
}

@Composable
private fun HeatmapLegend(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        androidx.compose.foundation.Canvas(Modifier.size(8.dp)) { drawCircle(color) }
        Text(label, color = Muted, fontSize = 9.sp)
    }
}
