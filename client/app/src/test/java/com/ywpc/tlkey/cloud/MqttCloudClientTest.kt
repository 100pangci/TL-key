package com.ywpc.tlkey.cloud

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/** 仅在回环地址上模拟 MQTT 握手，不访问真实服务。 */
class MqttCloudClientTest {
    private fun listener() = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 3000 }

    private fun ServerSocket.target() = MqttEndpoint(
        host = "tcp://127.0.0.1:$localPort", username = "test", password = "test", clientId = "test",
        imei = "demo", subscribeTopics = listOf("updates"), publishTopic = "outgoing", tls = false,
    )

    private fun Socket.receive(header: Int) {
        soTimeout = 3000
        val input = getInputStream()
        assertEquals(header, input.read())
        val length = input.read()
        require(length in 0..127)
        assertEquals(length, input.readNBytes(length).size)
    }

    private fun Socket.handshake(accepted: Boolean = true) {
        receive(0x10)
        getOutputStream().write(byteArrayOf(0x20, 2, 0, 0))
        receive(0x82)
        getOutputStream().write(byteArrayOf(0x90.toByte(), 3, 0, 1, if (accepted) 0 else -128))
    }

    private fun Socket.publish(topic: String, message: String) {
        val payload = byteArrayOf(0, topic.length.toByte()) + topic.toByteArray() + message.toByteArray()
        require(payload.size < 128)
        getOutputStream().write(byteArrayOf(0x30, payload.size.toByte()) + payload)
    }

    @Test fun onlyMatchingStatusCanCompletePendingCommand() = runBlocking {
        listener().use { server ->
            val client = MqttCloudClient()
            val attempt = async(start = CoroutineStart.UNDISPATCHED) { client.connect("A", server.target()) }
            server.accept().use { peer ->
                peer.handshake()
                assertTrue(withTimeout(3000) { attempt.await() })
                val result = async(start = CoroutineStart.UNDISPATCHED) { client.send("A", CloudCommand.POWER_OFF) }
                peer.receive(0x30)
                peer.publish("unrelated", """{"ACC":0,"seq":1}""")
                peer.publish("updates", """{"ACC":null,"seq":2}""")
                peer.publish("updates", """{"ACC":2,"seq":3}""")
                peer.publish("updates", """{"ACC":0,"seq":4}""")
                val response = withTimeout(3000) { result.await() }
                assertTrue(response.ok)
                assertEquals(4, response.status?.seq)
                client.disconnect()
            }
        }
    }

    @Test fun cancellationClosesSocketDuringHandshake() = runBlocking {
        listener().use { server ->
            val client = MqttCloudClient()
            val attempt = async(start = CoroutineStart.UNDISPATCHED) { client.connect("A", server.target()) }
            server.accept().use { peer ->
                peer.receive(0x10)
                attempt.cancelAndJoin()
                assertEquals(-1, peer.getInputStream().read())
                assertEquals(MqttConnectionState.Idle, client.state.value)
            }
        }
    }

    @Test fun replacementClosesOldSocketAndRejectsOtherVehicle() = runBlocking {
        listener().use { server ->
            val client = MqttCloudClient()
            val old = async(start = CoroutineStart.UNDISPATCHED) { client.connect("A", server.target()) }
            server.accept().use { first ->
                first.receive(0x10)
                val next = async(start = CoroutineStart.UNDISPATCHED) { client.connect("B", server.target()) }
                server.accept().use { second ->
                    second.handshake()
                    assertTrue(withTimeout(3000) { next.await() })
                    assertFalse(withTimeout(3000) { old.await() })
                    assertEquals(-1, first.getInputStream().read())
                    assertEquals(MqttConnectionState.Connected("B"), client.state.value)
                    assertFalse(client.send("A", CloudCommand.REFRESH).ok)
                    assertTrue(client.send("B", CloudCommand.REFRESH).ok)
                    second.receive(0x30)
                    client.disconnect()
                    assertEquals(-1, second.getInputStream().read())
                }
            }
        }
    }

    @Test fun refusedSubscriptionDoesNotBecomeConnected() = runBlocking {
        listener().use { server ->
            val client = MqttCloudClient()
            val attempt = async(start = CoroutineStart.UNDISPATCHED) { client.connect("A", server.target()) }
            server.accept().use { peer ->
                peer.handshake(accepted = false)
                assertFalse(withTimeout(3000) { attempt.await() })
                assertTrue(client.state.value is MqttConnectionState.Failed)
                assertEquals(-1, peer.getInputStream().read())
            }
        }
    }
}
