package com.mobiletracer.app.ui.canvas

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobiletracer.app.viewmodel.CableDraftState
import com.mobiletracer.app.viewmodel.DeviceNodeUi
import com.mobiletracer.app.viewmodel.LinkUi
import com.mobiletracer.app.viewmodel.WorkspaceTool
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.DeviceType
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.physical.PortLedState
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

private const val DEVICE_HIT_RADIUS_WORLD = 54f
private const val GRID_STEP_WORLD = 40f

/**
 * Hardware-accelerated 60fps Compose Topology Canvas.
 * Supports pan, pinch-to-zoom, device drag-to-move with snap-to-grid, hit-testing,
 * Cisco vector device icons, live Green/Amber/Red link-status LED triangles,
 * and toggleable port labels (`Gi0/0`, `Fa0/1`).
 */
@Composable
fun TopologyCanvas(
    devices: List<DeviceNodeUi>,
    links: List<LinkUi>,
    zones: List<com.mobiletracer.engine.persistence.MtrCanvasZone> = emptyList(),
    notes: List<com.mobiletracer.engine.persistence.MtrCanvasNote> = emptyList(),
    selectedDeviceId: DeviceId?,
    activeTool: WorkspaceTool,
    cableDraft: CableDraftState,
    activeSimHop: com.mobiletracer.engine.sim.SimulationPacketHop? = null,
    fitTriggerVersion: Int = 0,
    showPortLabels: Boolean,
    snapToGrid: Boolean,
    darkMode: Boolean,
    onDeviceTap: (DeviceId) -> Unit,
    onLinkTap: (LinkUi) -> Unit = {},
    onEnvelopeTap: (com.mobiletracer.engine.sim.SimulationPacketHop) -> Unit = {},
    onCanvasBackgroundTap: () -> Unit,
    onDeviceMoved: (DeviceId, Float, Float, Boolean) -> Unit,
    onViewportCenterChanged: (Float, Float) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset(40f, 40f)) }
    var canvasWidthPx by remember { mutableFloatStateOf(0f) }
    var canvasHeightPx by remember { mutableFloatStateOf(0f) }

    fun fitAllDevicesToViewport(targetDevices: List<DeviceNodeUi>, w: Float, h: Float) {
        if (w <= 1f || h <= 1f) return
        if (targetDevices.isEmpty()) {
            scale = 1f
            panOffset = Offset(w * 0.15f, h * 0.15f)
            return
        }
        val minX = targetDevices.minOf { it.x } - 90f
        val maxX = targetDevices.maxOf { it.x } + 90f
        val minY = targetDevices.minOf { it.y } - 90f
        val maxY = targetDevices.maxOf { it.y } + 110f
        val contentW = (maxX - minX).coerceAtLeast(220f)
        val contentH = (maxY - minY).coerceAtLeast(220f)
        val fitScale = minOf(w / contentW, h / contentH).coerceIn(0.45f, 1.35f)
        val centerX = (minX + maxX) / 2f
        val centerY = (minY + maxY) / 2f
        scale = fitScale
        panOffset = Offset(w / 2f - centerX * fitScale, h / 2f - centerY * fitScale)
    }

    val envelopeProgress = remember { androidx.compose.animation.core.Animatable(0f) }
    androidx.compose.runtime.LaunchedEffect(activeSimHop?.hopId) {
        if (activeSimHop != null) {
            envelopeProgress.snapTo(0.12f)
            envelopeProgress.animateTo(
                targetValue = 0.88f,
                animationSpec = androidx.compose.animation.core.tween(durationMillis = 650)
            )
        }
    }

    androidx.compose.runtime.LaunchedEffect(fitTriggerVersion, canvasWidthPx > 0f) {
        if (canvasWidthPx > 0f && canvasHeightPx > 0f && devices.isNotEmpty()) {
            fitAllDevicesToViewport(devices, canvasWidthPx, canvasHeightPx)
        }
    }

    androidx.compose.runtime.LaunchedEffect(scale, panOffset, canvasWidthPx, canvasHeightPx) {
        if (canvasWidthPx > 0f && canvasHeightPx > 0f) {
            val worldCenterX = (canvasWidthPx / 2f - panOffset.x) / scale
            val worldCenterY = (canvasHeightPx / 2f - panOffset.y) / scale
            onViewportCenterChanged(worldCenterX, worldCenterY)
        }
    }

    val latestDevices by rememberUpdatedState(devices)
    val latestLinks by rememberUpdatedState(links)
    val latestSnap by rememberUpdatedState(snapToGrid)
    val latestTool by rememberUpdatedState(activeTool)
    val latestActiveHop by rememberUpdatedState(activeSimHop)
    val latestOnTap by rememberUpdatedState(onDeviceTap)
    val latestOnLinkTap by rememberUpdatedState(onLinkTap)
    val latestOnEnvelopeTap by rememberUpdatedState(onEnvelopeTap)
    val latestOnBgTap by rememberUpdatedState(onCanvasBackgroundTap)
    val latestOnMove by rememberUpdatedState(onDeviceMoved)

    val textMeasurer = rememberTextMeasurer()
    val bgColor = if (darkMode) Color(0xFF0A101D) else Color(0xFFF1F5F9)
    val gridColor = if (darkMode) Color(0xFF172235) else Color(0xFFE2E8F0)
    val labelTextColor = if (darkMode) Color(0xFFE2E8F0) else Color(0xFF0F172A)
    val subLabelColor = if (darkMode) Color(0xFF94A3B8) else Color(0xFF475569)
    val badgeBgColor = if (darkMode) Color(0xDD0F172A) else Color(0xEEFFFFFF)
    val badgeBorderColor = if (darkMode) Color(0xFF334155) else Color(0xFFCBD5E1)
    val selectionGlowColor = MaterialTheme.colorScheme.primary

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(bgColor)
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val firstDown = awaitFirstDown(requireUnconsumed = false)
                        val downPos = firstDown.position
                        val downWorld = Offset(
                            x = (downPos.x - panOffset.x) / scale,
                            y = (downPos.y - panOffset.y) / scale
                        )

                        // Check animated PDU envelope hit first so users can tap envelopes directly to inspect!
                        val currentHop = latestActiveHop
                        val hitEnvelope = if (currentHop != null) {
                            val srcDev = latestDevices.firstOrNull { it.id == currentHop.sourceDeviceId }
                            val dstDev = latestDevices.firstOrNull { it.id == currentHop.targetDeviceId }
                            if (srcDev != null && dstDev != null) {
                                val t = envelopeProgress.value
                                val envWorldX = srcDev.x + (dstDev.x - srcDev.x) * t
                                val envWorldY = srcDev.y + (dstDev.y - srcDev.y) * t
                                hypot(envWorldX - downWorld.x, envWorldY - downWorld.y) <= 42f
                            } else false
                        } else false

                        val hitDevice = if (!hitEnvelope) {
                            latestDevices.lastOrNull { dev ->
                                hypot(dev.x - downWorld.x, dev.y - downWorld.y) <= DEVICE_HIT_RADIUS_WORLD
                            }
                        } else null

                        val hitLink = if (!hitEnvelope && hitDevice == null && latestTool == WorkspaceTool.SELECT_MOVE) {
                            val byId = latestDevices.associateBy { it.id }
                            latestLinks.firstOrNull { link ->
                                val a = byId[link.deviceAId]
                                val b = byId[link.deviceBId]
                                if (a != null && b != null) {
                                    distancePointToSegment(downWorld.x, downWorld.y, a.x, a.y, b.x, b.y) <= 20f / scale.coerceAtLeast(0.5f)
                                } else false
                            }
                        } else null

                        var dragged = false
                        var dragDeviceId: DeviceId? = if (latestTool == WorkspaceTool.SELECT_MOVE) hitDevice?.id else null
                        var currentDragX = hitDevice?.x ?: 0f
                        var currentDragY = hitDevice?.y ?: 0f

                        while (true) {
                            val event = awaitPointerEvent()
                            val activePointers = event.changes.filter { it.pressed }
                            if (activePointers.isEmpty()) {
                                if (!dragged) {
                                    when {
                                        hitEnvelope && currentHop != null -> latestOnEnvelopeTap(currentHop)
                                        hitDevice != null -> latestOnTap(hitDevice.id)
                                        hitLink != null -> latestOnLinkTap(hitLink)
                                        else -> latestOnBgTap()
                                    }
                                } else if (dragDeviceId != null && latestSnap) {
                                    latestOnMove(dragDeviceId, currentDragX, currentDragY, true)
                                }
                                break
                            }

                            if (activePointers.size >= 2) {
                                // Two-finger pinch-to-zoom + pan around centroid
                                dragDeviceId = null
                                dragged = true
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                val centroid = event.calculateCentroid(useCurrent = true)
                                val oldScale = scale
                                val newScale = (oldScale * zoomChange).coerceIn(0.40f, 2.6f)
                                val ratio = newScale / oldScale
                                panOffset = centroid - (centroid - panOffset) * ratio + panChange
                                scale = newScale
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            } else {
                                val change = activePointers.first()
                                val delta = change.position - change.previousPosition
                                if (delta.getDistance() > 2.5f) {
                                    dragged = true
                                }
                                if (dragged) {
                                    if (dragDeviceId != null) {
                                        currentDragX += delta.x / scale
                                        currentDragY += delta.y / scale
                                        latestOnMove(dragDeviceId, currentDragX, currentDragY, false)
                                    } else {
                                        panOffset += delta
                                    }
                                    change.consume()
                                }
                            }
                        }
                    }
                }
        ) {
            if (canvasWidthPx != size.width || canvasHeightPx != size.height) {
                canvasWidthPx = size.width
                canvasHeightPx = size.height
            }

            drawWorldGrid(scale = scale, pan = panOffset, gridColor = gridColor)

            // Draw logical network zones / areas behind cables & devices
            for (zone in zones) {
                val topLeft = worldToScreen(Offset(zone.x, zone.y), scale, panOffset)
                val sizePx = Size(zone.width * scale, zone.height * scale)
                val resolvedColor = Color(zone.colorHex)
                drawRoundRect(
                    color = resolvedColor.copy(alpha = if (darkMode) 0.14f else 0.10f),
                    topLeft = topLeft,
                    size = sizePx,
                    cornerRadius = CornerRadius(14f * scale, 14f * scale)
                )
                drawRoundRect(
                    color = resolvedColor.copy(alpha = 0.65f),
                    topLeft = topLeft,
                    size = sizePx,
                    cornerRadius = CornerRadius(14f * scale, 14f * scale),
                    style = Stroke(width = 1.6f * scale, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f), 0f))
                )
                val zLayout = textMeasurer.measure(
                    text = zone.label.uppercase(),
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = (10f * scale.coerceIn(0.75f, 1.3f)).sp,
                        color = resolvedColor
                    )
                )
                drawText(zLayout, topLeft = Offset(topLeft.x + 10f * scale, topLeft.y + 6f * scale))
            }

            // Draw sticky engineering notes/annotations
            for (note in notes) {
                val pos = worldToScreen(Offset(note.x, note.y), scale, panOffset)
                val nLayout = textMeasurer.measure(
                    text = note.text,
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = (10f * scale.coerceIn(0.75f, 1.25f)).sp,
                        color = Color(0xFFFEF3C7)
                    )
                )
                val pad = 7f * scale
                drawRoundRect(
                    color = Color(0xDD451A03),
                    topLeft = pos,
                    size = Size(nLayout.size.width + pad * 2, nLayout.size.height + pad * 2),
                    cornerRadius = CornerRadius(8f * scale, 8f * scale)
                )
                drawRoundRect(
                    color = Color(0xFFF59E0B),
                    topLeft = pos,
                    size = Size(nLayout.size.width + pad * 2, nLayout.size.height + pad * 2),
                    cornerRadius = CornerRadius(8f * scale, 8f * scale),
                    style = Stroke(width = 1.2f)
                )
                drawText(nLayout, topLeft = Offset(pos.x + pad, pos.y + pad))
            }

            val deviceById = devices.associateBy { it.id }

            // Draw cables & live link-status LED triangles
            for (link in links) {
                val devA = deviceById[link.deviceAId] ?: continue
                val devB = deviceById[link.deviceBId] ?: continue
                val startScreen = worldToScreen(Offset(devA.x, devA.y), scale, panOffset)
                val endScreen = worldToScreen(Offset(devB.x, devB.y), scale, panOffset)
                drawLinkWithLeds(
                    link = link,
                    start = startScreen,
                    end = endScreen,
                    scale = scale,
                    showPortLabels = showPortLabels,
                    textMeasurer = textMeasurer,
                    badgeBg = badgeBgColor,
                    badgeBorder = badgeBorderColor,
                    labelColor = labelTextColor
                )
            }

            // Draw each network device icon + hostname/IP label
            for (device in devices) {
                val center = worldToScreen(Offset(device.x, device.y), scale, panOffset)
                val isSelected = device.id == selectedDeviceId
                val isCableSource = device.id == cableDraft.sourceDeviceId
                drawDeviceNode(
                    device = device,
                    center = center,
                    scale = scale,
                    isSelected = isSelected,
                    isCableSource = isCableSource,
                    selectionColor = selectionGlowColor,
                    labelColor = labelTextColor,
                    subLabelColor = subLabelColor,
                    textMeasurer = textMeasurer
                )
            }

            // Draw animated color-coded PDU envelope along the active Simulation Mode hop
            if (activeSimHop != null) {
                val srcDev = deviceById[activeSimHop.sourceDeviceId]
                val dstDev = deviceById[activeSimHop.targetDeviceId]
                if (srcDev != null && dstDev != null) {
                    val t = envelopeProgress.value
                    val envWorld = Offset(
                        x = srcDev.x + (dstDev.x - srcDev.x) * t,
                        y = srcDev.y + (dstDev.y - srcDev.y) * t
                    )
                    val envScreen = worldToScreen(envWorld, scale, panOffset)
                    drawAnimatedPduEnvelope(
                        center = envScreen,
                        protocolTag = activeSimHop.protocolTag,
                        isDropped = activeSimHop.isDropped,
                        scale = scale,
                        textMeasurer = textMeasurer
                    )
                }
            }
        }

        // One-handed Fit / Zoom + / Zoom - controls
        Column(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilledTonalIconButton(
                onClick = { fitAllDevicesToViewport(devices, canvasWidthPx, canvasHeightPx) },
                shape = CircleShape,
                modifier = Modifier.size(38.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.CenterFocusStrong,
                    contentDescription = "Fit topology to screen",
                    modifier = Modifier.size(20.dp)
                )
            }
            FilledTonalIconButton(
                onClick = {
                    val center = Offset(canvasWidthPx / 2f, canvasHeightPx / 2f)
                    val newScale = (scale * 1.25f).coerceIn(0.40f, 2.6f)
                    val ratio = newScale / scale
                    panOffset = center - (center - panOffset) * ratio
                    scale = newScale
                },
                shape = CircleShape,
                modifier = Modifier.size(38.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "Zoom in",
                    modifier = Modifier.size(20.dp)
                )
            }
            FilledTonalIconButton(
                onClick = {
                    val center = Offset(canvasWidthPx / 2f, canvasHeightPx / 2f)
                    val newScale = (scale / 1.25f).coerceIn(0.40f, 2.6f)
                    val ratio = newScale / scale
                    panOffset = center - (center - panOffset) * ratio
                    scale = newScale
                },
                shape = CircleShape,
                modifier = Modifier.size(38.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Remove,
                    contentDescription = "Zoom out",
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

private fun distancePointToSegment(px: Float, py: Float, x1: Float, y1: Float, x2: Float, y2: Float): Float {
    val dx = x2 - x1
    val dy = y2 - y1
    val lenSq = dx * dx + dy * dy
    if (lenSq < 0.0001f) return hypot(px - x1, py - y1)
    val t = (((px - x1) * dx + (py - y1) * dy) / lenSq).coerceIn(0f, 1f)
    val projX = x1 + t * dx
    val projY = y1 + t * dy
    return hypot(px - projX, py - projY)
}

private fun worldToScreen(world: Offset, scale: Float, pan: Offset): Offset =
    Offset(world.x * scale + pan.x, world.y * scale + pan.y)

private fun DrawScope.drawWorldGrid(scale: Float, pan: Offset, gridColor: Color) {
    val stepPx = GRID_STEP_WORLD * scale
    if (stepPx < 10f) return
    val startX = ((pan.x % stepPx) + stepPx) % stepPx
    val startY = ((pan.y % stepPx) + stepPx) % stepPx

    var x = startX
    while (x < size.width) {
        drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
        x += stepPx
    }
    var y = startY
    while (y < size.height) {
        drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
        y += stepPx
    }
}

private fun DrawScope.drawLinkWithLeds(
    link: LinkUi,
    start: Offset,
    end: Offset,
    scale: Float,
    showPortLabels: Boolean,
    textMeasurer: TextMeasurer,
    badgeBg: Color,
    badgeBorder: Color,
    labelColor: Color
) {
    val dx = end.x - start.x
    val dy = end.y - start.y
    val dist = hypot(dx, dy).coerceAtLeast(1f)
    val ux = dx / dist
    val uy = dy / dist

    val cableColor = when (link.cableType) {
        CableType.FIBER -> Color(0xFFF59E0B)
        CableType.SERIAL_DCE_DTE -> Color(0xFFEF4444)
        CableType.COPPER_CROSSOVER -> Color(0xFF38BDF8)
        else -> if (link.isUp) Color(0xFF64748B) else Color(0xFF475569)
    }
    val dashEffect = if (link.cableType == CableType.COPPER_CROSSOVER) {
        PathEffect.dashPathEffect(floatArrayOf(14f * scale, 10f * scale), 0f)
    } else {
        null
    }

    drawLine(
        color = cableColor,
        start = start,
        end = end,
        strokeWidth = (3.2f * scale).coerceIn(2f, 6f),
        cap = StrokeCap.Round,
        pathEffect = dashEffect
    )

    // Draw live link-status LED triangles near each endpoint outside the device radius
    val ledOffsetDist = (44f * scale).coerceAtMost(dist * 0.35f)
    val ledPosA = Offset(start.x + ux * ledOffsetDist, start.y + uy * ledOffsetDist)
    val ledPosB = Offset(end.x - ux * ledOffsetDist, end.y - uy * ledOffsetDist)
    val angle = atan2(dy, dx)

    drawLedTriangle(ledPosA, angle, ledColor(link.ledA), scale)
    drawLedTriangle(ledPosB, angle + PI.toFloat(), ledColor(link.ledB), scale)

    if (showPortLabels && scale >= 0.65f) {
        val labelOffsetDist = (64f * scale).coerceAtMost(dist * 0.42f)
        val perpX = -uy * (15f * scale)
        val perpY = ux * (15f * scale)
        val labelPosA = Offset(start.x + ux * labelOffsetDist + perpX, start.y + uy * labelOffsetDist + perpY)
        val labelPosB = Offset(end.x - ux * labelOffsetDist + perpX, end.y - uy * labelOffsetDist + perpY)

        drawPortPill(link.interfaceA.shortName, labelPosA, textMeasurer, badgeBg, badgeBorder, labelColor)
        drawPortPill(link.interfaceB.shortName, labelPosB, textMeasurer, badgeBg, badgeBorder, labelColor)
    }
}

private fun DrawScope.drawLedTriangle(center: Offset, directionRad: Float, color: Color, scale: Float) {
    val r = (8.5f * scale).coerceIn(5.5f, 14f)
    val tip = Offset(center.x + cos(directionRad) * r, center.y + sin(directionRad) * r)
    val left = Offset(
        center.x + cos(directionRad + 2.35f) * r,
        center.y + sin(directionRad + 2.35f) * r
    )
    val right = Offset(
        center.x + cos(directionRad - 2.35f) * r,
        center.y + sin(directionRad - 2.35f) * r
    )
    val path = Path().apply {
        moveTo(tip.x, tip.y)
        lineTo(left.x, left.y)
        lineTo(right.x, right.y)
        close()
    }
    drawPath(path = path, color = color)
    drawPath(path = path, color = Color(0xFF020617), style = Stroke(width = 1.2f))
}

private fun ledColor(state: PortLedState): Color = when (state) {
    PortLedState.GREEN_UP -> Color(0xFF22C55E)
    PortLedState.AMBER_TRANSITION -> Color(0xFFF59E0B)
    PortLedState.RED_DOWN -> Color(0xFFEF4444)
    PortLedState.OFF -> Color(0xFF64748B)
}

private fun DrawScope.drawPortPill(
    label: String,
    center: Offset,
    textMeasurer: TextMeasurer,
    bgColor: Color,
    borderColor: Color,
    textColor: Color
) {
    val layout = textMeasurer.measure(
        text = label,
        style = TextStyle(
            fontFamily = FontFamily.Monospace,
            fontSize = 9.sp,
            fontWeight = FontWeight.Medium,
            color = textColor
        )
    )
    val padH = 5f
    val padV = 2f
    val w = layout.size.width + padH * 2
    val h = layout.size.height + padV * 2
    val topLeft = Offset(center.x - w / 2f, center.y - h / 2f)
    drawRoundRect(
        color = bgColor,
        topLeft = topLeft,
        size = Size(w, h),
        cornerRadius = CornerRadius(6f, 6f)
    )
    drawRoundRect(
        color = borderColor,
        topLeft = topLeft,
        size = Size(w, h),
        cornerRadius = CornerRadius(6f, 6f),
        style = Stroke(width = 1f)
    )
    drawText(
        textLayoutResult = layout,
        topLeft = Offset(topLeft.x + padH, topLeft.y + padV)
    )
}

private fun DrawScope.drawDeviceNode(
    device: DeviceNodeUi,
    center: Offset,
    scale: Float,
    isSelected: Boolean,
    isCableSource: Boolean,
    selectionColor: Color,
    labelColor: Color,
    subLabelColor: Color,
    textMeasurer: TextMeasurer
) {
    val radius = 32f * scale

    // Selection or active-cable highlight ring
    if (isSelected || isCableSource) {
        drawCircle(
            color = if (isCableSource) Color(0xFF34D399).copy(alpha = 0.25f) else selectionColor.copy(alpha = 0.22f),
            radius = radius + 12f * scale,
            center = center
        )
        drawCircle(
            color = if (isCableSource) Color(0xFF34D399) else selectionColor,
            radius = radius + 10f * scale,
            center = center,
            style = Stroke(width = 2.5f * scale)
        )
    }

    val alpha = if (device.poweredOn) 1f else 0.42f

    when (device.deviceType) {
        DeviceType.ROUTER -> drawRouterIcon(center, radius, alpha)
        DeviceType.FIREWALL -> drawFirewallIcon(center, radius, alpha)
        DeviceType.SWITCH_L3 -> drawMultilayerSwitchIcon(center, radius, alpha)
        DeviceType.SWITCH_L2 -> drawSwitchIcon(center, radius, alpha)
        DeviceType.SERVER -> drawServerIcon(center, radius, alpha, device.poweredOn)
        DeviceType.ACCESS_POINT -> drawAccessPointIcon(center, radius, alpha, device.poweredOn)
        DeviceType.WLC -> drawWlcIcon(center, radius, alpha)
        else -> drawPcIcon(center, radius, alpha, device.poweredOn)
    }

    // Power LED dot on top-right of device
    drawCircle(
        color = if (device.poweredOn) Color(0xFF22C55E) else Color(0xFFEF4444),
        radius = (4.5f * scale).coerceIn(3f, 7f),
        center = Offset(center.x + radius * 0.78f, center.y - radius * 0.72f)
    )

    // Device Hostname
    val nameLayout = textMeasurer.measure(
        text = device.hostname,
        style = TextStyle(
            fontSize = (12f * scale.coerceIn(0.8f, 1.25f)).sp,
            fontWeight = FontWeight.Bold,
            color = labelColor
        )
    )
    val nameTop = center.y + radius + 6f * scale
    drawText(
        textLayoutResult = nameLayout,
        topLeft = Offset(center.x - nameLayout.size.width / 2f, nameTop)
    )

    // Optional primary IPv4 subtitle
    if (!device.primaryIpLabel.isNullOrBlank()) {
        val ipLayout = textMeasurer.measure(
            text = device.primaryIpLabel,
            style = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = (9.5f * scale.coerceIn(0.8f, 1.15f)).sp,
                color = subLabelColor
            )
        )
        drawText(
            textLayoutResult = ipLayout,
            topLeft = Offset(center.x - ipLayout.size.width / 2f, nameTop + nameLayout.size.height + 1f)
        )
    }
}

private fun DrawScope.drawRouterIcon(center: Offset, r: Float, alpha: Float) {
    // Cisco Router blue circular puck with 4 directional routing arrows
    drawCircle(
        color = Color(0xFF0284C7).copy(alpha = alpha),
        radius = r,
        center = center
    )
    drawCircle(
        color = Color(0xFF7DD3FC).copy(alpha = alpha),
        radius = r,
        center = center,
        style = Stroke(width = r * 0.08f)
    )
    val arrowStroke = (r * 0.1f).coerceAtLeast(2f)
    val arrowColor = Color.White.copy(alpha = alpha)
    val arm = r * 0.56f
    // Cross axes representing packet routing
    drawLine(arrowColor, Offset(center.x - arm, center.y), Offset(center.x + arm, center.y), strokeWidth = arrowStroke, cap = StrokeCap.Round)
    drawLine(arrowColor, Offset(center.x, center.y - arm), Offset(center.x, center.y + arm), strokeWidth = arrowStroke, cap = StrokeCap.Round)
    // Diagonal arrowheads
    val head = r * 0.18f
    drawLine(arrowColor, Offset(center.x + arm, center.y), Offset(center.x + arm - head, center.y - head), strokeWidth = arrowStroke, cap = StrokeCap.Round)
    drawLine(arrowColor, Offset(center.x + arm, center.y), Offset(center.x + arm - head, center.y + head), strokeWidth = arrowStroke, cap = StrokeCap.Round)
    drawLine(arrowColor, Offset(center.x - arm, center.y), Offset(center.x - arm + head, center.y - head), strokeWidth = arrowStroke, cap = StrokeCap.Round)
    drawLine(arrowColor, Offset(center.x - arm, center.y), Offset(center.x - arm + head, center.y + head), strokeWidth = arrowStroke, cap = StrokeCap.Round)
}

private fun DrawScope.drawSwitchIcon(center: Offset, r: Float, alpha: Float) {
    // Cisco Catalyst Switch chassis with opposing horizontal switching arrows
    val w = r * 2.15f
    val h = r * 1.35f
    val topLeft = Offset(center.x - w / 2f, center.y - h / 2f)
    drawRoundRect(
        color = Color(0xFF0F766E).copy(alpha = alpha),
        topLeft = topLeft,
        size = Size(w, h),
        cornerRadius = CornerRadius(r * 0.22f, r * 0.22f)
    )
    drawRoundRect(
        color = Color(0xFF5EEAD4).copy(alpha = alpha),
        topLeft = topLeft,
        size = Size(w, h),
        cornerRadius = CornerRadius(r * 0.22f, r * 0.22f),
        style = Stroke(width = r * 0.08f)
    )
    val arrowColor = Color.White.copy(alpha = alpha)
    val sw = (r * 0.09f).coerceAtLeast(2f)
    val yTop = center.y - h * 0.18f
    val yBot = center.y + h * 0.18f
    val span = w * 0.30f
    // Top right-pointing arrow
    drawLine(arrowColor, Offset(center.x - span, yTop), Offset(center.x + span, yTop), strokeWidth = sw, cap = StrokeCap.Round)
    drawLine(arrowColor, Offset(center.x + span, yTop), Offset(center.x + span - r * 0.18f, yTop - r * 0.13f), strokeWidth = sw, cap = StrokeCap.Round)
    // Bottom left-pointing arrow
    drawLine(arrowColor, Offset(center.x + span, yBot), Offset(center.x - span, yBot), strokeWidth = sw, cap = StrokeCap.Round)
    drawLine(arrowColor, Offset(center.x - span, yBot), Offset(center.x - span + r * 0.18f, yBot + r * 0.13f), strokeWidth = sw, cap = StrokeCap.Round)
}

private fun DrawScope.drawFirewallIcon(center: Offset, r: Float, alpha: Float) {
    // Classic Cisco ASA Firewall brick-wall emblem with ember accent
    val w = r * 2.05f
    val h = r * 1.48f
    val topLeft = Offset(center.x - w / 2f, center.y - h / 2f)
    drawRoundRect(
        color = Color(0xFFB91C1C).copy(alpha = alpha),
        topLeft = topLeft,
        size = Size(w, h),
        cornerRadius = CornerRadius(r * 0.22f, r * 0.22f)
    )
    drawRoundRect(
        color = Color(0xFFFCA5A5).copy(alpha = alpha),
        topLeft = topLeft,
        size = Size(w, h),
        cornerRadius = CornerRadius(r * 0.22f, r * 0.22f),
        style = Stroke(width = r * 0.08f)
    )
    val mortar = Color(0xFFFEF2F2).copy(alpha = alpha * 0.85f)
    val sw = (r * 0.07f).coerceAtLeast(1.6f)
    val row1Y = topLeft.y + h * 0.34f
    val row2Y = topLeft.y + h * 0.67f
    drawLine(mortar, Offset(topLeft.x + r * 0.14f, row1Y), Offset(topLeft.x + w - r * 0.14f, row1Y), strokeWidth = sw)
    drawLine(mortar, Offset(topLeft.x + r * 0.14f, row2Y), Offset(topLeft.x + w - r * 0.14f, row2Y), strokeWidth = sw)
    // Staggered brick joints
    drawLine(mortar, Offset(center.x, topLeft.y + r * 0.10f), Offset(center.x, row1Y), strokeWidth = sw)
    drawLine(mortar, Offset(center.x - w * 0.22f, row1Y), Offset(center.x - w * 0.22f, row2Y), strokeWidth = sw)
    drawLine(mortar, Offset(center.x + w * 0.22f, row1Y), Offset(center.x + w * 0.22f, row2Y), strokeWidth = sw)
    drawLine(mortar, Offset(center.x, row2Y), Offset(center.x, topLeft.y + h - r * 0.10f), strokeWidth = sw)
}

private fun DrawScope.drawMultilayerSwitchIcon(center: Offset, r: Float, alpha: Float) {
    // Cisco Catalyst 3650 Layer 3 Switch: indigo square chassis with central routing sunburst
    val side = r * 1.9f
    val topLeft = Offset(center.x - side / 2f, center.y - side / 2f)
    drawRoundRect(
        color = Color(0xFF4F46E5).copy(alpha = alpha),
        topLeft = topLeft,
        size = Size(side, side),
        cornerRadius = CornerRadius(r * 0.22f, r * 0.22f)
    )
    drawRoundRect(
        color = Color(0xFFA5B4FC).copy(alpha = alpha),
        topLeft = topLeft,
        size = Size(side, side),
        cornerRadius = CornerRadius(r * 0.22f, r * 0.22f),
        style = Stroke(width = r * 0.08f)
    )
    val c = Color.White.copy(alpha = alpha)
    val sw = (r * 0.09f).coerceAtLeast(2f)
    drawCircle(color = c, radius = r * 0.34f, center = center, style = Stroke(width = sw))
    val arm = r * 0.65f
    drawLine(c, Offset(center.x - arm, center.y), Offset(center.x + arm, center.y), strokeWidth = sw, cap = StrokeCap.Round)
    drawLine(c, Offset(center.x, center.y - arm), Offset(center.x, center.y + arm), strokeWidth = sw, cap = StrokeCap.Round)
}

private fun DrawScope.drawPcIcon(center: Offset, r: Float, alpha: Float, poweredOn: Boolean) {
    // Workstation monitor + screen + stand
    val w = r * 1.95f
    val h = r * 1.35f
    val topLeft = Offset(center.x - w / 2f, center.y - h * 0.62f)
    drawRoundRect(
        color = Color(0xFF334155).copy(alpha = alpha),
        topLeft = topLeft,
        size = Size(w, h),
        cornerRadius = CornerRadius(r * 0.18f, r * 0.18f)
    )
    drawRoundRect(
        color = Color(0xFF94A3B8).copy(alpha = alpha),
        topLeft = topLeft,
        size = Size(w, h),
        cornerRadius = CornerRadius(r * 0.18f, r * 0.18f),
        style = Stroke(width = r * 0.07f)
    )
    // Inner screen
    val inset = r * 0.16f
    drawRoundRect(
        color = if (poweredOn) Color(0xFF0EA5E9).copy(alpha = 0.85f) else Color(0xFF0F172A),
        topLeft = Offset(topLeft.x + inset, topLeft.y + inset),
        size = Size(w - inset * 2, h - inset * 2.2f),
        cornerRadius = CornerRadius(r * 0.08f, r * 0.08f)
    )
    // Stand neck + base
    val standTop = topLeft.y + h
    drawLine(
        color = Color(0xFF94A3B8).copy(alpha = alpha),
        start = Offset(center.x, standTop),
        end = Offset(center.x, standTop + r * 0.34f),
        strokeWidth = (r * 0.16f).coerceAtLeast(3f)
    )
    drawLine(
        color = Color(0xFF94A3B8).copy(alpha = alpha),
        start = Offset(center.x - r * 0.55f, standTop + r * 0.34f),
        end = Offset(center.x + r * 0.55f, standTop + r * 0.34f),
        strokeWidth = (r * 0.14f).coerceAtLeast(3f),
        cap = StrokeCap.Round
    )
}

private fun DrawScope.drawServerIcon(center: Offset, r: Float, alpha: Float, poweredOn: Boolean) {
    val w = r * 1.35f
    val h = r * 2.05f
    val topLeft = Offset(center.x - w / 2f, center.y - h / 2f)
    drawRoundRect(
        color = Color(0xFF1E293B).copy(alpha = alpha),
        topLeft = topLeft,
        size = Size(w, h),
        cornerRadius = CornerRadius(r * 0.18f, r * 0.18f)
    )
    drawRoundRect(
        color = Color(0xFF38BDF8).copy(alpha = alpha),
        topLeft = topLeft,
        size = Size(w, h),
        cornerRadius = CornerRadius(r * 0.18f, r * 0.18f),
        style = Stroke(width = r * 0.08f)
    )
    val slotH = h * 0.17f
    val inset = w * 0.16f
    for (i in 0 until 3) {
        val y = topLeft.y + h * (0.14f + i * 0.26f)
        drawRoundRect(
            color = Color(0xFF334155).copy(alpha = alpha),
            topLeft = Offset(topLeft.x + inset, y),
            size = Size(w - inset * 2, slotH),
            cornerRadius = CornerRadius(3f, 3f)
        )
        drawCircle(
            color = if (poweredOn) Color(0xFF22C55E) else Color(0xFF64748B),
            radius = (r * 0.08f).coerceAtLeast(2f),
            center = Offset(topLeft.x + w - inset - r * 0.16f, y + slotH / 2f)
        )
    }
}

private fun DrawScope.drawAccessPointIcon(center: Offset, r: Float, alpha: Float, poweredOn: Boolean) {
    val w = r * 1.95f
    val h = r * 1.05f
    val topLeft = Offset(center.x - w / 2f, center.y - h * 0.1f)
    drawRoundRect(
        color = Color(0xFF0369A1).copy(alpha = alpha),
        topLeft = topLeft,
        size = Size(w, h),
        cornerRadius = CornerRadius(r * 0.25f, r * 0.25f)
    )
    drawRoundRect(
        color = Color(0xFF7DD3FC).copy(alpha = alpha),
        topLeft = topLeft,
        size = Size(w, h),
        cornerRadius = CornerRadius(r * 0.25f, r * 0.25f),
        style = Stroke(width = r * 0.07f)
    )
    // Dual antennas + RF wave arcs
    val waveColor = if (poweredOn) Color(0xFF38BDF8).copy(alpha = alpha) else Color(0xFF64748B)
    val sw = (r * 0.09f).coerceAtLeast(2f)
    drawLine(Color.White.copy(alpha = alpha), Offset(center.x - w * 0.28f, topLeft.y), Offset(center.x - w * 0.28f, topLeft.y - r * 0.55f), strokeWidth = sw, cap = StrokeCap.Round)
    drawLine(Color.White.copy(alpha = alpha), Offset(center.x + w * 0.28f, topLeft.y), Offset(center.x + w * 0.28f, topLeft.y - r * 0.55f), strokeWidth = sw, cap = StrokeCap.Round)
    drawCircle(color = waveColor, radius = r * 0.22f, center = Offset(center.x, topLeft.y - r * 0.35f), style = Stroke(width = sw))
}

private fun DrawScope.drawWlcIcon(center: Offset, r: Float, alpha: Float) {
    val w = r * 2.15f
    val h = r * 1.35f
    val topLeft = Offset(center.x - w / 2f, center.y - h / 2f)
    drawRoundRect(
        color = Color(0xFF6D28D9).copy(alpha = alpha),
        topLeft = topLeft,
        size = Size(w, h),
        cornerRadius = CornerRadius(r * 0.22f, r * 0.22f)
    )
    drawRoundRect(
        color = Color(0xFFC4B5FD).copy(alpha = alpha),
        topLeft = topLeft,
        size = Size(w, h),
        cornerRadius = CornerRadius(r * 0.22f, r * 0.22f),
        style = Stroke(width = r * 0.08f)
    )
    val c = Color.White.copy(alpha = alpha)
    val sw = (r * 0.09f).coerceAtLeast(2f)
    drawCircle(color = c, radius = r * 0.14f, center = center)
    drawCircle(color = c, radius = r * 0.34f, center = center, style = Stroke(width = sw))
    drawCircle(color = c.copy(alpha = alpha * 0.65f), radius = r * 0.52f, center = center, style = Stroke(width = sw))
}

private fun DrawScope.drawAnimatedPduEnvelope(
    center: Offset,
    protocolTag: String,
    isDropped: Boolean,
    scale: Float,
    textMeasurer: TextMeasurer
) {
    val color = com.mobiletracer.app.ui.inspector.protocolBadgeColor(protocolTag, isDropped)
    val w = (46f * scale).coerceIn(34f, 64f)
    val h = (28f * scale).coerceIn(22f, 40f)
    val topLeft = Offset(center.x - w / 2f, center.y - h / 2f)

    // Soft glow halo
    drawRoundRect(
        color = color.copy(alpha = 0.28f),
        topLeft = Offset(topLeft.x - 5f, topLeft.y - 5f),
        size = Size(w + 10f, h + 10f),
        cornerRadius = CornerRadius(10f, 10f)
    )
    // Envelope body
    drawRoundRect(
        color = color,
        topLeft = topLeft,
        size = Size(w, h),
        cornerRadius = CornerRadius(6f, 6f)
    )
    drawRoundRect(
        color = Color.White.copy(alpha = 0.9f),
        topLeft = topLeft,
        size = Size(w, h),
        cornerRadius = CornerRadius(6f, 6f),
        style = Stroke(width = 1.6f)
    )
    // Envelope flap V-line
    val flapPath = Path().apply {
        moveTo(topLeft.x + 2f, topLeft.y + 2f)
        lineTo(center.x, center.y + 1f)
        lineTo(topLeft.x + w - 2f, topLeft.y + 2f)
    }
    drawPath(flapPath, color = Color.White.copy(alpha = 0.85f), style = Stroke(width = 1.4f))

    // Protocol tag pill underneath
    val label = if (isDropped) "✕ $protocolTag" else protocolTag
    val layout = textMeasurer.measure(
        text = label,
        style = TextStyle(
            fontFamily = FontFamily.Monospace,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White
        )
    )
    val pillW = layout.size.width + 8f
    val pillH = layout.size.height + 3f
    val pillTop = Offset(center.x - pillW / 2f, topLeft.y + h + 3f)
    drawRoundRect(
        color = Color(0xDD020617),
        topLeft = pillTop,
        size = Size(pillW, pillH),
        cornerRadius = CornerRadius(4f, 4f)
    )
    drawText(layout, topLeft = Offset(pillTop.x + 4f, pillTop.y + 1.5f))
}
