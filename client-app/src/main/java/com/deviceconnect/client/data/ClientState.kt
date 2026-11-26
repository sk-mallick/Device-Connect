package com.deviceconnect.client.data

import com.deviceconnect.shared.protocol.FeatureState
import com.deviceconnect.shared.protocol.FeatureType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ClientConnStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED
}

data class ClientUiState(
    val connectionStatus: ClientConnStatus = ClientConnStatus.DISCONNECTED,
    val statusDetail: String = "Disconnected",
    val authorizedSessionId: String? = null,
    val approvedResources: Set<String> = emptySet(),
    val cameraState: String = FeatureState.IDLE,
    val cameraFacing: String = "rear",
    val microphoneState: String = FeatureState.IDLE,
    val locationState: String = FeatureState.IDLE
) {
    val isSessionAuthorized: Boolean
        get() = !authorizedSessionId.isNullOrBlank() && approvedResources.isNotEmpty()

    val hasActiveFeature: Boolean
        get() = cameraState == FeatureState.SHARING ||
            cameraState == FeatureState.CONNECTING ||
            microphoneState == FeatureState.SHARING ||
            microphoneState == FeatureState.CONNECTING ||
            locationState == FeatureState.SHARING ||
            locationState == FeatureState.CONNECTING
}

object ClientState {
    private val _state = MutableStateFlow(ClientUiState())
    val state: StateFlow<ClientUiState> = _state.asStateFlow()

    fun setConnection(status: ClientConnStatus, detail: String) {
        _state.update { it.copy(connectionStatus = status, statusDetail = detail) }
    }

    fun setAuthorizedSession(sessionId: String, resources: Set<String>) {
        _state.update {
            it.copy(
                authorizedSessionId = sessionId,
                approvedResources = resources,
                cameraState = FeatureState.IDLE,
                microphoneState = FeatureState.IDLE,
                locationState = FeatureState.IDLE
            )
        }
    }

    fun setFeatureState(feature: String, state: String, facing: String? = null) {
        _state.update {
            when (feature) {
                FeatureType.CAMERA -> it.copy(cameraState = state, cameraFacing = facing ?: it.cameraFacing)
                FeatureType.MICROPHONE -> it.copy(microphoneState = state)
                FeatureType.LOCATION -> it.copy(locationState = state)
                else -> it
            }
        }
    }

    fun clearSession() {
        _state.update {
            it.copy(
                authorizedSessionId = null,
                approvedResources = emptySet(),
                cameraState = FeatureState.IDLE,
                microphoneState = FeatureState.IDLE,
                locationState = FeatureState.IDLE
            )
        }
    }
}
