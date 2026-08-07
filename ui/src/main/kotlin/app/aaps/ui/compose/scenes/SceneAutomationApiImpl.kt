package app.aaps.ui.compose.scenes

import androidx.compose.ui.graphics.vector.ImageVector
import app.aaps.core.data.model.Scene
import app.aaps.core.data.model.SceneEndAction
import app.aaps.core.interfaces.bolus.WizardBolusExecutor
import app.aaps.core.interfaces.scenes.SceneAutomationApi
import app.aaps.core.interfaces.scenes.SceneAutomationResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SceneAutomationApiImpl @Inject constructor(
    private val sceneRepository: SceneRepository,
    private val sceneExecutor: SceneExecutor,
    private val activeSceneManager: ActiveSceneManager
) : SceneAutomationApi {

    override val scenesFlow: StateFlow<String> get() = sceneRepository.scenesFlow

    override fun isAnySceneActive(): Boolean = activeSceneManager.isActive() && !activeSceneManager.isExpired()

    override fun hasSceneToStop(): Boolean = activeSceneManager.isActive()

    override val activeFlow: Flow<Boolean> =
        activeSceneManager.activeSceneState.map { it != null }.distinctUntilChanged()

    override suspend fun stopActiveScene(): SceneAutomationResult =
        when {
            activeSceneManager.isExpired() -> {
                sceneExecutor.dismiss()
                SceneAutomationResult.Success
            }

            activeSceneManager.isActive()  -> {
                val result = sceneExecutor.deactivate()
                if (result.success) SceneAutomationResult.Success
                else SceneAutomationResult.Failed(result.errorMessage)
            }

            else                           -> SceneAutomationResult.Success
        }

    // ponytail: iconForScene removed from upstream interface; kept as local helper
    fun iconForScene(sceneId: String): ImageVector? =
        sceneRepository.getScene(sceneId)?.let { SceneIcons.fromKey(it.icon).icon }

    override fun getScenes(): List<Scene> = sceneRepository.getScenes()

    override fun getScene(id: String): Scene? = sceneRepository.getScene(id)

    override suspend fun runScene(id: String, durationMinutes: Int?): SceneAutomationResult {
        val scene = sceneRepository.getScene(id) ?: return SceneAutomationResult.SceneNotFound
        if (!scene.isEnabled) return SceneAutomationResult.SceneDisabled
        val effective = durationMinutes ?: scene.defaultDurationMinutes
        val result = sceneExecutor.activate(scene, effective)
        return if (result.success) SceneAutomationResult.Success
        else SceneAutomationResult.Failed(result.errorMessage)
    }

    override fun setEnabled(id: String, enabled: Boolean): SceneAutomationResult {
        val scene = sceneRepository.getScene(id) ?: return SceneAutomationResult.SceneNotFound
        if (scene.isEnabled == enabled) return SceneAutomationResult.Success
        sceneRepository.saveScene(scene.copy(isEnabled = enabled))
        return SceneAutomationResult.Success
    }

    // ponytail: parked scene prepare sessions; cleared on commit
    private data class ParkedScene(val scene: Scene, val durationMinutes: Int?)
    private val parkedScenes = mutableMapOf<Long, ParkedScene>()

    override suspend fun prepareScene(id: String, durationMinutes: Int?): WizardBolusExecutor.PrepareResult {
        val scene = sceneRepository.getScene(id)
            ?: return WizardBolusExecutor.PrepareResult.Error("Scene not found: $id")
        if (!scene.isEnabled)
            return WizardBolusExecutor.PrepareResult.Error("Scene \"${scene.name}\" is disabled")
        val bolusId = System.nanoTime()
        parkedScenes[bolusId] = ParkedScene(scene, durationMinutes)
        return WizardBolusExecutor.PrepareResult.Preview(insulin = 0.0, carbs = 0, bolusId = bolusId)
    }

    override suspend fun commitScene(bolusId: Long, onError: (String) -> Unit): WizardBolusExecutor.ConfirmResult {
        val parked = parkedScenes.remove(bolusId)
            ?: return WizardBolusExecutor.ConfirmResult.NoPending
        val result = runScene(parked.scene.id, parked.durationMinutes)
        if (result !is SceneAutomationResult.Success)
            onError((result as? SceneAutomationResult.Failed)?.message ?: "Scene activation failed")
        return WizardBolusExecutor.ConfirmResult.Delivered
    }

    override suspend fun stopActiveSceneAndStartScene(targetSceneId: String): SceneAutomationResult {
        stopActiveScene()
        return runScene(targetSceneId)
    }

    override suspend fun stopActiveSceneAndChain(): SceneAutomationResult {
        val activeState = activeSceneManager.getActiveState()
        val chainTarget = (activeState?.scene?.endAction as? SceneEndAction.ChainScene)?.sceneId
        val endedSceneName = activeState?.scene?.name
        stopActiveScene()
        if (chainTarget == null) return SceneAutomationResult.Success
        val result = runScene(chainTarget)
        return if (result is SceneAutomationResult.Success)
            SceneAutomationResult.ChainCompleted(endedSceneName, chainTarget, 0, 0)
        else result
    }
}
