package app.navimuse.watch

import app.navimuse.NaviMuseApp
import app.navimuse.watchlink.WatchProtocol
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService

/** Hears the watch app (Wear OS): its commands and the lists it asks for (see WatchLink). */
class WatchListenerService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        val app = application as NaviMuseApp
        val text = String(event.data, Charsets.UTF_8)
        when (event.path) {
            WatchProtocol.COMMAND -> WatchLink.command(app, text)
            WatchProtocol.ASK -> WatchLink.ask(app, event.sourceNodeId, text)
        }
    }
}
