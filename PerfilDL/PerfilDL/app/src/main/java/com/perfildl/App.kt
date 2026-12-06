package com.perfildl

import android.app.Application
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        try {
            YoutubeDL.getInstance().init(this)
            FFmpeg.getInstance().init(this)
        } catch (e: Exception) {
            Log.e("PerfilDL", "No se pudo iniciar yt-dlp", e)
            DownloadState.append("Error al iniciar yt-dlp: ${e.message}")
        }
    }
}
