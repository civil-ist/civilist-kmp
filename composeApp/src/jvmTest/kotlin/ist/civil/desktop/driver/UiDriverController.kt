package ist.civil.desktop.driver

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import ist.civil.compose.ui.composable.widgets.UiTestTags
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64

/**
 * Executes [DriverRequest] commands against a [UiDriverSurface].
 *
 * All Compose semantics reads/actions and event dispatches are marshaled onto the surface's UI
 * thread via [UiDriverSurface.runOnUiThread]. Blocking waits (`wait`, `unlock`) poll off the UI
 * thread so Compose recomposition and coroutines proceed freely.
 */
class UiDriverController(
    private val surface: UiDriverSurface,
    private val isUnlocked: () -> Boolean = { true },
    private val currentRoute: () -> String? = { null },
    private val onQuitRequested: () -> Unit = { surface.requestClose() },
) {

    fun handle(request: DriverRequest): DriverResponse {
        val (response, afterFlush) = handleRequest(request)
        afterFlush?.invoke()
        return response
    }

    internal fun handleRequest(request: DriverRequest): Pair<DriverResponse, (() -> Unit)?> {
        if (request.cmd.lowercase() == "quit") {
            return DriverResponse(ok = true) to onQuitRequested
        }
        return handleNonQuit(request) to null
    }

    private fun handleNonQuit(request: DriverRequest): DriverResponse = runCatching {
        when (request.cmd.lowercase()) {
            "ping" -> ping()
            "tree" -> tree(unmerged = request.unmerged)
            "tap" -> tap(request)
            "type" -> type(request)
            "key" -> key(request)
            "scroll" -> scroll(request)
            "wait" -> waitFor(request)
            "screenshot" -> screenshot(request)
            "unlock" -> unlock(request)
            else -> DriverResponse(ok = false, error = "Unknown command: '${request.cmd}'")
        }
    }.getOrElse { err ->
        DriverResponse(ok = false, error = err.message ?: err::class.simpleName ?: "Driver error")
    }

    private fun ping(): DriverResponse = surface.runOnUiThread {
        val (w, h) = surface.currentSize()
        DriverResponse(
            ok = true,
            info = DriverInfoDto(
                mode = surface.mode,
                unlocked = isUnlocked(),
                route = currentRoute(),
                width = w,
                height = h,
                pid = ProcessHandle.current().pid(),
            ),
        )
    }

    private fun tree(unmerged: Boolean): DriverResponse = surface.runOnUiThread {
        val nodes = collectNodes(unmerged)
        DriverResponse(ok = true, nodes = nodes, matched = nodes.size)
    }

    private fun tap(req: DriverRequest): DriverResponse = surface.runOnUiThread {
        if (req.x != null && req.y != null) {
            surface.dispatchPointerClick(req.x, req.y)
            return@runOnUiThread DriverResponse(ok = true, matched = 1)
        }
        val nodes = collectLiveNodes(req.unmerged)
        val matches = filterNodes(nodes, req)
        val chosen = pickNode(matches, req)
        val node = chosen.node
        val method = req.method.lowercase()

        if (method != "pointer") {
            val clickable = findSelfOrAncestorWithAction(node, SemanticsActions.OnClick)
            if (clickable != null) {
                val action = clickable.config.getOrNull(SemanticsActions.OnClick)
                if (action?.action?.invoke() == true) {
                    surface.pumpFrame()
                    return@runOnUiThread DriverResponse(ok = true, matched = matches.size)
                }
            }
            if (method == "semantic") {
                error("Matched node has no OnClick semantic action (tag=${chosen.dto.tag})")
            }
        }

        val center = node.boundsInRoot.center
        surface.dispatchPointerClick(center.x, center.y)
        DriverResponse(ok = true, matched = matches.size)
    }

    private fun type(req: DriverRequest): DriverResponse {
        val textToType = req.text ?: error("'type' requires 'text'")
        val selectorReq = req.copy(text = null)
        return surface.runOnUiThread {
            val nodes = collectLiveNodes(req.unmerged)
            val chosen = if (hasSelector(selectorReq)) {
                pickNode(filterNodes(nodes, selectorReq), selectorReq)
            } else {
                nodes.firstOrNull {
                    it.dto.focused == true &&
                        (it.node.config.contains(SemanticsActions.SetText) ||
                            it.node.config.contains(SemanticsActions.InsertTextAtCursor) ||
                            it.node.config.contains(SemanticsProperties.IsEditable))
                } ?: error("'type' requires a selector or a focused editable node")
            }

            val node = chosen.node
            // Focus the field first (semantic focus, falling back to pointer click).
            val focused = node.config.getOrNull(SemanticsActions.RequestFocus)?.action?.invoke() == true
            if (!focused) {
                val center = node.boundsInRoot.center
                surface.dispatchPointerClick(center.x, center.y)
            }
            surface.pumpFrame()

            // Re-resolve after focus in case composition updated the semantics tree.
            val targetNode = if (hasSelector(selectorReq)) {
                runCatching { pickNode(filterNodes(collectLiveNodes(req.unmerged), selectorReq), selectorReq).node }
                    .getOrDefault(node)
            } else {
                node
            }

            val cfg = targetNode.config
            val setText = cfg.getOrNull(SemanticsActions.SetText)
            val insertText = cfg.getOrNull(SemanticsActions.InsertTextAtCursor)

            val applied = when {
                req.replace && setText?.action != null -> {
                    setText.action!!.invoke(AnnotatedString(textToType))
                }
                !req.replace && insertText?.action != null -> {
                    insertText.action!!.invoke(AnnotatedString(textToType))
                }
                setText?.action != null -> {
                    val existing = (cfg.getOrNull(SemanticsProperties.EditableText)
                        ?: cfg.getOrNull(SemanticsProperties.InputText))?.text.orEmpty()
                    val next = if (req.replace) textToType else existing + textToType
                    setText.action!!.invoke(AnnotatedString(next))
                }
                else -> false
            }

            if (!applied) {
                error("Target node did not accept text input (tag=${chosen.dto.tag})")
            }
            surface.pumpFrame()

            if (req.submit) {
                val refreshed = if (hasSelector(selectorReq)) {
                    runCatching { pickNode(filterNodes(collectLiveNodes(req.unmerged), selectorReq), selectorReq).node }
                        .getOrDefault(targetNode)
                } else {
                    targetNode
                }
                val imeDone = refreshed.config.getOrNull(SemanticsActions.OnImeAction)?.action?.invoke() == true
                if (!imeDone) {
                    surface.dispatchKey("Enter")
                }
                surface.pumpFrame()
            }

            DriverResponse(ok = true, matched = 1)
        }
    }

    private fun key(req: DriverRequest): DriverResponse = surface.runOnUiThread {
        val keyName = req.key ?: error("'key' requires 'key'")
        surface.dispatchKey(
            keyName = keyName,
            ctrl = req.ctrl,
            shift = req.shift,
            alt = req.alt,
            meta = req.meta,
        )
        DriverResponse(ok = true)
    }

    private fun scroll(req: DriverRequest): DriverResponse = surface.runOnUiThread {
        val nodes = collectLiveNodes(req.unmerged)
        val target = if (hasSelector(req)) {
            pickNode(filterNodes(nodes, req), req).node
        } else {
            nodes.firstOrNull { it.node.config.contains(SemanticsActions.ScrollBy) }?.node
                ?: error("No scrollable node found")
        }
        val scrollAction = findSelfOrAncestorWithAction(target, SemanticsActions.ScrollBy)
            ?.config
            ?.getOrNull(SemanticsActions.ScrollBy)
            ?.action
            ?: error("Matched node has no ScrollBy action")

        val moved = scrollAction.invoke(req.dx, req.dy)
        surface.pumpFrame()
        DriverResponse(ok = moved, error = if (moved) null else "ScrollBy returned false")
    }

    private fun waitFor(req: DriverRequest): DriverResponse {
        require(hasSelector(req)) { "'wait' requires at least one selector (tag, text, textContains, desc)" }
        val timeoutMs = req.timeoutMs.coerceAtLeast(100L)
        val pollMs = req.pollMs.coerceIn(20L, 1_000L)
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        var lastVisibleSummary = ""

        while (true) {
            val matchCount = surface.runOnUiThread {
                val nodes = collectLiveNodes(req.unmerged)
                val matches = filterNodes(nodes, req)
                if (matches.isEmpty() != req.absent) {
                    lastVisibleSummary = summarizeVisibleNodes(nodes)
                }
                matches.size
            }
            val satisfied = if (req.absent) matchCount == 0 else matchCount > 0
            if (satisfied) {
                return DriverResponse(ok = true, matched = matchCount)
            }
            if (System.nanoTime() >= deadline) {
                val modeWord = if (req.absent) "disappear" else "appear"
                error(
                    "Timed out after ${timeoutMs}ms waiting for selector to $modeWord " +
                        "(${describeSelector(req)}). Visible nodes: $lastVisibleSummary",
                )
            }
            Thread.sleep(pollMs)
        }
    }

    private fun screenshot(req: DriverRequest): DriverResponse {
        val (pngBytes, size) = surface.runOnUiThread {
            surface.capturePng() to surface.currentSize()
        }
        val path = req.path
        return if (!path.isNullOrBlank()) {
            val target = File(path).absoluteFile
            target.parentFile?.mkdirs()
            val tmp = Files.createTempFile(target.parentFile.toPath(), ".giza-shot-", ".png")
            Files.write(tmp, pngBytes)
            Files.move(tmp, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            DriverResponse(
                ok = true,
                screenshotPath = target.absolutePath,
                width = size.first,
                height = size.second,
                bytes = pngBytes.size,
            )
        } else {
            DriverResponse(
                ok = true,
                screenshotBase64 = Base64.getEncoder().encodeToString(pngBytes),
                width = size.first,
                height = size.second,
                bytes = pngBytes.size,
            )
        }
    }

    private fun unlock(req: DriverRequest): DriverResponse {
        if (isUnlocked()) {
            return DriverResponse(ok = true, info = ping().info)
        }
        val passphrase = req.passphrase
        require(!passphrase.isNullOrEmpty()) { "'unlock' requires a non-empty 'passphrase'" }

        // Wait briefly for PassphraseGate input to mount.
        waitFor(DriverRequest(cmd = "wait", tag = UiTestTags.PASSPHRASE_INPUT, timeoutMs = req.timeoutMs))
        type(
            DriverRequest(
                cmd = "type",
                tag = UiTestTags.PASSPHRASE_INPUT,
                text = passphrase,
                replace = true,
                submit = false,
            ),
        )
        tap(DriverRequest(cmd = "tap", tag = UiTestTags.PASSPHRASE_UNLOCK))

        val timeoutMs = req.timeoutMs.coerceAtLeast(1_000L)
        val pollMs = req.pollMs.coerceIn(50L, 500L)
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            val state = surface.runOnUiThread {
                surface.pumpFrame()
                val errNode = filterNodes(
                    collectLiveNodes(unmerged = false),
                    DriverRequest(cmd = "tree", tag = UiTestTags.PASSPHRASE_ERROR),
                ).firstOrNull()
                Triple(isUnlocked(), errNode?.dto?.text?.joinToString(" "), Unit)
            }
            if (state.first) {
                return ping()
            }
            if (!state.second.isNullOrBlank()) {
                error("Passphrase unlock failed: ${state.second}")
            }
            Thread.sleep(pollMs)
        }
        error("Timed out after ${timeoutMs}ms waiting for PassphraseGate to unlock")
    }

    private data class LiveNode(
        val node: SemanticsNode,
        val dto: UiNodeDto,
    )

    private fun collectNodes(unmerged: Boolean): List<UiNodeDto> =
        collectLiveNodes(unmerged).map { it.dto }

    private fun collectLiveNodes(unmerged: Boolean): List<LiveNode> {
        val owners = surface.semanticsOwners()
        val result = ArrayList<LiveNode>(128)
        owners.forEachIndexed { ownerIdx, owner ->
            val root = if (unmerged) owner.unmergedRootSemanticsNode else owner.rootSemanticsNode
            fun walk(node: SemanticsNode, parentId: Int?) {
                val dto = toDto(node, parentId, ownerIdx)
                result += LiveNode(node, dto)
                for (child in node.children) {
                    walk(child, node.id)
                }
            }
            walk(root, null)
        }
        return result
    }

    private fun toDto(node: SemanticsNode, parentId: Int?, ownerIndex: Int): UiNodeDto {
        val cfg = node.config
        val isPassword = cfg.contains(SemanticsProperties.Password)
        val rawEditable = (cfg.getOrNull(SemanticsProperties.EditableText)
            ?: cfg.getOrNull(SemanticsProperties.InputText))?.text
        val editableText = when {
            rawEditable == null -> null
            isPassword -> if (rawEditable.isEmpty()) "" else "***"
            else -> rawEditable
        }
        val texts = cfg.getOrNull(SemanticsProperties.Text)
            ?.map { if (isPassword) "***" else it.text }
            .orEmpty()
        val bounds = node.boundsInRoot
        val toggleState = cfg.getOrNull(SemanticsProperties.ToggleableState)?.let {
            when (it) {
                ToggleableState.On -> "on"
                ToggleableState.Off -> "off"
                ToggleableState.Indeterminate -> "indeterminate"
            }
        }
        return UiNodeDto(
            id = node.id,
            parentId = parentId,
            ownerIndex = ownerIndex,
            tag = cfg.getOrNull(SemanticsProperties.TestTag),
            text = texts,
            editableText = editableText,
            contentDescription = cfg.getOrNull(SemanticsProperties.ContentDescription).orEmpty(),
            stateDescription = cfg.getOrNull(SemanticsProperties.StateDescription),
            role = cfg.getOrNull(SemanticsProperties.Role)?.toString(),
            enabled = !cfg.contains(SemanticsProperties.Disabled),
            focused = cfg.getOrNull(SemanticsProperties.Focused),
            selected = cfg.getOrNull(SemanticsProperties.Selected),
            checked = toggleState,
            isPassword = isPassword,
            bounds = BoundsDto(bounds.left, bounds.top, bounds.right, bounds.bottom),
            actions = collectActionNames(cfg),
        )
    }

    private fun collectActionNames(cfg: SemanticsConfiguration): List<String> {
        val actions = mutableListOf<String>()
        if (cfg.contains(SemanticsActions.OnClick)) actions += "click"
        if (cfg.contains(SemanticsActions.OnLongClick)) actions += "longClick"
        if (cfg.contains(SemanticsActions.SetText)) actions += "setText"
        if (cfg.contains(SemanticsActions.InsertTextAtCursor)) actions += "insertText"
        if (cfg.contains(SemanticsActions.OnImeAction)) actions += "imeAction"
        if (cfg.contains(SemanticsActions.ScrollBy)) actions += "scroll"
        if (cfg.contains(SemanticsActions.RequestFocus)) actions += "focus"
        if (cfg.contains(SemanticsActions.Expand)) actions += "expand"
        if (cfg.contains(SemanticsActions.Collapse)) actions += "collapse"
        if (cfg.contains(SemanticsActions.Dismiss)) actions += "dismiss"
        return actions
    }

    private fun hasSelector(req: DriverRequest): Boolean =
        req.tag != null || req.text != null || req.textContains != null || req.desc != null

    private fun filterNodes(nodes: List<LiveNode>, req: DriverRequest): List<LiveNode> {
        return nodes.filter { item ->
            val d = item.dto
            val tagOk = req.tag == null || d.tag == req.tag
            val allTexts = buildList {
                addAll(d.text)
                if (!d.isPassword && d.editableText != null) add(d.editableText)
            }
            val textOk = req.text == null || allTexts.any { it == req.text }
            val textContainsOk = req.textContains == null ||
                allTexts.any { it.contains(req.textContains, ignoreCase = true) }
            val descOk = req.desc == null || d.contentDescription.any { it == req.desc }
            tagOk && textOk && textContainsOk && descOk
        }
    }

    private fun pickNode(matches: List<LiveNode>, req: DriverRequest): LiveNode {
        if (matches.isEmpty()) {
            error("No UI node matched (${describeSelector(req)})")
        }
        val idx = req.index ?: 0
        if (idx < 0 || idx >= matches.size) {
            error("Match index $idx out of bounds for ${matches.size} match(es) (${describeSelector(req)})")
        }
        return matches[idx]
    }

    private fun findSelfOrAncestorWithAction(
        node: SemanticsNode,
        key: androidx.compose.ui.semantics.SemanticsPropertyKey<*>,
    ): SemanticsNode? {
        var cur: SemanticsNode? = node
        while (cur != null) {
            if (cur.config.contains(key)) return cur
            cur = cur.parent
        }
        return null
    }

    private fun describeSelector(req: DriverRequest): String = buildList {
        req.tag?.let { add("tag=$it") }
        req.text?.let { add("text=$it") }
        req.textContains?.let { add("textContains=$it") }
        req.desc?.let { add("desc=$it") }
        req.index?.let { add("index=$it") }
    }.joinToString(", ")

    private fun summarizeVisibleNodes(nodes: List<LiveNode>): String =
        nodes.mapNotNull { (_, d) ->
            val parts = listOfNotNull(
                d.tag?.let { "tag=$it" },
                d.text.firstOrNull()?.take(32)?.let { "text=\"$it\"" },
                d.contentDescription.firstOrNull()?.take(32)?.let { "desc=\"$it\"" },
            )
            if (parts.isEmpty()) null else parts.joinToString(" ")
        }.distinct().take(12).joinToString(" | ")
}
