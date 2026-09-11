package app.aaps.pump.apexcn

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

@SingleIn(AppScope::class)
class ApexCnDriverStatus @Inject constructor() {

	enum class ConnectionState {
		Disconnected,
		Connecting,
		Connected,
		Error
	}

	enum class Action {
		NONE,
		SCANNING,
		CONNECTING,
		BONDING,
		GATT_DISCOVERY,
		EXECUTING
	}

	var connectionState: ConnectionState = ConnectionState.Disconnected
	var currentAction: Action = Action.NONE
	var lastErrorTime: Long = 0
	var lastErrorMessage: String? = null

	fun updateConnectionState(state: ConnectionState) {
		connectionState = state
	}

	fun setError(message: String) {
		lastErrorMessage = message
		lastErrorTime = System.currentTimeMillis()
		connectionState = ConnectionState.Error
	}

	fun clearError() {
		lastErrorMessage = null
		lastErrorTime = 0
	}

	override fun toString(): String =
		"ApexCnDriverStatus(connectionState=$connectionState, action=$currentAction, lastError=$lastErrorMessage)"
}
