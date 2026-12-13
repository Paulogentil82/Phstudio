package com.example.core

import android.content.Context
import com.example.data.database.PhStudioDatabase
import com.example.data.preferences.PreferencesRepository
import com.example.data.repository.PresetRepository
import com.example.data.repository.ProjectRepository
import com.example.data.serialization.AdjustmentJsonSerializer
import com.example.domain.model.AdjustmentSettings
import com.example.export.ImageExporter
import com.example.imageprocessing.ImageProcessingEngine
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
    val engine = ImageProcessingEngine()
    val database = PhStudioDatabase.getInstance(appContext)
    val preferencesRepository = PreferencesRepository(appContext)
    val projectRepository = ProjectRepository(
        context = appContext,
        projectDao = database.photoProjectDao(),
        albumDao = database.albumDao(),
        versionDao = database.projectVersionDao(),
        serializer = serializer,
        engine = engine
    )
    val presetRepository = PresetRepository(
        presetDao = database.presetDao(),
        serializer = serializer
    )
    val imageExporter = ImageExporter(appContext, engine)

    private val _copiedAdjustments = MutableStateFlow<AdjustmentSettings?>(null)
    val copiedAdjustments: StateFlow<AdjustmentSettings?> = _copiedAdjustments.asStateFlow()

    fun copyAdjustments(settings: AdjustmentSettings) {
        _copiedAdjustments.value = settings
    }
}
