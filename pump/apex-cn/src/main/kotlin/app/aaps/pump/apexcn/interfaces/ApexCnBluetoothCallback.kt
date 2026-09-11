package app.aaps.pump.apexcn.interfaces

interface ApexCnBluetoothCallback {
	fun onConnect()
	fun onDisconnect()
	fun onData(data: ByteArray)
}
