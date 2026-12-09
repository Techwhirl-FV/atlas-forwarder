package io.atlas.forwarder.capture.accessibility

import android.util.Log
import io.atlas.forwarder.data.SettingsStore
import io.atlas.forwarder.net.ApiProvider
import io.atlas.forwarder.net.ScreenDumpRequest
import kotlinx.coroutines.sync.Mutex

/** Recursive AccessibilityNodeInfo serializer. */
object NodeTreeDumper {
    const val MAX_NODES = 4000
    const val MAX_CHARS = 190_000

    fun dump(root: NodeWrapper): String {
        val sb = StringBuilder()
        var count = 0
        fun walk(node: NodeWrapper, path: String, depth: Int) {
            if (count >= MAX_NODES || sb.length >= MAX_CHARS) {
                if (!sb.endsWith("… truncated\n")) {
                    sb.append("… truncated\n")
                }
                return
            }
            count++
            repeat(depth) { sb.append("  ") }
            sb.append(path)
            val simpleClass = node.className?.substringAfterLast('.') ?: "?"
            sb.append(" [").append(simpleClass).append(']')
            val id = node.viewIdResourceName?.substringAfter('/')
            if (!id.isNullOrEmpty()) {
                sb.append(" id=").append(id)
            }
            appendAttr(sb, "text", node.text)
            appendAttr(sb, "desc", node.contentDescription)
            if (node.isClickable) {
                sb.append(" [clickable]")
            }
            sb.append(" (").append(node.childCount).append(")\n")
            for (i in 0 until node.childCount) {
                val child = node.childAt(i) ?: continue
                walk(child, "$path.$i", depth + 1)
            }
        }
        walk(root, "0", 0)
        return sb.toString()
    }

    private fun appendAttr(sb: StringBuilder, key: String, value: String?) {
        val trimmed = value?.trim()?.takeIf { it.isNotEmpty() } ?: return
        sb.append(' ').append(key).append("=\"")
            .append(trimmed.replace("\n", "\\n"))
            .append('"')
    }
}

/** Diagnostic screen-text dumper & uploader. */
class ScreenDumpUploader(
    private val settingsStore: SettingsStore,
    private val apiProvider: ApiProvider,
    private val adapterProvider: () -> MerchantAppAdapter?,
) {
    private val mutex = Mutex()
    private val seenHashes = LinkedHashSet<Int>()
    private var uploadedCount = 0

    suspend fun captureAndUpload(root: NodeWrapper) {
        val settings = settingsStore.current()
        if (!settings.diagnosticsEnabled || !settings.isPaired) return
        if (!mutex.tryLock()) return
        try {
            val adapter = adapterProvider()
            val pkg = root.packageName ?: return
            val screenKind = when {
                adapter == null -> "unknown"
                adapter.isReceipt(root) -> "receipt"
                adapter.isList(root) -> "list"
                else -> "unknown"
            }
            val treeText = NodeTreeDumper.dump(root)
            val hash = treeText.hashCode()
            if (!seenHashes.add(hash)) return

            val resp = apiProvider.forUrl(settings.apiBaseUrl).screenDump(
                ScreenDumpRequest(appPackage = pkg, screenKind = screenKind, treeText = treeText)
            )
            if (resp.isSuccessful) {
                uploadedCount++
                if (uploadedCount >= AUTO_DISABLE_AFTER) {
                    settingsStore.update { it.copy(diagnosticsEnabled = false) }
                }
            } else {
                seenHashes.remove(hash)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Diagnostic screen dump failed", e)
        } finally {
            mutex.unlock()
        }
    }

    companion object {
        private const val TAG = "AtlasForwarder"
        const val AUTO_DISABLE_AFTER = 8
    }
}
