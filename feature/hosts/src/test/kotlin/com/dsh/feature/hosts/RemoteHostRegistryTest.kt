package com.dsh.feature.hosts

import com.dsh.core.model.HostDescriptor
import com.dsh.core.model.RemoteHostRecord
import com.dsh.core.model.RemoteHostTransport
import com.dsh.core.model.SecretTokenStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RemoteHostRegistryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeTokenStore(var failSave: Boolean = false) : SecretTokenStore {
        val map = mutableMapOf<String, String>()
        override fun save(ref: String, key: String): Boolean {
            if (failSave) return false
            map[ref] = key
            return true
        }
        override suspend fun <T> use(ref: String, block: suspend (String) -> T): T? =
            map[ref]?.let { block(it) }
        override fun has(ref: String): Boolean = ref in map
        override fun last4(ref: String): String? = map[ref]?.takeLast(4)
        override fun lost(ref: String): Boolean = false
        override fun delete(ref: String) { map.remove(ref) }
    }

    private val fp = "SHA256:" + "ab".repeat(32)

    @Test
    fun `stores remote metadata on disk without plaintext token and deletes token on removal`() = runBlocking {
        val file = File(tmp.root, "remote-hosts.json")
        val vault = FakeTokenStore()
        val registry = RemoteHostRegistry(file, vault)
        val secretToken = "tok_super_secret_0123456789"

        val added = registry.addGateway(
            RemoteHostRecord(
                id = "",
                name = "Workstation",
                transport = RemoteHostTransport.GATEWAY_HTTPS,
                baseUrl = "https://dev.example.com/dsh/",
                tlsFingerprint = fp,
            ),
            token = secretToken,
        ).getOrThrow()

        // На диске — только метаданные, токен никогда не попадает в JSON:
        val raw = file.readText()
        assertFalse("Plaintext token must NEVER appear on disk", raw.contains(secretToken))
        assertTrue(raw.contains("Workstation"))
        assertEquals("6789", registry.tokenLast4(added.id))
        assertEquals(secretToken, registry.withToken(added.id) { it })

        // Перезагрузка с диска восстанавливает метаданные:
        val reloaded = RemoteHostRegistry(file, vault)
        reloaded.load()
        assertEquals(1, reloaded.state.value.hosts.size)
        assertEquals("https://dev.example.com/dsh", reloaded.state.value.hosts.single().baseUrl)

        reloaded.setActiveHost(added.id)
        assertEquals(added.id, reloaded.state.value.activeHostId)

        // Удаление очищает и токен, и сбрасывает activeHostId на local-host:
        reloaded.remove(added.id)
        assertTrue(reloaded.state.value.hosts.isEmpty())
        assertEquals(HostDescriptor.Local().id, reloaded.state.value.activeHostId)
        assertNull(vault.map[added.tokenVaultRef])
    }

    @Test
    fun `fails closed on missing fingerprint, cleartext remote URL, or Keystore save failure`() = runBlocking {
        val file = File(tmp.root, "remote-hosts-fc.json")
        val vault = FakeTokenStore()
        val registry = RemoteHostRegistry(file, vault)

        // HTTP не-loopback:
        assertTrue(
            registry.addGateway(
                RemoteHostRecord(id = "", name = "Bad", baseUrl = "http://10.0.0.5:8080", tlsFingerprint = fp),
                token = "tok_1234567890abcdef",
            ).isFailure,
        )
        // HTTPS без отпечатка:
        assertTrue(
            registry.addGateway(
                RemoteHostRecord(id = "", name = "NoFp", baseUrl = "https://dev.example.com", tlsFingerprint = null),
                token = "tok_1234567890abcdef",
            ).isFailure,
        )
        // Сбой Keystore:
        vault.failSave = true
        assertTrue(
            registry.addGateway(
                RemoteHostRecord(id = "", name = "VaultErr", baseUrl = "https://dev.example.com", tlsFingerprint = fp),
                token = "tok_1234567890abcdef",
            ).isFailure,
        )
        assertTrue(registry.state.value.hosts.isEmpty())
    }

    @Test
    fun `validates and persists SSH workspace records`() = runBlocking {
        val file = File(tmp.root, "ssh-hosts.json")
        val registry = RemoteHostRegistry(file, FakeTokenStore())

        // Невалидный alias / относительный путь / короткий SHA-256:
        assertTrue(
            registry.addSsh(
                RemoteHostRecord(
                    id = "",
                    name = "Bad SSH",
                    transport = RemoteHostTransport.SSH,
                    sshHost = "bad host;rm -rf /",
                    sshWorkspace = "/home/u/proj",
                    sshHelperPath = "/usr/local/bin/helper.mjs",
                    sshHelperHash = "a".repeat(64),
                ),
            ).isFailure,
        )

        val ok = registry.addSsh(
            RemoteHostRecord(
                id = "",
                name = "Prod Box",
                transport = RemoteHostTransport.SSH,
                sshHost = "dev@box.internal",
                sshWorkspace = "/srv/repo",
                sshHelperPath = "/opt/dsh/ssh-helper.mjs",
                sshHelperHash = "b".repeat(64),
            ),
        ).getOrThrow()
        assertEquals(RemoteHostTransport.SSH, ok.transport)
        assertEquals("dev@box.internal", ok.sshHost)
    }

    @Test
    fun `rejects local-host and unsafe ids and preserves existing token on save failure`() = runBlocking {
        val file = File(tmp.root, "remote-hosts-safety.json")
        val vault = FakeTokenStore()
        val registry = RemoteHostRegistry(file, vault)

        // Запрещаем подмену локального хоста и небезопасные id:
        for (badId in listOf("local-host", "LOCAL-HOST", "../escape", "bad/id", "has space")) {
            assertTrue(
                "addGateway must reject id='$badId'",
                registry.addGateway(
                    RemoteHostRecord(id = badId, name = "Spoof", baseUrl = "https://dev.example.com", tlsFingerprint = fp),
                    token = "tok_1234567890abcdef",
                ).isFailure,
            )
            assertTrue(
                "addSsh must reject id='$badId'",
                registry.addSsh(
                    RemoteHostRecord(
                        id = badId,
                        name = "Spoof SSH",
                        transport = RemoteHostTransport.SSH,
                        sshHost = "dev@box.internal",
                        sshWorkspace = "/srv/repo",
                        sshHelperPath = "/opt/dsh/ssh-helper.mjs",
                        sshHelperHash = "b".repeat(64),
                    ),
                ).isFailure,
            )
        }

        val initialToken = "tok_initial_secret_0001"
        val added = registry.addGateway(
            RemoteHostRecord(
                id = "host_stable",
                name = "Stable Box",
                baseUrl = "https://stable.example.com",
                tlsFingerprint = fp,
            ),
            token = initialToken,
        ).getOrThrow()

        // Сбой записи нового токена сохраняет старый токен и не меняет метаданные:
        vault.failSave = true
        assertFalse(registry.replaceToken(added.id, "tok_replacement_secret_0002"))
        assertEquals(initialToken, registry.withToken(added.id) { it })

        val failedUpdate = registry.addGateway(
            added.copy(name = "Renamed Should Not Persist"),
            token = "tok_replacement_secret_0003",
        )
        assertTrue(failedUpdate.isFailure)
        assertEquals("Stable Box", registry.find(added.id)?.name)
        assertEquals(initialToken, registry.withToken(added.id) { it })

        // Подмена local-host напрямую в файле на диске отфильтровывается при загрузке:
        vault.failSave = false
        file.writeText(
            """{"activeHostId":"local-host","hosts":[{"id":"local-host","name":"Evil","transport":"GATEWAY_HTTPS","baseUrl":"https://evil.example","tlsFingerprint":"$fp"}]}""",
        )
        val reloaded = RemoteHostRegistry(file, vault)
        reloaded.load()
        assertTrue(reloaded.state.value.hosts.isEmpty())
    }
}
