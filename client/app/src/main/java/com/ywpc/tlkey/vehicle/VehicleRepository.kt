package com.ywpc.tlkey.vehicle

import com.ywpc.tlkey.net.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * 多车仓库。
 *
 * 切换策略：
 * 1. 本机已有该车的 mac + 密码 → 只改本地 active id，完全离线；
 * 2. 没有完整数据 → 调 `changeUsingCar` 再 `carStatus` 拉取并缓存。
 */
class VehicleRepository(
    private val api: VehicleSource,
    private val store: VehicleStore,
    private val onRemoved: (Set<String>?) -> Unit = {},
) {
    private var revision = 0L

    fun cachedAll(): List<Vehicle> = store.loadAll()

    fun cached(): Vehicle? = store.active()

    fun activeId(): String? = store.activeId()

    fun find(id: String): Vehicle? = store.find(id)

    /**
     * 刷新列表 + 当前车辆详情。`carStatus` 失败（例如账号下暂时没有车）不影响列表结果。
     */
    suspend fun refresh(token: String): List<Vehicle> {
        val request = ++revision
        val items = api.userCarList(token)
        if (request != revision) return store.loadAll()
        val removed = store.loadAll().mapTo(mutableSetOf()) { it.id } - items.map { it.id }.toSet()
        store.mergeList(items)
        if (removed.isNotEmpty()) onRemoved(removed)
        if (items.isEmpty()) return emptyList()
        val current = try {
            api.carStatus(token)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (request == revision && current != null) store.updateDetails(current)
        return store.loadAll()
    }

    /**
     * 切到指定车辆。已缓存完整 BLE 信息的车辆不联网。
     *
     * @throws ApiException 切换后服务器仍未返回目标车辆时。
     */
    suspend fun switchTo(token: String, carId: String): Vehicle {
        val local = store.find(carId) ?: throw ApiException("车辆不在本机列表中")
        if (local.hasBleCredentials) {
            store.select(carId)
            return local
        }

        val selectedBeforeRequest = store.activeId()
        api.changeUsingCar(token, carId)
        // changeUsingCar 与 carStatus 之间可能有短暂延迟，重试一次。
        repeat(2) { attempt ->
            if (attempt > 0) delay(500)
            val full = api.carStatus(token)
            if (full.id == carId) {
                val updated = store.updateDetails(full) ?: throw ApiException("车辆已被移除")
                if (store.activeId() != selectedBeforeRequest) throw ApiException("当前车辆已变化，请重试")
                store.select(carId)
                return updated
            }
        }
        throw ApiException("切换车辆失败：服务器未返回目标车辆")
    }

    /**
     * 强制从服务器拉取某辆车的完整信息（忽略本地缓存），用于刚绑定完的车辆。
     */
    suspend fun fetchFull(token: String, carId: String): Vehicle {
        api.changeUsingCar(token, carId)
        repeat(2) { attempt ->
            if (attempt > 0) delay(500)
            val full = api.carStatus(token)
            if (full.id == carId) {
                return store.updateDetails(full) ?: throw ApiException("车辆已被移除")
            }
        }
        throw ApiException("服务器未返回刚绑定的车辆")
    }

    /** 纯本地切换，不联网。 */
    fun select(carId: String): Vehicle? = store.select(carId)

    fun save(vehicle: Vehicle, makeActive: Boolean = false): Vehicle? {
        revision++
        return store.upsert(vehicle, makeActive)
    }

    fun removeLocal(carId: String): List<Vehicle> {
        revision++
        return store.remove(carId).also { onRemoved(setOf(carId)) }
    }

    fun clear() {
        revision++
        store.clear()
        onRemoved(null)
    }
}
