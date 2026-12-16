package app.komori.ui

import android.os.Bundle
import androidx.annotation.MainThread
import androidx.lifecycle.SavedStateHandle
import java.util.UUID

/** One picker at a time. The token also keys the ActivityResultRegistry registration. */
@MainThread
internal class ExportPickerState(private val savedState: SavedStateHandle) {
    val pending = savedState.getStateFlow<Bundle?>(KEY, null)

    fun begin(releaseId: String, suggestedName: String): Boolean {
        if (pending.value != null) return false
        savedState[KEY] = Bundle().apply {
            putString(TOKEN, UUID.randomUUID().toString())
            putString(RELEASE, releaseId)
            putString(NAME, suggestedName)
        }
        return true
    }

    fun takeLaunch(token: String): String? {
        val request = pending.value?.takeIf { token(it) == token && !it.getBoolean(LAUNCHED) } ?: return null
        val suggestedName = request.getString(NAME) ?: "Comic.cbz"
        savedState[KEY] = Bundle(request).apply {
            putBoolean(LAUNCHED, true)
            remove(NAME)
        }
        return suggestedName
    }

    /** Consume before dispatch. Late results for other requests cannot consume this one. */
    fun consume(token: String): String? {
        val request = pending.value?.takeIf { token(it) == token } ?: return null
        savedState[KEY] = null
        return request.getString(RELEASE).orEmpty()
    }

    companion object {
        private const val KEY = "cbzExportPicker"
        private const val TOKEN = "token"
        private const val RELEASE = "release"
        private const val NAME = "name"
        private const val LAUNCHED = "launched"
        fun token(request: Bundle?): String? = request?.getString(TOKEN)
    }
}
