package com.ywpc.tlkey.cloud

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed interface MqttConnectionState {
    data object Idle : MqttConnectionState
    data object Connecting : MqttConnectionState
    data class Connected(val vehicleId: String) : MqttConnectionState
    data class Failed(val message: String) : MqttConnectionState
    data class Disconnected(val reason: String?) : MqttConnectionState
}

data class MqttSendResult(
    val ok: Boolean,
    val message: String,
    val status: MqttStatus? = null,
)

/** 每次连接独占一个传输实例。只有当前实例可以更新状态及完成等待中的指令。 */
class MqttCloudClient {
    private val _state = MutableStateFlow<MqttConnectionState>(MqttConnectionState.Idle)
    val state = _state.asStateFlow()
    private val _status = MutableStateFlow(MqttStatus())
    val status = _status.asStateFlow()
    private val _lastMessageAt = MutableStateFlow(0L)
    val lastMessageAt = _lastMessageAt.asStateFlow()

    private class Connection(val vehicleId: String, val target: MqttEndpoint, val client: MiniMqttClient)
    private class PendingAck(val command: CloudCommand) {
        val result = CompletableDeferred<MqttSendResult>()
    }

    private val lock = Any()
    private var active: Connection? = null
    private var pending: PendingAck? = null

    suspend fun connect(vehicleId: String, target: MqttEndpoint): Boolean {
        require(vehicleId.isNotBlank())
        lateinit var attempt: Connection
        val client = MiniMqttClient(
            onMessage = { topic, bytes ->
                // OTA、充电器等主题不作为控车回执。
                if (topic == target.subscribeTopics.firstOrNull()) handleMessage(attempt, bytes)
            },
            onConnectionLost = { cause ->
                replace(null, MqttConnectionState.Disconnected(cause?.message), expected = attempt)
            },
        )
        attempt = Connection(vehicleId, target, client)
        replace(attempt, MqttConnectionState.Connecting)
        try {
            // 连接可能阻塞于 TLS 握手或订阅，取消时必须立即关闭对应套接字。
            suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation { client.disconnect() }
                Dispatchers.IO.dispatch(continuation.context) {
                    try {
                        client.connect(target)
                        continuation.resume(Unit)
                    } catch (t: Throwable) {
                        continuation.resumeWithException(t)
                    }
                }
            }
            return synchronized(lock) {
                if (active !== attempt) return false
                _state.value = MqttConnectionState.Connected(vehicleId)
                true
            }
        } catch (e: CancellationException) {
            replace(null, MqttConnectionState.Idle, expected = attempt)
            throw e
        } catch (e: Exception) {
            replace(null, MqttConnectionState.Failed(e.message ?: "云控连接失败"), expected = attempt)
            return false
        }
    }

    fun disconnect() = replace(null, MqttConnectionState.Idle)

    private fun replace(next: Connection?, state: MqttConnectionState, expected: Connection? = null) {
        val previous: Connection?
        val ack: PendingAck?
        synchronized(lock) {
            if (expected != null && active !== expected) return
            previous = active
            active = next
            ack = pending
            pending = null
            _status.value = MqttStatus()
            _lastMessageAt.value = 0L
            _state.value = state
        }
        previous?.client?.disconnect()
        ack?.result?.complete(MqttSendResult(false, "连接已断开"))
    }

    suspend fun send(vehicleId: String, command: CloudCommand): MqttSendResult {
        val connection = synchronized(lock) {
            active?.takeIf { it.vehicleId == vehicleId && _state.value is MqttConnectionState.Connected }
        } ?: return MqttSendResult(false, "目标车辆云端未连接")
        val target = connection.target
        val payload = MqttPayload.command(target.imei, command.wire).toByteArray(Charsets.UTF_8)
        val ack = if (command.needsAck) PendingAck(command) else null
        try {
            val published = withContext(Dispatchers.IO) {
                synchronized(lock) {
                    if (active !== connection || pending != null) return@withContext false
                    pending = ack
                }
                connection.client.publish(target.publishTopic, payload)
                true
            }
            if (!published) return MqttSendResult(false, "连接已变化或已有指令等待回执")
            if (ack == null) return MqttSendResult(true, "${command.label}指令已发送")
            return withTimeoutOrNull(ACK_TIMEOUT_MS) { ack.result.await() }
                ?: MqttSendResult(false, "${command.label}超时，未收到车辆回执")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return MqttSendResult(false, "发送失败：${e.message ?: e.javaClass.simpleName}")
        } finally {
            synchronized(lock) { if (pending === ack) pending = null }
        }
    }

    private fun handleMessage(source: Connection, bytes: ByteArray) {
        val fresh = MqttPayload.parse(String(bytes, Charsets.UTF_8)) ?: return
        val ack = synchronized(lock) {
            if (active !== source) return
            _status.value = _status.value.mergedWith(fresh)
            _lastMessageAt.value = System.currentTimeMillis()
            pending ?: return
        }
        val error = ack.command.errorCodeOf(fresh)
        val result = when {
            error != null -> MqttSendResult(false, "车辆返回错误码 $error", fresh)
            ack.command.successOf(fresh) == true -> MqttSendResult(true, "${ack.command.label}成功", fresh)
            else -> return
        }
        synchronized(lock) {
            if (active !== source || pending !== ack) return
            pending = null
        }
        ack.result.complete(result)
    }

    private companion object {
        const val ACK_TIMEOUT_MS = 15_000L
    }
}
