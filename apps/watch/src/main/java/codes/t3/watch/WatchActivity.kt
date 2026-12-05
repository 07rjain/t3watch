package codes.t3.watch

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.DateFormat
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class WatchActivity : Activity() {
  private lateinit var scroll: ScrollView
  private lateinit var content: LinearLayout
  private lateinit var store: SessionStore
  private val machines = linkedMapOf<String, MachineView>()
  private var screen: Screen = Screen.Machines
  private var busy = false
  private var status: String? = null

  private val fontRegular by lazy { Typeface.create("sans-serif", Typeface.NORMAL) }
  private val fontMedium by lazy { Typeface.create("sans-serif-medium", Typeface.NORMAL) }
  private val fontBold by lazy { Typeface.create("sans-serif", Typeface.BOLD) }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    window.decorView.setBackgroundColor(T3Theme.SCREEN)
    store = SessionStore(applicationContext)
    content = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      val round = resources.configuration.isScreenRound
      val side = if (round) (resources.displayMetrics.widthPixels * 0.11).toInt() else dp(12)
      setPadding(side, dp(if (round) 22 else 10), side, dp(if (round) 32 else 14))
    }
    scroll = ScrollView(this).apply {
      isFillViewport = true
      setBackgroundColor(T3Theme.SCREEN)
      setOnApplyWindowInsetsListener { view, insets ->
        val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        insets
      }
      addView(content)
    }
    setContentView(scroll)
  }

  override fun onStart() {
    super.onStart()
    when (val current = screen) {
      Screen.Machines -> refresh()
      is Screen.Threads -> refresh(current.origin)
      is Screen.OpenThread -> openThread(current, resetPage = current.page == null)
      else -> Unit
    }
  }

  @Suppress("DEPRECATION")
  @Deprecated("Used with the manifest’s opt-out from predictive back.")
  override fun onBackPressed() {
    if (busy) return
    when (val current = screen) {
      Screen.Machines -> super.onBackPressed()
      is Screen.Manage -> show(Screen.Threads(current.machine.origin))
      is Screen.OpenThread -> backToThreads(current.origin)
      is Screen.Actions -> show(current.target)
      is Screen.Reply -> show(Screen.Actions(current.target))
      is Screen.ConfirmAction -> show(Screen.Actions(current.target))
      is Screen.Usage -> show(Screen.Threads(current.origin))
      is Screen.Folder -> show(Screen.Threads(current.origin))
      is Screen.NewThread -> show(Screen.Threads(current.origin))
      else -> show(Screen.Machines)
    }
  }

  private fun refresh(origin: String? = null) = work("Refreshing…") {
    val saved = store.read()
    onUi {
      machines.keys.retainAll(saved.map { it.first.origin }.toSet())
      saved.forEach { (machine, session) ->
        machines.putIfAbsent(
          machine.origin,
          MachineView(
            machine,
            canOperate = session?.access?.canOperate == true,
            canReadUsage = session?.access?.canReadUsage == true,
          ),
        )
      }
      render()
    }
    for ((machine, session) in saved) {
      if (origin != null && machine.origin != origin) continue
      val result = load(machine, session)
      onUi { applyRefresh(result) }
    }
  }

  private fun pair(pairing: Pairing, operate: Boolean, usage: Boolean) = work("Pairing…") {
    val api = WatchApi(key = { store.proofKey(pairing.origin, create = true) })
    val machine = api.describe(pairing.origin)
    val session = api.pair(machine, pairing.code, operate, usage)
    val old = store.read().firstOrNull { it.first.origin == machine.origin }?.second?.access
    if (operate && old?.canOperate == true && !session.access.canOperate ||
      usage && old?.canReadUsage == true && !session.access.canReadUsage
    ) {
      throw WatchIssue("The new link would remove existing access. Create a link with all selected permissions.")
    }
    store.save(session)
    onUi {
      machines[machine.origin] = MachineView(
        machine,
        canOperate = session.access.canOperate,
        canReadUsage = session.access.canReadUsage,
      )
      show(Screen.Threads(machine.origin))
    }
    val result = load(machine, session)
    onUi { applyRefresh(result) }
  }

  private fun load(machine: Machine, session: Session?): MachineView = try {
    val current = session ?: throw WatchIssue("Pair this machine again.", true)
    val api = WatchApi(key = { store.proofKey(machine.origin) })
    MachineView(
      machine,
      api.refresh(current, store::save),
      Date(),
      canOperate = current.access.canOperate,
      canReadUsage = current.access.canReadUsage,
    )
  } catch (error: Exception) {
    MachineView(machine, issue = displayIssue(error))
  }

  private fun applyRefresh(result: MachineView) {
    val previous = machines[result.machine.origin]
    machines[result.machine.origin] = when {
      result.issue?.needsPairing == false && previous?.snapshot != null ->
        previous.copy(issue = result.issue)
      else -> result
    }
    render()
  }

  private fun forget(machine: Machine) = work("Removing…") {
    store.forget(machine.origin)
    onUi {
      machines.remove(machine.origin)
      show(Screen.Machines)
    }
  }

  private fun work(message: String, operation: () -> Unit) {
    if (busy) return
    busy = true
    status = message
    render()
    worker.execute {
      val issue = try {
        operation()
        null
      } catch (error: Exception) {
        displayIssue(error).message
      }
      onUi {
        busy = false
        status = issue
        val current = screen
        if (issue != null && current is Screen.ConfirmPair) {
          screen = Screen.Add(current.pairing.origin, current.operate, current.usage)
        }
        render()
      }
    }
  }

  private fun session(origin: String): Session =
    store.read().firstOrNull { (machine, _) -> machine.origin == origin }?.second
      ?: throw WatchIssue("Pair this machine again.", needsPairing = true)

  private fun openThread(target: Screen.OpenThread, resetPage: Boolean = true) = work("Loading thread…") {
    val api = WatchApi(key = { store.proofKey(target.origin) })
    val detail = api.detail(session(target.origin), target.thread.id, store::save)
    onUi {
      target.detail = detail
      if (resetPage) target.page = null
    }
  }

  private fun readUsage(target: Screen.Usage) = work("Loading usage…") {
    val api = WatchApi(key = { store.proofKey(target.origin) })
    val current = session(target.origin)
    val windows = usageWindows(api.config(current, store::save))
    val updated = session(target.origin)
    onUi {
      target.windows = windows
      target.canReadUsage = updated.access.canReadUsage
    }
    if (updated.access.canReadUsage) {
      val totals = usageTotals(api.usage(updated, store::save))
      onUi { target.totals = totals }
    }
  }

  private fun readProviders(target: Screen.NewThread) = work("Loading models…") {
    val api = WatchApi(key = { store.proofKey(target.origin) })
    val providers = providerChoices(api.config(session(target.origin), store::save))
    onUi { target.providers = providers }
  }

  private fun launch(target: Screen.NewThread, provider: ProviderChoice, model: String) {
    val project = target.project ?: return
    val payload = target.pending ?: launchPayload(project, provider, model, target.draft).also {
      target.pending = it
    }
    work("Starting thread…") {
      val api = WatchApi(key = { store.proofKey(target.origin) })
      val id = try {
        api.launch(session(target.origin), store::save, payload)
      } catch (_: ActionUnconfirmed) {
        throw WatchIssue("Start unconfirmed. Tap Retry to check the same thread.")
      } catch (error: Exception) {
        onUi { target.pending = null }
        throw error
      }
      val thread = Screen.OpenThread(
        target.origin,
        ThreadRow(id, payload.getString("title"), project.title, ThreadStatus.Queued),
      )
      onUi { show(thread) }
      val detail = api.detail(session(target.origin), id, store::save)
      onUi { thread.detail = detail }
    }
  }

  private fun createFolder(target: Screen.Folder) = work("Creating folder…") {
    val api = WatchApi(key = { store.proofKey(target.origin) })
    val name = target.name
    try {
      val result = api.newProject(session(target.origin), store::save, name)
      val path = result.getString("workspaceRoot")
      onUi {
        target.createdPath = path
        target.commitError = !result.isNull("commitError")
      }
    } catch (_: ActionUnconfirmed) {
      onUi { target.unconfirmed = true }
      throw WatchIssue("Folder creation unconfirmed. Refresh the project list before trying again.")
    }
  }

  private fun backToThreads(origin: String) {
    show(Screen.Threads(origin))
    refresh(origin)
  }

  private fun older(target: Screen.OpenThread, cursor: String) = work("Loading earlier messages…") {
    val api = WatchApi(key = { store.proofKey(target.origin) })
    val page = api.older(session(target.origin), target.thread.id, cursor, store::save)
    onUi {
      target.page = page
      scroll.scrollTo(0, 0)
    }
  }

  private fun send(target: Screen.OpenThread, action: ThreadAction) = work("Sending action…") {
    val api = WatchApi(key = { store.proofKey(target.origin) })
    try {
      api.dispatch(session(target.origin), action, store::save)
    } catch (error: ActionUnconfirmed) {
      onUi {
        target.unconfirmed = action
        show(Screen.Actions(target))
      }
      throw error
    }
    onUi {
      target.unconfirmed = null
      target.page = null
      target.detail = null
      show(target)
    }
    try {
      val detail = api.detail(session(target.origin), target.thread.id, store::save)
      onUi { target.detail = detail }
    } catch (_: Exception) {
      throw WatchIssue("Action accepted. Tap Refresh to load the updated thread.")
    }
  }

  private fun onUi(action: () -> Unit) = runOnUiThread {
    if (!isDestroyed) action()
  }

  private fun show(next: Screen) {
    screen = next
    if (!busy) status = null
    scroll.scrollTo(0, 0)
    render()
  }

  private fun render() {
    content.removeAllViews()
    when (val current = screen) {
      Screen.Machines -> renderMachines()
      is Screen.Threads -> machines[current.origin]?.let(::renderThreads) ?: show(Screen.Machines)
      is Screen.Add -> renderAdd(current)
      is Screen.ConfirmPair -> renderConfirmation(current.pairing)
      is Screen.Manage -> renderManage(current.machine)
      is Screen.OpenThread -> renderDetail(current)
      is Screen.Actions -> renderActions(current.target)
      is Screen.Reply -> renderReply(current)
      is Screen.ConfirmAction -> renderAction(current)
      is Screen.Usage -> renderUsage(current)
      is Screen.NewThread -> renderNewThread(current)
      is Screen.Folder -> renderFolder(current)
    }
  }

  private fun renderMachines() {
    brandHeader()
    statusBanner()
    if (machines.isEmpty() && status == null) {
      note("Pair a machine to control your live coding environments.", center = true)
    }
    if (machines.isNotEmpty()) {
      sectionHeader("Environments")
      val list = groupedContainer()
      machines.values.forEachIndexed { index, machine ->
        if (index > 0) list.addView(hairlineDivider(marginStartDp = 12))
        val (dotColor, summary, summaryColor) = when {
          machine.issue != null -> Triple(
            if (machine.issue.needsPairing) T3Theme.DANGER_FG else T3Theme.WARNING_FG,
            machine.issue.message.orEmpty(),
            if (machine.issue.needsPairing) T3Theme.DANGER_FG else T3Theme.WARNING_FG,
          )
          machine.snapshot != null -> {
            val attention = machine.snapshot.attention
            val text = when (attention) {
              0 -> if (machine.snapshot.threads.isEmpty()) "No recent threads" else "All clear"
              1 -> "1 needs attention"
              else -> "$attention need attention"
            }
            Triple(
              if (attention > 0) T3Theme.WARNING_FG else T3Theme.STATUS_CONNECTED,
              text,
              if (attention > 0) T3Theme.WARNING_FG else T3Theme.FOREGROUND_MUTED,
            )
          }
          else -> Triple(T3Theme.FOREGROUND_TERTIARY, "Tap to view threads", T3Theme.FOREGROUND_MUTED)
        }
        list.addView(
          groupedRow(
            title = machine.machine.label,
            subtitle = summary,
            subtitleColor = summaryColor,
            leading = statusDot(dotColor, halo = true),
            showChevron = true,
          ) { show(Screen.Threads(machine.machine.origin)) },
        )
      }
      add(list, 6)
    }
    if (machines.isNotEmpty()) {
      action("Refresh", ButtonTone.Secondary, iconRes = R.drawable.ic_refresh) { refresh() }
    }
    action(
      "Add machine",
      if (machines.isEmpty()) ButtonTone.Primary else ButtonTone.Secondary,
    ) { show(Screen.Add()) }
  }

  private fun renderThreads(machine: MachineView) {
    backPill("Machines") { show(Screen.Machines) }
    val dotColor = when {
      machine.issue?.needsPairing == true -> T3Theme.DANGER_FG
      machine.issue != null -> T3Theme.WARNING_FG
      machine.snapshot != null -> T3Theme.STATUS_CONNECTED
      else -> T3Theme.FOREGROUND_TERTIARY
    }
    machineHeading(machine.machine.label, dotColor)
    machine.checkedAt?.let { checkedAt ->
      val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(checkedAt)
      note(
        if (machine.issue == null) "Updated $time" else "Last updated $time",
        center = true,
        color = T3Theme.FOREGROUND_TERTIARY,
      )
    }
    statusBanner()
    machine.issue?.let {
      noticeCard(it.message.orEmpty(), danger = it.needsPairing)
    }

    val origin = machine.machine.origin
    if (machine.issue?.needsPairing == true) {
      action("Pair again", ButtonTone.Primary) { show(Screen.Add(origin)) }
    } else {
      action("New thread", ButtonTone.Primary, iconRes = R.drawable.ic_t3_new_thread) {
        if (!machine.canOperate) {
          show(Screen.Add(origin, wantActions = true))
        } else {
          val target = Screen.NewThread(origin, machine.snapshot?.projects.orEmpty())
          show(target)
          if (target.projects.isNotEmpty()) readProviders(target)
        }
      }
    }

    val tools = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    tools.addView(
      pillButton("Usage", ButtonTone.Secondary, iconRes = R.drawable.ic_t3_usage) {
        val target = Screen.Usage(origin)
        show(target)
        readUsage(target)
      },
      LinearLayout.LayoutParams(0, -2, 1f),
    )
    tools.addView(
      pillButton("Refresh", ButtonTone.Secondary, iconRes = R.drawable.ic_refresh) {
        refresh(origin)
      },
      LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(6) },
    )
    add(tools, 6)

    machine.snapshot?.let { snapshot ->
      if (snapshot.threads.isEmpty()) {
        note("No recent threads.", center = true, top = 10)
      } else {
        val groups = listOf(
          "Needs attention" to snapshot.threads.filter { it.status.priority == 0 },
          "Working" to snapshot.threads.filter { it.status.priority == 1 },
          "Recent" to snapshot.threads.filter { it.status.priority >= 2 },
        ).filter { it.second.isNotEmpty() }

        for ((title, rows) in groups) {
          sectionHeader(title)
          val group = groupedContainer()
          rows.forEachIndexed { index, thread ->
            if (index > 0) group.addView(hairlineDivider(marginStartDp = 12))
            group.addView(threadRowView(thread) {
              val target = Screen.OpenThread(origin, thread)
              show(target)
              openThread(target)
            })
          }
          add(group, 6)
        }
      }
      if (snapshot.total > snapshot.threads.size) {
        note("Showing ${snapshot.threads.size} of ${snapshot.total} threads.", center = true, top = 8)
      }
    }

    action("Manage machine", ButtonTone.Secondary, iconRes = R.drawable.ic_t3_settings, top = 10) {
      show(Screen.Manage(machine.machine))
    }
  }

  private fun renderAdd(target: Screen.Add) {
    backPill("Machines") { show(Screen.Machines) }
    heading("Pair machine")
    statusBanner()
    if (target.wantActions || target.wantUsage) {
      val permissions = listOfNotNull(
        "Operate tasks".takeIf { target.wantActions },
        "View diagnostics and usage".takeIf { target.wantUsage },
      )
      noticeCard("Use a fresh link with ${permissions.joinToString(" and ")}.")
    }
    val address = formField("HTTPS address or link", target.origin, secret = false)
    val code = formField("Pairing code (optional)", "", secret = true)
    val error = note("", color = T3Theme.DANGER_FG).apply { visibility = View.GONE }
    action("Continue", ButtonTone.Primary, top = 10) {
      val pairing = try {
        Pairing.parse(address.text.toString(), code.text.toString())
      } catch (failure: IllegalArgumentException) {
        error.text = failure.message ?: "Check the address and code."
        error.visibility = View.VISIBLE
        return@action
      } catch (_: java.net.URISyntaxException) {
        error.text = "Check the HTTPS address or pairing link."
        error.visibility = View.VISIBLE
        return@action
      }
      hideKeyboard(address)
      val machine = machines[pairing.origin]
      show(
        Screen.ConfirmPair(
          pairing,
          target.wantActions || machine?.canOperate == true,
          target.wantUsage || machine?.canReadUsage == true,
        ),
      )
    }
  }

  private fun renderConfirmation(pairing: Pairing) {
    backPill("Cancel") { show(Screen.Machines) }
    heading("Confirm pairing")
    note(pairing.origin, center = true, color = T3Theme.FOREGROUND_MUTED, top = 4)
    sectionHeader("Permissions")
    val card = groupedContainer()
    val operate = styledCheckBox(
      "Allow thread actions",
      (screen as? Screen.ConfirmPair)?.operate == true,
    )
    val usage = styledCheckBox(
      "Allow usage history",
      (screen as? Screen.ConfirmPair)?.usage == true,
    )
    card.addView(operate)
    card.addView(hairlineDivider(marginStartDp = 12))
    card.addView(usage)
    add(card, 6)
    statusBanner()
    action("Pair", ButtonTone.Primary, top = 10) {
      (screen as? Screen.ConfirmPair)?.apply {
        this.operate = operate.isChecked
        this.usage = usage.isChecked
      }
      pair(pairing, operate.isChecked, usage.isChecked)
    }
  }

  private fun renderManage(machine: Machine) {
    backPill("Threads") { show(Screen.Threads(machine.origin)) }
    heading(machine.label)
    note(machine.origin, center = true, color = T3Theme.FOREGROUND_TERTIARY)
    statusBanner()
    val view = machines[machine.origin]
    val group = groupedContainer()
    var hasRow = false
    if (view?.canOperate == false) {
      group.addView(
        groupedRow("Pair for actions", "Enable replies and approvals", showChevron = true) {
          show(Screen.Add(machine.origin, wantActions = true))
        },
      )
      hasRow = true
    }
    if (view?.canOperate == true) {
      if (hasRow) group.addView(hairlineDivider(marginStartDp = 12))
      group.addView(
        groupedRow("New project folder", "Initialize a T3 Git workspace", showChevron = true) {
          show(Screen.Folder(machine.origin))
        },
      )
      hasRow = true
    }
    if (hasRow) add(group, 10)
    action("Remove machine", ButtonTone.Danger, top = 10) { forget(machine) }
  }

  private fun renderUsage(target: Screen.Usage) {
    backPill("Threads") { show(Screen.Threads(target.origin)) }
    heading("Usage")
    statusBanner()
    target.totals?.let { totals ->
      sectionHeader("Today")
      val card = groupedContainer().apply { setPadding(dp(12), dp(10), dp(12), dp(10)) }
      card.addView(
        text(
          NumberFormat.getCurrencyInstance(Locale.US).format(totals.estimatedUsd),
          20,
          T3Theme.FOREGROUND,
          fontBold,
          tabular = true,
        ),
      )
      card.addView(
        text(
          "${NumberFormat.getIntegerInstance().format(totals.tokens)} tokens",
          12,
          T3Theme.FOREGROUND_MUTED,
          fontMedium,
          tabular = true,
        ).apply { setPadding(0, dp(2), 0, 0) },
      )
      if (totals.partial) {
        card.addView(
          text(
            "Some sources or prices are still refreshing.",
            11,
            T3Theme.WARNING_FG,
            fontRegular,
          ).apply { setPadding(0, dp(4), 0, 0) },
        )
      }
      add(card, 6)
    }

    target.windows?.let { windows ->
      sectionHeader("Provider limits")
      if (windows.isEmpty()) {
        note("No provider limits reported.", center = true)
      } else {
        val card = groupedContainer()
        windows.forEachIndexed { index, window ->
          if (index > 0) card.addView(hairlineDivider(marginStartDp = 12))
          card.addView(usageWindowRow(window))
        }
        add(card, 6)
      }
    }

    if (target.canReadUsage == false) {
      action("Pair for usage", ButtonTone.Secondary, top = 8) {
        show(Screen.Add(target.origin, wantUsage = true))
      }
    }
    action("Refresh", ButtonTone.Secondary, iconRes = R.drawable.ic_refresh, top = 8) {
      readUsage(target)
    }
  }

  private fun usageWindowRow(window: UsageWindow): View {
    val remaining = remainingPercent(window.usedPercent)
    val barColor = T3Theme.usageBarColor(window.driver, remaining)
    return LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(dp(12), dp(9), dp(12), dp(9))
      val topRow = LinearLayout(this@WatchActivity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
      }
      topRow.addView(
        text("${window.provider} · ${window.label}", 12, T3Theme.FOREGROUND, fontMedium).apply {
          maxLines = 1
          ellipsize = TextUtils.TruncateAt.END
        },
        LinearLayout.LayoutParams(0, -2, 1f),
      )
      topRow.addView(
        text("$remaining% left", 12, T3Theme.FOREGROUND, fontBold, tabular = true).apply {
          setPadding(dp(6), 0, 0, 0)
        },
      )
      addView(topRow)

      // Horizontal remaining-quota track copied from UsageLimitsSection.tsx
      val track = LinearLayout(this@WatchActivity).apply {
        orientation = LinearLayout.HORIZONTAL
        background = rounded(T3Theme.SUBTLE, 4, strokeColor = T3Theme.BORDER)
      }
      val fillWeight = remaining.coerceIn(0, 100).toFloat()
      if (fillWeight > 0f) {
        track.addView(
          View(this@WatchActivity).apply { background = rounded(barColor, 4) },
          LinearLayout.LayoutParams(0, dp(6), fillWeight),
        )
      }
      if (fillWeight < 100f) {
        track.addView(
          View(this@WatchActivity),
          LinearLayout.LayoutParams(0, dp(6), 100f - fillWeight),
        )
      }
      addView(track, LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(6) })

      window.resetsAt?.let { reset ->
        val instant = runCatching { Instant.parse(reset) }.getOrNull()
        if (instant != null) {
          val formatted = DateTimeFormatter.ofPattern("MMM d, HH:mm")
            .withZone(ZoneId.systemDefault())
            .format(instant)
          addView(
            text("Resets $formatted", 11, T3Theme.FOREGROUND_TERTIARY, fontRegular).apply {
              setPadding(0, dp(4), 0, 0)
            },
          )
        }
      }
    }
  }

  private fun renderNewThread(target: Screen.NewThread) {
    backPill("Threads") { backToThreads(target.origin) }
    heading("New thread")
    statusBanner()
    val project = target.project
    if (project == null) {
      if (target.projects.isEmpty()) {
        note("Create a project folder first.", center = true)
      } else {
        sectionHeader("Project")
        val list = groupedContainer()
        target.projects.forEachIndexed { index, item ->
          if (index > 0) list.addView(hairlineDivider(marginStartDp = 12))
          list.addView(groupedRow(item.title, showChevron = true) {
            target.project = item
            val preferred = item.defaultModel
            val configuredModel = preferred?.textOrNull("model")
            val configuredProvider = preferred?.textOrNull("instanceId") ?: preferred?.textOrNull("provider")
            target.provider = target.providers?.firstOrNull {
              it.instanceId == configuredProvider && configuredModel in it.models
            }
            target.model = configuredModel.takeIf { target.provider != null }
            show(target)
          })
        }
        add(list, 6)
      }
      action("New project folder", ButtonTone.Secondary, top = 8) {
        show(Screen.Folder(target.origin))
      }
      return
    }
    val provider = target.provider
    val model = target.model
    note(project.title, center = true, color = T3Theme.FOREGROUND, bold = true, top = 4)
    when {
      provider == null -> {
        val providers = target.providers
        if (providers.isNullOrEmpty() && !busy) {
          noticeCard("No available models that support approval-required mode.")
          action("Reload models", ButtonTone.Secondary, iconRes = R.drawable.ic_refresh) {
            readProviders(target)
          }
        } else if (!providers.isNullOrEmpty()) {
          sectionHeader("Provider")
          val list = groupedContainer()
          providers.forEachIndexed { index, item ->
            if (index > 0) list.addView(hairlineDivider(marginStartDp = 12))
            list.addView(groupedRow(item.label, showChevron = true) {
              target.provider = item
              show(target)
            })
          }
          add(list, 6)
        }
        action("Change project", ButtonTone.Secondary, top = 8) {
          target.project = null
          show(target)
        }
      }
      model == null -> {
        sectionHeader(provider.label)
        val list = groupedContainer()
        provider.models.forEachIndexed { index, slug ->
          if (index > 0) list.addView(hairlineDivider(marginStartDp = 12))
          list.addView(groupedRow(slug, showChevron = true) {
            target.model = slug
            show(target)
          })
        }
        add(list, 6)
        action("Change provider", ButtonTone.Secondary, top = 8) {
          target.provider = null
          show(target)
        }
      }
      else -> {
        note("${provider.label} · $model", center = true, color = T3Theme.FOREGROUND_MUTED)
        note("Approval required · Project folder", center = true, color = T3Theme.FOREGROUND_TERTIARY)
        val pending = target.pending != null
        val draft = formField("First message", target.draft, secret = false, multiline = true)
        draft.isEnabled = !pending && !busy
        action(if (pending) "Retry start" else "Start thread", ButtonTone.Primary, top = 10) {
          target.draft = draft.text.toString().trim()
          if (target.draft.isBlank()) {
            draft.error = "Enter a message."
          } else {
            hideKeyboard(draft)
            launch(target, provider, model)
          }
        }
        if (!pending) {
          action("Change model", ButtonTone.Secondary) {
            target.draft = draft.text.toString()
            target.model = null
            show(target)
          }
        }
      }
    }
  }

  private fun renderFolder(target: Screen.Folder) {
    backPill("Threads") { backToThreads(target.origin) }
    heading("New project folder")
    statusBanner()
    val path = target.createdPath
    if (path != null) {
      val card = borderedCard().apply {
        addView(text("Created", 11, T3Theme.STATUS_DONE, fontBold))
        addView(text(path, 13, T3Theme.FOREGROUND, fontRegular).apply { setPadding(0, dp(3), 0, 0) })
      }
      add(card, 8)
      if (target.commitError) noticeCard("The project exists. Its first Git commit failed.")
      action("Done", ButtonTone.Primary, top = 10) { backToThreads(target.origin) }
      return
    }
    if (target.unconfirmed) return
    note("Creates a T3 project and Git folder on this machine.", center = true)
    val name = formField("Project name", target.name, secret = false)
    action("Create folder", ButtonTone.Primary, top = 10) {
      target.name = name.text.toString().trim()
      if (!isProjectFolderName(target.name)) {
        name.error = "Enter a name without slashes (200 characters max)."
      } else {
        hideKeyboard(name)
        createFolder(target)
      }
    }
  }

  private fun renderDetail(target: Screen.OpenThread) {
    backPill("Threads") { backToThreads(target.origin) }
    val detail = target.detail
    heading(detail?.title ?: target.thread.title)
    statusBanner()
    val refreshLabel = if (target.page == null) "Refresh" else "Latest"
    if (detail != null && !detail.archived) {
      val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
      row.addView(
        pillButton(refreshLabel, ButtonTone.Secondary, iconRes = R.drawable.ic_refresh) {
          openThread(target)
        },
        LinearLayout.LayoutParams(0, -2, 1f),
      )
      row.addView(
        pillButton("Actions", ButtonTone.Primary, iconRes = R.drawable.ic_t3_chats) {
          show(Screen.Actions(target))
        },
        LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(6) },
      )
      add(row, 8)

      val approval = detail.approval
      if (approval != null && detail.canOperate && target.unconfirmed == null &&
        (approval.canAccept || approval.canDecline)
      ) {
        add(approvalCard(target, approval), 8)
      } else if (detail.hasPendingRequests) {
        noticeCard("Waiting for your input")
      }
      if (target.unconfirmed != null) {
        noticeCard("Check the last action under Actions.")
      }
    } else {
      action(refreshLabel, ButtonTone.Secondary, iconRes = R.drawable.ic_refresh) {
        openThread(target)
      }
    }
    if (detail == null) return

    val page = target.page ?: detail.page
    if (page.rows.isEmpty()) {
      note("No messages on this page.", center = true, top = 10)
    }
    for (row in page.rows.asReversed()) {
      renderMessageRow(row)
    }
    page.olderCursor?.let { cursor ->
      action("Earlier messages", ButtonTone.Secondary, top = 10) { older(target, cursor) }
    }
  }

  private fun renderMessageRow(row: ConversationRow) {
    val clipped = row.text.take(12000)
    when (row.role) {
      MessageRole.User, MessageRole.QueuedUser -> {
        val bubble = LinearLayout(this).apply {
          orientation = LinearLayout.VERTICAL
          background = rounded(T3Theme.USER_BUBBLE, 16, strokeColor = T3Theme.BORDER)
          setPadding(dp(11), dp(8), dp(11), dp(8))
        }
        if (row.role == MessageRole.QueuedUser) {
          bubble.addView(
            text("QUEUED", 10, T3Theme.STATUS_WORKING, fontBold).apply {
              letterSpacing = 0.08f
              setPadding(0, 0, 0, dp(2))
            },
          )
        }
        bubble.addView(
          text(clipped, 13, T3Theme.FOREGROUND, fontRegular).apply { setTextIsSelectable(true) },
        )
        content.addView(
          bubble,
          LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(10)
            marginStart = dp(14)
          },
        )
      }
      MessageRole.Plan -> {
        val card = borderedCard().apply {
          addView(text("Proposed plan", 13, T3Theme.FOREGROUND, fontBold))
          addView(
            text(clipped, 13, T3Theme.FOREGROUND, fontRegular).apply {
              setTextIsSelectable(true)
              setPadding(0, dp(4), 0, 0)
            },
          )
        }
        add(card, 10)
      }
      MessageRole.Agent -> {
        val card = borderedCard().apply {
          addView(
            text("AGENT MESSAGE", 10, T3Theme.FOREGROUND_MUTED, fontBold).apply {
              letterSpacing = 0.08f
            },
          )
          addView(
            text(clipped, 13, T3Theme.FOREGROUND, fontRegular).apply {
              setTextIsSelectable(true)
              setPadding(0, dp(3), 0, 0)
            },
          )
        }
        add(card, 10)
      }
      MessageRole.Assistant -> {
        val block = LinearLayout(this).apply {
          orientation = LinearLayout.VERTICAL
          setPadding(dp(2), 0, dp(2), 0)
          addView(text("Assistant", 11, T3Theme.FOREGROUND_MUTED, fontMedium))
          addView(
            text(clipped, 13, T3Theme.FOREGROUND, fontRegular).apply {
              setTextIsSelectable(true)
              setPadding(0, dp(2), 0, 0)
            },
          )
        }
        add(block, 11)
      }
    }
    if (row.text.length > 12000) {
      note("Open T3 Code on your phone or computer to read the rest.", top = 4)
    }
  }

  private fun approvalCard(target: Screen.OpenThread, approval: Approval): View =
    borderedCard().apply {
      addView(
        text("APPROVAL NEEDED", 10, T3Theme.WARNING_FG, fontBold).apply {
          letterSpacing = 0.08f
        },
      )
      addView(
        text(approval.description, 13, T3Theme.FOREGROUND, fontMedium).apply {
          setPadding(0, dp(4), 0, dp(8))
        },
      )
      if (approval.canAccept) {
        addView(
          pillButton("Approve once", ButtonTone.Primary) {
            show(
              Screen.ConfirmAction(
                target,
                ThreadAction.approve(target.thread.id, approval, true),
                approval.description,
              ),
            )
          },
          LinearLayout.LayoutParams(-1, -2),
        )
      }
      if (approval.canDecline) {
        addView(
          pillButton("Decline", ButtonTone.Danger) {
            show(
              Screen.ConfirmAction(
                target,
                ThreadAction.approve(target.thread.id, approval, false),
                approval.description,
              ),
            )
          },
          LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) },
        )
      }
    }

  private fun renderActions(target: Screen.OpenThread) {
    backPill("Conversation") { show(target) }
    val detail = target.detail ?: return
    heading(detail.title)
    statusBanner()
    if (!detail.canOperate) {
      noticeCard("Pair with Operate tasks to send replies or approvals.")
      action("Pair for actions", ButtonTone.Primary) {
        show(Screen.Add(target.origin, wantActions = true))
      }
      return
    }
    val pending = target.unconfirmed
    if (pending != null) {
      noticeCard("Check the thread before retrying the last action.")
      action("Retry same action", ButtonTone.Primary) { send(target, pending) }
      action("Dismiss retry", ButtonTone.Secondary) {
        target.unconfirmed = null
        show(target)
      }
      return
    }

    val approval = detail.approval
    if (approval != null && (approval.canAccept || approval.canDecline)) {
      add(approvalCard(target, approval), 8)
    } else if (detail.hasPendingRequests) {
      noticeCard("Open T3 Code on your phone or computer to review the pending request.")
    }

    action("Reply", ButtonTone.Primary, iconRes = R.drawable.ic_t3_new_thread, top = 8) {
      show(Screen.Reply(target))
    }
    val runId = detail.activeRunId
    if (runId != null) {
      action("Stop run", ButtonTone.Danger) {
        show(
          Screen.ConfirmAction(
            target,
            ThreadAction.stop(target.thread.id, runId),
            "Interrupt this run and pause its queue.",
          ),
        )
      }
    } else if (!detail.hasPendingRequests) {
      action(
        if (detail.settled) "Reopen thread" else "Mark as done",
        ButtonTone.Secondary,
      ) {
        val id = target.thread.id
        val command = if (detail.settled) ThreadAction.reopen(id)
        else ThreadAction.settle(id, detail.latestRunId)
        send(target, command)
      }
    }
  }

  private fun renderReply(reply: Screen.Reply) {
    backPill("Actions") { show(Screen.Actions(reply.target)) }
    heading("Reply")
    statusBanner()
    val draft = formField("Message", reply.draft, secret = false, multiline = true)
    action("Send reply", ButtonTone.Primary, top = 10) {
      reply.draft = draft.text.toString().trim()
      if (reply.draft.isBlank()) {
        draft.error = "Enter a message."
      } else {
        hideKeyboard(draft)
        send(reply.target, ThreadAction.reply(reply.target.thread.id, reply.draft))
      }
    }
  }

  private fun renderAction(confirm: Screen.ConfirmAction) {
    backPill("Cancel") { show(Screen.Actions(confirm.target)) }
    heading(confirm.action.label)
    note(confirm.target.detail?.title ?: confirm.target.thread.title, center = true)
    val card = borderedCard().apply {
      addView(text(confirm.description, 13, T3Theme.FOREGROUND, fontRegular))
    }
    add(card, 8)
    statusBanner()
    val tone = if (confirm.action.label in setOf("Decline", "Stop run")) ButtonTone.Danger
    else ButtonTone.Primary
    action(confirm.action.label, tone, top = 10) { send(confirm.target, confirm.action) }
  }

  private fun brandHeader() {
    val row = LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER
      setPadding(0, dp(2), 0, dp(4))
    }
    row.addView(
      ImageView(this).apply {
        setImageResource(R.drawable.ic_t3_mark)
        imageTintList = ColorStateList.valueOf(T3Theme.FOREGROUND)
      },
      LinearLayout.LayoutParams(dp(26), dp(16)),
    )
    val badge = TextView(this).apply {
      text = "WATCH"
      textSize = 9f
      typeface = fontBold
      letterSpacing = 0.1f
      setTextColor(T3Theme.FOREGROUND_MUTED)
      background = rounded(T3Theme.CARD, 10, strokeColor = T3Theme.BORDER)
      setPadding(dp(7), dp(2), dp(7), dp(2))
    }
    row.addView(badge, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(7) })
    add(row, 0)
  }

  private fun machineHeading(title: String, dotColor: Int) {
    val row = LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER
    }
    row.addView(statusDot(dotColor, halo = true))
    row.addView(
      text(title, 17, T3Theme.FOREGROUND, fontBold).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(4), 0, 0, 0)
      },
    )
    add(row, 4)
  }

  private fun backPill(label: String, onClick: () -> Unit) {
    val container = LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER
    }
    val pill = LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      background = rounded(T3Theme.CARD, 16, strokeColor = T3Theme.BORDER)
      foreground = RippleDrawable(ColorStateList.valueOf(T3Theme.RIPPLE), null, rounded(Color.WHITE, 16))
      setPadding(dp(8), dp(5), dp(11), dp(5))
      minimumHeight = dp(32)
      isEnabled = !busy
      alpha = if (busy) 0.5f else 1f
      setOnClickListener { if (!busy) onClick() }
      addView(
        ImageView(this@WatchActivity).apply {
          setImageResource(R.drawable.ic_arrow_back)
          imageTintList = ColorStateList.valueOf(T3Theme.FOREGROUND_MUTED)
        },
        LinearLayout.LayoutParams(dp(14), dp(14)),
      )
      addView(
        text(label, 12, T3Theme.FOREGROUND_MUTED, fontMedium).apply {
          setPadding(dp(3), 0, 0, 0)
        },
      )
    }
    container.addView(pill, LinearLayout.LayoutParams(-2, -2))
    add(container, 0)
  }

  private fun sectionHeader(label: String) {
    val row = LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(dp(2), 0, dp(2), 0)
    }
    row.addView(text(label, 11, T3Theme.FOREGROUND_TERTIARY, fontMedium))
    row.addView(
      View(this).apply { setBackgroundColor(T3Theme.BORDER) },
      LinearLayout.LayoutParams(0, dp(1), 1f).apply { marginStart = dp(8) },
    )
    add(row, 11)
  }

  private fun groupedContainer(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    background = rounded(T3Theme.GROUPED_CARD, 18, strokeColor = T3Theme.BORDER)
    clipToOutline = true
  }

  private fun borderedCard(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    background = rounded(T3Theme.CARD, 18, strokeColor = T3Theme.BORDER)
    setPadding(dp(12), dp(10), dp(12), dp(10))
  }

  private fun groupedRow(
    title: String,
    subtitle: String? = null,
    subtitleColor: Int = T3Theme.FOREGROUND_MUTED,
    leading: View? = null,
    showChevron: Boolean = false,
    onClick: () -> Unit,
  ): View = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    minimumHeight = dp(46)
    setPadding(dp(12), dp(9), dp(10), dp(9))
    foreground = RippleDrawable(ColorStateList.valueOf(T3Theme.RIPPLE), null, rounded(Color.WHITE, 0))
    isEnabled = !busy
    alpha = if (busy) 0.55f else 1f
    contentDescription = listOfNotNull(title, subtitle).joinToString(", ")
    setOnClickListener { if (!busy) onClick() }

    if (leading != null) {
      addView(leading, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
    }
    val textCol = LinearLayout(this@WatchActivity).apply {
      orientation = LinearLayout.VERTICAL
      addView(
        text(title, 14, T3Theme.FOREGROUND, fontMedium).apply {
          maxLines = 2
          ellipsize = TextUtils.TruncateAt.END
        },
      )
      if (!subtitle.isNullOrBlank()) {
        addView(
          text(subtitle, 11, subtitleColor, fontRegular).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(1), 0, 0)
          },
        )
      }
    }
    addView(textCol, LinearLayout.LayoutParams(0, -2, 1f))
    if (showChevron) {
      addView(
        ImageView(this@WatchActivity).apply {
          setImageResource(R.drawable.ic_chevron_right)
          imageTintList = ColorStateList.valueOf(T3Theme.CHEVRON)
        },
        LinearLayout.LayoutParams(dp(15), dp(15)).apply { marginStart = dp(4) },
      )
    }
  }

  private fun threadRowView(thread: ThreadRow, open: () -> Unit): View {
    val statusTone = T3Theme.statusColor(thread.status)
    return LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      minimumHeight = dp(50)
      setPadding(dp(12), dp(8), dp(10), dp(9))
      foreground = RippleDrawable(ColorStateList.valueOf(T3Theme.RIPPLE), null, rounded(Color.WHITE, 0))
      isEnabled = !busy
      alpha = if (busy) 0.55f else 1f
      contentDescription = listOfNotNull(thread.title, thread.status.label, thread.project).joinToString(", ")
      setOnClickListener { if (!busy) open() }

      val col = LinearLayout(this@WatchActivity).apply {
        orientation = LinearLayout.VERTICAL
        val statusRow = LinearLayout(this@WatchActivity).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
          addView(statusDot(statusTone, halo = thread.status.priority <= 1, dotDp = 6))
          addView(
            text(thread.status.label, 11, statusTone, fontBold).apply {
              setPadding(dp(4), 0, 0, 0)
            },
          )
        }
        addView(statusRow)
        addView(
          text(thread.title, 14, T3Theme.FOREGROUND, fontMedium).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
          },
        )
        thread.project?.let { project ->
          addView(
            text(project, 11, T3Theme.FOREGROUND_MUTED, fontRegular).apply {
              maxLines = 1
              ellipsize = TextUtils.TruncateAt.END
              setPadding(0, dp(1), 0, 0)
            },
          )
        }
      }
      addView(col, LinearLayout.LayoutParams(0, -2, 1f))
      addView(
        ImageView(this@WatchActivity).apply {
          setImageResource(R.drawable.ic_chevron_right)
          imageTintList = ColorStateList.valueOf(T3Theme.CHEVRON)
        },
        LinearLayout.LayoutParams(dp(15), dp(15)).apply { marginStart = dp(4) },
      )
    }
  }

  private fun statusDot(color: Int, halo: Boolean, dotDp: Int = 8): View {
    val haloDp = dotDp + 4
    val boxDp = if (halo) haloDp + 2 else dotDp
    return FrameLayout(this).apply {
      layoutParams = LinearLayout.LayoutParams(dp(boxDp), dp(boxDp))
      if (halo) {
        addView(
          View(this@WatchActivity).apply {
            background = rounded(T3Theme.withAlpha(color, 0.28f), haloDp)
          },
          FrameLayout.LayoutParams(dp(haloDp), dp(haloDp), Gravity.CENTER),
        )
      }
      addView(
        View(this@WatchActivity).apply { background = rounded(color, dotDp) },
        FrameLayout.LayoutParams(dp(dotDp), dp(dotDp), Gravity.CENTER),
      )
    }
  }

  private fun hairlineDivider(marginStartDp: Int = 0): View = View(this).apply {
    setBackgroundColor(T3Theme.SEPARATOR)
    layoutParams = LinearLayout.LayoutParams(-1, dp(1)).apply {
      marginStart = dp(marginStartDp)
    }
  }

  private fun statusBanner() {
    val message = status ?: return
    if (busy) {
      note(message, center = true, color = T3Theme.FOREGROUND_MUTED, top = 5)
    } else {
      noticeCard(message)
    }
  }

  private fun noticeCard(message: String, danger: Boolean = false) {
    val card = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      background = rounded(
        if (danger) T3Theme.DANGER_BG else T3Theme.WARNING_BG,
        14,
        strokeColor = if (danger) T3Theme.DANGER_BORDER else T3Theme.WARNING_BORDER,
      )
      setPadding(dp(10), dp(7), dp(10), dp(7))
      addView(
        text(
          message,
          12,
          if (danger) T3Theme.DANGER_FG else T3Theme.WARNING_FG,
          fontMedium,
        ),
      )
    }
    add(card, 6)
  }

  private fun heading(value: String) {
    val view = text(value, 17, T3Theme.FOREGROUND, fontBold).apply {
      gravity = Gravity.CENTER
      maxLines = 2
      ellipsize = TextUtils.TruncateAt.END
    }
    add(view, 5)
  }

  private fun note(
    value: String,
    center: Boolean = false,
    color: Int = T3Theme.FOREGROUND_MUTED,
    bold: Boolean = false,
    top: Int = 4,
  ): TextView = text(value, 12, color, if (bold) fontBold else fontRegular).apply {
    if (center) gravity = Gravity.CENTER
    add(this, top)
  }

  private fun text(
    value: String,
    size: Int,
    color: Int,
    face: Typeface,
    tabular: Boolean = false,
  ): TextView = TextView(this).apply {
    text = value
    textSize = size.toFloat()
    setTextColor(color)
    typeface = face
    if (tabular) fontFeatureSettings = "tnum"
  }

  private fun action(
    value: String,
    tone: ButtonTone = ButtonTone.Secondary,
    iconRes: Int? = null,
    top: Int = 6,
    onClick: () -> Unit,
  ) {
    add(pillButton(value, tone, iconRes, onClick), top)
  }

  private fun pillButton(
    value: String,
    tone: ButtonTone = ButtonTone.Secondary,
    iconRes: Int? = null,
    onClick: () -> Unit,
  ): View {
    val (bgColor, fgColor, borderColor) = when (tone) {
      ButtonTone.Primary -> Triple(T3Theme.PRIMARY, T3Theme.PRIMARY_FG, null)
      ButtonTone.Contrast -> Triple(T3Theme.CONTRAST, T3Theme.CONTRAST_FG, null)
      ButtonTone.Secondary -> Triple(T3Theme.GROUPED_CARD, T3Theme.FOREGROUND, T3Theme.BORDER)
      ButtonTone.Danger -> Triple(T3Theme.DANGER_BG, T3Theme.DANGER_FG, T3Theme.DANGER_BORDER)
      ButtonTone.Text -> Triple(Color.TRANSPARENT, T3Theme.PRIMARY_TEXT, null)
    }
    return LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER
      minimumHeight = dp(44)
      setPadding(dp(12), dp(8), dp(12), dp(8))
      background = rounded(bgColor, 22, strokeColor = borderColor)
      foreground = RippleDrawable(ColorStateList.valueOf(T3Theme.RIPPLE), null, rounded(Color.WHITE, 22))
      isEnabled = !busy
      alpha = if (busy) 0.5f else 1f
      contentDescription = value
      setOnClickListener { if (!busy) onClick() }

      if (iconRes != null) {
        addView(
          ImageView(this@WatchActivity).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(fgColor)
          },
          LinearLayout.LayoutParams(dp(15), dp(15)).apply { marginEnd = dp(6) },
        )
      }
      addView(
        text(value, 13, fgColor, fontMedium).apply {
          maxLines = 1
          ellipsize = TextUtils.TruncateAt.END
        },
      )
    }
  }

  private fun formField(
    prompt: String,
    initial: String,
    secret: Boolean,
    multiline: Boolean = false,
  ): EditText {
    val labelView = text(prompt.uppercase(Locale.US), 10, T3Theme.FOREGROUND_MUTED, fontBold).apply {
      letterSpacing = 0.08f
      setPadding(dp(2), 0, 0, dp(3))
    }
    add(labelView, 9)
    val edit = EditText(this).apply {
      hint = prompt
      textSize = 13f
      typeface = fontRegular
      setTextColor(T3Theme.FOREGROUND)
      setHintTextColor(T3Theme.FOREGROUND_TERTIARY)
      background = rounded(T3Theme.INPUT, 14, strokeColor = T3Theme.INPUT_BORDER)
      setPadding(dp(11), dp(9), dp(11), dp(9))
      setOnFocusChangeListener { view, hasFocus ->
        view.background = rounded(
          T3Theme.INPUT,
          14,
          strokeColor = if (hasFocus) T3Theme.PRIMARY else T3Theme.INPUT_BORDER,
        )
      }
      inputType = InputType.TYPE_CLASS_TEXT or when {
        secret -> InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        multiline -> InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        else -> InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
      }
      if (multiline) minLines = 2 else setSingleLine()
      filters = arrayOf(InputFilter.LengthFilter(if (secret) 64 else if (multiline) 4000 else 4096))
      importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
      isSaveEnabled = false
      setText(initial)
    }
    add(edit, 0)
    return edit
  }

  private fun styledCheckBox(label: String, checked: Boolean): CheckBox = CheckBox(this).apply {
    text = label
    textSize = 13f
    typeface = fontMedium
    setTextColor(T3Theme.FOREGROUND)
    buttonTintList = ColorStateList(
      arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
      intArrayOf(T3Theme.PRIMARY, T3Theme.FOREGROUND_TERTIARY),
    )
    setPadding(dp(6), dp(10), dp(10), dp(10))
    minimumHeight = dp(44)
    isChecked = checked
    isEnabled = !busy
  }

  private fun hideKeyboard(view: View) {
    (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
      .hideSoftInputFromWindow(view.windowToken, 0)
  }

  private fun add(view: View, top: Int) {
    content.addView(view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) })
  }

  private fun rounded(color: Int, radius: Int, strokeColor: Int? = null) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radius).toFloat()
    if (strokeColor != null) setStroke(dp(1), strokeColor)
  }

  private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

  private enum class ButtonTone { Primary, Contrast, Secondary, Danger, Text }

  private sealed interface Screen {
    data object Machines : Screen
    data class Threads(val origin: String) : Screen
    data class Add(
      val origin: String = "",
      val wantActions: Boolean = false,
      val wantUsage: Boolean = false,
    ) : Screen
    data class ConfirmPair(
      val pairing: Pairing,
      var operate: Boolean = false,
      var usage: Boolean = false,
    ) : Screen
    data class Manage(val machine: Machine) : Screen
    class OpenThread(val origin: String, val thread: ThreadRow) : Screen {
      var detail: ThreadDetail? = null
      var page: ConversationPage? = null
      var unconfirmed: ThreadAction? = null
    }
    data class Actions(val target: OpenThread) : Screen
    class Usage(val origin: String) : Screen {
      var windows: List<UsageWindow>? = null
      var totals: UsageTotals? = null
      var canReadUsage: Boolean? = null
    }
    class NewThread(val origin: String, val projects: List<ProjectChoice>) : Screen {
      var project: ProjectChoice? = null
      var provider: ProviderChoice? = null
      var model: String? = null
      var providers: List<ProviderChoice>? = null
      var draft = ""
      var pending: org.json.JSONObject? = null
    }
    class Folder(val origin: String) : Screen {
      var name = ""
      var createdPath: String? = null
      var commitError = false
      var unconfirmed = false
    }
    class Reply(val target: OpenThread, var draft: String = "") : Screen
    data class ConfirmAction(
      val target: OpenThread,
      val action: ThreadAction,
      val description: String,
    ) : Screen
  }

  private data class MachineView(
    val machine: Machine,
    val snapshot: ThreadSnapshot? = null,
    val checkedAt: Date? = null,
    val issue: WatchIssue? = null,
    val canOperate: Boolean = false,
    val canReadUsage: Boolean = false,
  )

  private companion object {
    val worker = Executors.newSingleThreadExecutor()
  }
}
