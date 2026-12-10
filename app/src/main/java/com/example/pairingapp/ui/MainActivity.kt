package com.example.pairingapp.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.graphics.Bitmap
import android.graphics.Outline
import android.net.Uri
import android.view.ViewOutlineProvider
import androidx.activity.result.contract.ActivityResultContracts
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import android.widget.Toast
import android.text.InputType
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.switchmaterial.SwitchMaterial
import com.example.pairingapp.engine.TimerCore
import com.example.pairingapp.R
import com.example.pairingapp.engine.Bracket
import com.example.pairingapp.engine.Match
import com.example.pairingapp.engine.Player
import com.example.pairingapp.engine.PointSystem
import com.example.pairingapp.engine.Result
import com.example.pairingapp.engine.StageConfig
import com.example.pairingapp.engine.StageType
import com.example.pairingapp.engine.Standing
import com.example.pairingapp.engine.Status
import com.example.pairingapp.engine.Store
import com.example.pairingapp.engine.Tournament
import com.example.pairingapp.engine.pctNum
import com.example.pairingapp.engine.suggestedSwissRounds

class MainActivity : AppCompatActivity() {

    private class StageDraft(var type: StageType, var n: Int)

    private class Draft {
        var name = ""
        var win = "3"; var draw = "1"; var loss = "0"; var doubleLoss = "0"; var bye = "3"
        var timerMin = "45"; var extraOn = false; var extraMin = "5"
        val stages = mutableListOf(StageDraft(StageType.SWISS, 4))
        val selected = mutableSetOf<String>()
    }

    private lateinit var store: Store
    private companion object {
        const val REQ_STORAGE = 77
        const val PAGE_ROWS = 50 // players per result image
    }

    private var downloading = false
    private var pendingDownload: (() -> Unit)? = null // runs once storage permission is granted (API 28-)
    private lateinit var timer: RoundTimer
    private var timerUi: (() -> Unit)? = null // refreshes the visible timer card, if any
    private lateinit var root: FrameLayout
    private val stack = ArrayList<() -> View>()
    private var scroll: ScrollView? = null

    private var draft = Draft()
    private var viewRound = 0
    private var tab = 0 // 0 = pairings, 1 = standings
    private var reviewing = false // standings preview shown before the next round is paired
    private var imageTarget: Pair<Tournament, Player>? = null // whose deck picture is being picked
    private var onLeaveDecks: (() -> Unit)? = null // runs when the deck-names screen is closed
    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri -> uri?.let { onImagePicked(it) } }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        timer = RoundTimer(this) {
            timerUi?.invoke()
            // Keep the screen awake while counting so the alarm is not missed.
            if (timer.core?.running == true) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        root = FrameLayout(this)
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val i = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(i.left, i.top, i.right, i.bottom)
            insets
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (stack.size > 1) pop() else { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
            }
        })
        push { home() }
    }

    override fun onDestroy() {
        super.onDestroy()
        timer.detach()
    }

    override fun onPause() {
        super.onPause()
        store.saveNow()
    }

    // ---------- navigation ----------

    private fun push(screen: () -> View) { stack.add(screen); render(false) }
    private fun pop() { onLeaveDecks?.invoke(); onLeaveDecks = null; store.save(); stack.removeAt(stack.size - 1); render(false) }
    private fun rerender() = render(true)

    private fun render(keepScroll: Boolean) {
        val y = if (keepScroll) scroll?.scrollY ?: 0 else 0
        timerUi = null
        root.removeAllViews()
        val build: () -> View = stack[stack.size - 1]
        root.addView(build())
        if (y > 0) scroll?.post { scroll?.scrollTo(0, y) }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun scaffold(title: String, canBack: Boolean, bottom: View? = null, body: LinearLayout.() -> Unit): View {
        val page = vbox()
        val header = hbox().apply {
            setPadding(dp(8), dp(10), dp(16), dp(14))
            background = banner()
        }
        if (canBack) header.add(iconButton(R.drawable.ic_arrow_back, "Back") { pop() }.apply {
            val white = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
            iconTint = white; strokeColor = white
        }, w = WRAP_CONTENT, end = 8)
        else header.setPadding(dp(20), dp(16), dp(16), dp(18))
        header.add(text(title, 22f, true).apply {
            setTextColor(android.graphics.Color.WHITE)
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }, 1f)
        page.addView(header)
        val content = vbox(16).apply(body)
        val sv = ScrollView(this).apply { addView(content) }
        scroll = sv
        page.addView(sv, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        bottom?.let { page.addView(it) }
        return page
    }

    private fun confirm(title: String, message: String, action: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(message)
            .setPositiveButton("Yes") { _, _ -> action() }.setNegativeButton("Cancel", null).show()
    }

    // ---------- home ----------

    private fun home(): View = scaffold("Pairing", false) {
        val row = hbox()
        row.add(button("New tournament") { draft = Draft(); push { setup() } }, 1f, end = 8)
        row.add(button("Players", true) { push { playersScreen() } }, 1f)
        add(row)
        if (store.tournaments.isEmpty()) add(text("No tournaments yet. Tap “New tournament” to start one.", muted = true), top = 20)
        store.tournaments.sortedByDescending { it.created }.forEach { t ->
            val c = card()
            c.add(text(t.name, 17f, true))
            val state = if (t.status == Status.FINISHED) "Finished" else "${t.roundTitle(t.currentRound)} in progress"
            c.add(text("${t.players.size} players · $state", 13f, muted = true), top = 2)
            c.add(text(t.stages.joinToString("  >  ") { it.describe() }, 12f, muted = true), top = 2)
            c.setOnClickListener { openTournament(t) }
            c.setOnLongClickListener {
                confirm("Delete tournament?", "“${t.name}” and all its results will be removed.") {
                    DeckImages.removeAll(this@MainActivity, t.id); store.tournaments.remove(t); store.save(); rerender()
                }
                true
            }
            add(c, top = 10)
        }
        if (store.tournaments.isNotEmpty()) add(text("Long-press a tournament to delete it.", 12f, muted = true), top = 12)
    }

    private fun openTournament(t: Tournament) {
        viewRound = t.currentRound
        tab = 0
        reviewing = false
        push { tournamentScreen(t) }
    }

    // ---------- players ----------

    private fun playersScreen(): View = scaffold("Players", true) {
        val field = input("New player name")
        fun doAdd() {
            val n = field.text.toString()
            if (n.isBlank()) return
            if (store.addPlayer(n) == null) toast("Already registered") else rerender()
        }
        field.imeOptions = EditorInfo.IME_ACTION_DONE
        field.setOnEditorActionListener { _, _, _ -> doAdd(); true }
        val addRow = hbox()
        addRow.add(field, 1f, end = 8)
        addRow.add(button("Add") { doAdd() }, w = WRAP_CONTENT)
        add(addRow)
        add(text("${store.roster.size} registered", 13f, muted = true), top = 12)
        store.roster.sortedBy { it.name.lowercase() }.forEach { p ->
            val r = hbox().apply { setPadding(0, dp(2), 0, dp(2)) }
            r.add(text(p.name, 16f), 1f)
            r.add(iconButton(R.drawable.ic_close, "Remove ${p.name}") {
                confirm("Remove player?", "Remove ${p.name} from the registered list? Past tournaments keep their results.") {
                    store.removePlayer(p); rerender()
                }
            }, w = WRAP_CONTENT)
            add(r, top = 4)
        }
    }

    // ---------- new tournament ----------

    private fun labeled(label: String, initial: String, onChange: (String) -> Unit): View = vbox().apply {
        add(text(label, 12f, muted = true))
        add(input(label, initial, number = true, signed = true, onChange = onChange))
    }

    private fun setup(): View {
        val d = draft
        val start = vbox(12).apply { add(button("Start tournament") { startTournament() }) }
        return scaffold("New tournament", true, start) {
            add(text("Name", 13f, muted = true))
            add(input("e.g. Friday Night Event", d.name) { d.name = it })

            add(text("Points per result", 15f, true), top = 16)
            val r1 = hbox()
            r1.add(labeled("Win", d.win) { d.win = it }, 1f, end = 8)
            r1.add(labeled("Draw", d.draw) { d.draw = it }, 1f, end = 8)
            r1.add(labeled("Loss", d.loss) { d.loss = it }, 1f)
            add(r1, top = 4)
            val r2 = hbox()
            r2.add(labeled("Double loss", d.doubleLoss) { d.doubleLoss = it }, 1f, end = 8)
            r2.add(labeled("Bye", d.bye) { d.bye = it }, 1f, end = 8)
            r2.add(View(this@MainActivity), 1f)
            add(r2, top = 4)
            add(text("Double loss: both players lose the match (e.g. both get a game loss). Bye: points for a free win.", 12f, muted = true), top = 4)

            add(text("Round timer", 15f, true), top = 16)
            add(labeled("Minutes per round (0 = no timer)", d.timerMin) { d.timerMin = it }, top = 4)
            add(SwitchMaterial(this@MainActivity).apply {
                text = "Additional time on time-out"
                isChecked = d.extraOn
                setOnCheckedChangeListener { _, on -> d.extraOn = on; rerender() }
            }, top = 8)
            if (d.extraOn) add(labeled("Additional minutes", d.extraMin) { d.extraMin = it }, top = 4)
            add(text(
                "At zero the phone vibrates and plays the alarm ringtone." +
                    if (d.extraOn) " The clock then restarts with the additional time and rings again at zero." else "",
                12f, muted = true
            ), top = 4)

            add(text("Stages", 15f, true), top = 16)
            add(text("Chain stages to mix formats, e.g. Swiss, then Top 8 single elimination.", 12f, muted = true))
            d.stages.forEachIndexed { i, sd -> add(stageRow(d, i, sd), top = 8) }
            add(button("+ Add stage", true) {
                d.stages.add(StageDraft(StageType.SINGLE_ELIM, 8)); rerender()
            }, top = 8)

            add(text("Players", 15f, true), top = 16)
            val info = text("", 13f, muted = true)
            fun refresh() {
                val n = d.selected.size
                info.text = "$n selected" + if (n >= 2) " · suggested Swiss rounds: ${suggestedSwissRounds(n)}" else ""
            }
            refresh()
            add(info)

            // New participant input, right at the top of the players section.
            val field = input("New participant name")
            fun addNew() {
                val n = field.text.toString().trim()
                if (n.isEmpty()) return
                val p = store.addPlayer(n) ?: store.roster.firstOrNull { it.name.equals(n, true) }
                p?.let { d.selected.add(it.id) }
                rerender()
            }
            field.imeOptions = EditorInfo.IME_ACTION_DONE
            field.setOnEditorActionListener { _, _, _ -> addNew(); true }
            val addCard = card()
            addCard.add(text("Add new participant", 13f, true))
            val addRow = hbox()
            addRow.add(field, 1f, end = 8)
            addRow.add(button("Add", accent = true) { addNew() }, w = WRAP_CONTENT)
            addCard.add(addRow)
            add(addCard, top = 6)

            val sel = hbox()
            sel.add(button("Select all", true) { d.selected.addAll(store.roster.map { it.id }); rerender() }, 1f, end = 8)
            sel.add(button("Clear", true) { d.selected.clear(); rerender() }, 1f)
            add(sel, top = 8)
            if (store.roster.isEmpty()) add(text("No registered players yet — add some above.", muted = true), top = 8)
            store.roster.sortedBy { it.name.lowercase() }.forEach { p ->
                add(CheckBox(this@MainActivity).apply {
                    text = p.name
                    textSize = 16f
                    isChecked = p.id in d.selected
                    setOnCheckedChangeListener { _, on -> if (on) d.selected.add(p.id) else d.selected.remove(p.id); refresh() }
                })
            }
        }
    }

    private fun stageRow(d: Draft, index: Int, sd: StageDraft): View {
        val c = card()
        val row = hbox()
        val types = StageType.values()
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, types.map { it.label })
            setSelection(sd.type.ordinal, false)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    if (pos == sd.type.ordinal) return
                    sd.type = types[pos]
                    sd.n = if (!sd.type.isElim) 4 else if (index == 0) 0 else 8
                    rerender()
                }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }
        row.add(spinner, 1f, end = 8)
        if (d.stages.size > 1) row.add(iconButton(R.drawable.ic_close, "Remove stage") { d.stages.removeAt(index); rerender() }, w = WRAP_CONTENT)
        c.add(row)
        when {
            !sd.type.isElim -> {
                c.add(text("Rounds", 12f, muted = true), top = 4)
                c.add(input("Rounds", sd.n.toString(), number = true) { sd.n = it.toIntOrNull() ?: 0 })
            }
            index == 0 -> c.add(text("Everyone registered enters, seeded randomly.", 12f, muted = true), top = 4)
            else -> {
                c.add(text("Top N from the standings advance (0 = everyone still active)", 12f, muted = true), top = 4)
                c.add(input("Top N", sd.n.toString(), number = true) { sd.n = it.toIntOrNull() ?: 0 })
            }
        }
        return c
    }

    private fun startTournament() {
        val d = draft
        val pts = listOf(d.win, d.draw, d.loss, d.doubleLoss, d.bye).map { it.trim().toIntOrNull() }
        if (pts.any { it == null }) { toast("Points must be whole numbers"); return }
        val players: List<Player> = store.roster.filter { it.id in d.selected }
        if (players.size < 2) { toast("Select at least 2 players"); return }
        val stages = ArrayList<StageConfig>()
        d.stages.forEachIndexed { i, sd ->
            if (!sd.type.isElim) {
                if (sd.n < 1) { toast("Swiss needs at least 1 round"); return }
                stages.add(StageConfig(sd.type, sd.n, 0))
            } else {
                if (i > 0 && sd.n != 0 && sd.n < 2) { toast("Top N must be 0 or at least 2"); return }
                stages.add(StageConfig(sd.type, 0, if (i == 0) 0 else sd.n))
            }
        }
        val roundMin = d.timerMin.trim().toIntOrNull()
        if (roundMin == null || roundMin < 0 || roundMin > 999) { toast("Round timer must be 0–999 minutes"); return }
        val extraMin = if (d.extraOn && roundMin > 0) d.extraMin.trim().toIntOrNull() ?: 0 else 0
        if (d.extraOn && roundMin > 0 && extraMin !in 1..999) { toast("Additional time must be 1–999 minutes"); return }
        val t = Tournament(
            store.newId(), d.name.trim().ifEmpty { "Tournament ${store.tournaments.size + 1}" },
            PointSystem(pts[0]!!, pts[1]!!, pts[2]!!, pts[3]!!, pts[4]!!), stages, players,
            roundMinutes = roundMin, extraMinutes = extraMin
        )
        t.start()
        store.tournaments.add(t)
        store.save()
        stack.removeAt(stack.size - 1)
        openTournament(t)
    }

    // ---------- tournament ----------

    private fun tournamentScreen(t: Tournament): View {
        val rounds = t.currentRound
        timer.bind(t.id, t.roundMinutes, t.extraMinutes)
        if (viewRound !in 1..rounds) viewRound = rounds
        val editable = t.status == Status.ACTIVE && viewRound == rounds
        return scaffold(t.name, true, bottomBar(t)) {
            val nav = hbox()
            nav.add(iconButton(R.drawable.ic_chevron_left, "Previous round") { if (viewRound > 1) { viewRound--; rerender() } }, w = WRAP_CONTENT)
            nav.add(text("Round $viewRound of $rounds\n${t.roundTitle(viewRound)}", 15f, true).apply { gravity = Gravity.CENTER }, 1f)
            nav.add(iconButton(R.drawable.ic_chevron_right, "Next round") { if (viewRound < rounds) { viewRound++; rerender() } }, w = WRAP_CONTENT)
            add(nav)
            val tabs = hbox()
            tabs.add(button("Pairings", tab != 0) { tab = 0; rerender() }, 1f, end = 8)
            tabs.add(button("Standings", tab != 1) { tab = 1; rerender() }, 1f)
            add(tabs, top = 8)
            if (reviewing) {
                val c = card()
                c.add(text("Review the standings", 15f, true))
                c.add(text("Use the red bin button in Standings to drop a player (you will be asked to confirm). Dropped players are skipped when the next round is paired.", 13f, muted = true), top = 2)
                if (t.canAddPlayer()) c.add(button("Add late player", true) { lateDialog(t) }, top = 10)
                add(c, top = 10)
            }
            if (tab == 0) pairingsBody(t, editable) else standingsBody(t)
        }
    }

    /** Late entry between Swiss rounds: each new player starts with a loss for every round already played. */
    private fun lateDialog(t: Tournament) {
        val missed = t.matches.filter { it.stage == t.currentStage }.map { it.round }.distinct().size
        val loss = if (missed == 1) "loss" else "losses"
        val body = vbox(20)
        body.add(text("Joins from round ${t.currentRound + 1} and starts with $missed $loss for the rounds already played.", 13f, muted = true))
        val field = input("New player name")
        body.add(field, top = 8)
        val ids = t.players.map { it.id }.toSet()
        val avail = store.roster.filter { it.id !in ids }.sortedBy { it.name.lowercase() }
        val checked = mutableSetOf<String>()
        if (avail.isNotEmpty()) {
            body.add(text("Or tick registered players", 13f, true), top = 12)
            avail.forEach { p ->
                body.add(CheckBox(this).apply {
                    text = p.name
                    textSize = 16f
                    setOnCheckedChangeListener { _, on -> if (on) checked.add(p.id) else checked.remove(p.id) }
                })
            }
        }
        val scroll = ScrollView(this).apply { addView(body) }
        AlertDialog.Builder(this)
            .setTitle("Add late players")
            .setView(scroll)
            .setPositiveButton("Add") { _, _ ->
                val picks = avail.filter { it.id in checked }.toMutableList()
                val n = field.text.toString().trim()
                if (n.isNotEmpty()) (store.addPlayer(n) ?: store.roster.firstOrNull { it.name.equals(n, true) })?.let { p ->
                    if (p.id !in ids && picks.none { it.id == p.id }) picks.add(p)
                }
                val added = picks.count { t.addLatePlayer(it) }
                if (added > 0) { store.saveNow(); toast("$added added with $missed $loss each"); render(false) }
                else toast("Nobody added")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Show the standings first whenever the next step pairs Swiss players (the only place dropping matters). */
    private fun needsReview(t: Tournament) =
        t.status == Status.ACTIVE && t.stages[t.currentStage].type == StageType.SWISS &&
            !(t.stageDone(t.currentStage) && t.currentStage + 1 >= t.stages.size)

    private fun advanceRound(t: Tournament) {
        reviewing = false
        // Pairing is time-capped (2 s) in SwissPairer, so it is safe on the UI thread;
        // that keeps Tournament single-threaded. Save immediately so a new round is never lost.
        t.advance()
        store.saveNow()
        timer.reset() // every round starts with a fresh clock
        viewRound = t.currentRound
        // render(false) rebuilds the page without restoring scroll, so the new round starts at the top.
        if (t.status == Status.FINISHED) {
            tab = 1
            render(false)
            push { decksScreen(t) }
        } else { tab = 0; render(false) }
    }

    private fun bottomBar(t: Tournament): View {
        val box = vbox(12)
        when {
            t.status == Status.FINISHED -> {
                val row = hbox()
                row.add(button("Deck names") { push { decksScreen(t) } }, 1f, end = 8)
                row.add(button("Share results", true) { share(t) }, 1f)
                box.add(row)
                box.add(button("Download tournament result", true) { downloadResult(t) }, top = 8)
            }
            viewRound != t.currentRound -> box.add(button("Go to current round") { viewRound = t.currentRound; rerender() })
            else -> {
                val ok = t.canAdvance()
                if (!ok) reviewing = false // a result was cleared again, so the preview no longer applies
                val review = ok && reviewing
                val active = t.players.size - t.dropped.size
                val label = when {
                    !ok -> "${t.pendingCount(t.currentRound)} result(s) still missing"
                    review && t.stageDone(t.currentStage) -> "${t.nextStepLabel()} · $active players"
                    review -> "Pair round ${t.currentRound + 1} · $active players"
                    else -> t.nextStepLabel()
                }
                val b = button(label) {
                    // First press shows the standings (with drop options); the second one pairs.
                    if (needsReview(t) && !reviewing) {
                        reviewing = true
                        tab = 1
                        viewRound = t.currentRound
                        render(false)
                    } else advanceRound(t)
                }
                b.maxLines = 2
                b.isEnabled = ok && !(review && active < 2)
                box.add(b)
                if (review && active < 2) box.add(text("Need at least 2 active players to pair.", 12f, muted = true), top = 6)
            }
        }
        return box
    }

    /** One stage: save straight away. Several stages: let the user tick which results to save. */
    private fun downloadResult(t: Tournament) {
        val results = t.stageResults()
        when {
            results.isEmpty() -> toast("Nothing to download yet")
            results.size == 1 -> saveResults(t, results)
            else -> {
                val checked = BooleanArray(results.size) { it == results.size - 1 } // final result pre-ticked
                AlertDialog.Builder(this)
                    .setTitle("Download which results?")
                    .setMultiChoiceItems(results.map { it.label }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
                    .setPositiveButton("Download") { _, _ ->
                        val picks = results.filterIndexed { i, _ -> checked[i] }
                        if (picks.isEmpty()) toast("Select at least one result") else saveResults(t, picks)
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
    }

    private fun saveResults(t: Tournament, picks: List<Tournament.StageResult>) {
        if (Build.VERSION.SDK_INT < 29 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingDownload = { saveResults(t, picks) }
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), REQ_STORAGE)
            return
        }
        if (downloading) return
        downloading = true
        toast("Saving...")
        val multi = t.stages.size > 1
        val title = t.name
        val tid = t.id
        val created = t.created
        val base = title.replace(Regex("[^A-Za-z0-9]+"), "_").trim('_').ifEmpty { "tournament" }
        val app = applicationContext
        // The standings are immutable snapshots, so drawing and PNG-encoding can run off the UI thread.
        // Big fields are split into pages so no single bitmap gets huge.
        Thread {
            var saved = 0
            var total = 0
            for (r in picks) {
                val pages = r.standings.chunked(PAGE_ROWS)
                pages.forEachIndexed { i, rows ->
                    total++
                    val label = if (pages.size > 1) "page ${i + 1}/${pages.size}" else null
                    val images = rows.mapNotNull { s -> DeckImages.loadFor(app, tid, s.player.id, s.deck, maxW = 1000)?.let { s.player.id to it } }.toMap()
                    val bmp = runCatching {
                        ResultImage.render(title, if (multi) r.label else null, rows, r.standings.size, label, images, created)
                    }.getOrNull() // includes OutOfMemoryError
                    images.values.forEach { it.recycle() }
                    if (bmp != null) {
                        val file = (if (multi) "${base}_stage${r.stage + 1}" else "${base}_results") +
                            if (pages.size > 1) "_p${i + 1}" else ""
                        if (ResultImage.save(app, bmp, file)) saved++
                        bmp.recycle()
                    }
                }
            }
            runOnUiThread {
                downloading = false
                toast(
                    if (saved == total) "Saved $saved image${if (saved == 1) "" else "s"} to Pictures/PairingApp"
                    else "Could not save every image ($saved of $total)"
                )
            }
        }.start()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_STORAGE) return
        val run = pendingDownload
        pendingDownload = null
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) run?.invoke()
        else toast("Storage permission is needed to save images")
    }

    private fun share(t: Tournament) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t.standingsText())
        startActivity(Intent.createChooser(send, "Share results"))
    }

    private fun timerCard(): View {
        val c = card()
        val label = text("", 12f, muted = true).apply { gravity = Gravity.CENTER }
        val clock = text("", 44f, true).apply { gravity = Gravity.CENTER }
        val startBtn = button("Start", accent = true) { timer.toggle() }
        val resetBtn = button("Reset", true) { timer.reset() }
        val silenceBtn = button("Silence", true) { timer.silence() }
        val row = hbox()
        row.add(startBtn, 1f, end = 8)
        row.add(resetBtn, 1f, end = 8)
        row.add(silenceBtn, 1f)
        c.add(label)
        c.add(clock)
        c.add(row, top = 8)
        fun update() {
            val s = timer.core ?: return
            val secs = (s.remainingMs() + 999) / 1000
            clock.text = "%d:%02d".format(secs / 60, secs % 60)
            val low = s.phase != TimerCore.Phase.IDLE && secs < 60
            clock.setTextColor(if (low) 0xFFFF6B6B.toInt() else cAccent)
            label.text = when (s.phase) {
                TimerCore.Phase.IDLE -> "Round timer · ready"
                TimerCore.Phase.ROUND -> "Round time" + if (s.running) "" else " · paused"
                TimerCore.Phase.EXTRA -> "Additional time" + if (s.running) "" else " · paused"
                TimerCore.Phase.DONE -> "Time's up"
            }
            startBtn.text = when {
                s.running -> "Pause"
                s.phase == TimerCore.Phase.IDLE -> "Start"
                else -> "Resume"
            }
            startBtn.isEnabled = s.phase != TimerCore.Phase.DONE
            silenceBtn.visibility = if (timer.ringing) View.VISIBLE else View.GONE
        }
        timerUi = { update() }
        update()
        return c
    }

    private fun LinearLayout.pairingsBody(t: Tournament, editable: Boolean) {
        if (editable && timer.enabled) add(timerCard(), top = 10)
        t.roundMatches(viewRound).forEach { m -> add(matchCard(t, m, editable), top = 10) }
    }

    private fun matchCard(t: Tournament, m: Match, editable: Boolean): View {
        val c = card()
        val where = if (m.isBye) m.bracket.label else "Table ${m.table} · ${m.bracket.label}"
        c.add(text(where, 12f, muted = true))
        val a = t.name(m.p1)
        val b = m.p2?.let { t.name(it) }
        when {
            b == null -> {
                c.add(text("$a — bye", 16f, true), top = 4)
                c.add(text(if (m.bracket == Bracket.SWISS) "Awarded ${t.points.bye} pts" else "Advances automatically", 13f, muted = true))
            }
            editable -> {
                val row = hbox()
                row.add(resultButton(t, m, Result.P1_WIN, a), 1f, end = 4)
                row.add(text("vs", 13f, muted = true), w = WRAP_CONTENT)
                row.add(resultButton(t, m, Result.P2_WIN, b), 1f, start = 4)
                c.add(row, top = 4)
                if (m.bracket == Bracket.SWISS) {
                    val row2 = hbox()
                    row2.add(resultButton(t, m, Result.DRAW, "Draw"), 1f, end = 8)
                    row2.add(resultButton(t, m, Result.DOUBLE_LOSS, "Double loss"), 1f)
                    c.add(row2, top = 4)
                }
            }
            else -> {
                c.add(text("$a  vs  $b", 16f, true), top = 4)
                c.add(text(
                    when (m.result) {
                        Result.P1_WIN -> "$a won"
                        Result.P2_WIN -> "$b won"
                        Result.DRAW -> "Draw"
                        Result.DOUBLE_LOSS -> "Double loss"
                        Result.PENDING -> "No result"
                    }, 13f, muted = true
                ))
            }
        }
        return c
    }

    private fun resultButton(t: Tournament, m: Match, r: Result, label: String) =
        button(label, outlined = m.result != r, accent = m.result == r) {
            if (t.setResult(m, if (m.result == r) Result.PENDING else r)) { store.save(); rerender() }
        }

    private fun LinearLayout.standingsBody(t: Tournament) {
        val rows = t.standings(viewRound)
        val canDrop = t.status == Status.ACTIVE && viewRound == t.currentRound &&
            t.stages[t.currentStage].type == StageType.SWISS
        add(text("After ${t.roundTitle(viewRound)}" + if (canDrop) " · use the bin to drop a player" else "", 12f, muted = true), top = 10)

        // Fixed-width rank + weighted columns so everything always fits the screen width.
        val wName = 3.3f; val wPts = 1f; val wPct = 1.2f
        fun num(s: String, bold: Boolean = false, color: Int? = null) = text(s, 12.5f, bold).apply {
            gravity = Gravity.END; maxLines = 1
            color?.let { setTextColor(it) }
        }

        val head = hbox().apply { setPadding(dp(10), dp(8), dp(10), 0) }
        head.addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(34), 1))
        head.add(text("PLAYER", 10.5f, true, true), wName)
        listOf("PTS" to wPts, "MW%" to wPct, "OMW%" to wPct, "OOMW%" to wPct).forEach { (h, w) ->
            head.add(text(h, 10.5f, true, true).apply { gravity = Gravity.END; maxLines = 1 }, w)
        }
        if (canDrop) head.addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(46), 1)) // room for the bin column
        add(head, top = 4)

        val medal = intArrayOf(0xFFFFC857.toInt(), 0xFFC4CAD8.toInt(), 0xFFD8925B.toInt())
        rows.forEach { s: Standing ->
            val champion = s.note == "Champion"
            val fade = if (s.dropped) 0.5f else 1f // dropped players are dimmed, but their buttons stay clear
            val r = hbox().apply {
                setPadding(dp(10), dp(9), dp(10), dp(9))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(cSurface)
                    setStroke(dp(if (champion) 2 else 1), if (champion) cAccent else androidx.core.graphics.ColorUtils.setAlphaComponent(cPrimary, 70))
                }
            }
            val top3 = s.rank <= 3
            r.addView(
                badge(s.rank.toString(), if (top3) medal[s.rank - 1] else androidx.core.graphics.ColorUtils.setAlphaComponent(cPrimary, 110),
                    if (top3) android.graphics.Color.BLACK else cOnSurface).apply { alpha = fade },
                LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(8) }
            )
            val nameCol = vbox()
            nameCol.add(text(s.player.name, 14.5f, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            val sub = listOfNotNull(
                "${s.wins}-${s.losses}-${s.draws}",
                s.deck.takeIf { it.isNotBlank() },
                (if (s.dropped) "Dropped" else s.note).takeIf { it.isNotBlank() }
            ).joinToString(" · ")
            nameCol.add(text(sub, 11f, muted = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            nameCol.alpha = fade
            r.add(nameCol, wName)
            r.add(num(s.points.toString(), true, cAccent).apply { alpha = fade }, wPts)
            r.add(num(pctNum(s.matchWinPct)).apply { alpha = fade }, wPct)
            r.add(num(pctNum(s.oppMatchWinPct)).apply { alpha = fade }, wPct)
            r.add(num(pctNum(s.oppOppMatchWinPct)).apply { alpha = fade }, wPct)
            if (canDrop) {
                // Red-bordered bin to drop; dropped players get a restore button instead. Both ask first.
                val red = 0xFFFF6B6B.toInt()
                val btn = iconButton(
                    if (s.dropped) R.drawable.ic_restore else R.drawable.ic_delete,
                    if (s.dropped) "Reinstate ${s.player.name}" else "Drop ${s.player.name}"
                ) { dropDialog(t, s) }.apply {
                    val tint = android.content.res.ColorStateList.valueOf(if (s.dropped) cPrimary else red)
                    iconTint = tint
                    strokeColor = tint
                    strokeWidth = dp(2)
                    cornerRadius = dp(10)
                    minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
                    insetTop = 0; insetBottom = 0
                    setPadding(0, 0, 0, 0)
                }
                r.addView(btn, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginStart = dp(6) })
            }
            add(r, top = 6)
        }
        add(text("MW% = match win · OMW% = opponents' match win · OOMW% = opponents' opponents'", 10.5f, muted = true), top = 10)
    }

    private fun dropDialog(t: Tournament, s: Standing) {
        val drop = !s.dropped
        AlertDialog.Builder(this)
            .setTitle(if (drop) "Drop ${s.player.name}?" else "Reinstate ${s.player.name}?")
            .setMessage(
                if (drop) "They will be skipped when the next round is paired. You can reinstate them later."
                else "They will be paired again from the next round."
            )
            .setPositiveButton(if (drop) "Drop" else "Reinstate") { _, _ ->
                t.setDropped(s.player.id, drop)
                store.save()
                toast(
                    when {
                        !reviewing -> "Takes effect from the next round"
                        drop -> "Dropped: skipped in the next pairing"
                        else -> "Reinstated: will be paired next"
                    }
                )
                rerender()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------- decks ----------

    private fun decksScreen(t: Tournament): View {
        val done = vbox(12).apply { add(button("Done") { pop() }) }
        val suggestions = store.knownDecks()
        // Leaving the screen files pictures added before their deck name was typed into the deck library.
        onLeaveDecks = { t.players.forEach { DeckImages.promote(this, t.id, it.id, t.decks[it.id].orEmpty()) } }
        return scaffold("Deck names", true, done) {
            add(text("Which deck did each player run? Optional — you can come back later. A picture added to a deck name is reused for that deck in every tournament.", 13f, muted = true))
            t.standings().forEach { s ->
                add(text("${s.rank}. ${s.player.name}", 15f, true), top = 12)
                val pic = deckPictureRow(t, s.player)
                add(AutoCompleteTextView(this@MainActivity).apply {
                    hint = "Deck name"
                    setSingleLine()
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
                    threshold = 1
                    setAdapter(ArrayAdapter(this@MainActivity, android.R.layout.simple_dropdown_item_1line, suggestions))
                    setText(t.decks[s.player.id].orEmpty())
                    doAfterTextChanged {
                        val v = it?.toString().orEmpty().trim()
                        if (v.isEmpty()) t.decks.remove(s.player.id) else t.decks[s.player.id] = v
                        pic.refresh() // a known deck name shows its saved picture straight away
                    }
                    onItemClickListener = AdapterView.OnItemClickListener { _, _, _, _ -> pic.refresh() }
                })
                add(pic.view, top = 6)
            }
        }
    }

    private class DeckPicture(val view: View, val refresh: () -> Unit)

    /** A player's deck picture as the banner it becomes in the result image, plus Add / Change / Remove buttons. */
    private fun deckPictureRow(t: Tournament, p: Player): DeckPicture {
        val box = vbox()
        val banner = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, dp(8).toFloat())
            }
            clipToOutline = true
            contentDescription = "Deck picture of ${p.name}"
            visibility = View.GONE
        }
        box.addView(banner, LinearLayout.LayoutParams(MATCH_PARENT, dp(36)).apply { bottomMargin = dp(6) })
        val refresh = arrayOf<() -> Unit>({})
        val pick = button("Add image", true) {
            imageTarget = t to p
            pickImage.launch("image/*")
        }
        val bin = iconButton(R.drawable.ic_delete, "Remove deck picture of ${p.name}") {
            val deck = t.decks[p.id].orEmpty()
            val remove = {
                val library = DeckImages.removeFor(this, t.id, p.id, deck)
                if (library) toast("Picture removed for every \"$deck\" player")
                rerender()
            }
            if (deck.isBlank()) remove()
            else confirm("Remove picture?", "This removes the \"$deck\" picture for every player and tournament that uses this deck.") { remove() }
        }
        val row = hbox()
        row.add(pick, 1f)
        row.add(bin, w = WRAP_CONTENT, start = 8)
        box.add(row)
        var shown: String? = "" // the file on screen, so typing in the deck field only decodes when it really changes
        refresh[0] = {
            val file = DeckImages.resolve(this, t.id, p.id, t.decks[p.id].orEmpty())
            val key = file?.let { "${it.path}:${it.lastModified()}" }
            if (key != shown) {
                shown = key
                val bmp = file?.let { DeckImages.loadFor(this, t.id, p.id, t.decks[p.id].orEmpty(), maxW = 600) }
                banner.setImageBitmap(bmp)
                banner.visibility = if (bmp != null) View.VISIBLE else View.GONE
                pick.text = if (bmp != null) "Change image" else "Add image"
                bin.visibility = if (bmp != null) View.VISIBLE else View.GONE
            }
        }
        refresh[0]()
        return DeckPicture(box) { refresh[0]() }
    }

    private fun onImagePicked(uri: Uri) {
        val (t, p) = imageTarget ?: return
        toast("Loading picture...")
        Thread {
            val bmp = DeckImages.decode(applicationContext, uri)
            runOnUiThread {
                if (isFinishing || isDestroyed) bmp?.recycle()
                else if (bmp == null) toast("Could not read that picture") else cropDialog(t, p, bmp)
            }
        }.start()
    }

    private fun cropDialog(t: Tournament, p: Player, bmp: Bitmap) {
        val crop = CropView(this, bmp)
        val deck = t.decks[p.id].orEmpty()
        val body = vbox(8)
        body.add(text(
            "Drag to move, pinch to zoom. The framed strip becomes ${p.name}'s row in the result image." +
                if (deck.isBlank()) " Type the deck name first if you want to reuse this picture for the deck later." else " It is saved for the deck \"$deck\" and reused wherever that deck appears.",
            13f, muted = true
        ))
        body.addView(crop, LinearLayout.LayoutParams(MATCH_PARENT, dp(300)).apply { topMargin = dp(8) })
        AlertDialog.Builder(this)
            .setTitle("Crop deck picture")
            .setView(body)
            .setPositiveButton("Use picture") { _, _ ->
                val out = crop.cropped()
                if (DeckImages.saveFor(this, t.id, p.id, t.decks[p.id].orEmpty(), out)) rerender() else toast("Could not save the picture")
                out.recycle()
            }
            .setNegativeButton("Cancel", null)
            .setOnDismissListener { bmp.recycle() } // fires after every way of closing, once the crop view is gone
            .show()
    }
}
