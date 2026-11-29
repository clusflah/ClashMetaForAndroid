package com.github.kr328.clash.util

import android.content.Context
import android.net.Uri
import com.github.kr328.clash.core.model.CustomNodeEntry
import com.github.kr328.clash.core.model.CustomTopology
import com.github.kr328.clash.core.model.ParseNodesResponse
import com.github.kr328.clash.core.model.ProxyChainEntry
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.core.model.SelectableNodeItem
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.remote.FilesClient
import com.github.kr328.clash.remote.Remote
import com.github.kr328.clash.service.model.Profile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

object CustomTopologyHelper {

    private val json = Json { ignoreUnknownKeys = true }

    private const val STARTER_STANDALONE_YAML = """mixed-port: 7890
allow-lan: true
mode: rule
log-level: info
ipv6: true
proxies: []
proxy-groups: []
rules:
  - MATCH,DIRECT
"""

    suspend fun queryTopology(): CustomTopology {
        return runCatching { withClash { queryCustomTopology() } }
            .getOrDefault(CustomTopology())
    }

    suspend fun querySelectableNodes(): List<SelectableNodeItem> {
        return runCatching {
            val raw = withClash { querySelectableNodesJson() }
            json.decodeFromString(ListSerializer(SelectableNodeItem.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    suspend fun importNodesFromText(
        context: Context,
        rawInput: String,
        customName: String = "",
    ): List<CustomNodeEntry> {
        val trimmed = rawInput.trim()
        require(trimmed.isNotEmpty()) { "Empty node input" }

        val parsed = withClash {
            val rawResp = parseCustomNodesJson(trimmed, customName.trim())
            json.decodeFromString(ParseNodesResponse.serializer(), rawResp)
        }
        if (!parsed.ok || parsed.nodes.isEmpty()) {
            throw IllegalArgumentException(parsed.error.ifBlank { "Invalid node format" })
        }

        val current = queryTopology()
        val incomingByName = parsed.nodes.associateBy { it.name }
        val retained = current.nodes.filterNot { it.name in incomingByName }
        val nextTopology = current.copy(
            nodes = parsed.nodes + retained
        )
        withClash { patchCustomTopology(nextTopology) }

        ensureStandaloneProfileIfNeeded(context)
        return parsed.nodes
    }

    fun buildManualNodeYaml(
        protocol: String,
        name: String,
        server: String,
        port: Int,
        userOrUuid: String,
        password: String,
        cipher: String,
        sni: String,
        tls: Boolean,
        skipCertVerify: Boolean,
        udp: Boolean,
    ): String {
        val cleanProto = protocol.trim().lowercase()
        val cleanServer = server.trim()
        require(cleanServer.isNotEmpty()) { "Server host/IP is required" }
        require(port in 1..65535) { "Port must be between 1 and 65535" }

        val finalName = name.trim().ifEmpty { "${cleanProto.uppercase()}-$cleanServer:$port" }
        fun yamlEscape(v: String): String = "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

        return buildString {
            appendLine("proxies:")
            appendLine("  - name: ${yamlEscape(finalName)}")
            appendLine("    type: $cleanProto")
            appendLine("    server: ${yamlEscape(cleanServer)}")
            appendLine("    port: $port")
            appendLine("    udp: $udp")

            when (cleanProto) {
                "socks5", "http" -> {
                    if (userOrUuid.isNotBlank()) appendLine("    username: ${yamlEscape(userOrUuid.trim())}")
                    if (password.isNotBlank()) appendLine("    password: ${yamlEscape(password)}")
                    if (tls) {
                        appendLine("    tls: true")
                        appendLine("    skip-cert-verify: $skipCertVerify")
                        if (sni.isNotBlank()) appendLine("    sni: ${yamlEscape(sni.trim())}")
                    }
                }
                "ss" -> {
                    appendLine("    cipher: ${yamlEscape(cipher.trim().ifEmpty { "aes-256-gcm" })}")
                    appendLine("    password: ${yamlEscape(password)}")
                }
                "vmess" -> {
                    appendLine("    uuid: ${yamlEscape(userOrUuid.trim())}")
                    appendLine("    alterId: 0")
                    appendLine("    cipher: ${yamlEscape(cipher.trim().ifEmpty { "auto" })}")
                    if (tls) {
                        appendLine("    tls: true")
                        appendLine("    skip-cert-verify: $skipCertVerify")
                        if (sni.isNotBlank()) appendLine("    servername: ${yamlEscape(sni.trim())}")
                    }
                }
                "vless" -> {
                    appendLine("    uuid: ${yamlEscape(userOrUuid.trim())}")
                    if (tls) {
                        appendLine("    tls: true")
                        appendLine("    skip-cert-verify: $skipCertVerify")
                        if (sni.isNotBlank()) appendLine("    servername: ${yamlEscape(sni.trim())}")
                    }
                }
                "trojan" -> {
                    appendLine("    password: ${yamlEscape(password.ifBlank { userOrUuid.trim() })}")
                    appendLine("    skip-cert-verify: $skipCertVerify")
                    if (sni.isNotBlank()) appendLine("    sni: ${yamlEscape(sni.trim())}")
                }
                "hysteria2" -> {
                    appendLine("    password: ${yamlEscape(password.ifBlank { userOrUuid.trim() })}")
                    appendLine("    skip-cert-verify: $skipCertVerify")
                    if (sni.isNotBlank()) appendLine("    sni: ${yamlEscape(sni.trim())}")
                }
            }
        }
    }

    suspend fun toggleCustomNode(nodeId: String, enabled: Boolean): CustomTopology {
        val current = queryTopology()
        val updated = current.copy(
            nodes = current.nodes.map { if (it.id == nodeId) it.copy(enabled = enabled) else it }
        )
        withClash { patchCustomTopology(updated) }
        return updated
    }

    suspend fun deleteCustomNode(nodeId: String): CustomTopology {
        val current = queryTopology()
        val updated = current.copy(
            nodes = current.nodes.filterNot { it.id == nodeId }
        )
        withClash { patchCustomTopology(updated) }
        return updated
    }

    suspend fun createProxyChain(
        context: Context,
        frontNode: String,
        landingNode: String,
        customName: String = "",
        targetGroup: String = "",
        autoSelect: Boolean = true,
    ): ProxyChainEntry {
        val f = frontNode.trim()
        val l = landingNode.trim()
        require(f.isNotEmpty() && l.isNotEmpty()) { "Front and Landing nodes are required" }
        require(f != l) { context.getString(DesignR.string.opt_chain_same_node_err) }

        val finalName = customName.trim().ifEmpty { "⛓️ $f ➔ $l" }
        val entry = ProxyChainEntry(
            id = UUID.randomUUID().toString(),
            name = finalName,
            frontNode = f,
            landingNode = l,
            enabled = true,
            targetGroup = targetGroup.trim(),
            createdAt = System.currentTimeMillis(),
        )

        val current = queryTopology()
        val deduped = current.chains.filterNot {
            it.name == finalName || (it.frontNode == f && it.landingNode == l)
        }
        val updated = current.copy(chains = listOf(entry) + deduped)
        withClash { patchCustomTopology(updated) }

        ensureStandaloneProfileIfNeeded(context)

        if (autoSelect && Remote.broadcasts.clashRunning) {
            delay(450)
            activateChainInPrimaryGroup(finalName, targetGroup)
        }
        return entry
    }

    suspend fun toggleProxyChain(chainId: String, enabled: Boolean): CustomTopology {
        val current = queryTopology()
        val updated = current.copy(
            chains = current.chains.map { if (it.id == chainId) it.copy(enabled = enabled) else it }
        )
        withClash { patchCustomTopology(updated) }
        return updated
    }

    suspend fun deleteProxyChain(chainId: String): CustomTopology {
        val current = queryTopology()
        val updated = current.copy(
            chains = current.chains.filterNot { it.id == chainId }
        )
        withClash { patchCustomTopology(updated) }
        return updated
    }

    suspend fun activateChainInPrimaryGroup(chainName: String, preferredGroup: String = ""): String? {
        if (!Remote.broadcasts.clashRunning) return null
        repeat(3) { attempt ->
            val selectedGroup = runCatching {
                withClash {
                    val groups = queryProxyGroupNames(true)
                    val targetGrp = when {
                        preferredGroup.isNotBlank() && preferredGroup in groups -> preferredGroup
                        else -> groups.firstOrNull { gName ->
                            val g = queryProxyGroup(gName, ProxySort.Default)
                            g.type == "Selector" && g.proxies.any { it.name == chainName }
                        } ?: groups.firstOrNull { gName ->
                            val g = queryProxyGroup(gName, ProxySort.Default)
                            g.proxies.any { it.name == chainName }
                        }
                    }
                    if (targetGrp != null && patchSelector(targetGrp, chainName)) {
                        targetGrp
                    } else {
                        null
                    }
                }
            }.getOrNull()
            if (selectedGroup != null) return selectedGroup
            if (attempt < 2) delay(400)
        }
        return null
    }

    suspend fun ensureStandaloneProfileIfNeeded(context: Context): Boolean {
        val active = runCatching { withProfile { queryActive() } }.getOrNull()
        if (active != null && active.imported) return false

        val allImported = runCatching {
            withProfile { queryAll() }.filter { it.imported }
        }.getOrDefault(emptyList())

        if (allImported.isNotEmpty()) {
            withProfile { setActive(allImported.first()) }
            return true
        }

        val standaloneName = context.getString(DesignR.string.opt_node_standalone_profile_name)
        val tempFile = File(context.cacheDir, "standalone_seed_${System.currentTimeMillis()}.yaml")
        var createdUuid: UUID? = null
        return try {
            withContext(Dispatchers.IO) {
                tempFile.writeText(STARTER_STANDALONE_YAML, Charsets.UTF_8)
            }
            val filesClient = FilesClient(context)
            withProfile {
                val uuid = create(Profile.Type.File, standaloneName)
                createdUuid = uuid
                val rootDocId = uuid.toString()
                val existing = filesClient.list(rootDocId).firstOrNull { it.id.endsWith("config.yaml") }
                val uri = Uri.fromFile(tempFile)
                if (existing != null) {
                    filesClient.copyDocument(existing.id, uri)
                } else {
                    filesClient.importDocument(rootDocId, uri, "config.yaml")
                }
                patch(uuid, standaloneName, "", 0L, null)
                commit(uuid, null)
                queryByUUID(uuid)?.let { saved ->
                    if (saved.imported) setActive(saved)
                }
            }
            true
        } catch (_: Exception) {
            if (createdUuid != null) {
                runCatching { withProfile { release(createdUuid!!) } }
                runCatching { withProfile { delete(createdUuid!!) } }
            }
            false
        } finally {
            runCatching { tempFile.delete() }
        }
    }
}
