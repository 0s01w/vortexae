package com.vortexae.editor.ui

import android.Manifest
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vortexae.engine.EngineNative
import com.vortexae.engine.GpuCaps
import com.vortexae.engine.SafeModeReport
import com.vortexae.editor.media.ExportPhase
import com.vortexae.editor.media.ExportService
import com.vortexae.editor.media.ExportState
import com.vortexae.editor.model.Clip
import com.vortexae.editor.model.EditorProject
import com.vortexae.editor.model.LayerKind
import com.vortexae.editor.model.LayoutMode
import com.vortexae.editor.model.TimelineMath
import com.vortexae.editor.model.Tracks
import com.vortexae.editor.model.demoProject
import com.vortexae.editor.model.layoutModeForWidth
import com.vortexae.editor.media.CubeLut
import com.vortexae.editor.media.LutStore
import com.vortexae.editor.media.ScopeData
import com.vortexae.editor.media.ShaderStore
import com.vortexae.editor.media.AudioAnalyzer
import com.vortexae.editor.media.AudioDsp
import com.vortexae.editor.model.AudioLink
import com.vortexae.editor.model.CompGraph
import com.vortexae.editor.model.Composition
import com.vortexae.editor.model.ExpressionGraph
import com.vortexae.editor.importer.ImportReport
import com.vortexae.editor.importer.PresetBundle
import com.vortexae.editor.importer.ProjectImporter
import com.vortexae.editor.model.LayerPreset
import com.vortexae.editor.model.OpticalFlow
import com.vortexae.editor.model.PlanarTracker
import com.vortexae.editor.model.ViewMode
import com.vortexae.editor.storage.LocalProjectStore
import com.vortexae.editor.storage.ProjectJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * VortexAE shell: Project Manager home -> editor (Preview + Timeline +
 * Inspector), responsive for phone / tablet / DeX. Everything local-first.
 */
@Composable
fun EditorShell() {
    val context = LocalContext.current
    val store = remember { LocalProjectStore.fromContext(context) }

    var project by remember { mutableStateOf<EditorProject?>(null) }
    var playheadSec by remember { mutableFloatStateOf(0f) }
    var playing by remember { mutableStateOf(false) }
    var selectedClipId by remember { mutableStateOf<String?>(null) }
    var gpuCaps by remember { mutableStateOf<GpuCaps?>(null) }
    var safeMode by remember { mutableStateOf<SafeModeReport?>(null) }
    var showExportDialog by remember { mutableStateOf(false) }
    var exportTick by remember { mutableStateOf(0) }
    var pendingImportKind by remember { mutableStateOf(LayerKind.VIDEO) }
    var showGraphEditor by remember { mutableStateOf(false) }
    var showShaderEditor by remember { mutableStateOf(false) }
    var splitEnabled by remember { mutableStateOf(false) }
    var splitX by remember { mutableFloatStateOf(0.5f) }
    var scopesEnabled by remember { mutableStateOf(false) }
    var scopeData by remember { mutableStateOf<ScopeData?>(null) }
    var libraryTick by remember { mutableStateOf(0) }
    var showMaskEditor by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var audioFrames by remember {
        mutableStateOf<Map<String, List<AudioDsp.BandFrame>>>(emptyMap())
    }
    var audioPcm by remember {
        mutableStateOf<Map<String, AudioAnalyzer.PcmData>>(emptyMap())
    }
    var audioAnalyzing by remember { mutableStateOf(false) }
    var viewMode by remember { mutableStateOf(ViewMode.ACTIVE_CAMERA) }
    var importReport by remember { mutableStateOf<ImportReport?>(null) }
    var showPuppetEditor by remember { mutableStateOf(false) }
    var vfxStatus by remember { mutableStateOf<String?>(null) }
    var pendingRelinkNames by remember { mutableStateOf<List<String>>(emptyList()) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val lutStore = remember { LutStore(store.lutsDir) }
    val shaderStore = remember { ShaderStore(store.shadersDir) }
    val lutNames = remember(libraryTick) { lutStore.listNames() }
    val shaderNames = remember(libraryTick) { shaderStore.listNames() }
    val userLayerPresets = remember(libraryTick) { loadUserLayerPresets(store) }

    val currentProject = project

    // Playback clock
    LaunchedEffect(playing, currentProject?.id) {
        if (!playing) return@LaunchedEffect
        var lastNs = System.nanoTime()
        while (true) {
            delay(16)
            val now = System.nanoTime()
            val delta = (now - lastNs) / 1_000_000_000f
            lastNs = now
            val duration = project?.durationSec ?: 0f
            val next = playheadSec + delta
            if (next >= duration) {
                playheadSec = duration
                playing = false
                break
            }
            playheadSec = next
        }
    }

    // Autosave (debounced) to Documents/VortexAE/Projects/<id>.vae
    LaunchedEffect(currentProject) {
        val proj = currentProject ?: return@LaunchedEffect
        delay(600)
        store.manager.save(proj)
    }

    // Poll export state while an export is active
    LaunchedEffect(exportTick) {
        while (ExportState.phase == ExportPhase.RUNNING ||
            ExportState.phase == ExportPhase.PAUSED ||
            ExportState.phase == ExportPhase.COOLING
        ) {
            delay(400)
            exportTick++
        }
    }

    fun updateProject(transform: (EditorProject) -> EditorProject) {
        project = project?.let(transform)
    }

    fun updateClip(updated: Clip) = updateProject { proj ->
        proj.copy(clips = proj.clips.map { if (it.id == updated.id) updated else it })
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        val proj = project ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        val kind = pendingImportKind
        val name = queryDisplayName(context, uri) ?: kind.name.lowercase()
        val duration = mediaDurationSec(context, uri)
            ?: if (kind == LayerKind.IMAGE) 5f else 10f
        val clip = Clip(
            kind = kind,
            name = name,
            uri = uri.toString(),
            trackIndex = Tracks.defaultTrackFor(kind),
            startSec = playheadSec,
            durationSec = duration.coerceAtLeast(0.5f),
            colorArgb = when (kind) {
                LayerKind.VIDEO -> 0xFF2E5E8C
                LayerKind.IMAGE -> 0xFF5B4A8A
                LayerKind.AUDIO -> 0xFF2E7D5B
                LayerKind.TEXT -> 0xFF8A6D2E
                LayerKind.NULL -> 0xFF555555
                LayerKind.ADJUSTMENT -> 0xFF7A4A8C
                LayerKind.PRECOMP -> 0xFF2E8C7A
                LayerKind.MODEL3D -> 0xFF2E8C7A
            },
        )
        updateProject { it.copy(clips = it.clips + clip) }
        selectedClipId = clip.id
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* export proceeds either way; notification is best-effort */ }

    val lutImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching {
            context.contentResolver.openInputStream(uri)
                ?.bufferedReader()?.use { it.readText() }
        }.getOrNull() ?: return@rememberLauncherForActivityResult
        runCatching { CubeLut.parse(text) }.onSuccess { lut ->
            lutStore.save(lut)
            libraryTick++
        }
    }
    val lutExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("*/*")
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val selected = project?.clips?.firstOrNull { it.id == selectedClipId }
        val lutName = selected?.effects
            ?.firstOrNull { it.type == "lut3d" }?.stringParam
        val lut = lutName?.let { lutStore.load(it) } ?: CubeLut.identity()
        runCatching {
            context.contentResolver.openOutputStream(uri)?.use {
                it.write(lut.toCubeText().toByteArray())
            }
        }
    }


    val importProjectLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val name = queryDisplayName(context, uri) ?: "import"
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val bytes = context.contentResolver.openInputStream(uri)
                    ?.use { it.readBytes() }
                if (bytes == null) null else {
                    val extractDir = java.io.File(
                        store.rootDir, "Imports/" +
                            name.substringBeforeLast('.')
                    )
                    ProjectImporter.importFile(bytes, name, extractDir)
                }
            }
            if (result != null) {
                store.manager.save(result.project)
                project = result.project
                playheadSec = 0f
                playing = false
                selectedClipId = result.project.clips.firstOrNull()?.id
                importReport = result.report
                pendingRelinkNames = result.report.missingMedia
            } else {
                statusMessage = "Import nahi hua — file format check karo."
            }
        }
    }

    val importModelLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        val name = queryDisplayName(context, uri) ?: "model.glb"
        val clip = Clip(
            kind = LayerKind.MODEL3D,
            name = name,
            uri = uri.toString(),
            trackIndex = Tracks.defaultTrackFor(LayerKind.MODEL3D),
            startSec = playheadSec,
            durationSec = 10f,
            colorArgb = 0xFF2E8C7A,
            is3D = true,
        )
        updateProject { it.copy(clips = it.clips + clip) }
        selectedClipId = clip.id
        statusMessage = "3D model layer add ho gaya 🧊"
    }

    val presetExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("*/*")
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val clip = project?.clips?.firstOrNull { it.id == selectedClipId }
        if (clip != null) {
            val bundle = PresetBundle.fromClip(clip) { shaderName ->
                shaderStore.loadCode(shaderName)
            }
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use {
                    it.write(PresetBundle.serialize(bundle).toByteArray())
                }
            }
            statusMessage = "Preset bundle export ho gaya 📦"
        }
    }

    val presetImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bundle = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)
                    ?.bufferedReader()?.use { it.readText() }
                    ?.let { PresetBundle.deserialize(it) }
            }
            if (bundle != null) {
                for (preset in bundle.layerPresets) {
                    saveUserLayerPreset(store, preset)
                }
                for ((shaderName, code) in bundle.shaders) {
                    shaderStore.save(
                        shaderName, code,
                        com.vortexae.editor.media.CustomShaderMeta(
                            name = shaderName,
                        ),
                    )
                }
                libraryTick++
                statusMessage = "Bundle import: ${bundle.layerPresets.size} " +
                    "presets, ${bundle.shaders.size} shaders 📦"
            } else {
                statusMessage = "Preset bundle parha nahi gaya."
            }
        }
    }

    val relinkGalleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val available = uris.map { uri ->
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            (queryDisplayName(context, uri) ?: uri.toString()) to uri
        }
        val resolved = ProjectImporter.resolveRelink(
            pendingRelinkNames,
            available.map { it.first },
        )
        var relinkedCount = 0
        updateProject { proj ->
            proj.copy(
                clips = proj.clips.map { clip ->
                    val matchName = resolved[clip.name]
                    val matchUri = available.firstOrNull {
                        it.first == matchName
                    }?.second
                    if (matchUri != null) {
                        relinkedCount++
                        clip.copy(uri = matchUri.toString())
                    } else clip
                }
            )
        }
        pendingRelinkNames = pendingRelinkNames.filter {
            resolved[it] == null
        }
        statusMessage = "$relinkedCount clips gallery se relink ho gaye 🔗"
    }

    if (currentProject == null) {
        ProjectManagerScreen(
            store = store,
            onOpenProject = { opened ->
                project = opened
                playheadSec = 0f
                playing = false
                selectedClipId = opened.clips.firstOrNull()?.id
            },
            onNewProject = { name, preset ->
                val created = demoProject(System.currentTimeMillis()).copy(
                    name = name, preset = preset,
                )
                store.manager.save(created)
                project = created
                playheadSec = 0f
                playing = false
                selectedClipId = created.clips.firstOrNull()?.id
            },
        )
        return
    }

    val selectedClip = currentProject.clips.firstOrNull { it.id == selectedClipId }

    Column(modifier = Modifier.fillMaxSize().background(EditorColors.Background)) {
        TopBar(
            projectName = currentProject.name,
            safeMode = safeMode,
            onBack = {
                playing = false
                store.manager.save(currentProject)
                project = null
            },
            onExportClick = { showExportDialog = true },
        )

        ExportStatusBar(
            tick = exportTick,
            onPause = { ExportService.pause(context) },
            onResume = { ExportService.resume(context) },
            onCancel = { ExportService.cancel(context) },
        )

        BoxWithConstraints(modifier = Modifier.weight(1f)) {
            val mode = layoutModeForWidth(maxWidth.value)
            val preview: @Composable (Modifier) -> Unit = { mod ->
                PreviewViewport(
                    project = currentProject,
                    playheadSec = playheadSec,
                    playing = playing,
                    onGpuReport = { caps ->
                        gpuCaps = caps
                        safeMode = EngineNative.evaluateSafeMode(caps)
                    },
                    modifier = mod,
                    splitX = if (splitEnabled) splitX else 2f,
                    scopesEnabled = scopesEnabled,
                    onScopes = { scopeData = it },
                    lutStore = lutStore,
                    shaderStore = shaderStore,
                    audioFrames = audioFrames,
                    viewMode = viewMode,
                )
            }
            val inspector: @Composable (Modifier) -> Unit = { mod ->
                InspectorPanel(
                    project = currentProject,
                    selectedClip = selectedClip,
                    onClipChange = { updateClip(it) },
                    onPaletteChange = { palette ->
                        updateProject { it.copy(palette = palette) }
                    },
                    gpuCaps = gpuCaps,
                    safeMode = safeMode,
                    storage = store,
                    modifier = mod,
                    onOpenGraphEditor = { showGraphEditor = true },
                    lutNames = lutNames,
                    shaderNames = shaderNames,
                    onImportLut = {
                        lutImportLauncher.launch(arrayOf("*/*"))
                    },
                    onExportLut = {
                        lutExportLauncher.launch("vortexae-lut.cube")
                    },
                    onOpenShaderEditor = { showShaderEditor = true },
                    userLayerPresets = userLayerPresets,
                    onSaveLayerPreset = { preset ->
                        saveUserLayerPreset(store, preset)
                        libraryTick++
                    },
                    scopeData = scopeData,
                    scopesEnabled = scopesEnabled,
                    onToggleScopes = { scopesEnabled = !scopesEnabled },
                    onOpenMaskEditor = { showMaskEditor = true },
                    onPickWhip = { link ->
                        val updated = ExpressionGraph.addLink(
                            currentProject.expressionLinks, link,
                        )
                        if (updated == null) {
                            statusMessage =
                                "Circular pick-whip rok diya — ye link loop banata."
                        } else {
                            updateProject { it.copy(expressionLinks = updated) }
                            statusMessage = "Pick-whip link lag gaya ✓"
                        }
                    },
                    audioAnalyzed = selectedClip?.let {
                        audioFrames.containsKey(it.id)
                    } ?: false,
                    audioAnalyzing = audioAnalyzing,
                    onAnalyzeAudio = {
                        val clip = selectedClip
                        if (clip != null && clip.uri != null) {
                            audioAnalyzing = true
                            scope.launch {
                                val pcm = withContext(Dispatchers.IO) {
                                    AudioAnalyzer.decodePcm(
                                        context, Uri.parse(clip.uri),
                                    )
                                }
                                if (pcm != null) {
                                    val frames = withContext(Dispatchers.Default) {
                                        AudioDsp.analyzeBands(
                                            pcm.samples, pcm.sampleRate,
                                        )
                                    }
                                    audioPcm = audioPcm + (clip.id to pcm)
                                    audioFrames = audioFrames + (clip.id to frames)
                                    statusMessage =
                                        "FFT analysis ho gaya — ${frames.size} frames"
                                } else {
                                    statusMessage =
                                        "Audio decode nahi hua — file check karo."
                                }
                                audioAnalyzing = false
                            }
                        }
                    },
                    onAutoBeats = {
                        val clip = selectedClip
                        val frames = clip?.let { audioFrames[it.id] }
                        if (clip != null && frames != null) {
                            val beats = AudioDsp.detectBeats(frames).map {
                                it.copy(
                                    timeSec = it.timeSec + clip.startSec -
                                        clip.sourceStartSec,
                                )
                            }
                            updateProject { it.copy(beatMarkers = beats) }
                            statusMessage =
                                "${beats.size} beat markers lag gaye 🥁"
                        } else {
                            statusMessage = "Pehle FFT Analyze karo."
                        }
                    },
                    onCutSilences = {
                        val clip = selectedClip
                        val pcm = clip?.let { audioPcm[it.id] }
                        if (clip != null && pcm != null) {
                            val silences = AudioDsp.detectSilences(
                                pcm.samples, pcm.sampleRate,
                            )
                            if (silences.isEmpty()) {
                                statusMessage = "Koi lambi silence nahi mili."
                            } else {
                                // Split audio clip into kept segments,
                                // shifting later segments earlier (ripple).
                                val kept = ArrayList<Clip>()
                                var cursor = 0f
                                var shift = 0f
                                for (silence in silences) {
                                    val segStart = cursor
                                    val segEnd = silence.startSec
                                    if (segEnd - segStart > 0.05f) {
                                        kept.add(
                                            clip.copy(
                                                id = UUID.randomUUID().toString(),
                                                startSec = clip.startSec +
                                                    segStart - shift,
                                                durationSec = segEnd - segStart,
                                                sourceStartSec = segStart,
                                            )
                                        )
                                    }
                                    shift += silence.durationSec
                                    cursor = silence.endSec
                                }
                                val tailStart = cursor
                                val tailEnd = clip.sourceStartSec + clip.durationSec
                                if (tailEnd - tailStart > 0.05f) {
                                    kept.add(
                                        clip.copy(
                                            id = UUID.randomUUID().toString(),
                                            startSec = clip.startSec +
                                                tailStart - shift,
                                            durationSec = tailEnd - tailStart,
                                            sourceStartSec = tailStart,
                                        )
                                    )
                                }
                                updateProject { proj ->
                                    proj.copy(
                                        clips = proj.clips.flatMap {
                                            if (it.id == clip.id) kept else listOf(it)
                                        }
                                    )
                                }
                                statusMessage =
                                    "${silences.size} silences cut — " +
                                        "${"%.1f".format(shift)}s bach gaya ✂"
                            }
                        } else {
                            statusMessage = "Pehle FFT Analyze karo."
                        }
                    },
                    onAddAudioLink = { band, property ->
                        val clip = selectedClip
                        val target = currentProject.clips
                            .filter {
                                it.kind != LayerKind.AUDIO &&
                                    it.kind != LayerKind.NULL
                            }
                            .maxByOrNull { it.trackIndex }
                        if (clip != null && target != null) {
                            val link = AudioLink(
                                audioClipId = clip.id,
                                targetClipId = target.id,
                                targetProperty = property,
                                band = band,
                                outputMin = 0f,
                                outputMax = when (property) {
                                    com.vortexae.editor.model.AnimProperty.SCALE -> 0.3f
                                    com.vortexae.editor.model.AnimProperty.OPACITY -> 0.5f
                                    com.vortexae.editor.model.AnimProperty.ROTATION -> 15f
                                    else -> 0.1f
                                },
                            )
                            updateProject {
                                it.copy(audioLinks = it.audioLinks + link)
                            }
                            statusMessage =
                                "Sound Keys: ${band.name} → ${target.name}." +
                                    property.label
                        }
                    },
                    onRemoveAudioLink = { linkId ->
                        updateProject { proj ->
                            proj.copy(
                                audioLinks = proj.audioLinks
                                    .filter { it.id != linkId },
                            )
                        }
                    },
                    viewMode = viewMode,
                    onViewMode = { viewMode = it },
                    onProjectChange = { updated -> project = updated },
                    onImportModel = {
                        importModelLauncher.launch(arrayOf("*/*"))
                    },
                    onOpenPuppetEditor = { showPuppetEditor = true },
                    vfxStatus = vfxStatus,
                    onPlanarTrack = {
                        val clip = selectedClip
                        val videoClip = currentProject.clips.firstOrNull {
                            it.kind == LayerKind.VIDEO && it.uri != null
                        }
                        if (clip == null || videoClip == null) {
                            vfxStatus =
                                "Planar track ke liye video layer chahiye."
                        } else {
                            vfxStatus = "Planar tracking chal raha hai…"
                            scope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    planarTrackClip(
                                        context, videoClip, playheadSec,
                                    )
                                }
                                if (result != null) {
                                    updateClip(
                                        clip.copy(
                                            cornerPin = result.toList(),
                                            is3D = true,
                                        )
                                    )
                                    vfxStatus =
                                        "Corner pin lag gaya 🎯 (tracked)"
                                } else {
                                    vfxStatus =
                                        "Track nahi hua — zyada contrast " +
                                            "wali surface chuno."
                                }
                            }
                        }
                    },
                    onOpticalFlowSlowMo = {
                        val clip = selectedClip
                        if (clip == null || clip.kind != LayerKind.VIDEO ||
                            clip.uri == null
                        ) {
                            vfxStatus = "Slow-mo ke liye video layer select karo."
                        } else {
                            vfxStatus = "Optical flow frames ban rahe hain…"
                            scope.launch {
                                val generated = withContext(Dispatchers.IO) {
                                    generateSlowMoFrames(
                                        context, clip, store,
                                        gpuCaps?.vendorKind ?: "",
                                    )
                                }
                                if (generated.isNotEmpty()) {
                                    val frameDuration = clip.durationSec /
                                        generated.size
                                    val slowClips = generated.mapIndexed {
                                        index, file ->
                                        Clip(
                                            kind = LayerKind.IMAGE,
                                            name = "SlowMo ${index + 1}",
                                            uri = "file://" + file.absolutePath,
                                            trackIndex = 0,
                                            startSec = clip.startSec +
                                                index * frameDuration * 2f,
                                            durationSec = frameDuration * 2f,
                                            colorArgb = 0xFF2E8C7A,
                                        )
                                    }
                                    updateProject {
                                        it.copy(clips = it.clips + slowClips)
                                    }
                                    vfxStatus = "${generated.size} flow frames " +
                                        "2x slow-mo track par lag gaye 🐌"
                                } else {
                                    vfxStatus =
                                        "Flow frames nahi bane — video check karo."
                                }
                            }
                        }
                    },
                    onImportProject = {
                        importProjectLauncher.launch(arrayOf("*/*"))
                    },
                    onExportPresetBundle = {
                        presetExportLauncher.launch("vortexae-preset.vaepreset")
                    },
                    onImportPresetBundle = {
                        presetImportLauncher.launch(arrayOf("*/*"))
                    },
                    onSharePresetBundle = {
                        val clip = selectedClip
                        if (clip != null) {
                            val bundle = PresetBundle.fromClip(clip) { name ->
                                shaderStore.loadCode(name)
                            }
                            val file = java.io.File(
                                context.cacheDir,
                                bundle.name.replace(
                                    Regex("[^A-Za-z0-9_-]"), "_",
                                ) + ".vaepreset",
                            )
                            file.writeText(PresetBundle.serialize(bundle))
                            val shareUri = androidx.core.content.FileProvider
                                .getUriForFile(
                                    context,
                                    context.packageName + ".fileprovider",
                                    file,
                                )
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                type = "*/*"
                                putExtra(Intent.EXTRA_STREAM, shareUri)
                                addFlags(
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                                )
                            }
                            context.startActivity(
                                Intent.createChooser(
                                    intent, "Preset bundle share karo",
                                )
                            )
                        }
                    },
                )
            }
            when (mode) {
                LayoutMode.COMPACT -> Column(Modifier.fillMaxSize()) {
                    preview(Modifier.fillMaxWidth().weight(1f))
                    inspector(Modifier.fillMaxWidth().height(220.dp))
                }
                LayoutMode.MEDIUM -> Row(Modifier.fillMaxSize()) {
                    preview(Modifier.weight(1f).fillMaxHeight())
                    inspector(Modifier.width(300.dp).fillMaxHeight())
                }
                LayoutMode.EXPANDED -> Row(Modifier.fillMaxSize()) {
                    ToolRail()
                    preview(Modifier.weight(1f).fillMaxHeight())
                    inspector(Modifier.width(340.dp).fillMaxHeight())
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(EditorColors.Panel)
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TransportButton(
                if (splitEnabled) "◐ Before/After ON" else "◐ Before/After"
            ) { splitEnabled = !splitEnabled }
            if (splitEnabled) {
                Text(
                    "  Before | After",
                    color = EditorColors.TextMuted, fontSize = 11.sp,
                )
                androidx.compose.material3.Slider(
                    value = splitX,
                    onValueChange = { splitX = it },
                    valueRange = 0f..1f,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                )
            }
        }

        if (statusMessage != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(EditorColors.PanelRaised)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    statusMessage ?: "",
                    color = EditorColors.Accent, fontSize = 11.sp,
                )
                Spacer(Modifier.weight(1f))
                TransportButton("✕") { statusMessage = null }
            }
        }

        TimelineDock(
            project = currentProject,
            playheadSec = playheadSec,
            playing = playing,
            selectedClipId = selectedClipId,
            onPlayPause = {
                if (!playing && playheadSec >= currentProject.durationSec - 0.05f) {
                    playheadSec = 0f
                }
                playing = !playing
            },
            onSeek = { playheadSec = it.coerceIn(0f, currentProject.durationSec) },
            onSelectClip = { selectedClipId = it },
            onMoveClip = { clip, newStart ->
                updateClip(TimelineMath.moveClip(clip, newStart, playheadSec))
            },
            onTrimStart = { clip, delta ->
                updateClip(TimelineMath.trimStart(clip, delta, playheadSec))
            },
            onTrimEnd = { clip, delta ->
                updateClip(TimelineMath.trimEnd(clip, delta, playheadSec))
            },
            onSplitSelected = {
                val clip = selectedClip ?: return@TimelineDock
                val parts = TimelineMath.splitClip(clip, playheadSec)
                    ?: return@TimelineDock
                updateProject { proj ->
                    proj.copy(
                        clips = proj.clips.flatMap {
                            if (it.id == clip.id) listOf(parts.first, parts.second)
                            else listOf(it)
                        }
                    )
                }
                selectedClipId = parts.second.id
            },
            onDeleteSelected = {
                val clip = selectedClip ?: return@TimelineDock
                updateProject { proj ->
                    proj.copy(clips = proj.clips.filter { it.id != clip.id })
                }
                selectedClipId = null
            },
            onDuplicateSelected = {
                val clip = selectedClip ?: return@TimelineDock
                val copy = clip.copy(
                    id = UUID.randomUUID().toString(),
                    startSec = clip.endSec,
                )
                updateProject { it.copy(clips = it.clips + copy) }
                selectedClipId = copy.id
            },
            onAddLayer = { kind ->
                if (kind == LayerKind.NULL || kind == LayerKind.ADJUSTMENT ||
                    kind == LayerKind.PRECOMP
                ) {
                    val clip = when (kind) {
                        LayerKind.NULL -> Clip(
                            kind = kind,
                            name = CompGraph.nextNullName(currentProject.clips),
                            trackIndex = Tracks.defaultTrackFor(kind),
                            startSec = playheadSec, durationSec = 10f,
                            colorArgb = 0xFF555555,
                        )
                        LayerKind.ADJUSTMENT -> Clip(
                            kind = kind, name = "Adjustment Layer",
                            trackIndex = Tracks.defaultTrackFor(kind),
                            startSec = playheadSec, durationSec = 10f,
                            colorArgb = 0xFF7A4A8C,
                        )
                        else -> {
                            // Pre-comp: nest selected clip (or a demo text)
                            val nested = selectedClip?.copy(
                                startSec = 0f,
                            ) ?: Clip(
                                kind = LayerKind.TEXT, name = "Nested Text",
                                text = "Pre-comp",
                                trackIndex = 1, startSec = 0f,
                                durationSec = 5f, colorArgb = 0xFF8A6D2E,
                            )
                            val comp = Composition(
                                name = "Pre-comp " +
                                    (currentProject.compositions.size + 1),
                                clips = listOf(nested),
                            )
                            updateProject {
                                it.copy(compositions = it.compositions + comp)
                            }
                            Clip(
                                kind = kind, name = comp.name,
                                compId = comp.id,
                                trackIndex = Tracks.defaultTrackFor(kind),
                                startSec = playheadSec,
                                durationSec = nested.durationSec,
                                colorArgb = 0xFF2E8C7A,
                            )
                        }
                    }
                    updateProject { it.copy(clips = it.clips + clip) }
                    selectedClipId = clip.id
                } else if (kind == LayerKind.TEXT) {
                    val clip = Clip(
                        kind = LayerKind.TEXT, name = "Text", text = "Your Text",
                        trackIndex = Tracks.defaultTrackFor(kind),
                        startSec = playheadSec, durationSec = 4f,
                        colorArgb = 0xFF8A6D2E,
                    )
                    updateProject { it.copy(clips = it.clips + clip) }
                    selectedClipId = clip.id
                } else {
                    pendingImportKind = kind
                    importLauncher.launch(
                        arrayOf(
                            when (kind) {
                                LayerKind.VIDEO -> "video/*"
                                LayerKind.IMAGE -> "image/*"
                                LayerKind.AUDIO -> "audio/*"
                                LayerKind.TEXT -> "text/*"
                                else -> "*/*"
                            }
                        )
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }

    if (showGraphEditor && selectedClip != null) {
        GraphEditorDialog(
            clip = selectedClip,
            playheadSec = playheadSec,
            onClipChange = { updateClip(it) },
            onDismiss = { showGraphEditor = false },
        )
    }
    if (showShaderEditor) {
        ShaderEditorDialog(
            shaderStore = shaderStore,
            onDismiss = { showShaderEditor = false },
            onSaved = { libraryTick++ },
        )
    }
    if (showExportDialog) {
        ExportDialog(
            project = currentProject,
            safeMode = safeMode?.enabled == true,
            onDismiss = { showExportDialog = false },
            onStart = { resolution ->
                showExportDialog = false
                if (Build.VERSION.SDK_INT >= 33) {
                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                store.manager.save(currentProject)
                ExportService.start(
                    context, currentProject.id, resolution,
                    safeMode?.enabled == true,
                )
                exportTick++
            },
        )
    }
}

@Composable
private fun TopBar(
    projectName: String,
    safeMode: SafeModeReport?,
    onBack: () -> Unit,
    onExportClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(EditorColors.PanelHeader)
            .border(1.dp, EditorColors.Border)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TransportButton("← Projects") { onBack() }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                projectName, color = EditorColors.TextPrimary,
                fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
            )
            Text(
                "Vortex Animation Engine • local-first • autosaved",
                color = EditorColors.TextMuted, fontSize = 10.sp,
            )
        }
        if (safeMode?.enabled == true) {
            Badge("AUTO-SAFE", EditorColors.Warning)
            Spacer(Modifier.width(8.dp))
        }
        TransportButton("⬆ Export") { onExportClick() }
    }
}

@Composable
private fun Badge(text: String, color: androidx.compose.ui.graphics.Color) {
    Box(
        modifier = Modifier
            .background(color.copy(alpha = 0.18f))
            .border(1.dp, color)
            .padding(horizontal = 7.dp, vertical = 3.dp),
    ) {
        Text(text, color = color, fontSize = 10.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun ToolRail() {
    Column(
        modifier = Modifier
            .width(52.dp)
            .fillMaxHeight()
            .background(EditorColors.Panel)
            .border(1.dp, EditorColors.Border)
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        listOf("🎬", "✂", "T", "🎨", "🎵", "✨").forEach { icon ->
            Text(icon, fontSize = 18.sp, modifier = Modifier.padding(vertical = 8.dp))
        }
    }
}

@Composable
private fun ExportStatusBar(
    tick: Int,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
) {
    @Suppress("UNUSED_EXPRESSION") tick // recompose trigger
    val phase = ExportState.phase
    if (phase == ExportPhase.IDLE) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(EditorColors.PanelRaised)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                when (phase) {
                    ExportPhase.RUNNING -> "Exporting… ${(ExportState.progress * 100).toInt()}%"
                    ExportPhase.PAUSED -> "Export paused"
                    ExportPhase.COOLING -> "Export cooling down (thermal)…"
                    ExportPhase.DONE -> "✓ Export complete: ${ExportState.outputPath}"
                    ExportPhase.FAILED -> "Export failed: ${ExportState.message}"
                    ExportPhase.CANCELLED -> "Export cancelled"
                    ExportPhase.IDLE -> ""
                },
                color = EditorColors.TextPrimary, fontSize = 12.sp,
                modifier = Modifier.weight(1f),
            )
            if (phase == ExportPhase.RUNNING || phase == ExportPhase.COOLING) {
                TransportButton("Pause") { onPause() }
                Spacer(Modifier.width(6.dp))
                TransportButton("Cancel") { onCancel() }
            }
            if (phase == ExportPhase.PAUSED) {
                TransportButton("Resume") { onResume() }
                Spacer(Modifier.width(6.dp))
                TransportButton("Cancel") { onCancel() }
            }
        }
        if (phase == ExportPhase.RUNNING || phase == ExportPhase.PAUSED ||
            phase == ExportPhase.COOLING
        ) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { ExportState.progress },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ExportDialog(
    project: EditorProject,
    safeMode: Boolean,
    onDismiss: () -> Unit,
    onStart: (String) -> Unit,
) {
    var resolution by remember { mutableStateOf("1080p") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Export — hardware MediaCodec") },
        text = {
            Column {
                Text(
                    "Rendered at target resolution (no 1080p upscale), " +
                        "in the background with pause/resume. " +
                        "Saves to Documents/VortexAE/Exports.",
                    fontSize = 12.sp,
                )
                if (safeMode) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "⚠ Auto-Safe Mode: export runs in shorter passes " +
                            "with thermal checkpoints.",
                        color = EditorColors.Warning, fontSize = 12.sp,
                    )
                }
                Spacer(Modifier.height(12.dp))
                listOf("1080p", "2K", "4K").forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                if (option == resolution) {
                                    EditorColors.PanelRaised
                                } else {
                                    EditorColors.Panel
                                }
                            )
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            when (option) {
                                "4K" -> "4K UHD • 3840 long edge • ~45 Mbps"
                                "2K" -> "2K QHD • 2560 long edge • ~24 Mbps"
                                else -> "1080p FHD • 1920 long edge • ~16 Mbps"
                            },
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f),
                        )
                        TransportButton(if (option == resolution) "●" else "○") {
                            resolution = option
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Note: Phase 1 export is video-only; audio mixing " +
                        "comes with the DSP phase.",
                    color = EditorColors.TextMuted, fontSize = 11.sp,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onStart(resolution) }) { Text("Start Export") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

private fun queryDisplayName(context: android.content.Context, uri: Uri): String? =
    runCatching {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
        }
    }.getOrNull()

private fun mediaDurationSec(context: android.content.Context, uri: Uri): Float? {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, uri)
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull()?.let { it / 1000f }
    } catch (_: Exception) {
        null
    } finally {
        runCatching { retriever.release() }
    }
}


/** User layer presets persist as .vaepreset files (JSON via project codec). */
private fun layerPresetDir(store: LocalProjectStore): java.io.File =
    java.io.File(store.rootDir, "Presets").apply { mkdirs() }

private fun saveUserLayerPreset(store: LocalProjectStore, preset: LayerPreset) {
    val carrier = EditorProject(
        name = preset.name,
        createdAtMs = 0, modifiedAtMs = 0,
        clips = listOf(
            Clip(
                kind = LayerKind.VIDEO, name = preset.name, trackIndex = 1,
                startSec = 0f, durationSec = 1f,
                tracks = preset.tracks, effects = preset.effects,
            )
        ),
    )
    val safe = preset.name.replace(Regex("[^A-Za-z0-9_-]"), "_")
    java.io.File(layerPresetDir(store), "$safe.vaepreset")
        .writeText(ProjectJson.serialize(carrier))
}

private fun loadUserLayerPresets(store: LocalProjectStore): List<LayerPreset> =
    layerPresetDir(store)
        .listFiles { f -> f.extension == "vaepreset" }
        ?.mapNotNull { file ->
            runCatching {
                val carrier = ProjectJson.deserialize(file.readText())
                val clip = carrier.clips.firstOrNull() ?: return@mapNotNull null
                LayerPreset(
                    id = file.nameWithoutExtension,
                    name = carrier.name,
                    tracks = clip.tracks,
                    effects = clip.effects,
                )
            }.getOrNull()
        }
        ?: emptyList()

/** Grab grayscale frames from a video clip for tracking/flow. */
private fun grabGrayFrames(
    context: android.content.Context,
    clip: Clip,
    timesSec: List<Float>,
    width: Int,
): List<Pair<IntArray, Int>> {
    val uri = clip.uri ?: return emptyList()
    val retriever = MediaMetadataRetriever()
    return try {
        if (uri.startsWith("file://")) {
            retriever.setDataSource(uri.removePrefix("file://"))
        } else {
            retriever.setDataSource(context, Uri.parse(uri))
        }
        timesSec.mapNotNull { timeSec ->
            val bitmap = retriever.getFrameAtTime(
                (timeSec * 1_000_000).toLong(),
                MediaMetadataRetriever.OPTION_CLOSEST,
            ) ?: return@mapNotNull null
            val height = (width * bitmap.height /
                bitmap.width.coerceAtLeast(1)).coerceAtLeast(2)
            val scaled = android.graphics.Bitmap.createScaledBitmap(
                bitmap, width, height, true,
            )
            val pixels = IntArray(width * height)
            scaled.getPixels(pixels, 0, width, 0, 0, width, height)
            val gray = IntArray(pixels.size) { i ->
                val pixel = pixels[i]
                (android.graphics.Color.red(pixel) * 299 +
                    android.graphics.Color.green(pixel) * 587 +
                    android.graphics.Color.blue(pixel) * 114) / 1000
            }
            if (scaled != bitmap) scaled.recycle()
            bitmap.recycle()
            gray to height
        }
    } catch (_: Exception) {
        emptyList()
    } finally {
        runCatching { retriever.release() }
    }
}

/**
 * Planar track: follow the frame corners' inner patches across the next
 * second of video and return the final corner-pin (normalized).
 */
private fun planarTrackClip(
    context: android.content.Context,
    videoClip: Clip,
    playheadSec: Float,
): FloatArray? {
    val start = videoClip.sourceTimeAt(playheadSec)
    val times = (0..10).map { start + it * 0.1f }
    val frames = grabGrayFrames(context, videoClip, times, 320)
    if (frames.size < 4) return null
    val height = frames.first().second
    val initialCorners = floatArrayOf(
        0.2f, 0.2f, 0.8f, 0.2f, 0.8f, 0.8f, 0.2f, 0.8f,
    )
    val result = PlanarTracker.track(
        frames.map { it.first }, 320, height, initialCorners,
    )
    if (result.confidence < 0.55f) return null
    return result.cornersPerFrame.lastOrNull()
}

/**
 * Optical-flow slow-mo: interpolate midpoint frames between sampled video
 * frames, save PNGs to cache, return files in order (originals + flow).
 */
private fun generateSlowMoFrames(
    context: android.content.Context,
    clip: Clip,
    store: LocalProjectStore,
    gpuVendor: String,
): List<java.io.File> {
    val uri = clip.uri ?: return emptyList()
    val activityManager = context.getSystemService(
        android.content.Context.ACTIVITY_SERVICE
    ) as? android.app.ActivityManager
    val memoryInfo = android.app.ActivityManager.MemoryInfo()
    activityManager?.getMemoryInfo(memoryInfo)
    val config = OpticalFlow.configFor(
        sourceWidth = 1920,
        totalRamBytes = memoryInfo.totalMem,
        gpuVendor = gpuVendor,
    )
    val width = config.analysisWidth.coerceAtMost(960)
    val frameCount = 12
    val retriever = MediaMetadataRetriever()
    val bitmaps = ArrayList<android.graphics.Bitmap>()
    try {
        if (uri.startsWith("file://")) {
            retriever.setDataSource(uri.removePrefix("file://"))
        } else {
            retriever.setDataSource(context, Uri.parse(uri))
        }
        for (i in 0 until frameCount) {
            val timeSec = clip.sourceStartSec +
                clip.durationSec * i / frameCount
            val frame = retriever.getFrameAtTime(
                (timeSec * 1_000_000).toLong(),
                MediaMetadataRetriever.OPTION_CLOSEST,
            ) ?: continue
            val height = (width * frame.height /
                frame.width.coerceAtLeast(1)).coerceAtLeast(2)
            bitmaps.add(
                android.graphics.Bitmap.createScaledBitmap(
                    frame, width, height, true,
                )
            )
            if (bitmaps.last() != frame) frame.recycle()
        }
    } catch (_: Exception) {
        return emptyList()
    } finally {
        runCatching { retriever.release() }
    }
    if (bitmaps.size < 2) return emptyList()
    val height = bitmaps.first().height
    fun pixelsOf(bitmap: android.graphics.Bitmap): IntArray {
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        return pixels
    }
    fun grayOf(pixels: IntArray): IntArray = IntArray(pixels.size) { i ->
        val pixel = pixels[i]
        (android.graphics.Color.red(pixel) * 299 +
            android.graphics.Color.green(pixel) * 587 +
            android.graphics.Color.blue(pixel) * 114) / 1000
    }
    val outDir = java.io.File(store.cacheDir, "slowmo_${clip.id.take(8)}")
    outDir.mkdirs()
    val files = ArrayList<java.io.File>()
    var frameIndex = 0
    fun saveFrame(pixels: IntArray) {
        val bitmap = android.graphics.Bitmap.createBitmap(
            pixels, width, height, android.graphics.Bitmap.Config.ARGB_8888,
        )
        val file = java.io.File(
            outDir, "frame_%03d.png".format(frameIndex++),
        )
        file.outputStream().use { out ->
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, out)
        }
        bitmap.recycle()
        files.add(file)
    }
    for (i in bitmaps.indices) {
        val pixelsA = pixelsOf(bitmaps[i])
        saveFrame(pixelsA)
        if (i + 1 < bitmaps.size) {
            val pixelsB = pixelsOf(bitmaps[i + 1])
            val interpolated = OpticalFlow.interpolate(
                pixelsA, pixelsB, grayOf(pixelsA), grayOf(pixelsB),
                width, height, 0.5f, config,
            )
            saveFrame(interpolated)
        }
    }
    bitmaps.forEach { it.recycle() }
    return files
}
