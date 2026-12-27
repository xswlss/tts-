package com.example.ui.components

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.BookEntity
import com.example.data.local.BookGroupEntity
import com.example.ui.theme.MewcpCaramelDeep
import com.example.ui.theme.MewcpCaramelLight
import com.example.ui.theme.MewcpCatEarBlush
import com.example.ui.theme.MewcpHazeBlue
import com.example.ui.theme.MewcpHazeBlueLight
import com.example.ui.theme.MewcpHazeTintDark
import com.example.ui.theme.MewcpHazeTintLight
import com.example.ui.theme.MewcpKraftPaper
import com.example.ui.theme.MewcpSageGreen
import com.example.ui.theme.MewcpSageGreenLight
import com.example.ui.theme.MewcpSageTintDark
import com.example.ui.theme.MewcpSageTintLight
import com.example.ui.theme.MewcpSoftWarmCardGradientDark
import com.example.ui.theme.MewcpSoftWarmCardGradientLight
import com.example.ui.theme.MewcpWarmCaramelGradientBrush
import com.example.ui.theme.MewcpWarmWood
import com.example.ui.viewmodel.BookshelfShelfItem
import kotlin.math.roundToInt

/**
 * Deterministic spatial pose for each book slot inside a rotated stacked group cover.
 *
 * Slot order is ranked by recency (0 = most recently read / topmost):
 * - rank 0 (topmost): tilted left (-7.5°), slightly lower than rank 1 so rank 1's header peeks above
 * - rank 1 (middle): slightly higher than rank 0, tilted slightly right (+6.5°)
 * - rank 2 (bottom): tilted further right (+17.5°), peeking out from behind on the right
 */
data class StackedBookPose(
    val rotationDeg: Float,
    val offsetXFraction: Float,
    val offsetYFraction: Float,
    val widthFraction: Float,
    val elevationDp: Float
)

internal fun computeStackedBookPoses(count: Int): List<StackedBookPose> {
    return when {
        count >= 3 -> listOf(
            // rank 0: topmost, tilted left
            StackedBookPose(
                rotationDeg = -7.5f,
                offsetXFraction = -0.095f,
                offsetYFraction = 0.105f,
                widthFraction = 0.67f,
                elevationDp = 7f
            ),
            // rank 1: middle, higher than rank 0, tilted slightly right
            StackedBookPose(
                rotationDeg = 6.5f,
                offsetXFraction = 0.075f,
                offsetYFraction = 0.015f,
                widthFraction = 0.64f,
                elevationDp = 4f
            ),
            // rank 2: bottommost, tilted further right
            StackedBookPose(
                rotationDeg = 17.5f,
                offsetXFraction = 0.215f,
                offsetYFraction = 0.145f,
                widthFraction = 0.58f,
                elevationDp = 2f
            )
        )
        count == 2 -> listOf(
            StackedBookPose(
                rotationDeg = -7.5f,
                offsetXFraction = -0.085f,
                offsetYFraction = 0.10f,
                widthFraction = 0.68f,
                elevationDp = 7f
            ),
            StackedBookPose(
                rotationDeg = 7.0f,
                offsetXFraction = 0.10f,
                offsetYFraction = 0.02f,
                widthFraction = 0.64f,
                elevationDp = 4f
            )
        )
        count == 1 -> listOf(
            StackedBookPose(
                rotationDeg = -5.5f,
                offsetXFraction = -0.04f,
                offsetYFraction = 0.085f,
                widthFraction = 0.69f,
                elevationDp = 6f
            )
        )
        else -> emptyList()
    }
}

/**
 * Stacked rotated book covers tucked inside a translucent frosted-acrylic pocket with
 * subtle cool-toned corner rivets (<= 10% cool accent against warm caramel/kraft surfaces).
 */
@Composable
fun BookGroupCoverArt(
    recentBooks: List<BookEntity>,
    modifier: Modifier = Modifier,
    pocketCornerRadius: Dp = 10.dp,
    showRivets: Boolean = true,
    compact: Boolean = false
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.45f
    val topThree = remember(recentBooks) { recentBooks.take(3) }
    val poses = remember(topThree.size) { computeStackedBookPoses(topThree.size) }
    val pocketShape = RoundedCornerShape(pocketCornerRadius)
    val pocketHeightFraction = 0.46f

    BoxWithConstraints(
        modifier = modifier.aspectRatio(0.75f)
    ) {
        val totalHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val pocketTopPx = totalHeightPx * (1f - pocketHeightFraction)

        // Subtle warm ambient backdrop glow behind the fanned stack
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = 2.dp)
                .clip(RoundedCornerShape(pocketCornerRadius + 2.dp))
                .background(
                    Brush.verticalGradient(
                        colors = if (isDark) {
                            listOf(
                                Color.Transparent,
                                MewcpWarmWood.copy(alpha = 0.08f),
                                MewcpHazeBlue.copy(alpha = 0.10f)
                            )
                        } else {
                            listOf(
                                Color.Transparent,
                                MewcpCaramelLight.copy(alpha = 0.08f),
                                MewcpHazeBlue.copy(alpha = 0.07f)
                            )
                        }
                    )
                )
        )

        // Layer 1: Crisp stacked & rotated books (back-to-front: 3rd -> 2nd -> 1st)
        StackedBooksLayer(
            books = topThree,
            poses = poses,
            totalWidth = maxWidth,
            totalHeight = maxHeight,
            isDark = isDark,
            compact = compact,
            modifier = Modifier.fillMaxSize()
        )

        // Layer 2: Translucent Frosted Acrylic Pocket covering the lower 46%
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(pocketHeightFraction)
                .shadow(
                    elevation = if (compact) 1.5.dp else 4.dp,
                    shape = pocketShape,
                    ambientColor = if (isDark) Color.Black else MewcpCaramelDeep.copy(alpha = 0.28f),
                    spotColor = if (isDark) Color.Black else MewcpCaramelDeep.copy(alpha = 0.32f)
                )
                .clip(pocketShape)
        ) {
            // Real GPU frosted-glass blur of the lower half of the stacked covers on Android 12+
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && topThree.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .wrapContentSize(align = Alignment.TopStart, unbounded = true)
                        .requiredSize(
                            width = this@BoxWithConstraints.maxWidth,
                            height = this@BoxWithConstraints.maxHeight
                        )
                        .offset { IntOffset(0, -pocketTopPx.roundToInt()) }
                        .blur(
                            radius = if (compact) 6.dp else 11.dp,
                            edgeTreatment = BlurredEdgeTreatment.Rectangle
                        )
                ) {
                    StackedBooksLayer(
                        books = topThree,
                        poses = poses,
                        totalWidth = this@BoxWithConstraints.maxWidth,
                        totalHeight = this@BoxWithConstraints.maxHeight,
                        isDark = isDark,
                        compact = compact,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            // Frosted warm-neutral acrylic film with cool haze-blue top refraction sheen
            val supportsRealBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            val glassGradient = if (isDark) {
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF3E4B5B).copy(alpha = if (supportsRealBlur) 0.44f else 0.70f),
                        Color(0xFF283341).copy(alpha = if (supportsRealBlur) 0.58f else 0.80f),
                        Color(0xFF1A222D).copy(alpha = if (supportsRealBlur) 0.74f else 0.88f)
                    )
                )
            } else {
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFFFDF9F3).copy(alpha = if (supportsRealBlur) 0.56f else 0.78f),
                        Color(0xFFF0E5D5).copy(alpha = if (supportsRealBlur) 0.64f else 0.84f),
                        Color(0xFFE0D0BA).copy(alpha = if (supportsRealBlur) 0.74f else 0.90f)
                    )
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(glassGradient)
            )

            // Diagonal soft acrylic sheen + crisp top rim + 4 metallic cool-tinted corner rivets
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val cornerPx = pocketCornerRadius.toPx()

                // Soft diagonal glass sheen from top-left
                drawRoundRect(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color.White.copy(alpha = if (isDark) 0.14f else 0.34f),
                            MewcpHazeBlueLight.copy(alpha = if (isDark) 0.06f else 0.08f),
                            Color.Transparent
                        ),
                        start = Offset(0f, 0f),
                        end = Offset(w * 0.78f, h * 0.85f)
                    ),
                    cornerRadius = CornerRadius(cornerPx, cornerPx)
                )

                // Top specular glass bevel line (cool haze tint for crisp separation)
                drawLine(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = if (isDark) 0.24f else 0.65f),
                            MewcpHazeBlueLight.copy(alpha = if (isDark) 0.38f else 0.42f),
                            Color.White.copy(alpha = if (isDark) 0.22f else 0.58f)
                        )
                    ),
                    start = Offset(cornerPx * 0.45f, 0.75.dp.toPx()),
                    end = Offset(w - cornerPx * 0.45f, 0.75.dp.toPx()),
                    strokeWidth = 1.dp.toPx(),
                    cap = StrokeCap.Round
                )

                // Outer frosted pocket border
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = if (isDark) {
                            listOf(
                                MewcpHazeBlueLight.copy(alpha = 0.34f),
                                Color.White.copy(alpha = 0.10f)
                            )
                        } else {
                            listOf(
                                MewcpHazeBlue.copy(alpha = 0.34f),
                                MewcpWarmWood.copy(alpha = 0.22f)
                            )
                        }
                    ),
                    cornerRadius = CornerRadius(cornerPx, cornerPx),
                    style = Stroke(width = if (compact) 0.7.dp.toPx() else 0.95.dp.toPx())
                )

                // Four metallic corner rivets (subtle cool-silver visual anchors)
                if (showRivets) {
                    val inset = (if (compact) 4.2.dp else 7.2.dp).toPx()
                    val rivetRadius = (if (compact) 1.6.dp else 2.7.dp).toPx()
                    val rivetCenters = listOf(
                        Offset(inset, inset),
                        Offset(w - inset, inset),
                        Offset(inset, h - inset),
                        Offset(w - inset, h - inset)
                    )
                    for (center in rivetCenters) {
                        // Subtle recessed ring shadow
                        drawCircle(
                            color = Color.Black.copy(alpha = if (isDark) 0.42f else 0.22f),
                            radius = rivetRadius * 1.22f,
                            center = Offset(center.x, center.y + 0.5.dp.toPx())
                        )
                        // Brushed cool-silver metallic cap
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = if (isDark) {
                                    listOf(
                                        Color(0xFFEAF0F5),
                                        MewcpHazeBlueLight,
                                        Color(0xFF4F5E6F)
                                    )
                                } else {
                                    listOf(
                                        Color(0xFFFFFFFF),
                                        Color(0xFFC5D0DA),
                                        MewcpHazeBlue
                                    )
                                },
                                center = Offset(center.x - rivetRadius * 0.3f, center.y - rivetRadius * 0.3f),
                                radius = rivetRadius * 1.4f
                            ),
                            radius = rivetRadius,
                            center = center
                        )
                        // Fine diagonal screw slot
                        if (!compact) {
                            val d = rivetRadius * 0.48f
                            drawLine(
                                color = Color(0xFF3E4B59).copy(alpha = 0.55f),
                                start = Offset(center.x - d, center.y - d),
                                end = Offset(center.x + d, center.y + d),
                                strokeWidth = 0.75.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StackedBooksLayer(
    books: List<BookEntity>,
    poses: List<StackedBookPose>,
    totalWidth: Dp,
    totalHeight: Dp,
    isDark: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier, contentAlignment = Alignment.TopCenter) {
        if (books.isEmpty()) {
            // Empty group: two delicate tilted warm-paper silhouette cards + sage bookmark pin
            EmptyGroupSilhouetteCard(
                width = totalWidth * 0.60f,
                rotationDeg = 8.5f,
                offsetX = totalWidth * 0.08f,
                offsetY = totalHeight * 0.04f,
                isDark = isDark,
                cornerRadius = if (compact) 4.dp else 7.dp
            )
            Box(
                modifier = Modifier
                    .offset(x = -totalWidth * 0.06f, y = totalHeight * 0.11f)
                    .width(totalWidth * 0.64f)
                    .aspectRatio(0.75f)
                    .graphicsLayer { rotationZ = -6.5f }
                    .shadow(if (compact) 1.dp else 3.dp, RoundedCornerShape(if (compact) 4.dp else 7.dp))
                    .clip(RoundedCornerShape(if (compact) 4.dp else 7.dp))
                    .background(
                        Brush.linearGradient(
                            colors = if (isDark) {
                                listOf(Color(0xFF334254), Color(0xFF263344))
                            } else {
                                listOf(Color(0xFFF6ECDD), Color(0xFFE7D7C1))
                            }
                        )
                    )
                    .border(
                        0.8.dp,
                        (if (isDark) MewcpHazeBlueLight else MewcpWarmWood).copy(alpha = 0.28f),
                        RoundedCornerShape(if (compact) 4.dp else 7.dp)
                    ),
                contentAlignment = Alignment.TopCenter
            ) {
                Icon(
                    imageVector = Icons.Filled.Bookmark,
                    contentDescription = null,
                    tint = if (isDark) MewcpSageGreenLight else MewcpSageGreen,
                    modifier = Modifier
                        .padding(top = if (compact) 6.dp else 12.dp)
                        .size(if (compact) 12.dp else 20.dp)
                )
            }
            return@Box
        }

        // If only 1 book, render a gentle warm silhouette behind it so the pocket feels dimensional
        if (books.size == 1) {
            EmptyGroupSilhouetteCard(
                width = totalWidth * 0.62f,
                rotationDeg = 7.5f,
                offsetX = totalWidth * 0.10f,
                offsetY = totalHeight * 0.03f,
                isDark = isDark,
                cornerRadius = if (compact) 4.dp else 7.dp
            )
        }

        // Render back-to-front: index 2 (bottommost right) -> index 1 (middle higher) -> index 0 (topmost left)
        for (rank in books.lastIndex downTo 0) {
            val book = books[rank]
            val pose = poses[rank]
            val cardWidth = totalWidth * pose.widthFraction
            val cardCorner = if (compact) 4.dp else 7.dp

            BookCoverCard(
                title = book.title,
                author = book.author,
                coverUrl = book.coverUrl,
                colorSeed = book.coverColorSeed,
                showWordCountBadge = false,
                showSourceBadge = false,
                cornerRadius = cardCorner,
                showShadow = false,
                modifier = Modifier
                    .offset(
                        x = totalWidth * pose.offsetXFraction,
                        y = totalHeight * pose.offsetYFraction
                    )
                    .width(cardWidth)
                    .graphicsLayer {
                        rotationZ = pose.rotationDeg
                        shadowElevation = if (compact) pose.elevationDp * 0.6f else pose.elevationDp * 2.2f
                        shape = RoundedCornerShape(cardCorner)
                        clip = true
                    }
                    .border(
                        width = 0.6.dp,
                        color = Color.White.copy(alpha = if (isDark) 0.16f else 0.42f),
                        shape = RoundedCornerShape(cardCorner)
                    )
            )
        }
    }
}

@Composable
private fun EmptyGroupSilhouetteCard(
    width: Dp,
    rotationDeg: Float,
    offsetX: Dp,
    offsetY: Dp,
    isDark: Boolean,
    cornerRadius: Dp
) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = Modifier
            .offset(x = offsetX, y = offsetY)
            .width(width)
            .aspectRatio(0.75f)
            .graphicsLayer { rotationZ = rotationDeg }
            .clip(shape)
            .background(
                if (isDark) Color(0xFF283647).copy(alpha = 0.72f)
                else Color(0xFFE7DAC6).copy(alpha = 0.80f)
            )
            .border(
                width = 0.7.dp,
                color = (if (isDark) MewcpHazeBlueLight else MewcpWarmWood).copy(alpha = 0.22f),
                shape = shape
            )
    )
}

/**
 * Bottom sheet for moving selected books into an existing group, creating a new group on the fly,
 * or removing books back to the ungrouped main shelf.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookGroupMoveSheet(
    selectedCount: Int,
    groups: List<BookshelfShelfItem.GroupItem>,
    canRemoveFromGroup: Boolean,
    currentGroupId: String?,
    onDismiss: () -> Unit,
    onCreateNewGroupClick: () -> Unit,
    onSelectGroup: (BookGroupEntity) -> Unit,
    onRemoveFromGroup: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.45f
    val sageAccent = if (isDark) MewcpSageGreenLight else MewcpSageGreen
    val sageTint = if (isDark) MewcpSageTintDark else MewcpSageTintLight
    val hazeAccent = if (isDark) MewcpHazeBlueLight else MewcpHazeBlue
    val hazeTint = if (isDark) MewcpHazeTintDark else MewcpHazeTintLight

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = "移动到分组",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "已选 $selectedCount 本书 · 选择目标分组或新建书单分组",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = sageTint
                ) {
                    Text(
                        text = "$selectedCount 本",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = sageAccent,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            // Primary action: Create new group & move directly
            Surface(
                onClick = onCreateNewGroupClick,
                shape = RoundedCornerShape(14.dp),
                color = Color.Transparent,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (isDark) MewcpSoftWarmCardGradientDark else MewcpSoftWarmCardGradientLight)
                    .border(
                        width = 1.dp,
                        color = sageAccent.copy(alpha = 0.42f),
                        shape = RoundedCornerShape(14.dp)
                    )
                    .testTag("sheet_create_new_group_row")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(sageTint),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CreateNewFolder,
                            contentDescription = "新建分组",
                            tint = sageAccent,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "新建分组并移入",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "自动用最近阅读的 3 本封面生成旋转堆叠口袋",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = null,
                        tint = sageAccent,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            if (canRemoveFromGroup) {
                Spacer(Modifier.height(10.dp))
                Surface(
                    onClick = onRemoveFromGroup,
                    shape = RoundedCornerShape(12.dp),
                    color = hazeTint.copy(alpha = 0.72f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("sheet_ungroup_books_row")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.FolderOff,
                            contentDescription = null,
                            tint = hazeAccent,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "移出分组（放回主书架）",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(10.dp))

            if (groups.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 22.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "还没有书架分组，点击上方「新建分组并移入」创建第一个吧",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                Text(
                    text = "已有分组（${groups.size}）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(groups, key = { it.group.id }) { groupItem ->
                        val isCurrent = groupItem.group.id == currentGroupId
                        Surface(
                            onClick = { if (!isCurrent) onSelectGroup(groupItem.group) },
                            shape = RoundedCornerShape(12.dp),
                            color = if (isCurrent) {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("sheet_target_group_${groupItem.group.id}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                BookGroupCoverArt(
                                    recentBooks = groupItem.recentCovers,
                                    pocketCornerRadius = 6.dp,
                                    showRivets = true,
                                    compact = true,
                                    modifier = Modifier.width(42.dp)
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = groupItem.group.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = buildString {
                                            append("${groupItem.books.size} 本")
                                            val latest = groupItem.books.firstOrNull()?.title
                                            if (!latest.isNullOrBlank()) {
                                                append(" · 最近：$latest")
                                            }
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (isCurrent) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = hazeTint
                                    ) {
                                        Text(
                                            text = "当前",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = hazeAccent,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        )
                                    }
                                } else {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.DriveFileMove,
                                        contentDescription = "移入此分组",
                                        tint = MewcpWarmWood,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

private val QuickGroupNameSuggestions = listOf("追更中", "睡前听书", "奇幻仙侠", "完结珍藏", "纯爱甜宠", "悬疑推理")

/**
 * Dialog for creating a new bookshelf group or renaming an existing one.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CreateOrRenameGroupDialog(
    isRename: Boolean,
    initialName: String = "",
    selectedBookCount: Int = 0,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.45f
    val sageAccent = if (isDark) MewcpSageGreenLight else MewcpSageGreen
    val sageTint = if (isDark) MewcpSageTintDark else MewcpSageTintLight

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(sageTint),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isRename) Icons.Filled.DriveFileRenameOutline else Icons.Filled.CreateNewFolder,
                        contentDescription = null,
                        tint = sageAccent,
                        modifier = Modifier.size(17.dp)
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = if (isRename) "重命名分组" else "新建分组",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        text = {
            Column {
                if (!isRename && selectedBookCount > 0) {
                    Text(
                        text = "创建后将把已选中的 $selectedBookCount 本书自动移入该分组",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { if (it.length <= 24) name = it },
                    label = { Text("分组名称") },
                    placeholder = { Text("例如：奇幻书单、睡前必听") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = sageAccent,
                        focusedLabelColor = sageAccent,
                        cursorColor = MewcpWarmWood
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("group_name_input")
                )
                if (!isRename) {
                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        QuickGroupNameSuggestions.forEach { preset ->
                            Surface(
                                onClick = { name = preset },
                                shape = RoundedCornerShape(14.dp),
                                color = if (name == preset) sageTint else MaterialTheme.colorScheme.surfaceContainerLow
                            ) {
                                Text(
                                    text = preset,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (name == preset) sageAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name.trim()) },
                enabled = name.trim().isNotEmpty(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MewcpWarmWood,
                    contentColor = Color.White
                ),
                modifier = Modifier.testTag("confirm_group_dialog_button")
            ) {
                Text(if (isRename) "保存" else if (selectedBookCount > 0) "创建并移入" else "创建")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    )
}

/**
 * Bottom sheet for managing an existing group (open / rename / dissolve without deleting books).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookGroupManageSheet(
    groupItem: BookshelfShelfItem.GroupItem,
    onDismiss: () -> Unit,
    onOpenGroup: () -> Unit,
    onRenameClick: () -> Unit,
    onDissolveClick: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.45f
    val hazeAccent = if (isDark) MewcpHazeBlueLight else MewcpHazeBlue

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BookGroupCoverArt(
                    recentBooks = groupItem.recentCovers,
                    pocketCornerRadius = 6.dp,
                    showRivets = true,
                    compact = true,
                    modifier = Modifier.width(48.dp)
                )
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = groupItem.group.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "共 ${groupItem.books.size} 本书 · 封面按最近阅读排序",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(10.dp))

            GroupSheetActionRow(
                icon = Icons.Filled.FolderOpen,
                iconTint = MewcpWarmWood,
                title = "打开分组",
                subtitle = "查看与管理本分组内所有书籍",
                onClick = onOpenGroup
            )
            GroupSheetActionRow(
                icon = Icons.Filled.DriveFileRenameOutline,
                iconTint = hazeAccent,
                title = "重命名分组",
                subtitle = "修改分组展示名称",
                onClick = onRenameClick
            )
            GroupSheetActionRow(
                icon = Icons.Filled.DeleteOutline,
                iconTint = MewcpCatEarBlush,
                title = "解散分组",
                subtitle = "仅解散分组，组内书籍全部安全放回主书架",
                onClick = onDissolveClick
            )
            Spacer(Modifier.height(18.dp))
        }
    }
}

@Composable
private fun GroupSheetActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
