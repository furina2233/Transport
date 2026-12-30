package com.lff.transport.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.lff.transport.data.model.AppSettings
import com.lff.transport.data.model.FilenameEncoding
import com.lff.transport.data.model.NetworkMode
import com.lff.transport.data.model.RemoteMountMode
import com.lff.transport.data.model.RootMappingMode
import com.lff.transport.data.model.RootTransportProtocol
import com.lff.transport.data.model.RunMode
import com.lff.transport.data.model.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "transport_settings")

/**
 * 应用设置持久化仓库
 */
class SettingsRepository(private val context: Context) {

    private object Keys {
        val RUN_MODE = stringPreferencesKey("run_mode")
        val NETWORK_MODE = stringPreferencesKey("network_mode")
        val ROOT_MAPPING_MODE = stringPreferencesKey("root_mapping_mode")
        val FTP_PORT = intPreferencesKey("ftp_port")
        val READ_ONLY = booleanPreferencesKey("read_only")
        val ALLOW_ANONYMOUS = booleanPreferencesKey("allow_anonymous")
        val USERNAME = stringPreferencesKey("username")
        val PASSWORD = stringPreferencesKey("password")
        val FILENAME_ENCODING = stringPreferencesKey("filename_encoding")
        val KEEP_ALIVE_SCREEN_OFF = booleanPreferencesKey("keep_alive_screen_off")
        val AUTO_PAUSE_NO_HOTSPOT_CLIENTS = booleanPreferencesKey("auto_pause_no_hotspot_clients")
        val IDLE_TIMEOUT_MINUTES = intPreferencesKey("idle_timeout_minutes")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val SHOW_NOTIFICATION_ACTIONS = booleanPreferencesKey("show_notification_actions")
        val LOG_SAVE_TREE_URI = stringPreferencesKey("log_save_tree_uri")
        val LOG_SAVE_DISPLAY_PATH = stringPreferencesKey("log_save_display_path")
        val USE_SYSTEM_PICKER = booleanPreferencesKey("use_system_picker")
        val ALLOW_ALL_PARTITIONS = booleanPreferencesKey("allow_all_partitions")
        val SMB_SHARE_NAME = stringPreferencesKey("smb_share_name")
        val SMB_FORWARD_PORT_445 = booleanPreferencesKey("smb_forward_port_445")
        val USE_CUSTOM_SMB = booleanPreferencesKey("use_custom_smb")
        val CUSTOM_SMB_HASH = stringPreferencesKey("custom_smb_hash")
        val MDNS_HOST_NAME = stringPreferencesKey("mdns_host_name")
        val MDNS_PORT = intPreferencesKey("mdns_port")
        val MDNS_PROTOCOL = stringPreferencesKey("mdns_protocol")
        val FIXED_IP_ADDRESS = stringPreferencesKey("fixed_ip_address")
        val WIFI_FIXED_IP_ADDRESS = stringPreferencesKey("wifi_fixed_ip_address")
        val FIXED_IP_PORT = intPreferencesKey("fixed_ip_port")
        val FIXED_IP_FORWARD_PORT_21 = booleanPreferencesKey("fixed_ip_forward_port_21")
        val FIXED_IP_PROTOCOL = stringPreferencesKey("fixed_ip_protocol")
        val REMOTE_MOUNT_MODE = stringPreferencesKey("remote_mount_mode")
    }

    val settingsFlow: Flow<AppSettings> = context.settingsDataStore.data.map { prefs ->
        val runMode = prefs[Keys.RUN_MODE]?.let { runCatching { RunMode.valueOf(it) }.getOrNull() } ?: RunMode.NORMAL
        AppSettings(
            runMode = runMode,
            networkMode = prefs[Keys.NETWORK_MODE]?.let {
                runCatching { NetworkMode.valueOf(it) }.getOrNull()
            } ?: NetworkMode.HOTSPOT,
            rootMappingMode = prefs[Keys.ROOT_MAPPING_MODE]?.let {
                runCatching { RootMappingMode.valueOf(it) }.getOrNull()
            } ?: RootMappingMode.FIXED_IP,
            ftpPort = prefs[Keys.FTP_PORT] ?: 2121,
            readOnly = prefs[Keys.READ_ONLY] ?: true,
            allowAnonymous = prefs[Keys.ALLOW_ANONYMOUS] ?: true,
            username = prefs[Keys.USERNAME] ?: "transport",
            password = prefs[Keys.PASSWORD] ?: "",
            filenameEncoding = prefs[Keys.FILENAME_ENCODING]?.let {
                runCatching { FilenameEncoding.valueOf(it) }.getOrNull()
            } ?: FilenameEncoding.UTF_8,
            keepAliveOnScreenOff = prefs[Keys.KEEP_ALIVE_SCREEN_OFF] ?: true,
            autoPauseWhenNoHotspotClients = prefs[Keys.AUTO_PAUSE_NO_HOTSPOT_CLIENTS] ?: true,
            idleTimeoutMinutes = prefs[Keys.IDLE_TIMEOUT_MINUTES] ?: 0,
            themeMode = prefs[Keys.THEME_MODE]?.let {
                runCatching { ThemeMode.valueOf(it) }.getOrNull()
            } ?: ThemeMode.SYSTEM,
            showNotificationActions = prefs[Keys.SHOW_NOTIFICATION_ACTIONS] ?: true,
            logSaveTreeUri = prefs[Keys.LOG_SAVE_TREE_URI] ?: "",
            logSaveDisplayPath = prefs[Keys.LOG_SAVE_DISPLAY_PATH] ?: "",
            useSystemPicker = prefs[Keys.USE_SYSTEM_PICKER] ?: false,
            allowAllPartitions = if (runMode == RunMode.ROOT) (prefs[Keys.ALLOW_ALL_PARTITIONS] ?: false) else false,
            smbShareName = prefs[Keys.SMB_SHARE_NAME] ?: "Transport",
            smbForwardPort445 = prefs[Keys.SMB_FORWARD_PORT_445] ?: true,
            useCustomSmb = prefs[Keys.USE_CUSTOM_SMB] ?: false,
            customSmbHash = prefs[Keys.CUSTOM_SMB_HASH] ?: "",
            mdnsHostName = prefs[Keys.MDNS_HOST_NAME] ?: "transport",
            mdnsPort = prefs[Keys.MDNS_PORT] ?: 2121,
            mdnsProtocol = prefs[Keys.MDNS_PROTOCOL]?.let {
                runCatching { RootTransportProtocol.valueOf(it) }.getOrNull()
            } ?: RootTransportProtocol.SMB,
            fixedIpAddress = prefs[Keys.FIXED_IP_ADDRESS] ?: "192.168.43.1",
            wifiFixedIpAddress = prefs[Keys.WIFI_FIXED_IP_ADDRESS] ?: "",
            fixedIpPort = prefs[Keys.FIXED_IP_PORT] ?: 2121,
            fixedIpForwardPort21 = prefs[Keys.FIXED_IP_FORWARD_PORT_21] ?: false,
            fixedIpProtocol = prefs[Keys.FIXED_IP_PROTOCOL]?.let {
                runCatching { RootTransportProtocol.valueOf(it) }.getOrNull()
            } ?: RootTransportProtocol.SMB,
            remoteMountMode = prefs[Keys.REMOTE_MOUNT_MODE]?.let {
                runCatching { RemoteMountMode.valueOf(it) }.getOrNull()
            } ?: RemoteMountMode.SAF
        )
    }

    suspend fun getSnapshot(): AppSettings = settingsFlow.first()

    suspend fun updateRunMode(mode: RunMode) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.RUN_MODE] = mode.name
            if (mode != RunMode.ROOT) {
                // 非 ROOT 模式下自动关闭“允许所有分区”
                prefs[Keys.ALLOW_ALL_PARTITIONS] = false
            }
        }
    }

    suspend fun updateNetworkMode(mode: NetworkMode) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.NETWORK_MODE] = mode.name
        }
    }

    suspend fun updateRootMappingConfig(
        mode: RootMappingMode,
        smbShareName: String,
        smbForwardPort445: Boolean,
        mdnsHostName: String,
        mdnsPort: Int,
        mdnsProtocol: RootTransportProtocol,
        fixedIpAddress: String,
        wifiFixedIpAddress: String,
        fixedIpPort: Int,
        fixedIpForwardPort21: Boolean,
        fixedIpProtocol: RootTransportProtocol
    ) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.ROOT_MAPPING_MODE] = mode.name
            prefs[Keys.SMB_SHARE_NAME] = smbShareName.ifBlank { "Transport" }
            prefs[Keys.SMB_FORWARD_PORT_445] = smbForwardPort445
            prefs[Keys.MDNS_HOST_NAME] = mdnsHostName.ifBlank { "transport" }
            prefs[Keys.MDNS_PORT] = mdnsPort
            prefs[Keys.MDNS_PROTOCOL] = mdnsProtocol.name
            prefs[Keys.FIXED_IP_ADDRESS] = fixedIpAddress.ifBlank { "192.168.43.1" }
            prefs[Keys.WIFI_FIXED_IP_ADDRESS] = wifiFixedIpAddress.trim()
            prefs[Keys.FIXED_IP_PORT] = fixedIpPort
            prefs[Keys.FIXED_IP_FORWARD_PORT_21] = fixedIpForwardPort21
            prefs[Keys.FIXED_IP_PROTOCOL] = fixedIpProtocol.name
        }
    }

    suspend fun updateFtpPort(port: Int) {
        context.settingsDataStore.edit { it[Keys.FTP_PORT] = port }
    }

    suspend fun updateReadOnly(readOnly: Boolean) {
        context.settingsDataStore.edit { it[Keys.READ_ONLY] = readOnly }
    }

    suspend fun updateAuth(allowAnonymous: Boolean, username: String, password: String) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.ALLOW_ANONYMOUS] = allowAnonymous
            prefs[Keys.USERNAME] = username.ifBlank { "transport" }
            prefs[Keys.PASSWORD] = password
        }
    }

    suspend fun updateFilenameEncoding(encoding: FilenameEncoding) {
        context.settingsDataStore.edit { it[Keys.FILENAME_ENCODING] = encoding.name }
    }

    suspend fun updateKeepAliveOnScreenOff(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.KEEP_ALIVE_SCREEN_OFF] = enabled }
    }

    suspend fun updateAutoPauseWhenNoHotspotClients(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_PAUSE_NO_HOTSPOT_CLIENTS] = enabled }
    }

    suspend fun updateIdleTimeoutMinutes(minutes: Int) {
        context.settingsDataStore.edit { it[Keys.IDLE_TIMEOUT_MINUTES] = minutes }
    }

    suspend fun updateThemeMode(mode: ThemeMode) {
        context.settingsDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun updateShowNotificationActions(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.SHOW_NOTIFICATION_ACTIONS] = enabled }
    }

    suspend fun updateLogSaveLocation(treeUri: String, displayPath: String) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.LOG_SAVE_TREE_URI] = treeUri
            prefs[Keys.LOG_SAVE_DISPLAY_PATH] = displayPath
        }
    }

    suspend fun updateUseSystemPicker(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.USE_SYSTEM_PICKER] = enabled }
    }

    suspend fun updateAllowAllPartitions(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.ALLOW_ALL_PARTITIONS] = enabled }
    }

    suspend fun updateCustomSmb(enabled: Boolean, hash: String) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.USE_CUSTOM_SMB] = enabled
            prefs[Keys.CUSTOM_SMB_HASH] = hash
        }
    }

    suspend fun updateRemoteMountMode(mode: RemoteMountMode) {
        context.settingsDataStore.edit { it[Keys.REMOTE_MOUNT_MODE] = mode.name }
    }
}
