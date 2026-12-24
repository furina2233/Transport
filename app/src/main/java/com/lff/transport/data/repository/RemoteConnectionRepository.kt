package com.lff.transport.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.lff.transport.data.model.RemoteConnection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import java.util.UUID

private val Context.remoteConnectionsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "transport_remote_connections"
)

/**
 * 远程网络连接配置持久化仓库
 */
class RemoteConnectionRepository(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private object Keys {
        val CONNECTIONS_JSON = stringPreferencesKey("remote_connections_json")
    }

    val connectionsFlow: Flow<List<RemoteConnection>> = context.remoteConnectionsDataStore.data.map { prefs ->
        decodeList(prefs[Keys.CONNECTIONS_JSON])
    }

    suspend fun getSnapshot(): List<RemoteConnection> = connectionsFlow.first()

    suspend fun addConnection(connection: RemoteConnection): RemoteConnection {
        val created = connection.normalized().copy(
            id = connection.id.ifBlank { UUID.randomUUID().toString() }
        )
        context.remoteConnectionsDataStore.edit { prefs ->
            val current = decodeList(prefs[Keys.CONNECTIONS_JSON])
            prefs[Keys.CONNECTIONS_JSON] = json.encodeToString(current + created)
        }
        return created
    }

    suspend fun updateConnection(connection: RemoteConnection) {
        val updated = connection.normalized()
        context.remoteConnectionsDataStore.edit { prefs ->
            val current = decodeList(prefs[Keys.CONNECTIONS_JSON])
            val next = current.map { if (it.id == updated.id) updated else it }
            prefs[Keys.CONNECTIONS_JSON] = json.encodeToString(next)
        }
    }

    suspend fun renameConnection(id: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        context.remoteConnectionsDataStore.edit { prefs ->
            val current = decodeList(prefs[Keys.CONNECTIONS_JSON])
            val next = current.map { if (it.id == id) it.copy(name = clean) else it }
            prefs[Keys.CONNECTIONS_JSON] = json.encodeToString(next)
        }
    }

    suspend fun deleteConnection(id: String) {
        context.remoteConnectionsDataStore.edit { prefs ->
            val current = decodeList(prefs[Keys.CONNECTIONS_JSON])
            val next = current.filterNot { it.id == id }
            prefs[Keys.CONNECTIONS_JSON] = json.encodeToString(next)
        }
    }

    suspend fun setManuallyClosed(id: String, closed: Boolean) {
        context.remoteConnectionsDataStore.edit { prefs ->
            val current = decodeList(prefs[Keys.CONNECTIONS_JSON])
            val next = current.map { if (it.id == id) it.copy(manuallyClosed = closed) else it }
            prefs[Keys.CONNECTIONS_JSON] = json.encodeToString(next)
        }
    }

    private fun decodeList(raw: String?): List<RemoteConnection> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<RemoteConnection>>(raw).map { it.normalized() }
        }.getOrDefault(emptyList())
    }
}
