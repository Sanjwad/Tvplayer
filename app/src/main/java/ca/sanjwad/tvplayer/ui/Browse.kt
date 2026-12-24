@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package ca.sanjwad.tvplayer.ui

import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.CompositionLocalProvider

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ca.sanjwad.tvplayer.Library
import ca.sanjwad.tvplayer.Session
import ca.sanjwad.tvplayer.stalker.Genre
import ca.sanjwad.tvplayer.stalker.Ratings
import ca.sanjwad.tvplayer.stalker.Season
import ca.sanjwad.tvplayer.stalker.VodItem
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock

private val Rail = Color(0xFF121826)
private val GoldTint = Color(0xFFFFC94D)

// ---------------- shell with side menu ----------------

/** Time under the logo (and the date when the menu is open). Follows the TV's 12/24-hour setting. */
@Composable
private fun MenuClock(expanded: Boolean) {
    val ctx = LocalContext.current
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(60_000 - now % 60_000 + 50) // tick on the minute
        }
    }
    val time = android.text.format.DateFormat.getTimeFormat(ctx).format(java.util.Date(now))
    Column(Modifier.fillMaxWidth().padding(start = if (expanded) 8.dp else 0.dp),
        horizontalAlignment = if (expanded) Alignment.Start else Alignment.CenterHorizontally) {
        Text(time, fontSize = if (expanded) 22.sp else 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
            maxLines = 1, softWrap = false)
        if (expanded) Text(java.text.SimpleDateFormat("EEE d MMM", java.util.Locale.getDefault()).format(java.util.Date(now)),
            fontSize = 13.sp, color = TextDim, maxLines = 1)
    }
}

@Composable
fun HomeScreen(
    section: Int, onSection: (Int) -> Unit,
    live: LiveState, movies: VodState, series: VodState,
    onOpen: (type: String, item: VodItem, seasonId: String?) -> Unit,
    onSettings: () -> Unit,
    onPerson: (Int) -> Unit = {},
) {
    // (label, section id) — ids stay stable so saved state keeps working.
    val entries = listOf(
        Triple("Search", 5, ca.sanjwad.tvplayer.R.drawable.ic_menu_search), Triple("Live TV", 0, ca.sanjwad.tvplayer.R.drawable.ic_menu_live),
        Triple("Movies", 1, ca.sanjwad.tvplayer.R.drawable.ic_menu_movies), Triple("TV Shows", 2, ca.sanjwad.tvplayer.R.drawable.ic_menu_shows),
        Triple("My List", 3, ca.sanjwad.tvplayer.R.drawable.ic_menu_list), Triple("Settings", 4, ca.sanjwad.tvplayer.R.drawable.ic_menu_settings),
    )
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        val vs = when (section) { 1 -> movies; 2 -> series; 5 -> SearchMemory.rows; else -> null }
        if (section == 5 && vs!!.restoreFocus) {
            // Search puts the cursor back itself (or on the search box).
        } else if (vs != null && vs.restoreFocus) {
            // Coming back from a title: its row (or the full-screen grid) puts the cursor back on it.
            // If that can't happen, use the menu.
            delay(900)
            if (vs.restoreFocus) { vs.restoreFocus = false; runCatching { fr.requestFocus() } }
        } else {
            if (vs != null) vs.restoreFocus = false
            delay(150); runCatching { fr.requestFocus() }
        }
    }

    // Back: first jump to the menu; from the menu, ask before closing the app.
    val ctx = LocalContext.current
    var menuFocused by remember { mutableStateOf(false) }
    var askExit by remember { mutableStateOf(false) }
    BackHandler(enabled = !askExit) {
        if (!menuFocused) runCatching { fr.requestFocus() } else askExit = true
    }

    // The menu folds down to a slim strip of icons while you browse, giving the posters the room,
    // and opens again when you move left onto it (or press Back), like TiVimate and Netflix.
    val menuWidth by androidx.compose.animation.core.animateDpAsState(if (menuFocused) 210.dp else 72.dp, label = "menu")
    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize()) {
            Column(
                Modifier.width(menuWidth).fillMaxHeight().background(Rail)
                    .padding(horizontal = if (menuFocused) 14.dp else 10.dp, vertical = 24.dp)
                    .onFocusChanged { menuFocused = it.hasFocus },
            ) {
                if (menuFocused) Logo(22.sp, Modifier.padding(start = 6.dp))
                else androidx.compose.foundation.Image(
                    androidx.compose.ui.res.painterResource(ca.sanjwad.tvplayer.R.drawable.ic_launcher), contentDescription = "TV Pal",
                    modifier = Modifier.padding(start = 6.dp).size(34.dp),
                )
                Spacer(Modifier.height(10.dp))
                MenuClock(expanded = menuFocused)
                Spacer(Modifier.height(if (menuFocused) 22.dp else 20.dp))
                entries.forEach { (label, i, icon) ->
                    FocusBox(
                        onClick = { if (i == 4) onSettings() else onSection(i) },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
                            .then(if (i == section) Modifier.focusRequester(fr) else Modifier),
                        selected = i == section,
                        shape = RoundedCornerShape(8.dp),
                        // Menu: the highlight is just the coral outline on the menu's own colour;
                        // blue only marks the page you're on.
                        fill = { if (i == section) SelectedFill else Rail },
                    ) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.Icon(
                                painter = androidx.compose.ui.res.painterResource(icon), contentDescription = null,
                                tint = when { i == section -> Accent; i == 3 -> LogoYellow; else -> Color(0xFFC9D1DE) },
                                modifier = Modifier.size(20.dp),
                            )
                            if (menuFocused) {
                                Spacer(Modifier.width(14.dp))
                                Text(label, fontSize = 17.sp, color = if (i == 3) LogoYellow else Color.White, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }
            // Leaving the page: Left always lands on this page's own menu entry (not whichever entry
            // happens to be level with the cursor), and Up/Down at the top or bottom go nowhere.
            Box(Modifier.weight(1f).fillMaxHeight().padding(start = 20.dp, end = 20.dp, top = 16.dp)
                .focusProperties {
                    exit = { dir ->
                        when (dir) {
                            androidx.compose.ui.focus.FocusDirection.Left -> fr
                            androidx.compose.ui.focus.FocusDirection.Up, androidx.compose.ui.focus.FocusDirection.Down -> FocusRequester.Cancel
                            else -> FocusRequester.Default
                        }
                    }
                }
                .focusGroup()) {
                when (section) {
                    0 -> LiveScreen(live)
                    1 -> VodTab(movies) { onOpen(movies.type, it, null) }
                    2 -> VodTab(series) { onOpen(series.type, it, null) }
                    5 -> GlobalSearch(movies.type, series.type, onOpen, onPerson)
                    else -> MyListScreen(onOpen, movies.type, series.type)
                }
            }
        }
        if (askExit) ExitDialog(
            onClose = { (ctx as? android.app.Activity)?.finish() },
            onStay = { askExit = false; runCatching { fr.requestFocus() } },
        )
    }
}

@Composable
private fun ExitDialog(onClose: () -> Unit, onStay: () -> Unit) {
    val yes = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(100); runCatching { yes.requestFocus() } }
    // A real dialog window, so the cursor can't wander onto the screen underneath. Back = Stay.
    androidx.compose.ui.window.Dialog(onDismissRequest = onStay,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.width(420.dp).clip(RoundedCornerShape(14.dp)).background(Panel).padding(28.dp)) {
            Text("Close TV Pal?", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Spacer(Modifier.height(6.dp))
            Text("Press Back to stay.", fontSize = 14.sp, color = TextDim)
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvButton("Yes, close", onClick = onClose, modifier = Modifier.focusRequester(yes))
                TvButton("Stay", onClick = onStay)
            }
        }
    }
}

// ---------------- ratings ----------------

private fun isRealTitle(item: VodItem) = !item.id.startsWith("m:") && !item.id.startsWith("e:")

/** Small "★ 7.3" badge for a poster: the provider's score, else TMDB's. */
@Composable
fun RatingBadge(item: VodItem, modifier: Modifier = Modifier) {
    if (!isRealTitle(item)) return
    val score by produceState(Ratings.providerScore(item) ?: Ratings.peekTmdb(item), item.id) {
        value = Ratings.providerScore(item) ?: Ratings.peekTmdb(item) // reset for this title
        if (value == null) {
            val t = Session.tmdb ?: return@produceState
            value = withContext(Dispatchers.IO) { runCatching { Ratings.tmdb(item, t) }.getOrNull() }
        }
    }
    val s = score
    if (s.isNullOrBlank()) return
    Text("★ $s", modifier.padding(5.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xCC000000))
        .padding(horizontal = 5.dp, vertical = 1.dp), color = GoldTint, fontSize = 11.sp, fontWeight = FontWeight.Bold)
}

@Composable
private fun Pill(label: String, value: String, bg: Color, fg: Color) {
    Row(Modifier.clip(RoundedCornerShape(5.dp)).background(Color(0x33FFFFFF)), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.background(bg).padding(horizontal = 6.dp, vertical = 2.dp), color = fg, fontSize = 12.sp, fontWeight = FontWeight.Black)
        Text(value, Modifier.padding(horizontal = 7.dp, vertical = 2.dp), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

/** IMDb and TMDB ratings for the featured area and movie/show pages. */
@Composable
fun RatingPills(item: VodItem) {
    val tmdb by produceState(Ratings.peekTmdb(item), item.id) {
        value = Ratings.peekTmdb(item) // reset for this title, don't keep the previous one's
        if (value == null) {
            val t = Session.tmdb ?: return@produceState
            value = withContext(Dispatchers.IO) { runCatching { Ratings.tmdb(item, t) }.getOrNull() }
        }
    }
    val imdb by produceState(Ratings.peekImdb(item), item.id) {
        value = Ratings.peekImdb(item)
        if (value == null) {
            val o = Session.omdb ?: return@produceState
            delay(300) // only look up titles that stay on screen
            value = withContext(Dispatchers.IO) { runCatching { Ratings.imdb(item, o, Session.tmdb) }.getOrNull() }
        }
    }
    val provider = Ratings.providerScore(item)
    val i = imdb; val t = tmdb
    if (i.isNullOrBlank() && t.isNullOrBlank() && provider == null) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
        if (!i.isNullOrBlank()) Pill("IMDb", i, Color(0xFFF5C518), Color.Black)
        if (!t.isNullOrBlank()) Pill("TMDB", t, Color(0xFF01B4E4), Color(0xFF0D253F))
        else if (provider != null) Pill("★", provider, GoldTint, Color.Black)
    }
}

// ---------------- posters ----------------

@Composable
fun PosterTile(item: VodItem, onFocus: () -> Unit = {}, badge: String? = null, modifier: Modifier = Modifier,
               onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    FocusBox(onClick = onClick, onLongClick = onLongClick, modifier = modifier.width(112.dp), onFocus = onFocus, shape = RoundedCornerShape(8.dp)) {
        Column(Modifier.padding(4.dp)) {
            Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(6.dp)).background(Bg)) {
                Text(item.name, Modifier.align(Alignment.Center).padding(6.dp), color = TextDim, fontSize = 12.sp, maxLines = 4)
                AsyncImage(model = item.poster, contentDescription = item.name,
                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                RatingBadge(item, Modifier.align(Alignment.BottomEnd))
                // Titles that aren't in English get a language tag (FR, ES…) in the top-right corner.
                val lang = remember(item) { ca.sanjwad.tvplayer.stalker.Lang.badge(item) }
                if (lang != null) {
                    Text(lang, Modifier.align(Alignment.TopEnd).padding(5.dp)
                        .clip(RoundedCornerShape(4.dp)).background(Color(0xE6FFFFFF)).padding(horizontal = 6.dp, vertical = 2.dp),
                        color = Color(0xFF0A101E), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                if (badge != null) {
                    Text(badge, Modifier.align(Alignment.TopStart).padding(5.dp)
                        .clip(RoundedCornerShape(4.dp)).background(Accent).padding(horizontal = 6.dp, vertical = 2.dp),
                        color = Color(0xFF0A101E), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(item.name, fontSize = 12.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun PosterRow(
    title: String, list: List<VodItem>?, onFocusItem: (VodItem) -> Unit, onOpen: (VodItem) -> Unit,
    badgeFor: (VodItem) -> String? = { null }, onSeeAll: (() -> Unit)? = null,
    firstItem: Modifier = Modifier,
    /** Coming back from "See all": open scrolled to the end with the cursor on "See all". */
    focusSeeAll: Boolean = false, onSeeAllFocused: () -> Unit = {},
    /** Any tile in this row got the cursor (used to line the row up with the top). */
    onRowFocus: () -> Unit = {},
    /** Scrolled near the end of the row: load more titles into it. */
    onNearEnd: (() -> Unit)? = null,
    /** Movies/TV rows: where to remember this row's place when a title is opened. */
    vs: VodState? = null, rowKey: String? = null,
    /** Pressing the row's heading (reached with Up from the row's first visible title) opens it full screen. */
    onTitleClick: (() -> Unit)? = null,
) {
    // The heading only takes the cursor from inside its own row, from the leftmost title on screen, so
    // moving up and down between rows still takes one press per row.
    var rowHasFocus by remember { mutableStateOf(false) }
    var atLeft by remember { mutableStateOf(false) }
    Column(Modifier.onFocusChanged { rowHasFocus = it.hasFocus }) {
        if (onTitleClick != null && !list.isNullOrEmpty()) {
            FocusBox(onClick = onTitleClick, modifier = Modifier.padding(bottom = 4.dp)
                .focusProperties { canFocus = rowHasFocus && atLeft }, shape = RoundedCornerShape(6.dp)) {
                Text("$title  ›", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
            }
        } else
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
        when {
            list == null -> Text("Loading…", color = TextDim, fontSize = 14.sp, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
            list.isEmpty() -> Text("Nothing here", color = TextDim, fontSize = 14.sp, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
            else -> {
              val saved = if (vs != null && rowKey != null) vs.rowScroll[rowKey] else null
              val rowState = androidx.compose.foundation.lazy.rememberLazyListState(
                  saved?.first ?: (if (focusSeeAll) list.size else 0), saved?.second ?: 0)
              // Back from a title's page: put the cursor back on the tile that was opened.
              val restoreFr = remember { FocusRequester() }
              val restoreIdx = if (vs != null && vs.restoreFocus && vs.focusRow == rowKey) vs.focusIndex else -1
              if (vs != null && restoreIdx in list.indices) LaunchedEffect(Unit) {
                  delay(200)
                  if (runCatching { restoreFr.requestFocus() }.isSuccess) vs.restoreFocus = false
              }
              val seeAll = remember { FocusRequester() }
              if (focusSeeAll && onSeeAll != null) LaunchedEffect(Unit) {
                  delay(150); runCatching { seeAll.requestFocus() }; onSeeAllFocused()
              }
              if (onNearEnd != null) LaunchedEffect(rowState, list.size) {
                  androidx.compose.runtime.snapshotFlow { rowState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
                      .collect { last -> if (last >= list.size - 8) onNearEnd() }
              }
              // Arriving from another row (Up/Down) lands on the leftmost title showing, not on whichever
              // tile happens to be nearest, which could be the last one in the row.
              val enterFr = remember { FocusRequester() }
              LazyRow(state = rowState, horizontalArrangement = Arrangement.spacedBy(8.dp),
                  modifier = Modifier.focusProperties {
                      enter = { if (restoreIdx >= 0) FocusRequester.Default else enterFr }
                  }) {
                items(list.size) { i -> val item = list[i]
                    PosterTile(item, { onFocusItem(item); onRowFocus(); atLeft = i <= rowState.firstVisibleItemIndex }, badgeFor(item),
                        (if (i == 0) firstItem else Modifier).then(if (i == restoreIdx) Modifier.focusRequester(restoreFr) else Modifier)
                            .then(if (i == rowState.firstVisibleItemIndex) Modifier.focusRequester(enterFr) else Modifier)) {
                        if (vs != null && rowKey != null) {
                            vs.rowScroll[rowKey] = rowState.firstVisibleItemIndex to rowState.firstVisibleItemScrollOffset
                            vs.focusRow = rowKey; vs.focusIndex = i; vs.restoreFocus = true
                        }
                        onOpen(item)
                    } }
                if (onSeeAll != null) item {
                    FocusBox(onClick = onSeeAll, modifier = Modifier.focusRequester(seeAll).width(112.dp).aspectRatio(0.6f), shape = RoundedCornerShape(8.dp),
                        onFocus = onRowFocus) {
                        Text("See all ›", Modifier.align(Alignment.Center), color = Accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
              }
            }
        }
    }
}

// ---------------- featured area ----------------

@Composable
internal fun Hero(item: VodItem?) {
    // Always the same height, even before anything is selected, so the rows never jump.
    Box(Modifier.fillMaxWidth().height(220.dp)) {
        if (item == null) return@Box
        // The whole picture (16:9, nothing cut off) in the top right, running down behind the first
        // row and fading into the background on the left and at the bottom, like a TV home screen.
        // The picture itself fades to see-through (rather than having a coloured fade painted over it),
        // so there's no visible edge whatever colour is behind it.
        // TMDB's scene picture when there is one (no title lettering), else the provider's.
        val tmdbPic by produceState(Session.tmdb?.peekBackdrop(item.name, item.year, item.isSeries), item.id) {
            val t = Session.tmdb
            value = t?.peekBackdrop(item.name, item.year, item.isSeries)
            if (t != null && value == null)
                value = withContext(Dispatchers.IO) { runCatching { t.backdrop(item.name, item.year, item.isSeries) }.getOrNull() }.orEmpty()
        }
        // Wait for the lookup (quick, and remembered) so the picture doesn't swap a moment later.
        val pic = when { Session.tmdb == null -> item.backdrop ?: item.poster; tmdbPic == null -> null
            else -> tmdbPic!!.ifEmpty { item.backdrop ?: item.poster } }
        if (pic != null) AsyncImage(model = pic, contentDescription = null,
            modifier = Modifier.align(Alignment.TopEnd).fillMaxWidth(0.62f)
                .then(Modifier.wrapContentHeight(Alignment.Top, unbounded = true)).aspectRatio(16f / 9f)
                .graphicsLayer(compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen, alpha = 0.9f)
                .drawWithContent {
                    drawContent()
                    drawRect(Brush.horizontalGradient(0.0f to Color.Transparent, 0.45f to Color.Black),
                        blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
                    drawRect(Brush.verticalGradient(0.0f to Color.Black, 0.45f to Color.Black, 1.0f to Color.Transparent),
                        blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
                },
            contentScale = ContentScale.Crop, alignment = androidx.compose.ui.BiasAlignment(0f, -0.4f))
        Column(Modifier.fillMaxWidth(0.55f).padding(top = 8.dp)) {
            Text(item.name, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            // How long it is, so you can pick one that fits the time you've got without opening it.
            val mins by produceState(0, item.id) {
                val t = Session.tmdb ?: return@produceState
                value = withContext(Dispatchers.IO) { runCatching { t.runtime(item.name, item.year, item.isSeries) }.getOrDefault(0) }
            }
            val length = mins.takeIf { it > 0 }?.let { m ->
                val hm = if (m >= 60) "${m / 60}h${if (m % 60 > 0) " ${m % 60}m" else ""}" else "${m}m"
                if (item.isSeries) "about $hm an episode" else hm
            }
            val meta = listOfNotNull(item.year.ifBlank { null }, if (item.isSeries) "Series" else null, length)
            if (meta.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(meta.joinToString("  ·  "), fontSize = 14.sp, color = TextDim)
            }
            RatingPills(item)
            if (item.description.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(item.description, fontSize = 14.sp, color = Color(0xFFD5DAE1), maxLines = 5, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Follows the focused title and fills in its description/backdrop after a short pause. */
@Composable
internal fun rememberHero(): Pair<VodItem?, (VodItem) -> Unit> {
    var focused by remember { mutableStateOf<VodItem?>(null) }
    var shown by remember { mutableStateOf<VodItem?>(null) }
    LaunchedEffect(focused?.id) {
        val f = focused ?: return@LaunchedEffect
        shown = f
        if (f.isSeries || (f.description.isNotBlank() && f.backdrop != null)) return@LaunchedEffect
        delay(400)
        val full = withContext(Dispatchers.IO) {
            runCatching { Session.client?.movieInfo(f) }.getOrNull()
        }
        if (full != null && focused?.id == f.id) shown = full
    }
    val setter: (VodItem) -> Unit = { focused = it }
    return shown to setter
}

// ---------------- movies & series tab ----------------

@Composable
fun VodTab(s: VodState, onOpen: (VodItem) -> Unit) {
    if (s.editMode) {
        BackHandler { s.editMode = false }
        ManageGroups(s.kind, s.categories) { s.editMode = false }
    } else if (s.gridMode) {
        BackHandler {
            // Back to the rows with the cursor on the first title of the row whose heading was pressed.
            s.gridFromRow?.let { row -> s.rowScroll.remove(row); s.focusRow = row; s.focusIndex = 0; s.restoreFocus = true }
            s.gridFromRow = null; s.gridIdx = -1
            s.gridMode = false; s.fixedItems = null; s.fixedTitle = null
        }
        VodScreen(s, onOpen)
    } else {
        androidx.compose.runtime.key(s.resetRows) { VodRows(s, onOpen) }
    }
}

/** Loads a Movies/TV Shows tab's lists; used both in the background at startup and when the tab opens. */
object VodLoader {
    suspend fun categories(s: VodState, showErrors: Boolean) = s.catsLock.withLock {
        if (s.catsLoaded) return@withLock
        if (showErrors) s.error = null
        val r = withContext(Dispatchers.IO) {
            runCatching { (Session.client ?: error("Not connected")).browseCategories(s.kind) }
        }
        r.exceptionOrNull()?.let {
            if (showErrors) s.error = if (it is java.io.InterruptedIOException) "Your provider took too long to reply." else it.message
        }
        r.getOrNull()?.let { (type, cats) -> Library.noteCategories(s.kind, cats); s.type = type; Session.vodTypes[s.kind] = type; s.categories = cats; s.catsLoaded = true }
    }

    /** Newest uploads for this tab. */
    suspend fun recent(s: VodState) {
        val hidden = Library.hidden[s.kind].orEmpty()
        if (!s.catsLoaded || (s.recent != null && s.recentHidden == hidden)) return
        s.recentHidden = hidden
        val list = withContext(Dispatchers.IO) {
            runCatching { Session.client?.recentlyAdded(s.type, hidden) }.getOrNull()
        }.orEmpty()
        // A tab built from the movie section (some Stalker portals) only keeps its own kind.
        s.recent = list.filter { if (s.kind == "series") it.isSeries else !it.isSeries }
    }

    /** Trending rows from TMDB, matched to this provider's catalogue. */
    suspend fun trending(s: VodState) = s.trendLock.withLock {
        val tmdb = Session.tmdb ?: return@withLock
        if (!s.catsLoaded || s.trending.any { it.second != null }) return@withLock
        val rows: List<Pair<String, () -> List<ca.sanjwad.tvplayer.stalker.TmdbClient.Hit>>> =
            if (s.kind == "series") listOf("🔥  Trending TV shows" to tmdb::trendingTv, "⭐  Popular TV shows" to tmdb::popularTv)
            else listOf("🔥  Trending this week" to tmdb::trendingMovies, "🎟  In theatres now" to tmdb::inTheatres)
        s.trending = rows.map { it.first to null }
        val catalogue = withContext(Dispatchers.IO) {
            runCatching { Session.client?.catalogue(s.type) }.getOrNull()
        }.orEmpty()
        // Both lists fetched together, and matched off the main thread: matching walks the whole
        // catalogue, and doing it on the screen's thread is what made the tab stutter on first open.
        s.trending = withContext(Dispatchers.Default) {
            val fetched = rows.map { (title, fetch) ->
                title to async(Dispatchers.IO) { runCatching { fetch() }.getOrDefault(emptyList()) }
            }
            fetched.map { (title, hits) -> title to ca.sanjwad.tvplayer.stalker.TitleMatch.match(hits.await(), catalogue) }
        }
    }

    /** Scrolled near the end of a row: add the category's next page to it. */
    suspend fun more(s: VodState, categoryId: String) {
        if (s.rowHasMore[categoryId] != true || !s.rowLoading.add(categoryId)) return
        try {
            val next = (s.rowPage[categoryId] ?: 1) + 1
            val page = withContext(Dispatchers.IO) {
                runCatching { Session.client?.vodPage(s.type, categoryId, next) }.getOrNull()
            } ?: return
            val have = s.rowItems[categoryId].orEmpty()
            val seen = have.mapTo(HashSet()) { it.id }
            val added = page.items.filter { seen.add(it.id) }
            s.rowItems[categoryId] = have + added
            s.rowPage[categoryId] = next
            s.rowHasMore[categoryId] = added.isNotEmpty() && page.totalItems > have.size + added.size
        } finally { s.rowLoading.remove(categoryId) }
    }

    fun mergedKey(members: List<ca.sanjwad.tvplayer.stalker.Genre>) = "merged:" + members.joinToString(",") { it.id }

    /** First page of each category, one after the other, in one row. */
    suspend fun mergedRow(s: VodState, key: String, ids: List<String>) {
        if (s.rowItems[key] != null) return
        ids.forEach { row(s, it) }
        val seen = HashSet<String>()
        s.rowItems[key] = ids.flatMap { s.rowItems[it].orEmpty() }.filter { seen.add(it.id) }
        s.rowHasMore[key] = ids.any { s.rowHasMore[it] == true }
    }

    /** Scrolled near the end of a merged row: the next page from the next category that has more, added at the end. */
    suspend fun mergedMore(s: VodState, key: String, ids: List<String>) {
        if (s.rowHasMore[key] != true || !s.rowLoading.add(key)) return
        try {
            val turn = s.rowPage[key] ?: 0
            val id = (ids.indices).map { ids[(turn + it) % ids.size] }.firstOrNull { s.rowHasMore[it] == true } ?: run {
                s.rowHasMore[key] = false; return
            }
            val before = s.rowItems[id].orEmpty().size
            more(s, id)
            val added = s.rowItems[id].orEmpty().drop(before)
            val have = s.rowItems[key].orEmpty()
            val seen = have.mapTo(HashSet()) { it.id }
            s.rowItems[key] = have + added.filter { seen.add(it.id) }
            s.rowPage[key] = ids.indexOf(id) + 1
            s.rowHasMore[key] = ids.any { s.rowHasMore[it] == true }
        } finally { s.rowLoading.remove(key) }
    }

    suspend fun row(s: VodState, categoryId: String) {
        if (s.rowItems[categoryId] != null) return
        // A failed request isn't an empty row: keep it "Loading…" and keep trying while it's on screen
        // (this stops when the row scrolls away, and starts again when it comes back).
        var attempt = 0
        while (s.rowItems[categoryId] == null) {
            val page = withContext(Dispatchers.IO) {
                runCatching { Session.client?.vodPage(s.type, categoryId, 1) }.getOrNull()
            }
            val list = page?.items
            if (list != null) {
                if (s.rowItems[categoryId] == null) {
                    s.rowItems[categoryId] = list
                    s.rowPage[categoryId] = 1
                    s.rowHasMore[categoryId] = list.isNotEmpty() && page.totalItems > list.size
                }
                break
            }
            attempt++
            delay(minOf(2_000L * attempt, 15_000L))
        }
    }

    /** Everything the top of the tab needs: categories, trending rows, the first few category rows. */
    suspend fun preload(s: VodState) {
        categories(s, showErrors = false)
        if (!s.catsLoaded) return
        // The rows you see first, then the slow trending rows.
        s.categories.filter { !Library.isHidden(s.kind, it.id) }.take(4).forEach { row(s, it.id) }
        recent(s)
        trending(s)
        prefetchImages(s)
    }

    /** Fetch the posters you'll see first into the image cache, so the rows don't fill in piece by piece. */
    private fun prefetchImages(s: VodState) {
        val ctx = Session.appContext ?: return
        val loader = coil.Coil.imageLoader(ctx)
        val first = buildList {
            s.trending.forEach { (_, l) -> l?.take(10)?.let { addAll(it) } }
            s.recent?.take(10)?.let { addAll(it) }
            s.categories.filter { !Library.isHidden(s.kind, it.id) }.take(4).forEach { c -> s.rowItems[c.id]?.take(10)?.let { addAll(it) } }
        }
        first.mapNotNull { it.poster }.distinct().forEach { url ->
            loader.enqueue(coil.request.ImageRequest.Builder(ctx).data(url)
                .memoryCachePolicy(coil.request.CachePolicy.DISABLED) // disk only: the tile decodes at its own size
                .build())
        }
        // The big picture at the top of the tab.
        (s.trending.firstNotNullOfOrNull { it.second?.firstOrNull() })?.backdrop?.let { url ->
            loader.enqueue(coil.request.ImageRequest.Builder(ctx).data(url).memoryCachePolicy(coil.request.CachePolicy.DISABLED).build())
        }
    }
}

@Composable
private fun VodRows(s: VodState, onOpen: (VodItem) -> Unit) {
    var waited by remember { mutableStateOf(0) }
    LaunchedEffect(s.kind, s.catsAttempt) { VodLoader.categories(s, showErrors = true) }
    // Count seconds while waiting, so a slow provider is obvious rather than looking frozen.
    LaunchedEffect(s.catsLoaded, s.catsAttempt) {
        waited = 0
        while (!s.catsLoaded && s.error == null) { delay(1000); waited++ }
    }
    // Trending rows from TMDB, matched to this provider's catalogue.
    LaunchedEffect(s.kind, s.catsLoaded) { VodLoader.trending(s) }
    LaunchedEffect(s.kind, s.catsLoaded, Library.hidden[s.kind]) { VodLoader.recent(s) }
    val (hero, setHero) = rememberHero()
    val label = kindLabel(s.kind)
    // Show the first title straight away so the panel is filled before you move into the rows.
    val firstTitle = s.trending.firstNotNullOfOrNull { it.second?.firstOrNull() }
        ?: s.categories.firstNotNullOfOrNull { c -> if (Library.isHidden(s.kind, c.id)) null else s.rowItems[c.id]?.firstOrNull() }
    LaunchedEffect(firstTitle?.id) { if (hero == null && firstTitle != null) setHero(firstTitle) }

    val listState = androidx.compose.foundation.lazy.rememberLazyListState(s.rowsIndex, s.rowsOffset)
    val openTitle: (VodItem) -> Unit = {
        s.rowsIndex = listState.firstVisibleItemIndex; s.rowsOffset = listState.firstVisibleItemScrollOffset
        onOpen(it)
    }

    /** A row's heading pressed: that row full screen. */
    fun openFixed(title: String, items: List<VodItem>?) {
        if (items.isNullOrEmpty()) return
        s.rowsIndex = listState.firstVisibleItemIndex; s.rowsOffset = listState.firstVisibleItemScrollOffset
        s.fixedTitle = title.trimStart { !it.isLetterOrDigit() }; s.fixedItems = items
        s.gridMode = true; s.focusGridOnce = true
    }
    fun openGrid(categoryId: String) {
        s.fixedItems = null; s.fixedTitle = null
        s.rowsIndex = listState.firstVisibleItemIndex; s.rowsOffset = listState.firstVisibleItemScrollOffset
        s.returnTo = categoryId
        s.category = categoryId; s.items = emptyList(); s.total = 0; s.page = 0
        s.gridMode = true
        s.focusGridOnce = true
    }

    Column(Modifier.fillMaxSize()) {
        Hero(hero)
        Spacer(Modifier.height(6.dp))
        val err = s.error
        when {
            !s.catsLoaded && err != null -> Column(Modifier.fillMaxWidth().padding(top = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Couldn't load $label", fontSize = 18.sp, color = Color.White)
                Spacer(Modifier.height(6.dp))
                Text(err, fontSize = 14.sp, color = TextDim)
                Spacer(Modifier.height(16.dp))
                TvButton("Try again", onClick = { s.catsAttempt++ })
            }
            !s.catsLoaded -> CenterMessage("Loading $label…",
                if (waited >= 8) "Waiting for your provider… ${waited}s" else null, loading = true)
            s.categories.isEmpty() -> CenterMessage("No $label on this server")
            else -> {
                val rowScope = rememberCoroutineScope()
                // Moving between rows lines the row with the cursor up at the top, so it's always shown whole.
                // Only this decides where the list sits: the automatic "keep the cursor in view" scrolling
                // is switched off for the up/down list (below), because it fought with this and made the
                // rows bob up and down while moving across a row.
                var alignJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
                var alignedTo by remember { mutableStateOf(-1) }
                // Holding Up/Down: the list jumps row by row (no sliding), at a steady pace the screen can
                // keep up with, so it runs smoothly to the top or bottom instead of getting tangled.
                val held = remember { longArrayOf(0L, 0L) } // [0] = 1 while a key is held, [1] = time of last move
                fun alignRow(index: Int) {
                    if (alignedTo == index && listState.firstVisibleItemIndex == index && listState.firstVisibleItemScrollOffset == 0) return
                    alignedTo = index
                    alignJob?.cancel()
                    alignJob = if (held[0] == 1L) rowScope.launch { listState.scrollToItem(index) }
                        else rowScope.launch { delay(30); listState.animateScrollToItem(index) }
                }
                val rowSpec = LocalBringIntoViewSpec.current
                val trendRows = s.trending.withIndex().filter { (_, t) -> t.second == null || t.second!!.isNotEmpty() }
                val cats = s.categories.filter { !Library.isHidden(s.kind, it.id) }
                val rows = remember(s.kind, cats) { rowGroups(s.kind, cats) }
                CompositionLocalProvider(LocalBringIntoViewSpec provides NoAutoScroll) {
                LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.onPreviewKeyEvent { e ->
                        val k = e.nativeKeyEvent
                        if (k.keyCode != android.view.KeyEvent.KEYCODE_DPAD_UP && k.keyCode != android.view.KeyEvent.KEYCODE_DPAD_DOWN) return@onPreviewKeyEvent false
                        if (k.action == android.view.KeyEvent.ACTION_UP) { held[0] = 0L; return@onPreviewKeyEvent false }
                        if (k.repeatCount == 0) { held[0] = 0L; held[1] = android.os.SystemClock.uptimeMillis(); return@onPreviewKeyEvent false }
                        held[0] = 1L
                        val now = android.os.SystemClock.uptimeMillis()
                        // Swallow repeats that come faster than the rows can be laid out.
                        if (now - held[1] < 120) return@onPreviewKeyEvent true
                        held[1] = now
                        false
                    }) {
                    trendRows.forEachIndexed { pos, (i, t) ->
                        item("trend$i") {
                            CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) {
                            PosterRow(t.first, t.second, setHero, openTitle, onRowFocus = { alignRow(pos) }, vs = s, rowKey = "trend$i",
                                onTitleClick = { s.gridFromRow = "trend$i"; openFixed(t.first, t.second) }) }
                        }
                    }
                    val recent = s.recent
                    val recentShown = recent == null || recent.isNotEmpty()
                    if (recentShown) item("recent") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) {
                        PosterRow("🆕  Recently added", recent, setHero, openTitle, onRowFocus = { alignRow(trendRows.size) }, vs = s, rowKey = "recent",
                            onTitleClick = { s.gridFromRow = "recent"; openFixed("Recently added", recent) }) }
                    }
                    itemsIndexed(rows, key = { _, r -> r.second.first().id }) { ci, (title, members) ->
                        // One category: its own row. Several with the same heading: one row that takes a page from each in turn.
                        val key = if (members.size == 1) members[0].id else VodLoader.mergedKey(members)
                        LaunchedEffect(key) { if (members.size == 1) VodLoader.row(s, key) else VodLoader.mergedRow(s, key, members.map { it.id }) }
                        CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) {
                        PosterRow(title, s.rowItems[key], setHero, openTitle, onSeeAll = null, vs = s, rowKey = key,
                            onNearEnd = { rowScope.launch { if (members.size == 1) VodLoader.more(s, key) else VodLoader.mergedMore(s, key, members.map { it.id }) } },
                            focusSeeAll = s.returnTo == key, onSeeAllFocused = { s.returnTo = null },
                            onTitleClick = { s.gridFromRow = key; if (members.size == 1) openGrid(key) else openFixed(title, s.rowItems[key]) },
                            onRowFocus = { alignRow(trendRows.size + (if (recentShown) 1 else 0) + ci) }) }
                    }
                }
                }
            }
        }
    }
}

/** Tells a scrolling list not to move by itself when something inside it gets the cursor. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private val NoAutoScroll = object : androidx.compose.foundation.gestures.BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
}

// ---------------- search everything ----------------

/** Search results for actors and directors: photo, name and what they're known for. */
@Composable
private fun PeopleRow(people: List<ca.sanjwad.tvplayer.stalker.TmdbClient.PersonHit>?, onPick: (Int) -> Unit) {
    if (people != null && people.isEmpty()) return  // no row at all when nobody matches
    Column {
        Text("People", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
        if (people == null) { Text("Searching…", fontSize = 14.sp, color = TextDim, modifier = Modifier.padding(start = 4.dp)); return@Column }
        androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(people.size) { i ->
                val p = people[i]
                FocusBox(onClick = { onPick(p.id) }, modifier = Modifier.width(120.dp), shape = RoundedCornerShape(10.dp)) {
                    Column(Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        AsyncImage(model = p.photo, contentDescription = null, contentScale = ContentScale.Crop,
                            modifier = Modifier.size(96.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Bg))
                        Spacer(Modifier.height(6.dp))
                        Text(p.name, fontSize = 13.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (p.knownFor.isNotBlank())
                            Text(p.knownFor, fontSize = 11.sp, color = TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** Recent searches (newest first), kept on the TV so a search never has to be typed twice. */
object SearchHistory {
    private const val MAX = 12
    private fun prefs(ctx: android.content.Context) = ctx.getSharedPreferences("search_history", 0)
    fun load(ctx: android.content.Context): List<String> =
        prefs(ctx).getString("list", "").orEmpty().split('\n').filter { it.isNotBlank() }
    /** Remembered when a result is actually opened, so half-typed searches don't clutter the list. */
    fun add(ctx: android.content.Context, q: String) {
        val t = q.trim(); if (t.length < 2) return
        val list = (listOf(t) + load(ctx).filterNot { it.equals(t, ignoreCase = true) }).take(MAX)
        prefs(ctx).edit().putString("list", list.joinToString("\n")).apply()
    }
    fun clear(ctx: android.content.Context) = prefs(ctx).edit().remove("list").apply()
}

/** Keeps the last search while a result is open, so Back returns to the same results and title. */
object SearchMemory {
    var query = ""
    var channels: List<ca.sanjwad.tvplayer.stalker.Channel>? = emptyList()
    var movies: List<VodItem>? = emptyList()
    var shows: List<VodItem>? = emptyList()
    var people: List<ca.sanjwad.tvplayer.stalker.TmdbClient.PersonHit>? = emptyList()
    /** Movies/TV rows remember their place and the opened tile through this. */
    val rows = VodState("search")
    fun reset() { query = ""; channels = emptyList(); movies = emptyList(); shows = emptyList(); people = emptyList(); rows.rowScroll.clear(); rows.restoreFocus = false }
}

@Composable
fun GlobalSearch(movieType: String, showType: String, onOpen: (type: String, item: VodItem, seasonId: String?) -> Unit,
                 onPerson: (Int) -> Unit = {}) {
    val ctx = LocalContext.current
    // Empty when Search is picked from the menu; the same as before when coming back from a result.
    var query by remember { mutableStateOf(SearchMemory.query) }
    var channels by remember { mutableStateOf(SearchMemory.channels) }
    var movies by remember { mutableStateOf(SearchMemory.movies) }
    var shows by remember { mutableStateOf(SearchMemory.shows) }
    var people by remember { mutableStateOf(SearchMemory.people) }
    val restoring = remember { SearchMemory.rows.restoreFocus }
    var skipSearch by remember { mutableStateOf(restoring && SearchMemory.query.isNotBlank()) }
    val fr = remember { FocusRequester() }
    val firstChannel = remember { FocusRequester() }
    val firstMovie = remember { FocusRequester() }
    val firstShow = remember { FocusRequester() }
    // Set when the keyboard's search key is pressed: jump to the first result as soon as there is one.
    var wantResults by remember { mutableStateOf(false) }
    var favVersion by remember { mutableStateOf(0) }
    var history by remember { mutableStateOf(SearchHistory.load(ctx)) }

    LaunchedEffect(query) {
        SearchMemory.query = query
        if (skipSearch) { skipSearch = false; return@LaunchedEffect } // results are already here
        val q = query.trim()
        if (q.length < 2) { channels = emptyList(); movies = emptyList(); shows = emptyList(); people = emptyList(); return@LaunchedEffect }
        delay(500)
        channels = null; movies = null; shows = null; people = null
        // Actors and directors by name (from TMDB), so "John Candy" finds his films without knowing one first.
        launch {
            people = withContext(Dispatchers.IO) { runCatching { Session.tmdb?.searchPeople(q) }.getOrNull().orEmpty() }
        }
        val c = Session.client ?: return@LaunchedEffect
        val lower = q.lowercase()
        channels = withContext(Dispatchers.IO) {
            runCatching { c.liveChannels().filter { it.name.lowercase().contains(lower) || it.number.toString() == q }.take(40) }
                .getOrDefault(emptyList())
        }
        movies = withContext(Dispatchers.IO) { runCatching { c.search(movieType, q).filterNot { it.isSeries } }.getOrDefault(emptyList()) }
        shows = withContext(Dispatchers.IO) {
            runCatching { c.search(showType, q).let { l -> if (showType == movieType) l.filter { it.isSeries } else l } }.getOrDefault(emptyList())
        }
        SearchMemory.rows.rowScroll.clear()
    }
    SearchMemory.channels = channels; SearchMemory.movies = movies; SearchMemory.shows = shows; SearchMemory.people = people
    LaunchedEffect(wantResults, channels, movies, shows) {
        if (!wantResults) return@LaunchedEffect
        val target = when {
            !channels.isNullOrEmpty() -> firstChannel
            !movies.isNullOrEmpty() -> firstMovie
            !shows.isNullOrEmpty() -> firstShow
            channels != null && movies != null && shows != null -> { wantResults = false; null } // nothing found
            else -> null // still searching; try again when results arrive
        } ?: return@LaunchedEffect
        delay(80)
        if (runCatching { target.requestFocus() }.isSuccess) wantResults = false
    }
    LaunchedEffect(Unit) {
        if (restoring) {
            // The result's row puts the cursor back on it; if it can't, fall back to the search box.
            delay(900)
            if (SearchMemory.rows.restoreFocus) { SearchMemory.rows.restoreFocus = false; runCatching { fr.requestFocus() } }
        } else { delay(200); runCatching { fr.requestFocus() } }
    }

    Column(Modifier.fillMaxSize()) {
        SearchField(query, { query = it; wantResults = false }, "Search channels, movies and TV shows", Modifier.focusRequester(fr),
            onSearch = { wantResults = true })
        val indexStatus by produceState((Session.client?.let { ca.sanjwad.tvplayer.stalker.mainOf(it) } as? ca.sanjwad.tvplayer.stalker.StalkerClient)?.indexStatus.orEmpty()) {
            while (true) { value = (Session.client?.let { ca.sanjwad.tvplayer.stalker.mainOf(it) } as? ca.sanjwad.tvplayer.stalker.StalkerClient)?.indexStatus.orEmpty(); delay(3000) }
        }
        if (indexStatus.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text("$indexStatus  Results so far may be incomplete.", fontSize = 12.sp, color = LogoYellow, modifier = Modifier.padding(start = 4.dp))
        }
        Spacer(Modifier.height(14.dp))
        val q = query.trim()
        if (q.length < 2) {
            if (history.isEmpty()) {
                CenterMessage("Type or speak at least two letters", "Results from Live TV, Movies and TV Shows appear here. Hold OK on a channel to make it a favourite.")
            } else {
                Text("Recent searches", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.padding(start = 4.dp))
                Spacer(Modifier.height(8.dp))
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(history.size) { i ->
                        FocusBox(onClick = { query = history[i]; wantResults = true }, shape = RoundedCornerShape(24.dp)) {
                            Text("🕘  " + history[i], Modifier.padding(horizontal = 18.dp, vertical = 10.dp), fontSize = 16.sp, color = Color.White)
                        }
                    }
                    item {
                        FocusBox(onClick = { SearchHistory.clear(ctx); history = emptyList() }, shape = RoundedCornerShape(24.dp)) {
                            Text("Clear", Modifier.padding(horizontal = 18.dp, vertical = 10.dp), fontSize = 16.sp, color = TextDim)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("Hold OK on a channel in the results to make it a favourite.", fontSize = 13.sp, color = TextDim, modifier = Modifier.padding(start = 4.dp))
            }
            return@Column
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item {
                Column {
                    Text("Live TV", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
                        modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
                    val ch = channels
                    when {
                        ch == null -> Text("Searching…", color = TextDim, fontSize = 14.sp, modifier = Modifier.padding(start = 4.dp))
                        ch.isEmpty() -> Text("No channels match", color = TextDim, fontSize = 14.sp, modifier = Modifier.padding(start = 4.dp))
                        else -> LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(ch.size) { i ->
                                val c = ch[i]
                                val fav = favVersion.let { ca.sanjwad.tvplayer.Library.isFavourite(c.id) }
                                FocusBox(onClick = {
                                    Session.channels = ch
                                    SearchHistory.add(ctx, query)
                                    ctx.startActivity(android.content.Intent(ctx, ca.sanjwad.tvplayer.PlayerActivity::class.java).putExtra("live_index", i))
                                }, onLongClick = {
                                    // Hold OK on a channel to add it to (or remove it from) favourites.
                                    ca.sanjwad.tvplayer.Library.toggleFavourite(c); favVersion++
                                    val now = ca.sanjwad.tvplayer.Library.isFavourite(c.id)
                                    android.widget.Toast.makeText(ctx, if (now) "★  ${c.name} added to favourites" else "${c.name} removed from favourites",
                                        android.widget.Toast.LENGTH_SHORT).show()
                                }, modifier = (if (i == 0) Modifier.focusRequester(firstChannel) else Modifier).width(150.dp), shape = RoundedCornerShape(8.dp)) {
                                    Column(Modifier.padding(8.dp)) {
                                        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(6.dp)).background(Bg)) {
                                            AsyncImage(model = c.logo, contentDescription = null, modifier = Modifier.fillMaxSize().padding(10.dp),
                                                contentScale = ContentScale.Fit)
                                            if (fav) Text("★", Modifier.align(Alignment.TopEnd).padding(4.dp), fontSize = 18.sp, color = Gold)
                                        }
                                        Spacer(Modifier.height(4.dp))
                                        Text((if (c.number > 0) "${c.number}  " else "") + c.name, fontSize = 12.sp, color = Color.White,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item { PosterRow("Movies", movies, {}, { SearchHistory.add(ctx, query); onOpen(movieType, it, null) }, firstItem = Modifier.focusRequester(firstMovie),
                vs = SearchMemory.rows, rowKey = "movies") }
            item { PosterRow("TV Shows", shows, {}, { SearchHistory.add(ctx, query); onOpen(showType, it, null) }, firstItem = Modifier.focusRequester(firstShow),
                vs = SearchMemory.rows, rowKey = "shows") }
            item { PeopleRow(people) {
                SearchHistory.add(ctx, query)
                // Back from the person keeps these results (the cursor returns to the search box).
                SearchMemory.rows.focusRow = "people"; SearchMemory.rows.restoreFocus = true
                onPerson(it)
            } }
        }
    }
}

// ---------------- smart My List ----------------

@Composable
private fun ResumeMenu(
    p: ca.sanjwad.tvplayer.Progress,
    onResume: () -> Unit, onStart: () -> Unit, onPage: () -> Unit, onRemove: () -> Unit, onDismiss: () -> Unit,
) {
    val first = remember { FocusRequester() }
    BackHandler(onBack = onDismiss)
    LaunchedEffect(Unit) { delay(100); runCatching { first.requestFocus() } }
    val left = ((p.durMs - p.posMs) / 60_000).coerceAtLeast(1)
    Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
        Column(Modifier.width(440.dp).clip(RoundedCornerShape(14.dp)).background(Panel).padding(24.dp)) {
            Text(p.title, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (p.subtitle.isNotBlank() && p.seriesId != null) Text(p.subtitle, fontSize = 14.sp, color = TextDim, maxLines = 1)
            Spacer(Modifier.height(16.dp))
            listOf(
                "▶   Resume  ·  ${left}m left" to onResume,
                "⟲   Play from the start" to onStart,
                (if (p.seriesId != null) "☰   Go to the show page" else "☰   Go to the movie page") to onPage,
                "✕   Remove from Continue watching" to onRemove,
            ).forEachIndexed { i, (label, action) ->
                FocusBox(onClick = action, modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
                    .then(if (i == 0) Modifier.focusRequester(first) else Modifier), shape = RoundedCornerShape(8.dp)) {
                    Text(label, Modifier.padding(horizontal = 14.dp, vertical = 11.dp), fontSize = 16.sp,
                        color = if (i == 3) ErrorRed else Color.White)
                }
            }
        }
    }
}

private data class ShowStatus(val badge: String, val seasonId: String?, val group: Int)

/** The last worked-out status of each saved show, kept on the TV so My List is right straight after a restart. */
private object ShowStatusStore {
    fun load(ctx: android.content.Context): MutableMap<String, ShowStatus> {
        val out = HashMap<String, ShowStatus>()
        val raw = ctx.getSharedPreferences("mylist_status", android.content.Context.MODE_PRIVATE).getString("s", null) ?: return out
        runCatching {
            val o = org.json.JSONObject(raw)
            for (k in o.keys()) { val a = o.getJSONArray(k)
                out[k] = ShowStatus(a.getString(0), a.optString(1).ifEmpty { null }, a.getInt(2)) }
        }
        return out
    }
    fun save(ctx: android.content.Context, m: Map<String, ShowStatus>) {
        val o = org.json.JSONObject()
        for ((k, v) in m) o.put(k, org.json.JSONArray().put(v.badge).put(v.seasonId ?: "").put(v.group))
        ctx.getSharedPreferences("mylist_status", android.content.Context.MODE_PRIVATE).edit().putString("s", o.toString()).apply()
    }
}

@Composable
fun MyListScreen(onOpen: (type: String, item: VodItem, seasonId: String?) -> Unit, movieType: String = "vod", showType: String = "series") {
    val saved = Library.myList
    val watched = Library.watched
    val (hero, setHero) = rememberHero()
    val listCtx = LocalContext.current
    // Episode lists are kept fresh in the background (EpisodeCheck); this only tops up anything
    // missing or more than half an hour old. Until a list arrives, the last known status is shown.
    val epVersion = ca.sanjwad.tvplayer.EpisodeCheck.version.intValue
    LaunchedEffect(saved.map { it.item.id }) {
        withContext(Dispatchers.IO) { runCatching { ca.sanjwad.tvplayer.EpisodeCheck.refresh(maxAgeMs = 30 * 60_000L) } }
    }
    val lastKnown = remember { ShowStatusStore.load(listCtx) }

    fun status(item: VodItem): ShowStatus? {
        epVersion
        val seasons = Session.seasonCache[item.id] ?: return lastKnown[item.id]
        val last = watched[item.id]
        val next = Library.nextEpisode(seasons, last)
        val st = when {
            next == null -> ShowStatus("Caught up", null, 2)
            last == null -> ShowStatus("S${next.third.first} E${next.third.second}", next.first.id, 1)
            else -> ShowStatus("S${next.third.first} E${next.third.second}", next.first.id, 0)
        }
        if (lastKnown[item.id] != st) { lastKnown[item.id] = st; ShowStatusStore.save(listCtx, lastKnown) }
        return st
    }

    val shows = saved.filter { it.item.isSeries }
    val movies = saved.filter { !it.item.isSeries }
    val withStatus = shows.map { it to status(it.item) }
    val newEps = withStatus.filter { it.second?.group == 0 }
    val notStarted = withStatus.filter { it.second?.group == 1 }
    val caughtUp = withStatus.filter { it.second?.group == 2 }
    val checking = withStatus.filter { it.second == null }

    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val resume = Library.progress.values.sortedByDescending { it.updated }
    val sent = ca.sanjwad.tvplayer.Share.inbox.value + ca.sanjwad.tvplayer.Share.phoneMissing.value
    val sentByMe = ca.sanjwad.tvplayer.Share.outbox.value
    var unsend by remember { mutableStateOf<ca.sanjwad.tvplayer.Share.Item?>(null) }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) {
        runCatching { ca.sanjwad.tvplayer.Share.refreshInbox() }; runCatching { ca.sanjwad.tvplayer.Share.processPhone() }
    } }
    if (saved.isEmpty() && resume.isEmpty() && sent.isEmpty() && sentByMe.isEmpty()) {
        CenterMessage("Your list is empty", "Open any movie or show and choose ＋ My List.")
        return
    }

    var menuFor by remember { mutableStateOf<ca.sanjwad.tvplayer.Progress?>(null) }
    // Sent-to-you titles stay until someone chooses to remove them (hold OK, then confirm).
    var removeSent by remember { mutableStateOf<ca.sanjwad.tvplayer.Share.Item?>(null) }
    // Find a shared title in this TV's own library (friends may have a different provider) and open it.
    fun openShared(it: ca.sanjwad.tvplayer.Share.Item) {
        scope.launch {
            val type = if (it.series) showType else movieType
            val hit = withContext(Dispatchers.IO) {
                runCatching {
                    val want = ca.sanjwad.tvplayer.stalker.TitleMatch.norm(it.title)
                    val y = it.year.take(4).toIntOrNull()
                    Session.client?.search(type, it.title).orEmpty()
                        .filter { r -> r.isSeries == it.series || type != movieType || showType != movieType }
                        .filter { r -> ca.sanjwad.tvplayer.stalker.TitleMatch.norm(r.name) == want }
                        .sortedBy { r -> val ry = r.year.take(4).toIntOrNull(); if (y == null || ry == null) 1 else kotlin.math.abs(ry - y) }
                        .firstOrNull()
                }.getOrNull()
            }
            if (hit != null) onOpen(type, hit, null)
            else android.widget.Toast.makeText(ctx, "${it.title} isn't on your service. Hold OK to remove it.",
                android.widget.Toast.LENGTH_LONG).show()
        }

    }


    fun resumePlay(p: ca.sanjwad.tvplayer.Progress, fromStart: Boolean = false) {
        scope.launch {
            val url = withContext(Dispatchers.IO) {
                runCatching { Session.client?.createLink("vod", p.cmd, "", null) }.getOrNull()
            } ?: p.cmd
            ctx.startActivity(android.content.Intent(ctx, ca.sanjwad.tvplayer.PlayerActivity::class.java)
                .putExtra("url", url).putExtra("cmd", p.cmd).putExtra("key", p.key).putExtra("title", p.title)
                .putExtra("subtitle", p.subtitle).putExtra("poster", p.poster).putExtra("series_id", p.seriesId)
                .putExtra("from_start", fromStart))
        }
    }

    fun openTitlePage(p: ca.sanjwad.tvplayer.Progress) {
        val sid = p.seriesId
        if (sid != null) {
            val show = Library.myList.firstOrNull { it.item.id == sid }
            if (show != null) onOpen(show.type, show.item, null)
            else onOpen("series", VodItem(sid, p.title, "", p.poster, "", true, "", ""), null)
        } else {
            val id = p.key.removePrefix("m:")
            onOpen("vod", VodItem(id, p.title, "", p.poster, p.cmd, false, p.subtitle, ""), null)
        }
    }

    @Composable
    fun showRow(title: String, rows: List<Pair<ca.sanjwad.tvplayer.SavedItem, ShowStatus?>>) {
        if (rows.isEmpty()) return
        val byId = rows.associate { it.first.item.id to it }
        PosterRow(title, rows.map { it.first.item }, setHero,
            onOpen = { item -> byId[item.id]?.let { (sv, st) -> onOpen(sv.type, item, st?.seasonId) } },
            badgeFor = { item -> byId[item.id]?.second?.badge })
    }

    /** Things you're partway through, with the time left; OK offers Resume / Start again / Details. */
    @Composable
    fun resumeRow(title: String, list: List<ca.sanjwad.tvplayer.Progress>) {
        if (list.isEmpty()) return
        val byKey = list.associateBy { it.key }
        val tiles = list.map { p ->
            VodItem(id = p.key, name = if (p.subtitle.isNotBlank() && p.seriesId != null) "${p.title} · ${p.subtitle}" else p.title,
                description = p.subtitle, poster = p.poster, cmd = p.cmd, isSeries = false, year = "", rating = "")
        }
        PosterRow(title, tiles, { v ->
            byKey[v.id]?.let { p ->
                val series = p.seriesId != null
                setHero(VodItem(id = p.seriesId ?: p.key.removePrefix("m:"), name = p.title,
                    description = if (series) p.subtitle else "", poster = p.poster, cmd = p.cmd, isSeries = series,
                    year = if (series) "" else p.subtitle, rating = ""))
            }
        },
            onOpen = { v -> byKey[v.id]?.let { menuFor = it } },
            badgeFor = { v -> byKey[v.id]?.let { "${((it.durMs - it.posMs) / 60_000).coerceAtLeast(1)}m left" } })
    }

    val firstSaved = (newEps + notStarted + caughtUp).firstOrNull()?.first?.item ?: movies.firstOrNull()?.item
    LaunchedEffect(firstSaved?.id) { if (hero == null && firstSaved != null) setHero(firstSaved) }
    Column(Modifier.fillMaxSize()) {
        Hero(hero)
        // Moving to a row lines it up right under the picture, so the row above never peeks out as a
        // cut-off strip. The list only moves for that; rows still scroll sideways as normal.
        val listState = androidx.compose.foundation.lazy.rememberLazyListState()
        val listScope = rememberCoroutineScope()
        val rowSpec = LocalBringIntoViewSpec.current
        // Where each row sits in the list (rows above the screen aren't "visible", so look it up here).
        val rowIndex = remember { HashMap<String, Int>() }
        fun align(key: String) {
            val idx = rowIndex[key] ?: listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.index ?: return
            if (listState.firstVisibleItemIndex == idx && listState.firstVisibleItemScrollOffset == 0) return
            listScope.launch { listState.animateScrollToItem(idx) }
        }
        var nextIndex = 0
        fun androidx.compose.foundation.lazy.LazyListScope.row(key: String, content: @Composable () -> Unit) = run { rowIndex[key] = nextIndex++ }.let { item(key) {
            Box(Modifier.onFocusChanged { if (it.hasFocus) align(key) }) {
                CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) { content() }
            }
        } }
        CompositionLocalProvider(LocalBringIntoViewSpec provides NoAutoScroll) {
        LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            nextIndex = 0; rowIndex.clear()
            // Titles friends sent with "Send to…". OK finds it on your service; hold OK to remove it.
            if (sent.isNotEmpty()) row("r1") {
                Column {
                    Text("📨  Sent to you", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
                        modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
                    androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(sent.size) { i ->
                            val it = sent[i]
                            val v = VodItem(it.id, it.title, "", it.poster, "", it.series, it.year, "")
                            PosterTile(v, onFocus = {
                                setHero(v.copy(description = "Sent by ${it.from}" + if (it.note.isNotBlank()) ": \"${it.note}\"" else "."))
                            }, badge = "From ${it.from}", onLongClick = { removeSent = it }) {
                                openShared(it)
                            }
                        }
                    }
                }
            }
            // Grouped by kind: shows first, then movies (to start, then the ones you're partway through).
            row("r2") { showRow("Shows — new episodes", newEps) }
            row("r3") { resumeRow("Shows — continue watching", resume.filter { it.seriesId != null }) }
            row("r4") { showRow("Shows — start watching", notStarted) }
            row("r5") { showRow("Checking for new episodes…", checking) }
            val resumeMovies = resume.filter { it.seriesId == null }
            val partway = resumeMovies.map { it.key.removePrefix("m:") }.toSet()
            val toStart = movies.filter { it.item.id !in partway }
            if (toStart.isNotEmpty()) row("r6") {
                val byId = toStart.associateBy { it.item.id }
                PosterRow("Movies — to start", toStart.map { it.item }, setHero,
                    onOpen = { item -> byId[item.id]?.let { onOpen(it.type, item, null) } })
            }
            row("r7") { resumeRow("Movies — continue watching", resumeMovies) }
            row("r8") { showRow("Shows — caught up, waiting for new episodes", caughtUp) }
            // Right at the bottom: what this household has sent to friends.
            if (sentByMe.isNotEmpty()) row("r9") {
                Column {
                    Text("📤  Sent by you", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
                        modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
                    androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(sentByMe.size) { i ->
                            val it = sentByMe[i]
                            val v = VodItem("out:" + it.id, it.title, "", it.poster, "", it.series, it.year, "")
                            val whenSent = android.text.format.DateUtils.getRelativeTimeSpanString(it.at).toString()
                            PosterTile(v, onFocus = { setHero(v.copy(description = "You sent this to ${it.to} $whenSent.")) },
                                badge = "To ${it.to}", onLongClick = { unsend = it }) { openShared(it) }
                        }
                    }
                }
            }
        }
        }
    }
    removeSent?.let { r ->
        WatchedMenu("Remove \"${r.title}\" from Sent to you?", listOf(
            "Keep it" to {},
            "Remove" to {
                if (r.from == "your phone") ca.sanjwad.tvplayer.Share.dismissPhone(r.id) else ca.sanjwad.tvplayer.Share.dismiss(r.id)
                android.widget.Toast.makeText(ctx, "Removed ${r.title}", android.widget.Toast.LENGTH_SHORT).show()
            },
        ), onClose = { removeSent = null })
    }
    unsend?.let { r ->
        WatchedMenu("Remove \"${r.title}\" from Sent by you?", listOf(
            "Keep it" to {},
            "Remove" to { ca.sanjwad.tvplayer.Share.unsend(r.id) },
        ), onClose = { unsend = null })
    }
    menuFor?.let { p ->
        ResumeMenu(p,
            onResume = { menuFor = null; resumePlay(p) },
            onStart = { menuFor = null; resumePlay(p, fromStart = true) },
            onPage = { menuFor = null; openTitlePage(p) },
            onRemove = { menuFor = null; Library.removeProgress(p.key) },
            onDismiss = { menuFor = null })
    }
}
