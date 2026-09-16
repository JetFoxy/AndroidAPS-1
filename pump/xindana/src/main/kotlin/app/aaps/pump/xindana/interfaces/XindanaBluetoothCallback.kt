package app.aaps.pump.xindana.interfaces

interface XindanaBluetoothCallback {
	fun onConnect()
	fun onDisconnect()
	fun onData(data: ByteArray)
}
