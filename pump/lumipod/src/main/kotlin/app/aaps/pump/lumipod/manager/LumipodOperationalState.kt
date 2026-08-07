package app.aaps.pump.lumipod.manager

import app.aaps.pump.equil.manager.AESUtil
import app.aaps.pump.equil.manager.EquilCmdModel
import app.aaps.pump.equil.manager.Utils

object LumipodOperationalState {

    var activeSession: LumipodSession? = null
        private set

    val isActive: Boolean get() = activeSession?.currentStage == LumipodSession.Stage.ACTIVE

    fun activate(session: LumipodSession) {
        check(session.currentStage == LumipodSession.Stage.ACTIVE) {
            "Session not active, current=${session.currentStage}"
        }
        activeSession = session
    }

    fun clear() {
        activeSession = null
    }

    fun encrypt(plaintext: ByteArray): EquilCmdModel {
        val session = activeSession ?: error("No active session")
        val envelope = LumipodOperationalCodec.buildEnvelope(session, plaintext)
        return LumipodOperationalCodec.encrypt(session, envelope)
    }

    fun decrypt(model: EquilCmdModel): ByteArray {
        val session = activeSession ?: error("No active session")
        return LumipodOperationalCodec.decrypt(session, model)
    }

    fun getKey(): ByteArray = activeSession?.operationalKey ?: error("No active session")
}
