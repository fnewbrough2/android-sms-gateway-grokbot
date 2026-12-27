package me.capcom.smsgateway.modules.gateway

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** How the connection for server events is doing. Keeps no address, login or error text. */
class CloudMonitor {
    enum class Connection {
        /** Not tried yet, or not needed because push notifications are used. */
        None,
        Connected,
        Lost,
        LoginRefused,
    }

    private val _connection = MutableStateFlow(Connection.None)
    val connection: StateFlow<Connection> = _connection.asStateFlow()

    fun onConnected() {
        _connection.value = Connection.Connected
    }

    /** A refused login is reported once, and each later attempt ends here as well. */
    fun onDisconnected() =
        _connection.update { if (it == Connection.LoginRefused) it else Connection.Lost }

    fun onRefused() {
        _connection.value = Connection.LoginRefused
    }

    fun onStopped() {
        _connection.value = Connection.None
    }
}
