package com.ywpc.tlkey.vehicle

import com.ywpc.tlkey.net.ApiException
import com.ywpc.tlkey.net.HttpClient
import org.json.JSONArray
import org.json.JSONObject

interface VehicleSource {
    suspend fun carStatus(token: String): Vehicle
    suspend fun changeUsingCar(token: String, carId: String)
    suspend fun userCarList(token: String): List<Vehicle>
}

class VehicleApi(private val http: HttpClient) : VehicleSource {

    override suspend fun carStatus(token: String): Vehicle {
        val response = http.post(
            "app/centralControl/carStatus",
            JSONObject().put("phoneMode", android.os.Build.MODEL.ifBlank { "Android" }),
            token,
        )
        return Vehicle.fromCarStatus(response.dataObject())
    }

    /** 切换服务器端“当前使用车辆”，之后 carStatus 才会返回该车完整信息。 */
    override suspend fun changeUsingCar(token: String, carId: String) {
        http.post(
            "app/centralControl/changeUsingCar",
            JSONObject().put("carId", carId),
            token,
        )
    }

    override suspend fun userCarList(token: String): List<Vehicle> {
        val response = http.post(
            "app/userCarList",
            JSONObject().put("containShare", true),
            token,
        )
        return parseVehicleList(response.json.opt("data"))
    }
}

/** 只有明确的完整数组才可替换缓存。格式变化或残缺列表按刷新失败处理。 */
internal fun parseVehicleList(data: Any?): List<Vehicle> {
    val array = when (data) {
        is JSONArray -> data
        is JSONObject -> data.optJSONArray("list") ?: data.optJSONArray("records") ?: data.optJSONArray("data")
        else -> null
    } ?: throw ApiException("车辆列表格式异常")
    if (data is JSONObject && data.optInt("total", 0) > array.length()) {
        throw ApiException("车辆列表返回不完整")
    }
    val ids = mutableSetOf<String>()
    return List(array.length()) { index ->
        val item = array.optJSONObject(index) ?: throw ApiException("车辆信息不完整")
        Vehicle.fromListItem(item).also {
            if (it.id.isBlank() || !ids.add(it.id)) throw ApiException("车辆标识缺失或重复")
        }
    }
}
