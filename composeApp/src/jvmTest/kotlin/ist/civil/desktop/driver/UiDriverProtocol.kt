package ist.civil.desktop.driver

import kotlinx.serialization.Serializable

/**
 * Newline-delimited JSON request accepted by [UiDriverServer] over its Unix domain socket.
 *
 * Security: Never log [passphrase] or [text] values (which may contain secrets or private messages).
 */
@Serializable
data class DriverRequest(
    val cmd: String,
    val tag: String? = null,
    val text: String? = null,
    val textContains: String? = null,
    val desc: String? = null,
    val index: Int? = null,
    val x: Float? = null,
    val y: Float? = null,
    val method: String = "auto",
    val replace: Boolean = false,
    val submit: Boolean = false,
    val unmerged: Boolean = false,
    val key: String? = null,
    val ctrl: Boolean = false,
    val shift: Boolean = false,
    val alt: Boolean = false,
    val meta: Boolean = false,
    val dx: Float = 0f,
    val dy: Float = 0f,
    val absent: Boolean = false,
    val timeoutMs: Long = 10_000L,
    val pollMs: Long = 100L,
    val path: String? = null,
    val passphrase: String? = null,
)

@Serializable
data class BoundsDto(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

@Serializable
data class UiNodeDto(
    val id: Int,
    val parentId: Int?,
    val ownerIndex: Int,
    val tag: String? = null,
    val text: List<String> = emptyList(),
    val editableText: String? = null,
    val contentDescription: List<String> = emptyList(),
    val stateDescription: String? = null,
    val role: String? = null,
    val enabled: Boolean = true,
    val focused: Boolean? = null,
    val selected: Boolean? = null,
    val checked: String? = null,
    val isPassword: Boolean = false,
    val bounds: BoundsDto,
    val actions: List<String> = emptyList(),
)

@Serializable
data class DriverInfoDto(
    val mode: String,
    val unlocked: Boolean,
    val route: String? = null,
    val width: Int,
    val height: Int,
    val pid: Long,
)

@Serializable
data class DriverResponse(
    val ok: Boolean,
    val error: String? = null,
    val info: DriverInfoDto? = null,
    val nodes: List<UiNodeDto>? = null,
    val matched: Int? = null,
    val screenshotPath: String? = null,
    val screenshotBase64: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val bytes: Int? = null,
)
