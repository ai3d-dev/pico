package dev.ai3d.pico

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.DirectionalLightComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.InteractableComponent
import com.pico.spatial.core.ecs.ModelFormat
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.animation.AnimationPlaybackController
import com.pico.spatial.core.ecs.resource.AnimationResource
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.ShapeResource
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.windows.Toolbar
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.dsl.Form
import com.pico.spatial.ui.foundation.dsl.Placement
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.WindowContainer
import com.pico.spatial.ui.foundation.dsl.WindowContainerSize
import com.pico.spatial.ui.foundation.dsl.WorldScale
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.detectSpatialDragGesture
import com.pico.spatial.ui.foundation.gesture.detectSpatialScaleGesture
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
import com.pico.spatial.ui.platform.containers.SpatialNavigator
import com.pico.spatial.ui.platform.resize.ContainerResizeType
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

const val MAX_SPATIAL_PREVIEW_BYTES = 128L * 1024L * 1024L

private const val PREVIEW_WINDOW = "ModelPreview"
private const val PREVIEW_TAG = "current"
private const val SAMPLE_ASSET = "field_camera.glb"
private const val START_YAW = -24f
private const val START_PITCH = 10f
private const val MIN_ZOOM = 0.5f
private const val MAX_ZOOM = 1.6f
private const val DRAG_DEGREES_PER_DP = 0.32f
private val previewWidth = 760.dp
private val previewHeight = 760.dp
private val previewDepth = 700.dp
private val previewLabelBackground = Color(0xEF202733)
private val previewLabelColor = Color(0xFFF3F7FB)
private val previewDetailColor = Color(0xFFD4DEE9)

private enum class Playback { Ready, Playing, Paused }

fun supportsSpatialPreview(filename: String): Boolean = modelFormat(filename) != null

suspend fun loadPreviewSample(context: Context): File = withContext(Dispatchers.IO) {
    val directory = File(context.cacheDir, "spatial-samples")
    if (!directory.mkdirs() && !directory.isDirectory) {
        throw IOException("Could not prepare local preview storage.")
    }
    val sample = File(directory, "field-camera-v1.glb")
    if (sample.isFile && sample.length() > 0) return@withContext sample

    val staging = File.createTempFile("field-camera-", ".tmp", directory)
    try {
        context.assets.open(SAMPLE_ASSET).use { source ->
            staging.outputStream().use { target -> source.copyTo(target) }
        }
        if (!staging.renameTo(sample)) throw IOException("Could not cache the sample model.")
        sample
    } finally {
        staging.delete()
    }
}

internal fun SpatialNavigator.openSpatialPreview(studio: StudioState, target: PreviewTarget) {
    // PICO may reuse a window or restore an old bundle. Select only in this
    // process and never persist a private file path, name or session identifier.
    studio.selectPreview(target)
    openWindowContainer(id = PREVIEW_WINDOW, tag = PREVIEW_TAG)
}

internal fun SpatialAppScope.registerSpatialPreview(studio: StudioState) {
    WindowContainer(
        id = PREVIEW_WINDOW,
        form = Form.Volumetric,
        resizeType = ContainerResizeType.ContentSize,
        defaultSize = WindowContainerSize(previewWidth, previewHeight, previewDepth),
        worldScale = WorldScale.Fixed,
        enableMaterialBackground = false,
        placement = {
            containers.firstOrNull { it.state.isFocused }?.let { Placement.right(it) }
                ?: Placement.none()
        },
    ) {
        val connection by studio.connection.collectAsState()
        val target = connection.preview
        PicoTheme {
            val constraints = Modifier.windowConstraints(previewWidth, previewHeight, previewDepth)
            if (target == null) {
                Box(constraints.fillMaxSize(), contentAlignment = Alignment.Center) {
                    PreviewNotice("Open a result from your workspace to preview it.")
                }
            } else {
                key(target) { PreviewContent(target, constraints) }
            }
        }
    }
}

@Composable
private fun PreviewContent(target: PreviewTarget, modifier: Modifier) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val length = LocalPhysicalLengthConverter.current
    // Reserve room for the toolbar and enough clearance for the model at maximum zoom.
    val radius = length.dpToLength(202.dp, LengthUnit.Meters)
    val scene = remember { PreviewScene() }
    var hitTarget by remember { mutableStateOf<Entity?>(null) }
    var message by remember { mutableStateOf<String?>("Loading spatial preview…") }
    var yaw by remember { mutableFloatStateOf(START_YAW) }
    var pitch by remember { mutableFloatStateOf(START_PITCH) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var scaling by remember { mutableStateOf(false) }
    var clipIndex by remember { mutableIntStateOf(0) }
    var playback by remember { mutableStateOf(Playback.Ready) }
    var animationError by remember { mutableStateOf(false) }
    val clip = scene.clips.getOrNull(clipIndex)

    DisposableEffect(scene) { onDispose { scene.close() } }
    LaunchedEffect(scene, playback) {
        if (playback == Playback.Playing) {
            do {
                delay(250)
            } while (scene.animationInProgress())
            scene.stopAnimation()
            playback = Playback.Ready
        }
    }

    Box(modifier.fillMaxSize()) {
        SpatialView(
            modifier = Modifier.fillMaxSize()
                .pointerInput(hitTarget) {
                    val targetEntity = hitTarget ?: return@pointerInput
                    detectSpatialDragGesture(
                        context = context,
                        targetedToEntity = TargetEntity.hit(targetEntity),
                        onDrag = { drag ->
                            if (!scaling) {
                                val horizontal = with(density) { drag.dragAmount.x.toDp().value }
                                val vertical = with(density) { drag.dragAmount.y.toDp().value }
                                yaw = (yaw + horizontal * DRAG_DEGREES_PER_DP) % 360f
                                pitch = (pitch + vertical * DRAG_DEGREES_PER_DP).coerceIn(-75f, 75f)
                            }
                        },
                    )
                }
                .pointerInput(hitTarget) {
                    val targetEntity = hitTarget ?: return@pointerInput
                    detectSpatialScaleGesture(
                        context = context,
                        targetedToEntity = TargetEntity.hit(targetEntity),
                        onScaleStart = { scaling = true },
                        onScaleEnd = { scaling = false },
                        onScaleCancel = { scaling = false },
                        onScale = { scale ->
                            if (scale.scaleValue.isFinite()) {
                                zoom = (zoom * scale.scaleValue).coerceIn(MIN_ZOOM, MAX_ZOOM)
                            }
                        },
                    )
                },
            update = { _, _ -> scene.pose(yaw, pitch, zoom) },
            initial = { content, _ ->
                try {
                    val file = withContext(Dispatchers.IO) { previewFile(context, target.file) }
                    hitTarget = scene.load(content, file, radius)
                    message = null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: PreviewFailure) {
                    scene.close()
                    message = failure.message
                } catch (_: Exception) {
                    scene.close()
                    message = "PICO could not render this file. You can still export it from the workspace."
                }
            },
        )

        Column(
            modifier = Modifier.align(Alignment.TopCenter).padding(horizontal = 28.dp, vertical = 24.dp)
                .background(previewLabelBackground, RoundedCornerShape(24.dp))
                .padding(horizontal = 24.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                target.title,
                color = previewLabelColor,
                fontSize = 39.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (hitTarget != null) {
                Text(
                    "Drag to turn  ·  Pinch with both hands to zoom",
                    color = previewDetailColor,
                    fontSize = 28.sp,
                )
            }
            if (clip != null) {
                Text(
                    if (animationError) "PICO could not play this clip."
                    else clip.label.ifBlank { "Animation ${clipIndex + 1}" },
                    modifier = Modifier.widthIn(max = 560.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    color = previewDetailColor,
                    fontSize = 24.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        message?.let {
            PreviewNotice(it, Modifier.align(Alignment.Center))
        }

        if (hitTarget != null) {
            Toolbar {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { yaw = (yaw - 45f) % 360f }) { Text("Turn left", fontSize = 22.sp, maxLines = 1) }
                    Button(onClick = { yaw = (yaw + 45f) % 360f }) { Text("Turn right", fontSize = 22.sp, maxLines = 1) }
                    Button(
                        enabled = zoom > MIN_ZOOM,
                        onClick = { zoom = (zoom / 1.23f).coerceAtLeast(MIN_ZOOM) },
                    ) { Text("Zoom out", fontSize = 22.sp, maxLines = 1) }
                    Button(
                        enabled = zoom < MAX_ZOOM,
                        onClick = { zoom = (zoom * 1.23f).coerceAtMost(MAX_ZOOM) },
                    ) { Text("Zoom in", fontSize = 22.sp, maxLines = 1) }
                    Button(onClick = {
                        yaw = START_YAW
                        pitch = START_PITCH
                        zoom = 1f
                    }) { Text("Reset", fontSize = 22.sp, maxLines = 1) }
                    if (clip != null) {
                        Button(onClick = {
                            animationError = false
                            try {
                                playback = when (playback) {
                                    Playback.Playing -> {
                                        scene.pauseAnimation()
                                        Playback.Paused
                                    }
                                    Playback.Paused -> {
                                        scene.resumeAnimation(clip)
                                        Playback.Playing
                                    }
                                    Playback.Ready -> {
                                        scene.playAnimation(clip)
                                        Playback.Playing
                                    }
                                }
                            } catch (_: Exception) {
                                scene.stopAnimation()
                                playback = Playback.Ready
                                animationError = true
                            }
                        }) {
                            Text(when (playback) {
                                Playback.Playing -> "Pause"
                                Playback.Paused -> "Resume"
                                Playback.Ready -> "Play"
                            }, fontSize = 22.sp, maxLines = 1)
                        }
                        if (scene.clips.size > 1) Button(onClick = {
                            scene.stopAnimation()
                            playback = Playback.Ready
                            animationError = false
                            clipIndex = (clipIndex + 1) % scene.clips.size
                        }) { Text("Next clip", fontSize = 22.sp, maxLines = 1) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewNotice(message: String, modifier: Modifier = Modifier) {
    Text(
        message,
        modifier = modifier.padding(48.dp)
            .background(previewLabelBackground, RoundedCornerShape(24.dp))
            .padding(horizontal = 24.dp, vertical = 14.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        color = previewLabelColor,
        fontSize = 28.sp,
    )
}

private fun modelFormat(filename: String): ModelFormat? =
    when (filename.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "glb" -> ModelFormat.GLTF
        "usdz" -> ModelFormat.USD
        "obj" -> ModelFormat.OBJ
        "stl" -> ModelFormat.STL
        "fbx" -> ModelFormat.FBX
        "ply" -> ModelFormat.PLY
        "spz" -> ModelFormat.SPZ
        else -> null
    }

private class PreviewFailure(message: String) : Exception(message)

private fun previewFile(context: Context, requested: File): File {
    val file = requested.canonicalFile
    val owned = listOf(context.cacheDir, context.filesDir).any {
        file.toPath().startsWith(it.canonicalFile.toPath())
    }
    if (!owned || !file.isFile || !file.canRead()) {
        throw PreviewFailure("This local file is unavailable. Download the result again.")
    }
    if (!supportsSpatialPreview(file.name)) {
        throw PreviewFailure("This format is available for export only.")
    }
    if (file.length() !in 1..MAX_SPATIAL_PREVIEW_BYTES) {
        throw PreviewFailure("Spatial preview supports files up to 128 MiB. Export this file to inspect it.")
    }
    return file
}

private data class PreviewClip(val target: Entity, val resource: AnimationResource) {
    val label: String = resource.getName().trim().take(100)
}

private class PreviewScene {
    private var closed = false
    private var model: Entity? = null
    private var root: Entity? = null
    private var keyLight: Entity? = null
    private var shape: ShapeResource? = null
    private var material: PhysicsMaterialResource? = null
    private var controller: AnimationPlaybackController? = null
    var clips by mutableStateOf<List<PreviewClip>>(emptyList())
        private set

    suspend fun load(content: SpatialViewContent, file: File, targetRadius: Float): Entity {
        val format = checkNotNull(modelFormat(file.name))
        val loaded = AssetFileDescriptor(
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY),
            0,
            file.length(),
        ).use { Entity.loadSuspend(it, format) }
        if (closed) {
            if (loaded.valid) loaded.destroy()
            throw CancellationException("The preview was closed.")
        }
        model = loaded

        val pivot = Entity()
        root = pivot
        val modelOffset = Entity()
        pivot.addChild(modelOffset)
        modelOffset.addChild(loaded)
        content.addEntity(pivot)

        val bounds = loaded.getVisualBounds(modelOffset, recursive = true, enabledOnly = true)
        val radius = bounds.boundingSphereRadius
        if (!radius.isFinite() || radius <= 0.000001f) {
            throw PreviewFailure("PICO could not find visible geometry in this file.")
        }
        val fitScale = targetRadius / radius
        val center = bounds.center
        modelOffset.components[TransformComponent::class.java]?.apply {
            setPosition(Vector3(-center.x * fitScale, -center.y * fitScale, -center.z * fitScale))
            setScaleVector(Vector3(fitScale))
        }

        // Match the centered model, with a small hit depth for almost-flat geometry.
        val size = bounds.size
        val hitShape = ShapeResource.createBox(
            Vector3(
                (size.x * fitScale).coerceAtLeast(0.025f),
                (size.y * fitScale).coerceAtLeast(0.025f),
                (size.z * fitScale).coerceAtLeast(0.025f),
            ),
        )
        shape = hitShape
        val hitMaterial = PhysicsMaterialResource()
        material = hitMaterial
        pivot.components.set(CollisionComponent(listOf(hitShape), hitMaterial))
        pivot.components.set(InteractableComponent())

        if (format != ModelFormat.PLY && format != ModelFormat.SPZ) {
            // Retain the system environment and add one neutral key for surface readability.
            val light = Entity()
            keyLight = light
            light.components.set(DirectionalLightComponent(Color4.WHITE, 800f))
            light.components[TransformComponent::class.java]?.setEulerAngles(
                EulerAngles(pitch = -35f, yaw = 28f),
            )
            content.addEntity(light)
        }
        if (format == ModelFormat.GLTF || format == ModelFormat.USD) {
            clips = availableClips(loaded)
        }
        return pivot
    }

    private fun availableClips(model: Entity): List<PreviewClip> {
        val roots = runCatching { model.findSkeletonRootEntity().toList() }.getOrDefault(emptyList())
        return roots.flatMap(::clipsForEntity).ifEmpty { clipsForEntity(model) }
    }

    private fun clipsForEntity(entity: Entity): List<PreviewClip> {
        val resources = runCatching { entity.getAnimationResources() }.getOrNull() ?: return emptyList()
        return resources.mapNotNull { resource ->
            try {
                PreviewClip(entity, resource)
            } catch (_: Exception) {
                runCatching { resource.close() }
                null
            }
        }
    }

    fun playAnimation(clip: PreviewClip) {
        stopAnimation()
        val playback = clip.target.playAnimation(clip.resource)
        controller = playback
        check(playback.valid) { "Animation playback is unavailable." }
    }

    fun pauseAnimation() {
        controller?.takeIf { it.valid }?.pause()
    }

    fun resumeAnimation(clip: PreviewClip) {
        val paused = controller?.takeIf { it.valid && it.isPaused() }
        if (paused == null) playAnimation(clip) else paused.resume()
    }

    fun animationInProgress() = runCatching {
        controller?.let { it.valid && !it.isComplete() && !it.isStopped() } ?: false
    }.getOrDefault(false)

    fun stopAnimation() {
        val active = controller ?: return
        controller = null
        runCatching { if (active.valid && !active.isComplete()) active.stop() }
        runCatching { active.close() }
    }

    fun pose(yaw: Float, pitch: Float, zoom: Float) {
        root?.takeIf { it.valid }?.components?.get(TransformComponent::class.java)?.apply {
            setEulerAngles(EulerAngles(pitch = pitch, yaw = yaw))
            setScaleVector(Vector3(zoom))
        }
    }

    fun close() {
        closed = true
        stopAnimation()
        clips.forEach { runCatching { it.resource.close() } }
        clips = emptyList()
        root?.takeIf { it.valid }?.apply {
            removeFromParent()
            destroy()
        }
        model?.takeIf { it.valid }?.destroy()
        keyLight?.takeIf { it.valid }?.apply {
            removeFromParent()
            destroy()
        }
        shape?.takeIf { it.valid }?.close()
        material?.takeIf { it.valid }?.close()
        root = null
        model = null
        keyLight = null
        shape = null
        material = null
    }
}
