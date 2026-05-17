package app.aaps.pump.apexcn

import android.app.Service
import android.content.Intent
import android.os.IBinder
import javax.inject.Inject

class ApexCnService @Inject constructor() : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
}
