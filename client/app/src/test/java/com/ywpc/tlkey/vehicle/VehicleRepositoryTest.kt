package com.ywpc.tlkey.vehicle

import com.ywpc.tlkey.net.ApiException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class VehicleRepositoryTest {
    private class Memory : VehicleStorage {
        override var vehicleJson: String? = null
        override var vehiclesJson: String? = null
        override var activeVehicleId: String? = null
    }

    private val a = Vehicle.fromListItem(JSONObject("""{"carId":"A","isUsing":true}"""))
    private val b = Vehicle.fromListItem(JSONObject("""{"carId":"B","shareCarFlag":true}"""))
    private var list: suspend () -> List<Vehicle> = { listOf(a, b) }
    private var status: suspend () -> Vehicle = { a.copy(name = "refreshed") }
    private val removed = mutableListOf<Set<String>?>()
    private val repository = VehicleRepository(object : VehicleSource {
        override suspend fun carStatus(token: String) = status()
        override suspend fun userCarList(token: String) = list()
        override suspend fun changeUsingCar(token: String, carId: String) = error("unexpected switch")
    }, VehicleStore(Memory())) { removed.add(it) }

    @Test fun refreshPreservesLocalSelectionAndEnrichesOtherCar() = runBlocking {
        repository.refresh("test")
        repository.select("B")
        repository.refresh("test")
        assertEquals("B", repository.activeId())
        assertEquals("refreshed", repository.find("A")?.name)
        assertTrue(removed.isEmpty())
    }

    @Test fun validEmptyListRevokesAllAndDoesNotFetchStaleDetails() = runBlocking {
        repository.refresh("test")
        list = { parseVehicleList(JSONObject("""{"records":[],"total":0}""")) }
        status = { error("must not request details") }
        assertTrue(repository.refresh("test").isEmpty())
        assertNull(repository.activeId())
        assertEquals(setOf("A", "B"), removed.single())
    }

    @Test fun removedVehicleCannotReturnThroughDetails() = runBlocking {
        repository.refresh("test")
        list = { listOf(b) }
        repository.refresh("test")
        assertNull(repository.find("A"))
        assertEquals("B", repository.activeId())
        assertEquals(setOf("A"), removed.single())
    }

    @Test fun malformedAndIncompleteResponsesPreserveCache() = runBlocking {
        repository.refresh("test")
        for (data in listOf(null, JSONObject(), JSONArray("[{}]"), JSONObject("""{"list":[],"total":1}"""))) {
            list = { parseVehicleList(data) }
            assertTrue(runCatching { repository.refresh("test") }.exceptionOrNull() is ApiException)
            assertEquals(2, repository.cachedAll().size)
            assertTrue(removed.isEmpty())
        }
    }

    @Test fun logoutDiscardsInflightRefresh() = runBlocking {
        val waiting = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        list = { waiting.complete(Unit); resume.await(); listOf(a) }
        val job = launch { repository.refresh("test") }
        waiting.await()
        repository.clear()
        resume.complete(Unit)
        job.join()
        assertTrue(repository.cachedAll().isEmpty())
        assertNull(removed.single())
    }

    @Test fun bindingRequiresIdenticalNonEmptyVehicleIds() {
        requireSameVehicle("A", "A")
        assertThrows(BindException::class.java) { requireSameVehicle("B", "A") }
        assertThrows(BindException::class.java) { requireSameVehicle("", "") }
    }
}
