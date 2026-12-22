package com.ywpc.tlkey.shortcut

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.ywpc.tlkey.App
import com.ywpc.tlkey.R
import com.ywpc.tlkey.cloud.CloudCommand
import com.ywpc.tlkey.cloud.MqttCloudClient
import com.ywpc.tlkey.cloud.MqttEndpointResult
import com.ywpc.tlkey.cloud.MqttEndpoints
import com.ywpc.tlkey.control.userMessage
import com.ywpc.tlkey.protocol.ControlAction
import com.ywpc.tlkey.ui.MainActivity
import kotlinx.coroutines.launch

/**
 * 桌面快捷方式入口：不进入主界面，直接执行固定车辆的动作。
 * 固定图标验证令牌。旧静态图标不携带令牌，必须确认车辆和动作。
 */
class VehicleShortcutActivity : AppCompatActivity() {

    private lateinit var app: App

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as App
        if (savedInstanceState != null) {
            finish()
            return
        }
        if (getSystemService(KeyguardManager::class.java).isDeviceLocked) {
            showMessage("请先解锁手机")
            return
        }
        if (!app.loginManager.hasSession()) {
            openMain()
            return
        }

        if (intent?.action == VehicleShortcuts.ACTION_EXECUTE) {
            val target = VehicleShortcuts.resolve(this, intent)
            if (target == null) {
                showMessage("快捷方式已失效，请重新添加")
                return
            }
            when (target.channel) {
                VehicleShortcuts.Channel.BLE -> {
                    val vehicle = app.vehicleRepository.find(target.vehicleId)
                    val action = VehicleShortcuts.resolveAction(target.channel, target.action)
                    if (vehicle == null || action == null || !vehicle.hasBleCredentials) {
                        showMessage("目标车辆或蓝牙凭据不存在，请重新添加快捷方式")
                        return
                    }
                    if (!hasConnectPermission()) {
                        showMessage("请先打开 TL Key 并授权蓝牙后重试")
                        openMain()
                        return
                    }
                    lifecycleScope.launch {
                        val result = app.controller.control(action, vehicle.id)
                        showMessage(result.userMessage())
                    }
                }
                VehicleShortcuts.Channel.CLOUD -> {
                    val vehicle = app.vehicleRepository.find(target.vehicleId)
                    val command = VehicleShortcuts.resolveCloudAction(target.channel, target.action)
                    if (vehicle == null || command == null) {
                        showMessage("目标车辆或云控动作不存在，请重新添加快捷方式")
                        return
                    }
                    executeCloud(vehicle.id, command)
                }
            }
            return
        }

        // 旧版静态图标没有车辆令牌，确认时仍须核对用户看到的车辆。
        val action = when (intent?.action) {
            ACTION_UNLOCK -> ControlAction.UNLOCK
            ACTION_LOCK -> ControlAction.LOCK
            else -> null
        }
        if (action == null) {
            finish()
            return
        }
        if (!hasConnectPermission()) {
            showMessage("请先打开 TL Key 并授权蓝牙后重试")
            openMain()
            return
        }
        val vehicle = app.controller.cachedVehicle() ?: return openMain()
        val label = vehicle.name.ifBlank { vehicle.carType }.ifBlank { getString(R.string.car_unknown) }
        val verb = VehicleShortcuts.actionLabel(VehicleShortcuts.Channel.BLE, action.name)
        MaterialAlertDialogBuilder(this)
            .setTitle("确认$verb？")
            .setMessage("车辆：$label")
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .setPositiveButton(verb) { _, _ ->
                if (getSystemService(KeyguardManager::class.java).isDeviceLocked ||
                    !app.loginManager.hasSession() || !hasConnectPermission() ||
                    app.controller.activeVehicleId() != vehicle.id
                ) {
                    showMessage("车辆或授权状态已变化，请重试")
                } else {
                    lifecycleScope.launch { showMessage(app.controller.control(action, vehicle.id).userMessage()) }
                }
            }
            .show()
    }

    private fun executeCloud(vehicleId: String, command: CloudCommand) {
        val vehicle = app.vehicleRepository.find(vehicleId)
        if (vehicle == null) {
            showMessage("目标车辆不存在，请重新添加快捷方式")
            return
        }
        val uid = vehicle.userId.takeIf(String::isNotBlank)
            ?: app.authRepository.currentUid().orEmpty()
        val endpointResult = MqttEndpoints.resolve(vehicle, uid)
        if (endpointResult !is MqttEndpointResult.Ready) {
            showMessage("该车云控信息不完整，请在应用中刷新车辆信息")
            return
        }
        val client = MqttCloudClient()
        lifecycleScope.launch {
            val result = try {
                if (!client.connect(vehicleId, endpointResult.endpoint)) {
                    showMessage("连接车辆云端失败")
                    return@launch
                }
                if (getSystemService(KeyguardManager::class.java).isDeviceLocked ||
                    VehicleShortcuts.resolve(this@VehicleShortcutActivity, intent)?.vehicleId != vehicleId ||
                    app.vehicleRepository.find(vehicleId) != vehicle
                ) {
                    showMessage("车辆或授权状态已变化，请重试")
                    return@launch
                }
                client.send(vehicleId, command)
            } finally {
                client.disconnect()
            }
            showMessage(result.message)
        }
    }

    private fun showMessage(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun openMain() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    private fun hasConnectPermission(): Boolean = Build.VERSION.SDK_INT < 31 ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    companion object {
        const val ACTION_UNLOCK = "com.ywpc.tlkey.action.UNLOCK"
        const val ACTION_LOCK = "com.ywpc.tlkey.action.LOCK"
    }
}
