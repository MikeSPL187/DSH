package com.dsh.feature.hosts

import com.dsh.core.model.HostDescriptor
import com.dsh.core.model.RemoteHostRecord
import com.dsh.core.model.SecretTokenStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Регрессионные тесты Wave 6.5.5 для RemoteHostRegistry (DSH-105, DSH-107, DSH-108). */
class RemoteHostRegistryWave65Test {

    @get:Rule
    val tmp = TemporaryFolder()

    private class MemoryTokenStore : SecretTokenStore {
        val map = mutableMapOf<String, String>()
        override fun save(ref: String, key: String): Boolean {
            map[ref] = key
            return true
        }
        override suspend fun <T> use(ref: String, block: suspend (String) -> T): T? = map[ref]?.let { block(it) }
        override fun has(ref: String): Boolean = ref in map
        override fun last4(ref: String): String? = map[ref]?.takeLast(4)
        override fun lost(ref: String): Boolean = false
        override fun delete(ref: String) { map.remove(ref) }
    }

    private val fp = "SHA256:" + "cd".repeat(32)

    @Test
    fun `corrupt registry creates backup and blocks overwrite (DSH-108)`() = runBlocking {
        val file = File(tmp.root, "remote-hosts.json")
        file.writeText("{ broken json")
        val vault = MemoryTokenStore()
        val registry = RemoteHostRegistry(file, vault)

        val snap = registry.load()
        assertTrue(snap.hosts.isEmpty())
        assertTrue("Registry must flag corruption", registry.isCorrupted)
        assertNotNull("Corrupt backup must be created", registry.lastCorruptBackup)
        assertTrue(registry.lastCorruptBackup!!.isFile)
        assertEquals("{ broken json", registry.lastCorruptBackup!!.readText())

        // Перезапись заблокирована до явного сброса:
        assertFalse(registry.setActiveHost(HostDescriptor.Local().id))
        assertEquals("{ broken json", file.readText())
    }

    @Test
    fun `setActiveHost and remove do not mutate state or delete token on write failure (DSH-105, DSH-107)`() = runBlocking {
        val dir = File(tmp.root, "regdir").apply { mkdirs() }
        val file = File(dir, "remote-hosts.json")
        val vault = MemoryTokenStore()
        val registry = RemoteHostRegistry(file, vault)

        val added = registry.addGateway(
            RemoteHostRecord(
                id = "host_alpha",
                name = "Alpha",
                baseUrl = "https://alpha.example.com",
                tlsFingerprint = fp,
            ),
            token = "tok_alpha_secret_0123456789",
        ).getOrThrow()

        // Подменяем файл на непустой каталог, чтобы renameTo(file) гарантированно провалился:
        assertTrue(file.delete())
        assertTrue(file.mkdir())
        File(file, "blocker").writeText("x")

        assertFalse(registry.setActiveHost(added.id))
        assertEquals(HostDescriptor.Local().id, registry.state.value.activeHostId)

        assertFalse(registry.remove(added.id))
        assertEquals(1, registry.state.value.hosts.size)
        assertTrue("Token must survive failed remove", vault.has(added.tokenVaultRef))
    }
}
