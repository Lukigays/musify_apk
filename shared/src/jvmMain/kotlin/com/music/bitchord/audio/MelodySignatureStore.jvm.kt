package com.music.bitchord.audio

import java.io.File

actual fun melodySignatureFile(): File? {
    val home = System.getProperty("user.home").orEmpty()
    if (home.isBlank()) return null
    return File(File(home, ".bitchord"), "melody-signatures.json")
}
