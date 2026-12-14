package com.example.core

import android.content.Context
import com.example.aimask.AiMaskStore
import com.example.aimask.MlKitOnDeviceBackend
import com.example.aimask.OnDeviceAiSegmentationEngine
import com.example.data.database.PhStudioDatabase
import com.example.data.preferences.PreferencesRepository
import com.example.data.repository.LutRepository
import com.example.data.repository.PresetRepository
import com.example.data.repository.ProjectRepository
import com.example.data.serialization.AdjustmentJsonSerializer
import com.example.domain.model.AdjustmentSettings
import com.example.export.ImageExporter
import com.example.imageprocessing.ImageProcessingEngine
import com.example.lut.LutProcessingEngine
import com.example.optics.LensProfileRepository
import com.example.presets.PresetPackageManager
import com.example.restoration.ImageRestorationEngine
import com.example.restoration.RestorationAssetStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lightweight, zero-overhead manual DI container for PH Studio.
 */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val serializer = AdjustmentJsonSerializer()
    val lutEngine = LutProcessingEngine()
    val aiMaskStore = AiMaskStore(appContext)
    val aiSegmentationEngine = OnDeviceAiSegmentationEngine(MlKitOnDeviceBackend(appContext))
    val restorationAssetStore = RestorationAssetStore(appContext)
    val restorationEngine = ImageRestorationEngine(restorationAssetStore, aiMaskStore)
    val lensProfileRepository = LensProfileRepository(appContext)
    val hdrAssetStore = com.example.hdr.HdrAssetStore(appContext, serializer.moshiInstance)
    val engine = ImageProcessingEngine(
        lutEngine = lutEngine,
        aiMaskResolver = aiMaskStore,
        restorationAssetResolver = restorationAssetStore,
        lensProfileRepository = lensProfileRepository
    )
    val database = PhStudioDatabase.getInstance(appContext)
    val preferencesRepository = PreferencesRepository(appContext)
    val projectRepository = ProjectRepository(
        context = appContext,
        projectDao = database.photoProjectDao(),
        albumDao = database.albumDao(),
        versionDao = database.projectVersionDao(),
        serializer = serializer,
        engine = engine,
        hdrAssetStore = hdrAssetStore
    )
    val presetRepository = PresetRepository(
        presetDao = database.presetDao(),
        serializer = serializer,
        importHistoryDao = database.importHistoryDao()
    )
    val lutRepository = LutRepository(
        context = appContext,
        lutDao = database.lutDao(),
        importHistoryDao = database.importHistoryDao(),
        lutEngine = lutEngine
    )
    val presetPackageManager = PresetPackageManager(
        context = appContext,
        serializer = serializer,
        presetRepository = presetRepository,
        lutRepository = lutRepository
    )
    val imageExporter = ImageExporter(appContext, engine, hdrAssetStore)

    private val _copiedAdjustments = MutableStateFlow<AdjustmentSettings?>(null)
    val copiedAdjustments: StateFlow<AdjustmentSettings?> = _copiedAdjustments.asStateFlow()

    fun copyAdjustments(settings: AdjustmentSettings) {
        _copiedAdjustments.value = settings
    }
}
