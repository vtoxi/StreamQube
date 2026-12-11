package com.vtoxi.streamqube

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.PopupMenu
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale
import kotlin.concurrent.thread

private val GENRES = listOf(
    "pop", "rock", "news", "jazz", "classical", "talk", "dance", "hits", "oldies", "country", "hip hop",
    "electronic", "folk", "sports", "religious", "islamic", "christian", "chillout", "80s", "90s"
)

/** Live TV (free list and your own playlists) or internet radio, depending on how it was created. */
class ChannelsFragment : Screen(R.layout.fragment_channels) {
    private class Holder(view: View) : RecyclerView.ViewHolder(view)

    private val radio by lazy { arguments?.getBoolean("radio") == true }
    private val favouriteKey get() = if (radio) "radio" else "favourites"
    private val rowIcon get() = if (radio) R.drawable.ic_radio else R.drawable.ic_tv

    private var items: List<Station> = emptyList()
    private var playlist: String? = null
    private var shown: List<Station> = emptyList()
    private var country = ""
    private var category = ""
    private var request = 0
    private var loading = false
    private var checking = false
    private var favourites: Set<String> = emptySet()
    private var working: Set<String> = emptySet()
    private var broken: Set<String> = emptySet()
    private val adapter = Adapter()
    private var back: OnBackPressedCallback? = null

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val name = uri.lastPathSegment.orEmpty().substringAfterLast('/').substringAfterLast(':')
        Saved.add(ctx, "playlists", Station(name, uri.toString(), "File"))
        openPlaylist(Station(name, uri.toString()))
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        findViewById<RecyclerView>(R.id.list).apply {
            layoutManager = LinearLayoutManager(ctx)
            adapter = this@ChannelsFragment.adapter
        }
        findViewById<MaterialButtonToggleGroup>(R.id.kind).check(if (radio) R.id.kindRadio else R.id.kindTv)
        findViewById<View>(R.id.kindTv).setOnClickListener { (activity as? MainActivity)?.showLive(false) }
        findViewById<View>(R.id.kindRadio).setOnClickListener { (activity as? MainActivity)?.showLive(true) }
        val input = findViewById<EditText>(R.id.input)
        input.hint = if (radio) "Search stations" else "Search channels"
        input.doAfterTextChanged { render() }
        input.setOnEditorActionListener { _, action, _ ->
            val search = action == EditorInfo.IME_ACTION_SEARCH
            if (search && radio) load()
            search
        }
        val prefs = filterPrefs()
        country = prefs.getString("${favouriteKey}Country", "").orEmpty()
        category = prefs.getString("${favouriteKey}Category", "").orEmpty()
        findViewById<Chip>(R.id.country).apply {
            closeIconContentDescription = "Show all countries"
            setOnCloseIconClickListener { setFilters("", category) }
        }
        findViewById<Chip>(R.id.category).apply {
            closeIconContentDescription = if (radio) "Show all genres" else "Show all categories"
            setOnCloseIconClickListener { setFilters(country, "") }
        }
        findViewById<View>(R.id.country).setOnClickListener { chooseCountry() }
        findViewById<View>(R.id.category).setOnClickListener { chooseCategory() }
        findViewById<Chip>(R.id.favourites).setOnCheckedChangeListener { _, _ -> render() }
        findViewById<Chip>(R.id.hideBroken).setOnCheckedChangeListener { _, _ -> render() }
        findViewById<View>(R.id.menu).setOnClickListener { showMenu(it) }
        findViewById<View>(R.id.retry).setOnClickListener { load() }
        back = object : OnBackPressedCallback(playlist != null) {
            override fun handleOnBackPressed() {
                playlist = null
                load()
            }
        }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, back!!)
        // coming back to the tab keeps the list that was already loaded
        if (items.isEmpty()) load() else render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    /** Fetches the list for the current filters; the answer of an older request is ignored. */
    private fun load() {
        back?.isEnabled = playlist != null
        if (playlist != null) return render()
        val words = findViewById<EditText>(R.id.input).text.toString().trim()
        if (radio && isStreamUrl(words)) return play(listOf(Station(words.substringAfter("://"), words)), 0)
        val context = applicationContext
        val countryNow = country
        val categoryNow = category
        fetch({ if (radio) searchRadio(words, countryNow, categoryNow) else freeChannels(context) }) {
            items = it
            loadGuide()
        }
    }

    private fun fetch(work: () -> List<Station>, done: (List<Station>) -> Unit) {
        val mine = ++request
        loading = true
        findViewById<View>(R.id.loading).visibility = View.VISIBLE
        findViewById<View>(R.id.retry).visibility = View.GONE
        findViewById<TextView>(R.id.note).text = "Loading…"
        thread {
            val result = runCatching(work)
            runOnUiThread {
                if (mine != request) return@runOnUiThread
                loading = false
                findViewById<View>(R.id.loading).visibility = View.INVISIBLE
                result.onSuccess {
                    done(it)
                    back?.isEnabled = playlist != null
                    render()
                }.onFailure {
                    findViewById<TextView>(R.id.note).text = "Could not load: ${it.message}"
                    findViewById<View>(R.id.retry).visibility = View.VISIBLE
                }
            }
        }
    }

    private fun openPlaylist(source: Station, save: Boolean = false) {
        val resolver = contentResolver
        fetch({
            val text = if (source.url.startsWith("content:"))
                resolver.openInputStream(Uri.parse(source.url))!!.use { it.readLimited() }
            else fetchText(source.url)
            // a playlist that names its own TV guide gets it without asking
            guideAddress(text)?.let { address -> if (address !in Guide.addresses(applicationContext)) Guide.add(applicationContext, address) }
            parseM3u(text).also { check(it.isNotEmpty()) { "No channels in that playlist" } }
        }) {
            loadGuide()
            if (save) Saved.add(applicationContext, "playlists", Station(source.name, source.url, "${it.size} channels"))
            items = it
            playlist = source.name
            findViewById<EditText>(R.id.input).text.clear()
        }
    }

    /** Reads the TV guide in the background, then shows what is on. */
    private fun loadGuide(force: Boolean = false) {
        if (radio || Guide.addresses(applicationContext).isEmpty()) return
        val context = applicationContext
        thread {
            runCatching { Guide.refresh(context, force) }
            runOnUiThread { render() }
        }
    }

    private fun guideSettings() {
        val addresses = Guide.addresses(ctx)
        if (addresses.isEmpty()) return askGuide()
        val actions = addresses.map { address -> "Remove $address" to { Guide.setAddresses(ctx, addresses - address); render() } } +
            listOf("Add a guide address (XMLTV)" to { askGuide() }, "Refresh the guide now" to { loadGuide(force = true); toast("Refreshing the guide…") })
        MaterialAlertDialogBuilder(ctx)
            .setTitle("TV guide")
            .setItems(actions.map { it.first }.toTypedArray()) { _, i -> actions[i].second() }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun askGuide() {
        val input = EditText(ctx).apply { hint = "https://…/guide.xml.gz"; isSingleLine = true }
        MaterialAlertDialogBuilder(ctx)
            .setTitle("TV guide address")
            .setMessage("An XMLTV address (.xml or .xml.gz) shows what is on each channel. Playlists that name a guide add it by themselves.")
            .setView(input)
            .setPositiveButton("Add") { _, _ ->
                val url = input.text.toString().trim()
                if (!url.startsWith("http")) return@setPositiveButton toast("Enter a full address")
                Guide.add(ctx, url)
                loadGuide(force = true)
                toast("Loading the guide…")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showSchedule(station: Station) {
        val format = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
        val list = Guide.schedule(station.tvgId).filter { it.stop > System.currentTimeMillis() }
        MaterialAlertDialogBuilder(ctx)
            .setTitle(station.name)
            .setItems(list.map { "${format.format(java.util.Date(it.start))}  ${it.title}" }.toTypedArray(), null)
            .setPositiveButton("Watch") { _, _ -> play(listOf(station), 0) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun filterPrefs() = getSharedPreferences("prism", android.content.Context.MODE_PRIVATE)

    /** Applies and remembers the filters, separately for television and radio. */
    private fun setFilters(newCountry: String, newCategory: String) {
        country = newCountry
        category = newCategory
        filterPrefs().edit().putString("${favouriteKey}Country", country).putString("${favouriteKey}Category", category).apply()
        if (radio) load() else render()
    }

    private fun countryName(code: String): String {
        val iso = if (code == "uk") "GB" else code.uppercase()
        return Locale("", iso).displayCountry.ifEmpty { iso }
    }

    private fun categories(station: Station) = station.details.split(';').filter { it.isNotBlank() }

    private fun render() {
        if (view == null) return
        val words = findViewById<EditText>(R.id.input).text.toString().trim()
        val onlyFavourites = findViewById<Chip>(R.id.favourites).isChecked
        val saved = Saved.list(ctx, favouriteKey)
        favourites = saved.map { it.url }.toSet()
        working = Health.working(ctx)
        broken = Health.broken(ctx)
        findViewById<Chip>(R.id.country).text = if (country.isEmpty()) "All countries" else countryName(country)
        findViewById<Chip>(R.id.category).text =
            category.ifEmpty { if (radio) "All genres" else "All categories" }

        findViewById<Chip>(R.id.country).isCloseIconVisible = country.isNotEmpty()
        findViewById<Chip>(R.id.category).isCloseIconVisible = category.isNotEmpty()

        val source = if (onlyFavourites) saved else items
        // radio is filtered by the server; television and favourites are filtered here
        var list = if (radio && !onlyFavourites) source else source.filter {
            it.name.contains(words, ignoreCase = true) &&
                (onlyFavourites || (country.isEmpty() || it.country == country) &&
                    (category.isEmpty() || category in categories(it)))
        }
        if (findViewById<Chip>(R.id.hideBroken).isChecked) list = list.filterNot { it.url in broken }
        // your own playlists head the unfiltered television list
        val playlists = if (!radio && !onlyFavourites && playlist == null && words.isEmpty() && country.isEmpty() && category.isEmpty())
            Saved.list(ctx, "playlists").map { it.copy(details = "Your playlist · long-press to remove", logo = "playlist") }
        else emptyList()
        shown = playlists + list
        adapter.notifyDataSetChanged()
        findViewById<TextView>(R.id.note).text = when {
            loading && !onlyFavourites -> "Loading…"
            onlyFavourites && saved.isEmpty() -> "Tap the star on a ${if (radio) "station" else "channel"} to keep it here."
            list.isEmpty() -> "Nothing matches. Clear the search or filters."
            playlist != null -> "$playlist · ${list.size} channels"
            radio -> "${list.size} stations from radio-browser.info" + if (words.isNotEmpty()) " · press search to look up" else ""
            else -> "${list.size} channels. Free public streams listed by iptv-org; some are offline."
        }
    }

    private fun chooseCountry() {
        val codes = if (radio) Locale.getISOCountries().map { it.lowercase() }
        else items.map { it.country }.filter { it.isNotEmpty() }.distinct()
        pick("Country", "All countries", codes.sortedBy(::countryName), ::countryName) { setFilters(it, category) }
    }

    private fun chooseCategory() {
        val names = if (radio) GENRES else items.flatMap(::categories).distinct()
        pick(if (radio) "Genre" else "Category", "All", names.sorted(), { it }) { setFilters(country, it) }
    }

    private fun pick(title: String, all: String, values: List<String>, label: (String) -> String, set: (String) -> Unit) {
        if (values.isEmpty()) return toast("The list is still loading")
        searchPick(ctx, title, listOf(all) + values.map(label)) { i ->
            set(if (i == 0) "" else values[i - 1])
        }
    }

    private fun showMenu(anchor: View) {
        PopupMenu(ctx, anchor).apply {
            val check = menu.add("Check which are online").setEnabled(!checking)
            val add = if (radio) menu.add("Add station by address") else menu.add("Add playlist address")
            val file = if (radio) null else menu.add("Open playlist file")
            val guide = if (radio) null else menu.add("TV guide")
            setOnMenuItemClickListener {
                when (it) {
                    check -> checkShown()
                    add -> askAddress()
                    file -> pickFile.launch(arrayOf("*/*"))
                    guide -> guideSettings()
                }
                true
            }
            show()
        }
    }

    private fun askAddress() {
        val input = EditText(ctx).apply {
            hint = "https://"
            isSingleLine = true
        }
        MaterialAlertDialogBuilder(ctx)
            .setTitle(if (radio) "Station address" else "Playlist address (.m3u)")
            .setView(input)
            .setPositiveButton("Add") { _, _ ->
                val url = input.text.toString().trim()
                if (!isStreamUrl(url)) return@setPositiveButton toast("Enter a full address")
                val name = Uri.parse(url).host ?: url
                if (radio) {
                    Saved.add(ctx, "radio", Station(name, url, "Added by you"))
                    findViewById<Chip>(R.id.favourites).isChecked = true
                    render()
                } else openPlaylist(Station(name, url), save = true)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Tries the first entries on screen; the whole list is far too big to test. */
    private fun checkShown() {
        val urls = shown.filter { it.logo != "playlist" }.take(100).map { it.url }
        val context = applicationContext
        if (urls.isEmpty()) return toast("Nothing to check")
        if (!Health.online(context)) return toast("No internet connection")
        checking = true
        toast("Checking ${urls.size}…")
        thread {
            val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
            urls.forEach { url -> pool.execute { Health.reachable(url)?.let { Health.mark(context, url, it) } } }
            pool.shutdown()
            pool.awaitTermination(5, java.util.concurrent.TimeUnit.MINUTES)
            runOnUiThread {
                checking = false
                render()
                val bad = Health.broken(context)
                toast("${urls.count { it in bad }} of ${urls.size} did not answer")
            }
        }
    }

    private fun toggleFavourite(station: Station) {
        if (station.url in favourites) Saved.remove(ctx, favouriteKey, station.url)
        else {
            val details = listOfNotNull(
                station.country.takeIf { it.isNotEmpty() }?.let(::countryName),
                station.details.replace(";", ", ").takeIf { it.isNotBlank() }
            ).joinToString(" · ")
            Saved.add(ctx, favouriteKey, station.copy(details = details))
        }
        render()
    }

    private fun channelMenu(station: Station) {
        val url = station.url
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions.add("Report: not working" to { Health.mark(ctx, url, false) })
        if (url in broken || url in working) actions.add("Clear the mark" to { Health.mark(ctx, url, null) })
        if (!radio && Guide.schedule(station.tvgId).isNotEmpty()) actions.add(0, "TV guide" to { showSchedule(station) })
        if (!radio) actions.add("Report to iptv-org (opens browser)" to { reportUpstream(station) })
        MaterialAlertDialogBuilder(ctx)
            .setTitle(station.name)
            .setItems(actions.map { it.first }.toTypedArray()) { _, i ->
                actions[i].second()
                render()
            }
            .show()
    }

    /** Nothing is sent by the app: the details are copied for the user to paste into their report. */
    private fun reportUpstream(station: Station) {
        Health.mark(ctx, station.url, false)
        getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("channel", "${station.name}\n${station.url}"))
        toast("Channel name and address copied. Paste them into the report.")
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/iptv-org/iptv/issues/new/choose"))) }
    }

    private fun confirmRemove(station: Station) {
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Remove ${station.name}?")
            .setPositiveButton("Remove") { _, _ ->
                Saved.remove(ctx, "playlists", station.url)
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun play(list: List<Station>, index: Int) =
        PlayQueue.play(ctx, list.map { Uri.parse(it.url) to it.name }, index)

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = shown.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(stationRow(parent))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val station = shown[position]
            val view = holder.itemView
            if (station.logo == "playlist") {
                bindStation(view, station, R.drawable.ic_folder, null, null)
                view.setOnClickListener { openPlaylist(station) }
                view.setOnLongClickListener {
                    confirmRemove(station)
                    true
                }
                return
            }
            // what is on now replaces the country and category, which matter less once a guide is there
            val details = Guide.nowNext(station.tvgId) ?: if (station.country.isEmpty()) station.details else
                listOf(countryName(station.country), station.details.replace(";", ", "))
                    .filter { it.isNotBlank() }.joinToString(" · ")
            val health = if (station.url in broken) false else if (station.url in working) true else null
            bindStation(view, station.copy(details = details), rowIcon, station.url in favourites, health) {
                toggleFavourite(station)
            }
            view.setOnClickListener {
                val playable = shown.filter { it.logo != "playlist" }
                play(playable, playable.indexOfFirst { it.url == station.url }.coerceAtLeast(0))
            }
            view.setOnLongClickListener {
                channelMenu(station)
                true
            }
        }
    }

    companion object {
        fun create(radio: Boolean) = ChannelsFragment().apply { arguments = Bundle().apply { putBoolean("radio", radio) } }
    }
}
