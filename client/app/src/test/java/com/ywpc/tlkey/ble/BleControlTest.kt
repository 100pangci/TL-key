package com.ywpc.tlkey.ble

import android.bluetooth.BluetoothGattCharacteristic as Characteristic
import com.ywpc.tlkey.control.ControlResult
import com.ywpc.tlkey.control.ControlTrace
import com.ywpc.tlkey.control.LinkState
import com.ywpc.tlkey.control.VehicleLinkState
import com.ywpc.tlkey.control.userMessage
import com.ywpc.tlkey.protocol.ControlAction
import com.ywpc.tlkey.protocol.QgjFrame
import com.ywpc.tlkey.protocol.QgjVariant
import org.junit.Assert.*
import org.junit.Test

class BleControlTest {
    @Test fun qgjNormalResponseRequiresBothVariantAndId() {
        val frame = QgjFrame(QgjVariant.V2, 102, byteArrayOf(1))
        assertFalse(frame.matches(QgjVariant.V2, 101))
        assertFalse(frame.matches(QgjVariant.GPS, 102))
        assertTrue(frame.matches(QgjVariant.V2, 102))
    }

    @Test fun unnumberedErrorsAreLimitedToTheSameVariant() {
        val failure = QgjFrame(QgjVariant.GPS, -1, byteArrayOf(), -3)
        assertTrue(failure.matches(QgjVariant.GPS, 101))
        assertFalse(failure.matches(QgjVariant.V2, 101))
        assertFalse(failure.copy(errorCode = null).matches(QgjVariant.GPS, 101))
        assertTrue(failure.copy(variant = QgjVariant.V1, commandId = 0xF001).matches(QgjVariant.V1, 101))
    }

    @Test fun writeTypeRespectsDeclaredProperties() {
        assertEquals(Characteristic.WRITE_TYPE_NO_RESPONSE, writeTypeFor(Characteristic.PROPERTY_WRITE_NO_RESPONSE))
        assertEquals(Characteristic.WRITE_TYPE_DEFAULT, writeTypeFor(Characteristic.PROPERTY_WRITE))
        assertEquals(Characteristic.WRITE_TYPE_DEFAULT,
            writeTypeFor(Characteristic.PROPERTY_WRITE or Characteristic.PROPERTY_WRITE_NO_RESPONSE))
        assertThrows(BleException.ServiceNotFound::class.java) { writeTypeFor(Characteristic.PROPERTY_READ) }
    }

    @Test fun unconfirmedWriteDoesNotClaimSuccess() {
        val action = ControlAction.LOCK
        val result = ControlResult.Sent(action, ControlTrace(action))
        assertTrue(result.userMessage().contains("未确认"))
        assertFalse(result.userMessage().contains("成功"))
    }

    @Test fun readyStateDoesNotFollowUnrelatedHomePage() {
        val connected = VehicleLinkState("B", LinkState.READY)
        assertEquals(LinkState.IDLE, connected.forVehicle("A"))
        assertEquals(LinkState.IDLE, connected.forVehicle(null))
        assertEquals(LinkState.READY, connected.forVehicle("B"))
    }
}
