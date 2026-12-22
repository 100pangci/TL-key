package com.ywpc.tlkey.control

import com.ywpc.tlkey.protocol.ControlAction

sealed interface ControlResult {

    val trace: ControlTrace

    data class Success(
        val action: ControlAction,
        override val trace: ControlTrace,
    ) : ControlResult

    data class Sent(val action: ControlAction, override val trace: ControlTrace) : ControlResult

    data class BluetoothDisabled(override val trace: ControlTrace) : ControlResult
    data class PermissionDenied(override val trace: ControlTrace) : ControlResult
    data class DeviceNotFound(override val trace: ControlTrace) : ControlResult
    data class ConnectTimeout(override val trace: ControlTrace) : ControlResult
    data class GattError(override val trace: ControlTrace, val status: Int) : ControlResult
    data class ServiceNotFound(override val trace: ControlTrace) : ControlResult
    data class AuthFailed(
        override val trace: ControlTrace,
        val message: String,
    ) : ControlResult

    data class CommandRejected(
        override val trace: ControlTrace,
        val message: String,
    ) : ControlResult

    data class CommandTimeout(override val trace: ControlTrace) : ControlResult
    data class TokenExpired(override val trace: ControlTrace) : ControlResult
    data class NetworkError(
        override val trace: ControlTrace,
        val message: String,
    ) : ControlResult

    data class Unknown(
        override val trace: ControlTrace,
        val message: String,
    ) : ControlResult
}

val ControlResult.wasSent: Boolean
    get() = this is ControlResult.Success || this is ControlResult.Sent

fun ControlResult.userMessage(): String = when (this) {
    is ControlResult.Success -> "${action.displayName()}成功"
    is ControlResult.Sent -> "${action.displayName()}指令已发送，车辆未确认"
    is ControlResult.BluetoothDisabled -> "蓝牙未开启"
    is ControlResult.PermissionDenied -> "缺少蓝牙权限"
    is ControlResult.DeviceNotFound -> "未找到车辆"
    is ControlResult.ConnectTimeout -> "连接车辆超时"
    is ControlResult.GattError -> "蓝牙通信错误（$status）"
    is ControlResult.ServiceNotFound -> "车辆蓝牙服务不匹配"
    is ControlResult.AuthFailed -> message
    is ControlResult.CommandRejected -> "车辆拒绝执行：$message"
    is ControlResult.CommandTimeout -> "车辆响应超时"
    is ControlResult.TokenExpired -> "登录已失效，请重新登录"
    is ControlResult.NetworkError -> "网络错误：$message"
    is ControlResult.Unknown -> message
}

fun ControlAction.displayName(): String = when (this) {
    ControlAction.UNLOCK -> "开锁"
    ControlAction.LOCK -> "上锁"
    ControlAction.POWER_ON -> "上电"
    ControlAction.POWER_OFF -> "断电"
    ControlAction.FIND -> "寻车"
    ControlAction.SEAT -> "座桶"
}
