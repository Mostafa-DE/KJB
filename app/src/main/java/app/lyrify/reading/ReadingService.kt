package app.lyrify.reading

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Messenger

class ReadingService : Service() {
    override fun onBind(intent: Intent): IBinder = Messenger(Handler(Looper.getMainLooper()) { true }).binder

    companion object {
        const val READ = 1
        const val SHOW = 2
        const val PAGE = 3
        const val DONE = 4
        const val FAILED = 5
        const val FD = "fd"
        const val OUT = "out"
        const val TEXT = "text"

        fun order(count: Int, first: Int): List<Int> = emptyList()
    }
}
