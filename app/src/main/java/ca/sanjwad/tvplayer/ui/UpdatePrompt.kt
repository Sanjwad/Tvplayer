package ca.sanjwad.tvplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.focusable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ca.sanjwad.tvplayer.BuildConfig
import ca.sanjwad.tvplayer.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Checks for a newer build once per launch and offers a one-click update. */
@Composable
fun UpdatePrompt() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var update by remember { mutableStateOf<Updater.Update?>(null) }
    var dismissed by remember { mutableStateOf(false) }
    var state by remember { mutableStateOf("ask") } // ask | downloading | allow | error
    var progress by remember { mutableFloatStateOf(0f) }
    var error by remember { mutableStateOf("") }
    val fr = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        // Turned off in Settings: no pop-ups, updates only when someone presses "Check for updates".
        if (!ca.sanjwad.tvplayer.Prefs(ctx).updatePrompts) return@LaunchedEffect
        delay(3000) // let the app settle first
        update = withContext(Dispatchers.IO) { Updater.check() }
    }
    // "Check for updates" in Settings: check now and open this window straight away if there's one.
    val manual = Updater.manualCheck.intValue
    LaunchedEffect(manual) {
        if (manual == 0) return@LaunchedEffect
        Updater.manualStatus.value = "Checking…"
        val r = withContext(Dispatchers.IO) { runCatching { Updater.checkOrThrow() } }
        r.onSuccess { found ->
            if (found != null) { update = found; dismissed = false; state = "ask"; Updater.manualStatus.value = "Build ${found.versionCode} is ready" }
            else Updater.manualStatus.value = "You have the newest build (${BuildConfig.VERSION_CODE})"
        }.onFailure { Updater.manualStatus.value = "Couldn't check: ${it.message ?: "no connection"}" }
    }
    var fresh by remember { mutableStateOf<List<ca.sanjwad.tvplayer.WhatsNew.Entry>>(emptyList()) }
    LaunchedEffect(Unit) { delay(2500); fresh = withContext(Dispatchers.IO) { ca.sanjwad.tvplayer.WhatsNew.unseen(ctx) } }
    if (fresh.isNotEmpty() && (update == null || dismissed)) {
        WhatsNewDialog(fresh, title = "TV Pal has been updated", onClose = { ca.sanjwad.tvplayer.WhatsNew.markSeen(ctx); fresh = emptyList() })
        return
    }
    val u = update ?: return
    if (dismissed) return

    LaunchedEffect(u, state) { delay(150); runCatching { fr.requestFocus() } }

    fun start() {
        if (!Updater.ensureInstallAllowed(ctx)) { state = "allow"; return }
        state = "downloading"; progress = 0f
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { Updater.download(ctx) { p -> scope.launch { progress = p } } }
            }
            r.onSuccess { Updater.install(ctx, it); state = "ask" }
                .onFailure { error = it.message ?: "Download failed"; state = "error" }
        }
    }

    // A real dialog window, so the cursor stays on these buttons. Back = Later (except mid-download).
    androidx.compose.ui.window.Dialog(onDismissRequest = { if (state != "downloading") dismissed = true },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.width(500.dp).clip(RoundedCornerShape(14.dp)).background(Panel).padding(28.dp)) {
            Text("Update available", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Spacer(Modifier.height(6.dp))
            Text("TV Pal build ${u.versionCode} is ready. You have build ${BuildConfig.VERSION_CODE}.", fontSize = 15.sp, color = TextDim)
            if (u.notes.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text("What's new", fontSize = 15.sp, color = Accent, fontWeight = FontWeight.SemiBold)
                u.notes.take(5).forEach { n -> Text("•  $n", fontSize = 14.sp, color = Color.White, modifier = Modifier.padding(top = 3.dp)) }
            }
            Spacer(Modifier.height(18.dp))
            if (state == "downloading") {
                Text("Downloading…  ${(progress * 100).toInt()}%", fontSize = 15.sp, color = Color.White)
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Color(0x33FFFFFF))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(progress).background(Accent))
                }
            } else {
                if (state == "allow") {
                    Text("Android needs your OK first: turn on TV Pal in the screen that just opened, press Back, then choose Update now again.",
                        fontSize = 14.sp, color = Accent)
                    Spacer(Modifier.height(12.dp))
                }
                if (state == "error") {
                    Text(error, fontSize = 14.sp, color = ErrorRed)
                    Spacer(Modifier.height(12.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvButton("Update now", onClick = { start() }, modifier = Modifier.focusRequester(fr))
                    TvButton("Later", onClick = { dismissed = true })
                }
            }
        }
    }
}

/** The list of changes, newest first: after an update (once) and from Settings → What's new. */
@Composable
fun WhatsNewDialog(entries: List<ca.sanjwad.tvplayer.WhatsNew.Entry>, title: String = "What's new in TV Pal", onClose: () -> Unit) {
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(150); runCatching { fr.requestFocus() } }
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.width(640.dp).clip(RoundedCornerShape(14.dp)).background(Panel).padding(28.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.weight(1f))
                TvButton("Got it", onClick = onClose, modifier = Modifier.focusRequester(fr))
            }
            Spacer(Modifier.height(14.dp))
            // Each update is focusable so Down scrolls through older ones.
            androidx.compose.foundation.lazy.LazyColumn(Modifier.height(400.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(entries.size) { i ->
                    val e = entries[i]
                    var focused by remember { mutableStateOf(false) }
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                        .background(if (focused) Color(0x22FFFFFF) else Color.Transparent)
                        .onFocusChanged { focused = it.isFocused }.focusable().padding(12.dp)) {
                        Text(ca.sanjwad.tvplayer.WhatsNew.pretty(e.date), fontSize = 14.sp, color = Accent, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        e.notes.forEach { n ->
                            Row(Modifier.padding(vertical = 3.dp)) {
                                Text("•  ", fontSize = 15.sp, color = TextDim)
                                Text(n, fontSize = 15.sp, color = Color.White)
                            }
                        }
                    }
                }
            }
        }
    }
}
