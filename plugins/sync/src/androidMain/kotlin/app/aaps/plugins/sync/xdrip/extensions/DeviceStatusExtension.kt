package app.aaps.plugins.sync.xdrip.extensions

import app.aaps.core.data.model.DS
import app.aaps.core.interfaces.utils.DateUtil

import org.json.JSONObject

fun DS.toJson(dateUtil: DateUtil): JSONObject =
    JSONObject()
        .put("created_at", dateUtil.toISOString(timestamp))
        .also {
            if (device != null) it.put("device", device)
            pump?.let { pump -> it.put("pump", JSONObject(pump)) }
            it.put("openaps", JSONObject().also { openaps ->
                enacted?.let { enacted -> openaps.put("enacted", JSONObject(enacted)) }
                suggested?.let { suggested -> openaps.put("suggested", JSONObject(suggested)) }
                iob?.let { iob -> openaps.put("iob", JSONObject(iob)) }
            })
            if (uploaderBattery != 0) it.put("uploaderBattery", uploaderBattery)
            if (isCharging != null) it.put("isCharging", isCharging)
            configuration?.let { configuration -> it.put("configuration", JSONObject(configuration)) }
        }
