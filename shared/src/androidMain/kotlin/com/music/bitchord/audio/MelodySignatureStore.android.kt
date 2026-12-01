package com.music.bitchord.audio

import java.io.File

actual fun melodySignatureFile(): File? {
    val context = AndroidVoiceInput.context() ?: return null
    return File(context.filesDir, "melody-signatures.json")
}
