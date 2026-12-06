package com.perfildl

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** Estado compartido entre el servicio de descarga y la pantalla. */
object DownloadState {
    val running = MutableStateFlow(false)
    val progress = MutableStateFlow(-1f)
    val log = MutableStateFlow("")

    fun append(line: String) {
        log.update { (it + line + "\n").takeLast(30_000) }
    }
}
