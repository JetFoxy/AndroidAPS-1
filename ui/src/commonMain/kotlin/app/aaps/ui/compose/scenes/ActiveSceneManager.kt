package app.aaps.ui.compose.scenes

import app.aaps.core.data.model.ActiveSceneState
import app.aaps.core.data.model.SceneLifecycle
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages the currently active scene state.
 * Persists to SharedPreferences via StringNonKey.ActiveScene.
 * Exposes a StateFlow for reactive UI updates.
 */
@Singleton
class ActiveSceneManager @Inject constructor(
    private val preferences: Preferences,
    private val sceneRepository: SceneRepository,
    private val aapsLogger: AAPSLogger
) {

    private val _activeSceneState = MutableStateFlow<ActiveSceneState?>(null)
    private val _expired = MutableStateFlow(false)

    /** Observable active scene state */
    val activeSceneState: StateFlow<ActiveSceneState?> = _activeSceneState.asStateFlow()

    /** Whether the active scene has expired (duration-based actions already reverted) */
    val expired: StateFlow<Boolean> = _expired.asStateFlow()

    init {
        // Restore from preferences on startup
        _activeSceneState.value = loadActiveState()
    }

    /** Set the active scene state (called by SceneExecutor on activation) */
    fun setActive(state: ActiveSceneState) {
        aapsLogger.info(LTag.UI, "XXXX ActiveSceneManager.setActive('${state.scene.name}')")
        _activeSceneState.value = state
        _expired.value = false
        persistActiveState(state)
    }

    /** Mark scene as expired (non-duration actions reverted, banner stays for dismiss) */
    fun setExpired() {
        aapsLogger.info(LTag.UI, "XXXX ActiveSceneManager.setExpired() — scene='${_activeSceneState.value?.scene?.name}'")
        _expired.value = true
    }

    /** Clear the active scene (called by SceneExecutor on deactivation or dismiss) */
    fun clearActive() {
        aapsLogger.info(LTag.UI, "XXXX ActiveSceneManager.clearActive() — was='${_activeSceneState.value?.scene?.name}'")
        _activeSceneState.value = null
        _expired.value = false
        preferences.put(StringNonKey.ActiveScene, "")
    }

    /** Check if any scene is currently active */
    fun isActive(): Boolean = _activeSceneState.value != null

    /** True once [setExpired] has been called for the current active scene.
     *  Stays true until [clearActive]. Used by [SceneExpiryWorker] to make
     *  retried runs idempotent — onExpiry's revert + chain-activation must
     *  not happen twice. */
    fun isExpired(): Boolean = _expired.value

    /** Get the current active state */
    fun getActiveState(): ActiveSceneState? = _activeSceneState.value

    /** Update the scope fields (called after scene activation to store record IDs) */
    fun updateScoped(priorSmb: Boolean? = null, scopedRecords: ActiveSceneState.ScopedRecords? = null) {
        val state = _activeSceneState.value ?: return
        var updated = state
        if (priorSmb != null) updated = updated.copy(priorSmb = priorSmb)
        if (scopedRecords != null) updated = updated.copy(scopedRecords = scopedRecords)
        _activeSceneState.value = updated
        persistActiveState(updated)
    }

    private fun persistActiveState(state: ActiveSceneState) {
        val json = JSONObject().apply {
            put("sceneId", state.scene.id)
            put("activatedAt", state.activatedAt)
            put("durationMs", state.durationMs)
            put("lifecycle", state.lifecycle.name)
            state.priorSmb?.let { put("priorSmb", it) }
            put("scopedRecords", state.scopedRecords.toJson())
        }
        preferences.put(StringNonKey.ActiveScene, json.toString())
    }

    private fun loadActiveState(): ActiveSceneState? {
        val raw = preferences.get(StringNonKey.ActiveScene)
        if (raw.isEmpty()) return null
        return try {
            val json = JSONObject(raw)
            val sceneId = json.getString("sceneId")
            val scene = sceneRepository.getScene(sceneId) ?: return null
            ActiveSceneState(
                scene = scene,
                activatedAt = json.getLong("activatedAt"),
                durationMs = json.getLong("durationMs"),
                lifecycle = if (json.has("lifecycle")) SceneLifecycle.valueOf(json.getString("lifecycle")) else SceneLifecycle.ACTIVE,
                priorSmb = if (json.has("priorSmb")) json.getBoolean("priorSmb") else null,
                scopedRecords = if (json.has("scopedRecords")) json.getJSONObject("scopedRecords").toScopedRecords() else ActiveSceneState.ScopedRecords()
            )
        } catch (_: Exception) {
            null
        }
    }
}

// --- ScopedRecords serialization ---

private fun ActiveSceneState.ScopedRecords.toJson(): JSONObject = JSONObject().apply {
    ttId?.let { put("ttId", it) }
    ttNsId?.let { put("ttNsId", it) }
    psId?.let { put("psId", it) }
    psNsId?.let { put("psNsId", it) }
    rmId?.let { put("rmId", it) }
    rmNsId?.let { put("rmNsId", it) }
    teId?.let { put("teId", it) }
    teNsId?.let { put("teNsId", it) }
}

private fun JSONObject.toScopedRecords(): ActiveSceneState.ScopedRecords = ActiveSceneState.ScopedRecords(
    ttId = if (has("ttId")) getLong("ttId") else null,
    ttNsId = if (has("ttNsId")) getString("ttNsId") else null,
    psId = if (has("psId")) getLong("psId") else null,
    psNsId = if (has("psNsId")) getString("psNsId") else null,
    rmId = if (has("rmId")) getLong("rmId") else null,
    rmNsId = if (has("rmNsId")) getString("rmNsId") else null,
    teId = if (has("teId")) getLong("teId") else null,
    teNsId = if (has("teNsId")) getString("teNsId") else null
)
