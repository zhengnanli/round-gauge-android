package dev.roundgauge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dev.roundgauge.nav.Route
import dev.roundgauge.search.Place

@Composable
fun Ui.SearchBar() = Row(
    Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(26.dp)).background(colors.panel).beside(18.dp).padding(start = 18.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Field(
        words, ::type, hint, Modifier.weight(1f).focusRequester(focus).onFocusChanged { typing = it.isFocused; if (it.isFocused) { listing = true; page = null } }, // the menu would cover what it finds
        KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search), done = release,
    )
    if (searching || homing) IconButton(Icon.CLOSE, "Close the search", colors.soft) { stopTyping(); homing = false }
    IconButton(Icon.MENU, "Menu", size = 44.dp) { stopTyping(); page = if (page == null) Page.MENU else null }
}

private val KINDS = listOf("Banks" to "bank", "Gas" to "gas station", "Food" to "restaurant", "Stores" to "supermarket")

@Composable
fun Ui.Shortcuts() = Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
    val ground = colors.panel
    Chip("Home", ground = ground) { model.home?.let(::choose) ?: findHome() }
    model.parked?.let { Chip("My car", ground = ground) { choose(it) } }
    for ((name, kind) in KINDS) Chip(name, ground = ground) { type(kind) }
}

@Composable
fun Ui.Results() {
    val finder = model.finder
    val found by finder.results.collectAsState()
    val recent by finder.recent.collectAsState()
    val saved by finder.saved.collectAsState()
    val scroll = rememberScrollState()
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(scroll.isScrollInProgress) { if (scroll.isScrollInProgress) keyboard?.hide() } // more room for the list
    Column(Modifier.padding(top = 8.dp).fillMaxWidth().heightIn(max = 440.dp).clip(RoundedCornerShape(22.dp)).background(colors.panel).beside()) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(scroll)) {
            if (words.isEmpty()) {
                screen.Paste(::type)
                model.home?.let { Row(it, Icon.HOME) }
                model.parked?.takeIf { !model.link.isReady }?.let { Row(it, Icon.CAR) }
                for (p in saved) Row(p, Icon.SAVED) { asks = Ui.Question("Remove from the saved places?", p.name, "Remove") { finder.save(p, null) } }
                for (p in recent) Row(p, Icon.CLOCK) { asks = Ui.Question("Remove from the history?", p.name, "Remove") { finder.keep(p, first = false) } }
                if (recent.isNotEmpty()) Tap("Clear the history", 15, colors.soft) { finder.forgetRecent() }
                if (recent.isEmpty() && saved.isEmpty()) Words("A place, an address, a link of Google Maps or Apple Maps, or coordinates", 15, colors.soft, Modifier.padding(18.dp, 12.dp))
            } else {
                for (p in found.places) Row(p, Icon.PIN)
                if (found.state.isNotEmpty()) Words(found.state, 16, colors.soft, Modifier.padding(18.dp, 12.dp))
            }
        }
        // Below the list, so that it is always on the screen
        val more = found.more
        if (words.isNotEmpty() && more != null) Column(Modifier.fillMaxWidth().combinedClickable { release(); more() }.padding(18.dp, 10.dp)) {
            Words(if (found.places.isEmpty() && dev.roundgauge.search.SharedLink.find(words) != null) "Ask the server" else "Search the internet", 16, colors.accent, bold = true)
            Words("Photon sees the words and the area. The US Census Bureau sees an address.", 13, colors.soft)
        }
    }
}

@Composable
fun Tap(text: String, size: Int = 16, ink: androidx.compose.ui.graphics.Color = colors.accent, action: () -> Unit) =
    Words(text, size, ink, Modifier.fillMaxWidth().combinedClickable(onClick = action).padding(18.dp, 12.dp), bold = ink == colors.accent)

@Composable
private fun Ui.Row(p: Place, icon: Icon, held: (() -> Unit)? = null) = Row(
    Modifier.fillMaxWidth().combinedClickable(onLongClick = held, onClick = { choose(p) }).testTag("result").padding(18.dp, 9.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Icon(icon, colors.soft, 20.dp)
    Column {
        Words(p.name, 16)
        val far = model.fix?.let { Route.distance(Route.meters(it.point, p.point), model.miles) }
        val more = dotted(far, p.detail)
        if (more.isNotEmpty()) Words(more, 14, colors.soft)
    }
}
