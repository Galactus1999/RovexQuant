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
    val isFresh: Boolean,
    val isAvailable: Boolean
)

@Composable
fun SectorHeatmapDialog(
    sectors: List<SectorHeatmapTile>,
    liveCount: Int,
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
                        val lastObservedCount = sectors.count { it.isAvailable && !it.isFresh }
                        val unavailableCount = sectors.count { !it.isAvailable }
                        Text(
                            "$liveCount LIVE · $lastObservedCount LAST OBSERVED · $unavailableCount UNAVAILABLE",
                            color = Muted,
                            fontSize = 10.sp
                        )
                    }
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Each tile shows the sector index move and last price. Tap a tile to open its index chart; this is not constituent breadth or contribution data.",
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
                        val available = sector.isAvailable &&
                            sector.lastPrice?.isFinite() == true && sector.lastPrice > 0.0
                        val hasChange = sector.changePercent?.isFinite() == true
                        val fresh = sector.isFresh && available
                        val positive = hasChange && sector.changePercent!! >= 0.0
                        val tileColor = when {
                            !available -> Color(0xFF657386)
                            !hasChange -> Color(0xFF52647A)
                            fresh && positive -> Color(0xFF16834F)
                            fresh -> Color(0xFFC33445)
                            positive -> Color(0xFF356B54)
                            else -> Color(0xFF7B4650)
                        }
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
                                    if (available && hasChange) String.format(Locale.US, "%+.2f%%", sector.changePercent)
                                    else "—",
                                    color = Color.White,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    if (available) sector.lastPrice?.let { String.format(Locale.US, "%.2f", it) } ?: "—"
                                    else "UNAVAILABLE",
                                    color = Color.White.copy(alpha = 0.86f),
                                    fontSize = 9.sp
                                )
                                Text(
                                    when {
                                        fresh -> "LIVE"
                                        available -> "LAST OBSERVED"
                                        else -> "UNAVAILABLE"
                                    },
                                    color = Color.White.copy(alpha = 0.92f),
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                if (available) Text(
                                    "Observed " + (sector.receivedAt?.take(19)?.replace("T", " ") ?: "time unavailable"),
                                    color = Color.White.copy(alpha = 0.78f), fontSize = 7.sp, maxLines = 1
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("Index-level price change only. Constituent weights, advances/declines and index contribution require a separate validated point-in-time constituent feed.", color = Muted, fontSize = 9.sp, lineHeight = 13.sp)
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
                    HeatmapLegend(Color(0xFF356B54), "Last observed")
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
