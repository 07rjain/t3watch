package codes.t3.watch

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.InputMethodManager
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.io.FileInputStream
import java.text.DateFormat
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class WatchActivity : Activity() {
  private lateinit var rootFrame: FrameLayout
  private lateinit var scroll: ScrollView
  private lateinit var content: LinearLayout
  private lateinit var overlayHost: FrameLayout
  private lateinit var store: SessionStore
  private var statusSlot: LinearLayout? = null
  private var density = 1f
  private var rotaryFactor = 64f

  private val machines = linkedMapOf<String, MachineView>()
  private val detailCache = object : LinkedHashMap<String, ThreadDetail>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ThreadDetail>?): Boolean = size > 16
  }
  private val configCache = HashMap<String, CachedConfig>(4)
  private val showSettledByOrigin = HashMap<String, Boolean>(4)
  private val peerLinksCache = HashMap<String, List<PeerLinkInfo>>(4)

  private var screen: Screen = Screen.Machines
  private var overlay: Overlay? = null
  private var mutating = false
  private var loadingMessage: String? = null
  private var statusError: String? = null
  private var screenGen = 0

  private var releases: List<ReleaseInfo>? = null
  private var lastUpdateCheckMs = 0L
  private var demo: DemoEnvironment? = null

  private val transitionInterpolator = DecelerateInterpolator(1.6f)
  private val pressReleaseInterpolator = OvershootInterpolator(1.2f)

  private val installedInfo by lazy {
    runCatching {
      if (Build.VERSION.SDK_INT >= 33) {
        packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
      } else {
        @Suppress("DEPRECATION")
        packageManager.getPackageInfo(packageName, 0)
      }
    }.getOrNull()
  }
  private val installedVersion: String by lazy { installedInfo?.versionName ?: "0.8.0" }
  private val installedBuild: Long by lazy { installedInfo?.longVersionCode ?: 0L }
  private var backCallback: OnBackInvokedCallback? = null
  private var backCallbackRegistered = false

  private val installReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      if (intent.action != ACTION_INSTALL_RESULT) return
      val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
      when (status) {
        PackageInstaller.STATUS_PENDING_USER_ACTION -> {
          val confirm = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
          } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_INTENT)
          }
          if (confirm != null) {
            try {
              startActivity(confirm)
            } catch (_: Exception) {
              statusError = "Couldn’t open the system installer prompt."
              render()
            }
          }
        }
        PackageInstaller.STATUS_SUCCESS -> {
          statusError = null
          loadingMessage = null
          render()
        }
        PackageInstaller.STATUS_FAILURE_ABORTED -> {
          statusError = "Update cancelled."
          render()
        }
        else -> {
          val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
          statusError = if (detail.isNullOrBlank()) {
            "Couldn’t install update. Check storage or update with adb install -r."
          } else {
            "Install failed: $detail"
          }
          render()
        }
      }
    }
  }

  private val fontRegular by lazy { Typeface.create("sans-serif", Typeface.NORMAL) }
  private val fontMedium by lazy { Typeface.create("sans-serif-medium", Typeface.NORMAL) }
  private val fontBold by lazy { Typeface.create("sans-serif", Typeface.BOLD) }

  private val rippleTint = ColorStateList.valueOf(T3Theme.RIPPLE)
  private val chevronTint = ColorStateList.valueOf(T3Theme.CHEVRON)
  private val mutedTint = ColorStateList.valueOf(T3Theme.FOREGROUND_MUTED)
  private val checkBoxTint = ColorStateList(
    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
    intArrayOf(T3Theme.PRIMARY, T3Theme.FOREGROUND_TERTIARY),
  )

  private val timeFormat by lazy { DateFormat.getTimeInstance(DateFormat.SHORT) }
  private val currencyFormat by lazy { NumberFormat.getCurrencyInstance(Locale.US) }
  private val integerFormat by lazy { NumberFormat.getIntegerInstance() }
  private val resetFormatter by lazy {
    DateTimeFormatter.ofPattern("MMM d, HH:mm").withZone(ZoneId.systemDefault())
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    density = resources.displayMetrics.density
    window.decorView.setBackgroundColor(T3Theme.SCREEN)
    store = SessionStore(applicationContext)
    content = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      val round = resources.configuration.isScreenRound
      val side = if (round) (resources.displayMetrics.widthPixels * 0.11f).toInt() else dp(12)
      setPadding(side, dp(if (round) 28 else 12), side, dp(if (round) 46 else 18))
    }
    rotaryFactor = ViewConfiguration.get(this).scaledVerticalScrollFactor
    scroll = ScrollView(this).apply {
      isFillViewport = true
      isFocusable = true
      isFocusableInTouchMode = true
      isVerticalScrollBarEnabled = true
      overScrollMode = View.OVER_SCROLL_ALWAYS
      setBackgroundColor(T3Theme.SCREEN)
      setOnGenericMotionListener { view, event ->
        if (event.action == MotionEvent.ACTION_SCROLL &&
          event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)
        ) {
          val delta = (-event.getAxisValue(MotionEvent.AXIS_SCROLL) * rotaryFactor).toInt()
          (view as ScrollView).smoothScrollBy(0, delta)
          true
        } else {
          false
        }
      }
      addView(content)
    }
    overlayHost = FrameLayout(this).apply {
      visibility = View.GONE
      isClickable = true
      isFocusable = true
      setBackgroundColor(0xD9000000.toInt())
      setOnClickListener { dismissOverlay() }
    }
    rootFrame = FrameLayout(this).apply {
      setBackgroundColor(T3Theme.SCREEN)
      setOnApplyWindowInsetsListener { view, insets ->
        val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        insets
      }
      addView(scroll, FrameLayout.LayoutParams(-1, -1))
      addView(overlayHost, FrameLayout.LayoutParams(-1, -1))
    }
    setContentView(rootFrame)
    scroll.requestFocus()
    if (Build.VERSION.SDK_INT >= 33) {
      backCallback = OnBackInvokedCallback { handleBackNavigation() }
    }
    if (DistributionConfig.SUPPORTS_SELF_UPDATE) {
      File(cacheDir, UPDATE_APK_NAME).delete()
      val installFilter = IntentFilter(ACTION_INSTALL_RESULT)
      if (Build.VERSION.SDK_INT >= 33) {
        registerReceiver(installReceiver, installFilter, Context.RECEIVER_NOT_EXPORTED)
      } else {
        @Suppress("UnspecifiedRegisterReceiverFlag")
        registerReceiver(installReceiver, installFilter)
      }
    }
    render()
  }

  override fun onStart() {
    super.onStart()
    scroll.requestFocus()
    when (val current = screen) {
      Screen.Machines -> {
        refresh()
        checkUpdates(silent = true)
      }
      is Screen.Threads -> refresh(current.origin)
      is Screen.OpenThread -> openThread(current, resetPage = current.page == null)
      Screen.Updates -> {
        render()
        if (releases == null) checkUpdates(silent = false)
      }
      else -> Unit
    }
  }

  override fun onStop() {
    super.onStop()
    worker.execute { WatchRpcPool.closeAll() }
  }

  override fun onDestroy() {
    if (Build.VERSION.SDK_INT >= 33 && backCallbackRegistered) {
      backCallback?.let { runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) } }
      backCallbackRegistered = false
    }
    if (DistributionConfig.SUPPORTS_SELF_UPDATE) {
      runCatching { unregisterReceiver(installReceiver) }
    }
    super.onDestroy()
  }

  private fun syncBackCallback() {
    if (Build.VERSION.SDK_INT < 33) return
    val callback = backCallback ?: return
    val shouldIntercept = overlay != null || screen !== Screen.Machines || mutating
    if (shouldIntercept && !backCallbackRegistered) {
      onBackInvokedDispatcher.registerOnBackInvokedCallback(
        OnBackInvokedDispatcher.PRIORITY_DEFAULT,
        callback,
      )
      backCallbackRegistered = true
    } else if (!shouldIntercept && backCallbackRegistered) {
      onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback)
      backCallbackRegistered = false
    }
  }

  private fun handleBackNavigation(): Boolean {
    if (mutating) return true
    if (overlay != null) {
      dismissOverlay()
      return true
    }
    when (val current = screen) {
      Screen.Machines -> return false
      is Screen.Manage -> show(Screen.Threads(current.machine.origin), back = true)
      is Screen.OpenThread -> backToThreads(current.origin)
      is Screen.Actions -> show(current.target, back = true)
      is Screen.Reply -> show(Screen.Actions(current.target), back = true)
      is Screen.ConfirmAction -> show(Screen.Actions(current.target), back = true)
      is Screen.Usage -> show(Screen.Threads(current.origin), back = true)
      is Screen.Folder -> show(Screen.Threads(current.origin), back = true)
      is Screen.NewThread -> show(Screen.Threads(current.origin), back = true)
      else -> show(Screen.Machines, back = true)
    }
    return true
  }

  @Suppress("DEPRECATION")
  @Deprecated("Fallback for API 30-32 before OnBackInvokedDispatcher.")
  override fun onBackPressed() {
    if (!handleBackNavigation()) super.onBackPressed()
  }

  private fun apiFor(origin: String, createKey: Boolean = false) =
    WatchApi(key = { store.proofKey(origin, create = createKey) })

  private fun hasRealMachines(): Boolean =
    machines.keys.any { it != DemoEnvironment.DEMO_ORIGIN }

  private fun clearDemoState() {
    demo = null
    machines.remove(DemoEnvironment.DEMO_ORIGIN)
    detailCache.keys.removeAll { it.startsWith("${DemoEnvironment.DEMO_ORIGIN}|") }
    configCache.remove(DemoEnvironment.DEMO_ORIGIN)
    showSettledByOrigin.remove(DemoEnvironment.DEMO_ORIGIN)
    peerLinksCache.remove(DemoEnvironment.DEMO_ORIGIN)
  }

  private fun startDemo() {
    if (hasRealMachines()) return
    val active = demo ?: DemoEnvironment().also { demo = it }
    val includeSettled = showSettledByOrigin[active.origin] == true
    machines[active.origin] = MachineView(
      active.machine,
      active.snapshot(includeSettled = includeSettled),
      Date(),
      canOperate = true,
      canReadUsage = true,
    )
    show(Screen.Threads(active.origin))
  }

  private fun exitDemo() {
    clearDemoState()
    show(Screen.Machines, back = true)
  }

  private fun refresh(origin: String? = null) {
    val activeDemo = demo
    if (origin == DemoEnvironment.DEMO_ORIGIN && activeDemo != null) {
      val includeSettled = showSettledByOrigin[activeDemo.origin] == true
      machines[activeDemo.origin] = MachineView(
        activeDemo.machine,
        activeDemo.snapshot(includeSettled = includeSettled),
        Date(),
        canOperate = true,
        canReadUsage = true,
      )
      render()
      return
    }
    readWork("Refreshing…") { gen ->
      val saved = store.read()
      val targets = if (origin == null) saved else saved.filter { it.first.origin == origin }
      onUi {
        var changed = false
        if (saved.isNotEmpty() && (demo != null || machines.containsKey(DemoEnvironment.DEMO_ORIGIN))) {
          clearDemoState()
          changed = true
        }
        val validOrigins = HashSet<String>(saved.size * 2 + 1)
        for ((machine, _) in saved) validOrigins.add(machine.origin)
        if (saved.isEmpty() && demo != null) validOrigins.add(DemoEnvironment.DEMO_ORIGIN)
        if (machines.keys.retainAll(validOrigins)) changed = true
        for ((machine, session) in saved) {
          if (!machines.containsKey(machine.origin)) {
            machines[machine.origin] = MachineView(
              machine,
              canOperate = session?.access?.canOperate == true,
              canReadUsage = session?.access?.canReadUsage == true,
            )
            changed = true
          }
        }
        if (changed && gen == screenGen) render()
      }
      if (targets.size <= 1) {
        for ((machine, session) in targets) {
          val result = load(machine, session)
          onUi { applyRefresh(result) }
        }
      } else {
        val latch = CountDownLatch(targets.size)
        for ((machine, session) in targets) {
          worker.execute {
            try {
              val result = load(machine, session)
              onUi { applyRefresh(result) }
            } finally {
              latch.countDown()
            }
          }
        }
        latch.await()
      }
    }
  }

  private fun pair(pairing: Pairing, operate: Boolean, usage: Boolean) = mutateWork("Pairing…") {
    val api = apiFor(pairing.origin, createKey = true)
    val machine = api.describe(pairing.origin)
    val session = api.pair(machine, pairing.code, operate, usage)
    val old = store.session(machine.origin)?.access
    if (operate && old?.canOperate == true && !session.access.canOperate ||
      usage && old?.canReadUsage == true && !session.access.canReadUsage
    ) {
      throw WatchIssue("The new link would remove existing access. Create a link with all selected permissions.")
    }
    store.save(session)
    onUi {
      clearDemoState()
      configCache.remove(machine.origin)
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
    val includeSettled = showSettledByOrigin[machine.origin] == true
    MachineView(
      machine,
      apiFor(machine.origin).refresh(current, store::save, includeSettled = includeSettled),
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
    if (screen === Screen.Machines || (screen as? Screen.Threads)?.origin == result.machine.origin) {
      render()
    }
  }

  private fun forget(machine: Machine) {
    if (machine.origin == DemoEnvironment.DEMO_ORIGIN) {
      exitDemo()
      return
    }
    mutateWork("Removing…") {
      store.forget(machine.origin)
      onUi {
        configCache.remove(machine.origin)
        machines.remove(machine.origin)
        detailCache.keys.removeAll { it.startsWith("${machine.origin}|") }
        show(Screen.Machines, back = true)
      }
    }
  }

  private fun readWork(message: String, operation: (Int) -> Unit) {
    if (mutating) return
    val gen = screenGen
    loadingMessage = message
    statusError = null
    updateStatusSlot()
    worker.execute {
      val issue = try {
        operation(gen)
        null
      } catch (error: Exception) {
        displayIssue(error).message
      }
      onUi {
        if (gen == screenGen) {
          val hadLoading = loadingMessage != null
          loadingMessage = null
          statusError = issue
          if (hadLoading || issue != null) updateStatusSlot()
        }
      }
    }
  }

  private fun mutateWork(message: String, operation: () -> Unit) {
    if (mutating) return
    mutating = true
    loadingMessage = message
    statusError = null
    render()
    worker.execute {
      val issue = try {
        operation()
        null
      } catch (error: Exception) {
        displayIssue(error).message
      }
      onUi {
        mutating = false
        loadingMessage = null
        statusError = issue
        val current = screen
        if (issue != null && current is Screen.ConfirmPair) {
          screen = Screen.Add(current.pairing.origin, current.operate, current.usage)
        }
        render()
      }
    }
  }

  private fun session(origin: String): Session =
    store.session(origin) ?: throw WatchIssue("Pair this machine again.", needsPairing = true)

  private fun openThread(target: Screen.OpenThread, resetPage: Boolean = true) {
    val activeDemo = demo
    if (target.origin == DemoEnvironment.DEMO_ORIGIN && activeDemo != null) {
      target.detail = activeDemo.detail(target.thread.id)
      if (resetPage) target.page = null
      if (screen === target) render()
      return
    }
    val cacheKey = "${target.origin}|${target.thread.id}"
    if (target.detail == null) {
      detailCache[cacheKey]?.let { cached ->
        target.detail = cached
        if (screen === target) render()
      }
    }
    readWork("Loading thread…") { gen ->
      val detail = apiFor(target.origin).detail(session(target.origin), target.thread.id, store::save)
      onUi {
        detailCache[cacheKey] = detail
        target.detail = detail
        if (resetPage) target.page = null
        if (gen == screenGen && screen === target) {
          loadingMessage = null
          render()
        }
      }
    }
  }

  private fun readUsage(target: Screen.Usage, forceRefresh: Boolean = false) {
    val activeDemo = demo
    if (target.origin == DemoEnvironment.DEMO_ORIGIN && activeDemo != null) {
      target.windows = activeDemo.usageWindows
      target.totals = activeDemo.usageTotals
      target.canReadUsage = true
      if (screen === target) render()
      return
    }
    if (!forceRefresh) {
      configCache[target.origin]?.takeIf { !it.isExpired() }?.let { cached ->
        target.windows = cached.windows
        if (screen === target) render()
      }
    }
    readWork(if (forceRefresh) "Refreshing usage…" else "Loading usage…") { gen ->
      val current = session(target.origin)
      val (configJson, usageJson) = apiFor(target.origin).usageBundle(
        current,
        store::save,
        refreshProvidersFirst = forceRefresh,
      )
      val windows = usageWindows(configJson)
      val providers = providerChoices(configJson)
      val totals = usageJson?.let(::usageTotals)
      val updated = store.session(target.origin) ?: current
      val cached = CachedConfig(providers, windows, System.currentTimeMillis())
      onUi {
        configCache[target.origin] = cached
        target.windows = windows
        target.canReadUsage = updated.access.canReadUsage
        if (totals != null) target.totals = totals
        if (gen == screenGen && screen === target) {
          loadingMessage = null
          render()
        }
      }
    }
  }

  private fun readProviders(target: Screen.NewThread, forceRefresh: Boolean = false) {
    val activeDemo = demo
    if (target.origin == DemoEnvironment.DEMO_ORIGIN && activeDemo != null) {
      target.providers = activeDemo.providers
      if (screen === target) render()
      return
    }
    if (!forceRefresh) {
      configCache[target.origin]?.takeIf { !it.isExpired() }?.let { cached ->
        target.providers = cached.providers
        if (screen === target) render()
        return
      }
    }
    readWork("Loading models…") { gen ->
      val configJson = apiFor(target.origin).config(session(target.origin), store::save)
      val providers = providerChoices(configJson)
      val windows = usageWindows(configJson)
      val cached = CachedConfig(providers, windows, System.currentTimeMillis())
      onUi {
        configCache[target.origin] = cached
        target.providers = providers
        if (gen == screenGen && screen === target) {
          loadingMessage = null
          render()
        }
      }
    }
  }

  private fun launch(target: Screen.NewThread, provider: ProviderChoice, model: String) {
    val project = target.project ?: return
    val activeDemo = demo
    if (target.origin == DemoEnvironment.DEMO_ORIGIN && activeDemo != null) {
      val thread = Screen.OpenThread(
        target.origin,
        ThreadRow("demo-1", target.draft.take(60), project.title, ThreadStatus.Running),
      ).apply { detail = activeDemo.detail("demo-1") }
      show(thread)
      return
    }
    val payload = target.pending ?: launchPayload(project, provider, model, target.draft).also {
      target.pending = it
    }
    mutateWork("Starting thread…") {
      val api = apiFor(target.origin)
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
      onUi {
        detailCache["${target.origin}|$id"] = detail
        thread.detail = detail
        if (screen === thread) render()
      }
    }
  }

  private fun createFolder(target: Screen.Folder) {
    if (target.origin == DemoEnvironment.DEMO_ORIGIN) {
      target.createdPath = "/Users/demo/Projects/${target.name}"
      render()
      return
    }
    mutateWork("Creating folder…") {
      val name = target.name
      try {
        val result = apiFor(target.origin).newProject(session(target.origin), store::save, name)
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
  }

  private fun backToThreads(origin: String) {
    show(Screen.Threads(origin), back = true)
    refresh(origin)
  }

  private fun older(target: Screen.OpenThread, cursor: String) = readWork("Loading earlier messages…") { gen ->
    val page = apiFor(target.origin).older(session(target.origin), target.thread.id, cursor, store::save)
    onUi {
      target.page = page
      if (gen == screenGen && screen === target) {
        loadingMessage = null
        scroll.scrollTo(0, 0)
        render()
      }
    }
  }

  private fun loadPeerLinks(origin: String) {
    if (origin == DemoEnvironment.DEMO_ORIGIN) return
    worker.execute {
      val current = store.session(origin) ?: return@execute
      val links = apiFor(origin).peerLinks(current, store::save)
      onUi {
        peerLinksCache[origin] = links
        if ((screen as? Screen.Manage)?.machine?.origin == origin) render()
      }
    }
  }

  private fun send(target: Screen.OpenThread, action: ThreadAction) {
    val activeDemo = demo
    if (target.origin == DemoEnvironment.DEMO_ORIGIN && activeDemo != null) {
      activeDemo.applyAction(target.thread.id, action)
      val includeSettled = showSettledByOrigin[activeDemo.origin] == true
      machines[activeDemo.origin] = MachineView(
        activeDemo.machine,
        activeDemo.snapshot(includeSettled = includeSettled),
        Date(),
        canOperate = true,
        canReadUsage = true,
      )
      target.detail = activeDemo.detail(target.thread.id)
      show(target, back = true)
      return
    }
    mutateWork("Sending action…") {
      val api = apiFor(target.origin)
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
        detailCache.remove("${target.origin}|${target.thread.id}")
        target.unconfirmed = null
        target.page = null
        target.detail = null
        show(target)
      }
      try {
        val detail = api.detail(session(target.origin), target.thread.id, store::save)
        onUi {
          detailCache["${target.origin}|${target.thread.id}"] = detail
          target.detail = detail
          if (screen === target) render()
        }
      } catch (_: Exception) {
        throw WatchIssue("Action accepted. Tap Refresh to load the updated thread.")
      }
    }
  }

  private fun latestAvailableUpdate(): ReleaseInfo? =
    releases?.firstOrNull()?.takeIf { AppUpdater.isUpdateAvailable(installedVersion, it.version) }

  private fun checkUpdates(silent: Boolean, force: Boolean = false) {
    if (silent && !force && System.currentTimeMillis() - lastUpdateCheckMs < UPDATE_CHECK_TTL_MS) return
    if (silent) {
      worker.execute {
        val fetched = runCatching { AppUpdater.fetchReleases() }.getOrNull() ?: return@execute
        onUi {
          releases = fetched
          lastUpdateCheckMs = System.currentTimeMillis()
          if (screen === Screen.Machines || screen === Screen.Updates) render()
        }
      }
      return
    }
    readWork("Checking releases…") { gen ->
      val fetched = AppUpdater.fetchReleases()
      onUi {
        releases = fetched
        lastUpdateCheckMs = System.currentTimeMillis()
        if (gen == screenGen && (screen === Screen.Updates || screen === Screen.Machines)) {
          loadingMessage = null
          render()
        }
      }
    }
  }

  private fun openInstallPermissionSettings() {
    val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
    try {
      startActivity(intent)
    } catch (_: ActivityNotFoundException) {
      statusError = "Enable Install unknown apps in watch Settings, or update with adb install -r."
      updateStatusSlot()
    }
  }

  private fun openPlayStoreListing() {
    val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName"))
    val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$packageName"))
    try {
      startActivity(market)
    } catch (_: ActivityNotFoundException) {
      try {
        startActivity(web)
      } catch (_: ActivityNotFoundException) {
        statusError = "Open Google Play on your watch to check for updates."
        updateStatusSlot()
      }
    }
  }

  private fun installUpdate(release: ReleaseInfo) {
    if (!DistributionConfig.SUPPORTS_SELF_UPDATE) {
      openPlayStoreListing()
      return
    }
    if (!packageManager.canRequestPackageInstalls()) {
      openInstallPermissionSettings()
      return
    }
    mutateWork("Downloading v${release.version}…") {
      val apkFile = File(cacheDir, UPDATE_APK_NAME)
      try {
        AppUpdater.downloadVerifiedApk(
          release = release,
          destination = apkFile,
          onProgress = { pct ->
            onUi {
              loadingMessage = "Downloading $pct%…"
              updateStatusSlot()
            }
          },
        )
        onUi {
          loadingMessage = "Preparing install…"
          updateStatusSlot()
        }
        val installer = packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
          setSize(apkFile.length())
          setAppPackageName(packageName)
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
          FileInputStream(apkFile).use { input ->
            session.openWrite("base.apk", 0, apkFile.length()).use { output ->
              val buf = ByteArray(16_384)
              while (true) {
                val read = input.read(buf)
                if (read == -1) break
                output.write(buf, 0, read)
              }
              session.fsync(output)
            }
          }
          val callback = Intent(ACTION_INSTALL_RESULT).setPackage(packageName)
          val pending = PendingIntent.getBroadcast(
            this,
            sessionId,
            callback,
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
          )
          session.commit(pending.intentSender)
        }
      } finally {
        apkFile.delete()
      }
    }
  }

  private fun onUi(action: () -> Unit) = runOnUiThread {
    if (!isDestroyed) action()
  }

  private fun show(next: Screen, back: Boolean = false) {
    if (overlay != null) {
      overlay = null
      overlayHost.removeAllViews()
      overlayHost.visibility = View.GONE
    }
    screenGen++
    screen = next
    if (!mutating) {
      loadingMessage = null
      statusError = null
    }
    content.animate().cancel()
    scroll.scrollTo(0, 0)
    render()
    scroll.requestFocus()
    content.alpha = 0f
    content.translationY = dp(if (back) -8 else 8).toFloat()
    content.animate()
      .alpha(1f)
      .translationY(0f)
      .setDuration(150L)
      .setInterpolator(transitionInterpolator)
      .start()
  }

  private fun showOverlay(next: Overlay) {
    overlay = next
    syncBackCallback()
    renderOverlay()
  }

  private fun dismissOverlay() {
    if (overlay == null) return
    overlay = null
    overlayHost.removeAllViews()
    overlayHost.visibility = View.GONE
    syncBackCallback()
    scroll.requestFocus()
  }

  private fun render() {
    syncBackCallback()
    content.removeAllViews()
    statusSlot = null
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
      Screen.Updates -> renderUpdates()
    }
    if (overlay != null) renderOverlay()
  }

  private fun renderMachines() {
    brandHeader()
    statusBanner()
    if (machines.isEmpty() && loadingMessage == null && statusError == null) {
      note("Pair a T3 Code machine to control your live coding agents from your wrist.", center = true)
    }
    if (machines.isNotEmpty()) {
      sectionHeader("Environments")
      val list = groupedContainer()
      var index = 0
      for (machine in machines.values) {
        if (index++ > 0) list.addView(hairlineDivider(marginStartDp = 12))
        val dotColor: Int
        val summary: String
        val summaryColor: Int
        val issue = machine.issue
        val snap = machine.snapshot
        when {
          issue != null -> {
            val danger = issue.needsPairing
            dotColor = if (danger) T3Theme.DANGER_FG else T3Theme.WARNING_FG
            summary = issue.message.orEmpty()
            summaryColor = dotColor
          }
          snap != null -> {
            val attention = snap.attention
            summary = when (attention) {
              0 -> if (snap.threads.isEmpty()) "No recent threads" else "All clear"
              1 -> "1 needs attention"
              else -> "$attention need attention"
            }
            dotColor = if (attention > 0) T3Theme.WARNING_FG else T3Theme.STATUS_CONNECTED
            summaryColor = if (attention > 0) T3Theme.WARNING_FG else T3Theme.FOREGROUND_MUTED
          }
          else -> {
            dotColor = T3Theme.FOREGROUND_TERTIARY
            summary = "Tap to view threads"
            summaryColor = T3Theme.FOREGROUND_MUTED
          }
        }
        list.addView(
          groupedRow(
            title = machine.machine.label,
            subtitle = summary,
            subtitleColor = summaryColor,
            leading = statusDot(dotColor, halo = true),
            showChevron = true,
          ) { show(Screen.Threads(machine.machine.origin)) },
          LinearLayout.LayoutParams(-1, -2),
        )
      }
      add(list, 6)
      action("Refresh", ButtonTone.Secondary, iconRes = R.drawable.ic_refresh) { refresh() }
    }
    action(
      if (machines.isEmpty()) "Add machine" else "Link another machine",
      if (machines.isEmpty()) ButtonTone.Primary else ButtonTone.Secondary,
      iconRes = if (machines.isEmpty()) null else R.drawable.ic_link,
    ) { show(Screen.Add()) }
    if (!hasRealMachines() && machines.isEmpty()) {
      action("Try demo", ButtonTone.Secondary) { startDemo() }
    }

    val available = latestAvailableUpdate()
    if (available != null) {
      action("Update to v${available.version}", ButtonTone.Primary, top = 8) {
        show(Screen.Updates)
      }
    }
    val aboutGroup = groupedContainer()
    aboutGroup.addView(
      groupedRow(
        title = "Tick v$installedVersion",
        subtitle = if (available != null) "v${available.version} available" else "Updates & release notes",
        subtitleColor = if (available != null) T3Theme.STATUS_WORKING else T3Theme.FOREGROUND_MUTED,
        leading = statusDot(
          if (available != null) T3Theme.STATUS_WORKING else T3Theme.FOREGROUND_TERTIARY,
          halo = available != null,
          dotDp = 6,
        ),
        showChevron = true,
      ) {
        show(Screen.Updates)
        if (releases == null) checkUpdates(silent = false)
      },
      LinearLayout.LayoutParams(-1, -2),
    )
    add(aboutGroup, 10)
  }

  private fun renderUpdates() {
    backPill("Machines") { show(Screen.Machines, back = true) }
    heading("Tick")
    val buildSuffix = if (installedBuild > 0L) " (build $installedBuild)" else ""
    note("For T3 Code · v$installedVersion$buildSuffix", center = true, color = T3Theme.FOREGROUND_TERTIARY)
    statusBanner()

    val fetched = releases
    val latest = fetched?.firstOrNull()
    if (latest != null && AppUpdater.isUpdateAvailable(installedVersion, latest.version)) {
      val sizeText = AppUpdater.formatBytes(latest.apkSizeBytes)
      val meta = if (sizeText.isNotEmpty() && DistributionConfig.SUPPORTS_SELF_UPDATE) {
        "v${latest.version} · $sizeText"
      } else {
        "v${latest.version}"
      }
      val card = borderedCard().apply {
        addView(
          text("UPDATE AVAILABLE", 10, T3Theme.STATUS_WORKING, fontBold).apply {
            letterSpacing = 0.08f
          },
        )
        addView(
          text(meta, 14, T3Theme.FOREGROUND, fontBold).apply {
            setPadding(0, dp(3), 0, dp(6))
          },
        )
        if (!DistributionConfig.SUPPORTS_SELF_UPDATE) {
          addView(
            pillButton("Open Google Play", ButtonTone.Primary) { openPlayStoreListing() },
            LinearLayout.LayoutParams(-1, -2),
          )
        } else if (latest.apkUrl != null) {
          val canInstall = packageManager.canRequestPackageInstalls()
          if (!canInstall) {
            addView(
              text(
                "Allow app installs for Tick once, then return here to install.",
                11,
                T3Theme.FOREGROUND_MUTED,
                fontRegular,
              ).apply { setPadding(0, 0, 0, dp(8)) },
            )
            addView(
              pillButton("Allow app installs", ButtonTone.Primary) { openInstallPermissionSettings() },
              LinearLayout.LayoutParams(-1, -2),
            )
          } else {
            addView(
              pillButton("Download & install", ButtonTone.Primary) { installUpdate(latest) },
              LinearLayout.LayoutParams(-1, -2),
            )
          }
        }
      }
      add(card, 8)
    } else if (latest != null) {
      val card = borderedCard().apply {
        addView(
          text("UP TO DATE", 10, T3Theme.STATUS_DONE, fontBold).apply {
            letterSpacing = 0.08f
          },
        )
        addView(
          text("Latest release v${latest.version}", 13, T3Theme.FOREGROUND, fontMedium).apply {
            setPadding(0, dp(3), 0, 0)
          },
        )
      }
      add(card, 8)
    }

    action("Check for updates", ButtonTone.Secondary, iconRes = R.drawable.ic_refresh, top = 8) {
      checkUpdates(silent = false, force = true)
    }
    if (!hasRealMachines()) {
      if (demo == null) {
        action("Try demo mode", ButtonTone.Secondary, top = 6) { startDemo() }
      } else {
        action("Exit demo mode", ButtonTone.Secondary, top = 6) { exitDemo() }
      }
    }

    sectionHeader("Release notes")
    val notesList = fetched?.take(3)
    if (notesList.isNullOrEmpty()) {
      renderReleaseNotesCard(
        version = "v$installedVersion",
        subtitle = "Installed release",
        notes = AppUpdater.BUILT_IN_NOTES,
      )
    } else {
      for (release in notesList) {
        val isCurrent = AppUpdater.compareVersions(release.version, installedVersion) == 0
        val meta = when {
          isCurrent && release.publishedDate != null -> "Installed · ${release.publishedDate}"
          isCurrent -> "Installed"
          release.publishedDate != null -> release.publishedDate
          else -> null
        }
        renderReleaseNotesCard(
          version = "v${release.version}",
          subtitle = meta,
          notes = release.notes.ifBlank { if (isCurrent) AppUpdater.BUILT_IN_NOTES else "No release notes." },
        )
      }
    }
  }

  private fun renderReleaseNotesCard(version: String, subtitle: String?, notes: String) {
    val card = borderedCard().apply {
      val top = LinearLayout(this@WatchActivity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
      }
      top.addView(
        text(version, 13, T3Theme.FOREGROUND, fontBold),
        LinearLayout.LayoutParams(0, -2, 1f),
      )
      if (!subtitle.isNullOrBlank()) {
        top.addView(text(subtitle, 10, T3Theme.FOREGROUND_TERTIARY, fontMedium))
      }
      addView(top)

      val entries = AppUpdater.formatReleaseNotes(notes)
      if (entries.isEmpty()) {
        addView(
          text("No release notes provided.", 12, T3Theme.FOREGROUND_MUTED, fontRegular).apply {
            setPadding(0, dp(4), 0, 0)
          },
        )
      } else {
        for (entry in entries) {
          val rowView = if (entry.isHeading) {
            text(entry.text, 10, T3Theme.FOREGROUND_MUTED, fontBold).apply {
              letterSpacing = 0.06f
              setPadding(0, dp(7), 0, 0)
            }
          } else {
            markdownText(entry.text, 12, T3Theme.FOREGROUND, fontRegular).apply {
              setPadding(0, dp(4), 0, 0)
            }
          }
          addView(rowView)
        }
      }
    }
    add(card, 6)
  }

  private fun renderThreads(machine: MachineView) {
    val origin = machine.machine.origin
    val showingSettled = showSettledByOrigin[origin] == true
    topBarWithMenu("Machines", onBack = { show(Screen.Machines, back = true) }) {
      showOverlay(Overlay.ThreadsMenu(origin))
    }
    val dotColor = when {
      machine.issue?.needsPairing == true -> T3Theme.DANGER_FG
      machine.issue != null -> T3Theme.WARNING_FG
      machine.snapshot != null -> T3Theme.STATUS_CONNECTED
      else -> T3Theme.FOREGROUND_TERTIARY
    }
    machineHeading(machine.machine.label, dotColor)
    machine.checkedAt?.let { checkedAt ->
      val time = timeFormat.format(checkedAt)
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
      val attentionRows = ArrayList<ThreadRow>()
      val workingRows = ArrayList<ThreadRow>()
      val recentRows = ArrayList<ThreadRow>()
      val settledRows = ArrayList<ThreadRow>()
      for (thread in snapshot.threads) {
        if (thread.settled) {
          if (showingSettled) settledRows.add(thread)
          continue
        }
        when (thread.status.priority) {
          0 -> attentionRows.add(thread)
          1 -> workingRows.add(thread)
          else -> recentRows.add(thread)
        }
      }
      val hasAny = attentionRows.isNotEmpty() || workingRows.isNotEmpty() ||
        recentRows.isNotEmpty() || settledRows.isNotEmpty()
      if (!hasAny) {
        note(
          if (showingSettled) "No threads found." else "No active threads. Open ☰ to view settled.",
          center = true,
          top = 10,
        )
      } else {
        renderThreadSection("Needs attention", origin, attentionRows)
        renderThreadSection("Working", origin, workingRows)
        renderThreadSection("Recent", origin, recentRows)
        if (showingSettled) {
          renderThreadSection("Settled", origin, settledRows)
        }
      }
      if (snapshot.total > snapshot.threads.size) {
        note("Showing ${snapshot.threads.size} of ${snapshot.total} threads.", center = true, top = 8)
      }
    }

    action("Manage machine", ButtonTone.Secondary, iconRes = R.drawable.ic_t3_settings, top = 10) {
      show(Screen.Manage(machine.machine))
      loadPeerLinks(origin)
    }
  }

  private fun renderThreadSection(title: String, origin: String, rows: List<ThreadRow>) {
    if (rows.isEmpty()) return
    sectionHeader(title)
    val group = groupedContainer()
    for (i in rows.indices) {
      if (i > 0) group.addView(hairlineDivider(marginStartDp = 12))
      val thread = rows[i]
      group.addView(
        threadRowView(thread) {
          val target = Screen.OpenThread(origin, thread)
          show(target)
          openThread(target)
        },
        LinearLayout.LayoutParams(-1, -2),
      )
    }
    add(group, 6)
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
    backPill("Threads") { show(Screen.Threads(machine.origin), back = true) }
    heading(machine.label)
    val isDemo = machine.origin == DemoEnvironment.DEMO_ORIGIN
    note(
      if (isDemo) "Offline demo environment" else machine.origin,
      center = true,
      color = T3Theme.FOREGROUND_TERTIARY,
    )
    statusBanner()
    val view = machines[machine.origin]
    val group = groupedContainer()
    var hasRow = false
    if (view?.canOperate == false) {
      group.addView(
        groupedRow("Pair for actions", "Enable replies, settle & transfer", showChevron = true) {
          show(Screen.Add(machine.origin, wantActions = true))
        },
        LinearLayout.LayoutParams(-1, -2),
      )
      hasRow = true
    }
    if (view?.canOperate == true) {
      if (hasRow) group.addView(hairlineDivider(marginStartDp = 12))
      group.addView(
        groupedRow("New project folder", "Initialize a T3 Git workspace", showChevron = true) {
          show(Screen.Folder(machine.origin))
        },
        LinearLayout.LayoutParams(-1, -2),
      )
      hasRow = true
    }
    if (hasRow) group.addView(hairlineDivider(marginStartDp = 12))
    group.addView(
      groupedRow("Link another machine", "Pair another T3 server for handoff", showChevron = true) {
        show(Screen.Add())
      },
      LinearLayout.LayoutParams(-1, -2),
    )
    add(group, 10)

    val otherMachines = machines.values.filter {
      it.machine.origin != machine.origin && it.machine.origin != DemoEnvironment.DEMO_ORIGIN
    }
    val serverPeers = peerLinksCache[machine.origin].orEmpty()
    if (otherMachines.isNotEmpty() || serverPeers.isNotEmpty()) {
      sectionHeader("Linked machines")
      val peerGroup = groupedContainer()
      var count = 0
      for (other in otherMachines) {
        if (count++ > 0) peerGroup.addView(hairlineDivider(marginStartDp = 12))
        peerGroup.addView(
          groupedRow(
            title = other.machine.label,
            subtitle = if (other.canOperate) "Paired · ready for transfer" else "Paired · read-only",
            leading = statusDot(
              if (other.canOperate) T3Theme.STATUS_CONNECTED else T3Theme.WARNING_FG,
              halo = false,
              dotDp = 6,
            ),
            showChevron = true,
          ) { show(Screen.Threads(other.machine.origin)) },
          LinearLayout.LayoutParams(-1, -2),
        )
      }
      for (peer in serverPeers) {
        val alreadyPaired = otherMachines.any { it.machine.label.equals(peer.label, ignoreCase = true) }
        if (alreadyPaired) continue
        if (count++ > 0) peerGroup.addView(hairlineDivider(marginStartDp = 12))
        val dotColor = if (peer.status == "reachable") T3Theme.STATUS_CONNECTED else T3Theme.WARNING_FG
        peerGroup.addView(
          groupedRow(
            title = peer.label,
            subtitle = "Server peer · ${peer.status}",
            leading = statusDot(dotColor, halo = false, dotDp = 6),
            showChevron = peer.url != null,
          ) {
            if (peer.url != null) show(Screen.Add(origin = peer.url, wantActions = true))
          },
          LinearLayout.LayoutParams(-1, -2),
        )
      }
      if (count > 0) add(peerGroup, 6)
    }
    action(if (isDemo) "Exit demo" else "Remove machine", ButtonTone.Danger, top = 10) { forget(machine) }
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
          currencyFormat.format(totals.estimatedUsd),
          20,
          T3Theme.FOREGROUND,
          fontBold,
          tabular = true,
        ),
      )
      card.addView(
        text(
          "${integerFormat.format(totals.tokens)} tokens",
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
      sectionHeader(if (windows.size > 1) "Subscriptions (${windows.size})" else "Subscriptions")
      if (windows.isEmpty()) {
        note("No subscription limits reported.", center = true)
      } else {
        val card = groupedContainer()
        for (i in windows.indices) {
          if (i > 0) card.addView(hairlineDivider(marginStartDp = 12))
          card.addView(usageWindowRow(windows[i]), LinearLayout.LayoutParams(-1, -2))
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
      readUsage(target, forceRefresh = true)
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

      if (!window.account.isNullOrBlank()) {
        addView(
          text(window.account, 10, T3Theme.FOREGROUND_MUTED, fontRegular).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(1), 0, 0)
          },
        )
      }

      val track = LinearLayout(this@WatchActivity).apply {
        orientation = LinearLayout.HORIZONTAL
        background = rounded(T3Theme.CARD, 4, strokeColor = T3Theme.BORDER)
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
          addView(
            text("Resets ${resetFormatter.format(instant)}", 11, T3Theme.FOREGROUND_TERTIARY, fontRegular).apply {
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
        for (i in target.projects.indices) {
          if (i > 0) list.addView(hairlineDivider(marginStartDp = 12))
          val item = target.projects[i]
          list.addView(
            groupedRow(item.title, showChevron = true) {
              target.project = item
              val preferred = item.defaultModel
              val configuredModel = preferred?.textOrNull("model")
              val configuredProvider = preferred?.textOrNull("instanceId") ?: preferred?.textOrNull("provider")
              target.provider = target.providers?.firstOrNull {
                it.instanceId == configuredProvider && configuredModel in it.models
              }
              target.model = configuredModel.takeIf { target.provider != null }
              show(target)
            },
          )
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
        if (providers.isNullOrEmpty() && loadingMessage == null) {
          noticeCard("No available models that support approval-required mode.")
          action("Reload models", ButtonTone.Secondary, iconRes = R.drawable.ic_refresh) {
            readProviders(target, forceRefresh = true)
          }
        } else if (!providers.isNullOrEmpty()) {
          sectionHeader("Provider")
          val list = groupedContainer()
          for (i in providers.indices) {
            if (i > 0) list.addView(hairlineDivider(marginStartDp = 12))
            val item = providers[i]
            list.addView(
              groupedRow(item.label, showChevron = true) {
                target.provider = item
                show(target)
              },
            )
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
        for (i in provider.models.indices) {
          if (i > 0) list.addView(hairlineDivider(marginStartDp = 12))
          val slug = provider.models[i]
          list.addView(
            groupedRow(slug, showChevron = true) {
              target.model = slug
              show(target)
            },
          )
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
        draft.isEnabled = !pending && !mutating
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
    topBarWithMenu("Threads", onBack = { backToThreads(target.origin) }) {
      showOverlay(Overlay.ThreadMenu(target))
    }
    val detail = target.detail
    heading(detail?.title ?: target.thread.title)
    if (detail?.settled == true || (detail == null && target.thread.settled)) {
      val badgeWrap = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
      }
      badgeWrap.addView(
        TextView(this).apply {
          text = "SETTLED"
          textSize = 9f
          typeface = fontBold
          letterSpacing = 0.08f
          setTextColor(T3Theme.STATUS_DONE)
          background = rounded(T3Theme.CARD, 10, strokeColor = T3Theme.BORDER)
          setPadding(dp(7), dp(2), dp(7), dp(2))
        },
      )
      add(badgeWrap, 4)
    }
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
    for (i in page.rows.size - 1 downTo 0) {
      renderMessageRow(page.rows[i])
    }
    page.olderCursor?.let { cursor ->
      action("Earlier messages", ButtonTone.Secondary, top = 10) { older(target, cursor) }
    }
  }

  private fun renderMessageRow(row: ConversationRow) {
    val clipped = if (row.text.length > 12000) row.text.substring(0, 12000) else row.text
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
        bubble.addView(markdownText(clipped, 13, T3Theme.FOREGROUND, fontRegular))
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
            markdownText(clipped, 13, T3Theme.FOREGROUND, fontRegular).apply {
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
            markdownText(clipped, 13, T3Theme.FOREGROUND, fontRegular).apply {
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
            markdownText(clipped, 13, T3Theme.FOREGROUND, fontRegular).apply {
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
        if (detail.settled) "Unsettle (Reopen)" else "Settle (Mark done)",
        ButtonTone.Secondary,
        iconRes = R.drawable.ic_check_circle,
      ) {
        val id = target.thread.id
        val command = if (detail.settled) ThreadAction.reopen(id)
        else ThreadAction.settle(id, detail.latestRunId)
        send(target, command)
      }
    }
    if (target.origin != DemoEnvironment.DEMO_ORIGIN) {
      action("Transfer to machine", ButtonTone.Secondary, iconRes = R.drawable.ic_transfer) {
        showOverlay(Overlay.Transfer(target))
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
    val tone = if (confirm.action.label == "Decline" || confirm.action.label == "Stop run") {
      ButtonTone.Danger
    } else {
      ButtonTone.Primary
    }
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
        setImageResource(R.drawable.ic_tick_mark)
      },
      LinearLayout.LayoutParams(dp(19), dp(19)),
    )
    row.addView(
      text("Tick", 15, T3Theme.FOREGROUND, fontBold).apply {
        setPadding(dp(5), 0, 0, 0)
      },
    )
    val badge = TextView(this).apply {
      text = "FOR T3"
      textSize = 9f
      typeface = fontBold
      letterSpacing = 0.08f
      setTextColor(T3Theme.FOREGROUND_MUTED)
      background = rounded(T3Theme.CARD, 10, strokeColor = T3Theme.BORDER)
      setPadding(dp(6), dp(2), dp(6), dp(2))
    }
    row.addView(badge, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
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
    container.addView(buildBackPillView(label, onClick), LinearLayout.LayoutParams(-2, -2))
    add(container, 0)
  }

  private fun topBarWithMenu(backLabel: String, onBack: () -> Unit, onMenu: () -> Unit) {
    val container = LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER
    }
    container.addView(buildBackPillView(backLabel, onBack), LinearLayout.LayoutParams(-2, -2))
    val menuButton = LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER
      background = rounded(T3Theme.CARD, 16, strokeColor = T3Theme.BORDER)
      foreground = RippleDrawable(rippleTint, null, rounded(Color.WHITE, 16))
      setPadding(dp(9), dp(5), dp(9), dp(5))
      minimumHeight = dp(32)
      minimumWidth = dp(36)
      isEnabled = !mutating
      alpha = if (mutating) 0.5f else 1f
      contentDescription = "Menu"
      attachPressFeedback(this)
      setOnClickListener { if (!mutating) onMenu() }
      addView(
        ImageView(this@WatchActivity).apply {
          setImageResource(R.drawable.ic_menu)
          imageTintList = ColorStateList.valueOf(T3Theme.FOREGROUND)
        },
        LinearLayout.LayoutParams(dp(16), dp(16)),
      )
    }
    container.addView(
      menuButton,
      LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) },
    )
    add(container, 0)
  }

  private fun buildBackPillView(label: String, onClick: () -> Unit): View = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    background = rounded(T3Theme.CARD, 16, strokeColor = T3Theme.BORDER)
    foreground = RippleDrawable(rippleTint, null, rounded(Color.WHITE, 16))
    setPadding(dp(8), dp(5), dp(11), dp(5))
    minimumHeight = dp(32)
    isEnabled = !mutating
    alpha = if (mutating) 0.5f else 1f
    attachPressFeedback(this)
    setOnClickListener { if (!mutating) onClick() }
    addView(
      ImageView(this@WatchActivity).apply {
        setImageResource(R.drawable.ic_arrow_back)
        imageTintList = mutedTint
      },
      LinearLayout.LayoutParams(dp(14), dp(14)),
    )
    addView(
      text(label, 12, T3Theme.FOREGROUND_MUTED, fontMedium).apply {
        setPadding(dp(3), 0, 0, 0)
      },
    )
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
    foreground = RippleDrawable(rippleTint, null, rounded(Color.WHITE, 0))
    isEnabled = !mutating
    alpha = if (mutating) 0.55f else 1f
    contentDescription = if (subtitle != null) "$title, $subtitle" else title
    setOnClickListener { if (!mutating) onClick() }

    if (leading != null) {
      val existing = leading.layoutParams
      val lp = LinearLayout.LayoutParams(
        existing?.width ?: -2,
        existing?.height ?: -2,
      ).apply { marginEnd = dp(8) }
      addView(leading, lp)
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
          imageTintList = chevronTint
        },
        LinearLayout.LayoutParams(dp(15), dp(15)).apply { marginStart = dp(4) },
      )
    }
  }

  private fun threadRowView(thread: ThreadRow, open: () -> Unit): View {
    val statusTone = if (thread.settled) T3Theme.STATUS_DONE else T3Theme.statusColor(thread.status)
    val statusLabel = if (thread.settled) "Settled" else thread.status.label
    return LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      minimumHeight = dp(50)
      setPadding(dp(12), dp(8), dp(10), dp(9))
      foreground = RippleDrawable(rippleTint, null, rounded(Color.WHITE, 0))
      isEnabled = !mutating
      alpha = if (mutating) 0.55f else if (thread.settled) 0.82f else 1f
      contentDescription = if (thread.project != null) {
        "${thread.title}, $statusLabel, ${thread.project}"
      } else {
        "${thread.title}, $statusLabel"
      }
      attachPressFeedback(this)
      setOnClickListener { if (!mutating) open() }

      val col = LinearLayout(this@WatchActivity).apply {
        orientation = LinearLayout.VERTICAL
        val statusRow = LinearLayout(this@WatchActivity).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
          addView(statusDot(statusTone, halo = !thread.settled && thread.status.priority <= 1, dotDp = 6))
          addView(
            text(statusLabel, 11, statusTone, fontBold).apply {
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
          imageTintList = chevronTint
        },
        LinearLayout.LayoutParams(dp(15), dp(15)).apply { marginStart = dp(4) },
      )
    }
  }

  private fun statusDot(color: Int, halo: Boolean, dotDp: Int = 8): View {
    val boxDp = if (halo) dotDp + 6 else dotDp
    val px = dp(boxDp)
    return DotView(this, px).apply {
      layoutParams = LinearLayout.LayoutParams(px, px)
      background = DotDrawable(color, halo, dp(dotDp) * 0.5f, dp(dotDp + 4) * 0.5f, px)
    }
  }

  private fun hairlineDivider(marginStartDp: Int = 0): View = View(this).apply {
    setBackgroundColor(T3Theme.SEPARATOR)
    layoutParams = LinearLayout.LayoutParams(-1, dp(1)).apply {
      marginStart = dp(marginStartDp)
    }
  }

  private fun statusBanner() {
    val slot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    statusSlot = slot
    add(slot, 0)
    updateStatusSlot()
  }

  private fun updateStatusSlot() {
    val slot = statusSlot ?: return
    slot.removeAllViews()
    val loading = loadingMessage
    val err = statusError
    when {
      loading != null -> {
        val row = LinearLayout(this).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER
          alpha = 0f
        }
        val dot = statusDot(T3Theme.STATUS_CONNECTED, halo = true, dotDp = 5)
        val pulse = ObjectAnimator.ofFloat(dot, View.ALPHA, 1f, 0.3f).apply {
          duration = 650L
          repeatMode = ValueAnimator.REVERSE
          repeatCount = ValueAnimator.INFINITE
        }
        dot.addOnAttachStateChangeListener(
          object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
              pulse.start()
            }

            override fun onViewDetachedFromWindow(v: View) {
              pulse.cancel()
            }
          },
        )
        row.addView(dot)
        row.addView(
          text(loading, 12, T3Theme.FOREGROUND_MUTED, fontRegular).apply {
            setPadding(dp(5), 0, 0, 0)
          },
        )
        slot.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
        row.animate().alpha(1f).setDuration(120L).start()
      }
      err != null -> {
        val card = buildNoticeCard(err, danger = false).apply { alpha = 0f }
        slot.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        card.animate().alpha(1f).setDuration(140L).start()
      }
    }
  }

  private fun attachPressFeedback(view: View) {
    view.setOnTouchListener { v, event ->
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> if (v.isEnabled) {
          v.animate().cancel()
          v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(65L).setInterpolator(transitionInterpolator).start()
        }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
          v.animate().cancel()
          v.animate().scaleX(1f).scaleY(1f).setDuration(120L).setInterpolator(pressReleaseInterpolator).start()
        }
      }
      false
    }
  }

  private fun noticeCard(message: String, danger: Boolean = false) {
    add(buildNoticeCard(message, danger), 6)
  }

  private fun buildNoticeCard(message: String, danger: Boolean): LinearLayout = LinearLayout(this).apply {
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

  private fun markdownText(
    value: String,
    size: Int,
    color: Int,
    face: Typeface,
  ): TextView = TextView(this).apply {
    text = formatMarkdown(value, T3Theme.CARD)
    textSize = size.toFloat()
    setTextColor(color)
    typeface = face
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
    val bgColor: Int
    val fgColor: Int
    val borderColor: Int?
    when (tone) {
      ButtonTone.Primary -> {
        bgColor = T3Theme.PRIMARY
        fgColor = T3Theme.PRIMARY_FG
        borderColor = null
      }
      ButtonTone.Secondary -> {
        bgColor = T3Theme.GROUPED_CARD
        fgColor = T3Theme.FOREGROUND
        borderColor = T3Theme.BORDER
      }
      ButtonTone.Danger -> {
        bgColor = T3Theme.DANGER_BG
        fgColor = T3Theme.DANGER_FG
        borderColor = T3Theme.DANGER_BORDER
      }
    }
    return LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER
      minimumHeight = dp(44)
      setPadding(dp(12), dp(8), dp(12), dp(8))
      background = rounded(bgColor, 22, strokeColor = borderColor)
      foreground = RippleDrawable(rippleTint, null, rounded(Color.WHITE, 22))
      isEnabled = !mutating
      alpha = if (mutating) 0.5f else 1f
      contentDescription = value
      attachPressFeedback(this)
      setOnClickListener { if (!mutating) onClick() }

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
      background = rounded(T3Theme.CARD, 14, strokeColor = T3Theme.INPUT_BORDER)
      setPadding(dp(11), dp(9), dp(11), dp(9))
      setOnFocusChangeListener { view, hasFocus ->
        view.background = rounded(
          T3Theme.CARD,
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
    buttonTintList = checkBoxTint
    setPadding(dp(6), dp(10), dp(10), dp(10))
    minimumHeight = dp(44)
    isChecked = checked
    isEnabled = !mutating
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

  private fun dp(value: Int) = (value * density + 0.5f).toInt()

  private fun renderOverlay() {
    val active = overlay
    overlayHost.removeAllViews()
    if (active == null) {
      overlayHost.visibility = View.GONE
      return
    }
    overlayHost.visibility = View.VISIBLE
    val round = resources.configuration.isScreenRound
    val side = if (round) (resources.displayMetrics.widthPixels * 0.09f).toInt() else dp(10)
    val sheet = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      background = rounded(T3Theme.CARD, 20, strokeColor = T3Theme.INPUT_BORDER)
      setPadding(dp(12), dp(12), dp(12), dp(12))
      isClickable = true
    }

    when (active) {
      is Overlay.ThreadsMenu -> populateThreadsMenuOverlay(sheet, active)
      is Overlay.ThreadMenu -> populateThreadMenuOverlay(sheet, active)
      is Overlay.Transfer -> populateTransferOverlay(sheet, active)
    }

    val wrap = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER
      setPadding(side, dp(if (round) 24 else 12), side, dp(if (round) 36 else 16))
      addView(sheet, LinearLayout.LayoutParams(-1, -2))
    }
    val modalScroll = ScrollView(this).apply {
      isFillViewport = true
      isFocusable = true
      isFocusableInTouchMode = true
      isVerticalScrollBarEnabled = true
      setOnGenericMotionListener { view, event ->
        if (event.action == MotionEvent.ACTION_SCROLL &&
          event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)
        ) {
          val delta = (-event.getAxisValue(MotionEvent.AXIS_SCROLL) * rotaryFactor).toInt()
          (view as ScrollView).smoothScrollBy(0, delta)
          true
        } else {
          false
        }
      }
      addView(wrap)
    }
    overlayHost.addView(modalScroll, FrameLayout.LayoutParams(-1, -1))
    modalScroll.requestFocus()
    sheet.alpha = 0f
    sheet.scaleX = 0.96f
    sheet.scaleY = 0.96f
    sheet.animate()
      .alpha(1f)
      .scaleX(1f)
      .scaleY(1f)
      .setDuration(130L)
      .setInterpolator(transitionInterpolator)
      .start()
  }

  private fun populateThreadsMenuOverlay(sheet: LinearLayout, menu: Overlay.ThreadsMenu) {
    val machine = machines[menu.origin] ?: run {
      dismissOverlay()
      return
    }
    val showingSettled = showSettledByOrigin[menu.origin] == true
    sheet.addView(
      text("Menu", 15, T3Theme.FOREGROUND, fontBold).apply { gravity = Gravity.CENTER },
      LinearLayout.LayoutParams(-1, -2),
    )
    sheet.addView(
      text(machine.machine.label, 11, T3Theme.FOREGROUND_MUTED, fontRegular).apply {
        gravity = Gravity.CENTER
        setPadding(0, dp(2), 0, dp(8))
      },
      LinearLayout.LayoutParams(-1, -2),
    )
    val group = groupedContainer()
    group.addView(
      groupedRow(
        title = if (showingSettled) "Hide settled threads" else "Show settled threads",
        subtitle = if (showingSettled) "Showing active & settled" else "Include completed/settled",
        leading = menuIcon(R.drawable.ic_check_circle, if (showingSettled) T3Theme.STATUS_DONE else T3Theme.FOREGROUND_MUTED),
        showChevron = true,
      ) {
        showSettledByOrigin[menu.origin] = !showingSettled
        dismissOverlay()
        refresh(menu.origin)
      },
      LinearLayout.LayoutParams(-1, -2),
    )
    group.addView(hairlineDivider(marginStartDp = 12))
    group.addView(
      groupedRow(
        title = "New thread",
        subtitle = "Start a task on ${machine.machine.label}",
        leading = menuIcon(R.drawable.ic_t3_new_thread, T3Theme.FOREGROUND),
        showChevron = true,
      ) {
        dismissOverlay()
        if (!machine.canOperate) {
          show(Screen.Add(menu.origin, wantActions = true))
        } else {
          val target = Screen.NewThread(menu.origin, machine.snapshot?.projects.orEmpty())
          show(target)
          if (target.projects.isNotEmpty()) readProviders(target)
        }
      },
      LinearLayout.LayoutParams(-1, -2),
    )
    group.addView(hairlineDivider(marginStartDp = 12))
    group.addView(
      groupedRow(
        title = "Usage & subscriptions",
        subtitle = "View all limits & spend",
        leading = menuIcon(R.drawable.ic_t3_usage, T3Theme.FOREGROUND),
        showChevron = true,
      ) {
        dismissOverlay()
        val target = Screen.Usage(menu.origin)
        show(target)
        readUsage(target)
      },
      LinearLayout.LayoutParams(-1, -2),
    )
    group.addView(hairlineDivider(marginStartDp = 12))
    group.addView(
      groupedRow(
        title = "Link another machine",
        subtitle = "Pair another T3 server",
        leading = menuIcon(R.drawable.ic_link, T3Theme.FOREGROUND),
        showChevron = true,
      ) {
        dismissOverlay()
        show(Screen.Add())
      },
      LinearLayout.LayoutParams(-1, -2),
    )
    group.addView(hairlineDivider(marginStartDp = 12))
    group.addView(
      groupedRow(
        title = "Manage machine",
        subtitle = "Projects, links & access",
        leading = menuIcon(R.drawable.ic_t3_settings, T3Theme.FOREGROUND_MUTED),
        showChevron = true,
      ) {
        dismissOverlay()
        show(Screen.Manage(machine.machine))
        loadPeerLinks(menu.origin)
      },
      LinearLayout.LayoutParams(-1, -2),
    )
    sheet.addView(group, LinearLayout.LayoutParams(-1, -2))
    sheet.addView(
      pillButton("Close", ButtonTone.Secondary) { dismissOverlay() },
      LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) },
    )
  }

  private fun populateThreadMenuOverlay(sheet: LinearLayout, menu: Overlay.ThreadMenu) {
    val target = menu.target
    val detail = target.detail
    val isSettled = detail?.settled ?: target.thread.settled
    val canOperate = detail?.canOperate ?: (machines[target.origin]?.canOperate == true)
    val activeRunId = detail?.activeRunId

    sheet.addView(
      text("Thread menu", 15, T3Theme.FOREGROUND, fontBold).apply { gravity = Gravity.CENTER },
      LinearLayout.LayoutParams(-1, -2),
    )
    sheet.addView(
      text(detail?.title ?: target.thread.title, 11, T3Theme.FOREGROUND_MUTED, fontRegular).apply {
        gravity = Gravity.CENTER
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setPadding(0, dp(2), 0, dp(8))
      },
      LinearLayout.LayoutParams(-1, -2),
    )

    val group = groupedContainer()
    var rows = 0
    if (detail != null && !detail.archived) {
      if (canOperate && activeRunId == null && !detail.hasPendingRequests) {
        group.addView(
          groupedRow(
            title = if (isSettled) "Unsettle (Reopen)" else "Settle (Mark done)",
            subtitle = if (isSettled) "Move back to active list" else "Mark thread complete",
            leading = menuIcon(R.drawable.ic_check_circle, if (isSettled) T3Theme.STATUS_WORKING else T3Theme.STATUS_DONE),
            showChevron = true,
          ) {
            dismissOverlay()
            val id = target.thread.id
            val command = if (isSettled) ThreadAction.reopen(id) else ThreadAction.settle(id, detail.latestRunId)
            send(target, command)
          },
          LinearLayout.LayoutParams(-1, -2),
        )
        rows++
      } else if (!canOperate) {
        group.addView(
          groupedRow(
            title = "Pair for actions",
            subtitle = "Enable settle, reply & stop",
            leading = menuIcon(R.drawable.ic_check_circle, T3Theme.WARNING_FG),
            showChevron = true,
          ) {
            dismissOverlay()
            show(Screen.Add(target.origin, wantActions = true))
          },
          LinearLayout.LayoutParams(-1, -2),
        )
        rows++
      }
      if (activeRunId != null && canOperate) {
        if (rows > 0) group.addView(hairlineDivider(marginStartDp = 12))
        group.addView(
          groupedRow(
            title = "Stop run",
            subtitle = "Interrupt active agent turn",
            subtitleColor = T3Theme.DANGER_FG,
            leading = statusDot(T3Theme.DANGER_FG, halo = false, dotDp = 7),
            showChevron = true,
          ) {
            dismissOverlay()
            show(
              Screen.ConfirmAction(
                target,
                ThreadAction.stop(target.thread.id, activeRunId),
                "Interrupt this run and pause its queue.",
              ),
            )
          },
          LinearLayout.LayoutParams(-1, -2),
        )
        rows++
      }
      if (canOperate) {
        if (rows > 0) group.addView(hairlineDivider(marginStartDp = 12))
        group.addView(
          groupedRow(
            title = "Reply",
            subtitle = "Send a follow-up message",
            leading = menuIcon(R.drawable.ic_t3_new_thread, T3Theme.FOREGROUND),
            showChevron = true,
          ) {
            dismissOverlay()
            show(Screen.Reply(target))
          },
          LinearLayout.LayoutParams(-1, -2),
        )
        rows++
      }
    }

    if (target.origin != DemoEnvironment.DEMO_ORIGIN) {
      if (rows > 0) group.addView(hairlineDivider(marginStartDp = 12))
      group.addView(
        groupedRow(
          title = "Transfer to machine",
          subtitle = "Continue on another machine",
          leading = menuIcon(R.drawable.ic_transfer, T3Theme.STATUS_WORKING),
          showChevron = true,
        ) {
          showOverlay(Overlay.Transfer(target))
        },
        LinearLayout.LayoutParams(-1, -2),
      )
      rows++
    }

    if (rows > 0) group.addView(hairlineDivider(marginStartDp = 12))
    group.addView(
      groupedRow(
        title = "Refresh thread",
        subtitle = "Reload latest messages",
        leading = menuIcon(R.drawable.ic_refresh, T3Theme.FOREGROUND_MUTED),
        showChevron = true,
      ) {
        dismissOverlay()
        openThread(target)
      },
      LinearLayout.LayoutParams(-1, -2),
    )

    sheet.addView(group, LinearLayout.LayoutParams(-1, -2))
    sheet.addView(
      pillButton("Close", ButtonTone.Secondary) { dismissOverlay() },
      LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) },
    )
  }

  private fun populateTransferOverlay(sheet: LinearLayout, transfer: Overlay.Transfer) {
    val sourceOrigin = transfer.target.origin
    val sourceLabel = machines[sourceOrigin]?.machine?.label ?: "this machine"
    val threadTitle = transfer.target.detail?.title ?: transfer.target.thread.title

    sheet.addView(
      text("Transfer thread", 15, T3Theme.FOREGROUND, fontBold).apply { gravity = Gravity.CENTER },
      LinearLayout.LayoutParams(-1, -2),
    )
    sheet.addView(
      text(threadTitle, 11, T3Theme.FOREGROUND_MUTED, fontRegular).apply {
        gravity = Gravity.CENTER
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setPadding(0, dp(2), 0, dp(8))
      },
      LinearLayout.LayoutParams(-1, -2),
    )

    transfer.error?.let { err ->
      sheet.addView(
        buildNoticeCard(err, danger = false),
        LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) },
      )
    }

    val destOrigin = transfer.selectedOrigin
    if (destOrigin == null) {
      val others = machines.values.filter {
        it.machine.origin != sourceOrigin && it.machine.origin != DemoEnvironment.DEMO_ORIGIN
      }
      if (others.isEmpty()) {
        sheet.addView(
          text(
            "Link another T3 Code machine to transfer this thread.",
            12,
            T3Theme.FOREGROUND_MUTED,
            fontRegular,
          ).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, dp(8))
          },
          LinearLayout.LayoutParams(-1, -2),
        )
        sheet.addView(
          pillButton("Link another machine", ButtonTone.Primary, iconRes = R.drawable.ic_link) {
            dismissOverlay()
            show(Screen.Add(wantActions = true))
          },
          LinearLayout.LayoutParams(-1, -2),
        )
      } else {
        sheet.addView(
          text("SELECT DESTINATION", 10, T3Theme.FOREGROUND_TERTIARY, fontBold).apply {
            letterSpacing = 0.08f
            setPadding(dp(2), 0, 0, dp(5))
          },
          LinearLayout.LayoutParams(-1, -2),
        )
        val group = groupedContainer()
        for (i in others.indices) {
          if (i > 0) group.addView(hairlineDivider(marginStartDp = 12))
          val candidate = others[i]
          group.addView(
            groupedRow(
              title = candidate.machine.label,
              subtitle = if (candidate.canOperate) "Ready to receive" else "Tap to enable actions",
              subtitleColor = if (candidate.canOperate) T3Theme.STATUS_CONNECTED else T3Theme.WARNING_FG,
              leading = statusDot(
                if (candidate.canOperate) T3Theme.STATUS_CONNECTED else T3Theme.WARNING_FG,
                halo = false,
                dotDp = 6,
              ),
              showChevron = true,
            ) {
              if (!candidate.canOperate) {
                dismissOverlay()
                show(Screen.Add(candidate.machine.origin, wantActions = true))
              } else {
                transfer.selectedOrigin = candidate.machine.origin
                transfer.error = null
                loadTransferTarget(transfer)
              }
            },
            LinearLayout.LayoutParams(-1, -2),
          )
        }
        sheet.addView(group, LinearLayout.LayoutParams(-1, -2))
        sheet.addView(
          pillButton("Link another machine", ButtonTone.Secondary, iconRes = R.drawable.ic_link) {
            dismissOverlay()
            show(Screen.Add(wantActions = true))
          },
          LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) },
        )
      }
      sheet.addView(
        pillButton("Cancel", ButtonTone.Secondary) { dismissOverlay() },
        LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) },
      )
      return
    }

    val destLabel = machines[destOrigin]?.machine?.label ?: destOrigin
    sheet.addView(
      text("$sourceLabel → $destLabel", 11, T3Theme.STATUS_WORKING, fontBold).apply {
        gravity = Gravity.CENTER
        setPadding(0, 0, 0, dp(8))
      },
      LinearLayout.LayoutParams(-1, -2),
    )

    if (transfer.loadingTarget) {
      sheet.addView(
        text("Loading destination projects…", 12, T3Theme.FOREGROUND_MUTED, fontRegular).apply {
          gravity = Gravity.CENTER
          setPadding(0, dp(4), 0, dp(10))
        },
        LinearLayout.LayoutParams(-1, -2),
      )
      sheet.addView(
        pillButton("Cancel", ButtonTone.Secondary) { dismissOverlay() },
        LinearLayout.LayoutParams(-1, -2),
      )
      return
    }

    val projects = transfer.targetProjects.orEmpty()
    val providers = transfer.targetProviders.orEmpty()
    val selectedProject = transfer.selectedProject

    if (projects.isEmpty()) {
      sheet.addView(
        text("No projects found on $destLabel.", 12, T3Theme.FOREGROUND_MUTED, fontRegular).apply {
          gravity = Gravity.CENTER
          setPadding(0, dp(2), 0, dp(8))
        },
        LinearLayout.LayoutParams(-1, -2),
      )
      sheet.addView(
        pillButton("Choose another machine", ButtonTone.Secondary) {
          transfer.selectedOrigin = null
          transfer.targetProjects = null
          transfer.targetProviders = null
          transfer.selectedProject = null
          renderOverlay()
        },
        LinearLayout.LayoutParams(-1, -2),
      )
      sheet.addView(
        pillButton("Cancel", ButtonTone.Secondary) { dismissOverlay() },
        LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) },
      )
      return
    }

    if (selectedProject == null) {
      sheet.addView(
        text("SELECT PROJECT ON $destLabel", 10, T3Theme.FOREGROUND_TERTIARY, fontBold).apply {
          letterSpacing = 0.08f
          setPadding(dp(2), 0, 0, dp(5))
        },
        LinearLayout.LayoutParams(-1, -2),
      )
      val group = groupedContainer()
      for (i in projects.indices) {
        if (i > 0) group.addView(hairlineDivider(marginStartDp = 12))
        val proj = projects[i]
        group.addView(
          groupedRow(proj.title, showChevron = true) {
            transfer.selectedProject = proj
            transfer.error = null
            renderOverlay()
          },
          LinearLayout.LayoutParams(-1, -2),
        )
      }
      sheet.addView(group, LinearLayout.LayoutParams(-1, -2))
      sheet.addView(
        pillButton("Back", ButtonTone.Secondary) {
          transfer.selectedOrigin = null
          renderOverlay()
        },
        LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) },
      )
      return
    }

    val modelPair = pickTransferModel(selectedProject, providers)
    val summaryCard = groupedContainer().apply {
      setPadding(dp(10), dp(8), dp(10), dp(8))
      addView(text("Project: ${selectedProject.title}", 12, T3Theme.FOREGROUND, fontMedium))
      addView(
        text(
          if (modelPair != null) "${modelPair.first.label} · ${modelPair.second}" else "No available model",
          11,
          if (modelPair != null) T3Theme.FOREGROUND_MUTED else T3Theme.DANGER_FG,
          fontRegular,
        ).apply { setPadding(0, dp(2), 0, 0) },
      )
    }
    sheet.addView(summaryCard, LinearLayout.LayoutParams(-1, -2))

    val canSettleSource = transfer.target.detail?.canOperate == true && transfer.target.detail?.activeRunId == null
    var settleBox: CheckBox? = null
    if (canSettleSource) {
      val box = styledCheckBox("Settle original thread", transfer.settleOriginal).apply {
        setOnCheckedChangeListener { _, checked -> transfer.settleOriginal = checked }
      }
      settleBox = box
      sheet.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
    }

    if (modelPair != null) {
      sheet.addView(
        pillButton("Transfer now", ButtonTone.Primary, iconRes = R.drawable.ic_transfer) {
          val settle = settleBox?.isChecked ?: false
          executeTransfer(transfer, destOrigin, selectedProject, modelPair.first, modelPair.second, settle)
        },
        LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) },
      )
    }
    if (projects.size > 1) {
      sheet.addView(
        pillButton("Change project", ButtonTone.Secondary) {
          transfer.selectedProject = null
          renderOverlay()
        },
        LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) },
      )
    }
    sheet.addView(
      pillButton("Cancel", ButtonTone.Secondary) { dismissOverlay() },
      LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) },
    )
  }

  private fun loadTransferTarget(transfer: Overlay.Transfer) {
    val destOrigin = transfer.selectedOrigin ?: return
    val cachedSnap = machines[destOrigin]?.snapshot
    val cachedConf = configCache[destOrigin]?.takeIf { !it.isExpired() }
    if (cachedSnap != null && cachedConf != null) {
      transfer.targetProjects = cachedSnap.projects
      transfer.targetProviders = cachedConf.providers
      transfer.selectedProject = matchTransferProject(transfer.target.thread.project, cachedSnap.projects)
      transfer.loadingTarget = false
      renderOverlay()
      return
    }
    transfer.loadingTarget = true
    transfer.error = null
    renderOverlay()
    worker.execute {
      try {
        val destSession = session(destOrigin)
        val api = apiFor(destOrigin)
        val snap = cachedSnap ?: api.refresh(destSession, store::save)
        val providers = if (cachedConf != null) {
          cachedConf.providers
        } else {
          val conf = api.config(destSession, store::save)
          val list = providerChoices(conf)
          val wins = usageWindows(conf)
          onUi { configCache[destOrigin] = CachedConfig(list, wins, System.currentTimeMillis()) }
          list
        }
        onUi {
          if (overlay === transfer && transfer.selectedOrigin == destOrigin) {
            transfer.targetProjects = snap.projects
            transfer.targetProviders = providers
            transfer.selectedProject = matchTransferProject(transfer.target.thread.project, snap.projects)
            transfer.loadingTarget = false
            renderOverlay()
          }
        }
      } catch (error: Exception) {
        onUi {
          if (overlay === transfer) {
            transfer.loadingTarget = false
            transfer.error = displayIssue(error).message
            transfer.selectedOrigin = null
            renderOverlay()
          }
        }
      }
    }
  }

  private fun executeTransfer(
    transfer: Overlay.Transfer,
    destOrigin: String,
    project: ProjectChoice,
    provider: ProviderChoice,
    model: String,
    settleOriginal: Boolean,
  ) {
    val sourceTarget = transfer.target
    val sourceOrigin = sourceTarget.origin
    val sourceLabel = machines[sourceOrigin]?.machine?.label ?: "previous machine"
    val title = sourceTarget.detail?.title ?: sourceTarget.thread.title
    val prompt = buildTransferPrompt(sourceLabel, title, sourceTarget.detail)
    val payload = launchPayload(project, provider, model, prompt, explicitTitle = title)
    dismissOverlay()
    mutateWork("Transferring thread…") {
      val destApi = apiFor(destOrigin)
      val newId = destApi.launch(session(destOrigin), store::save, payload)
      if (settleOriginal && sourceTarget.detail?.canOperate == true) {
        runCatching {
          apiFor(sourceOrigin).dispatch(
            session(sourceOrigin),
            ThreadAction.settle(sourceTarget.thread.id, sourceTarget.detail?.latestRunId),
            store::save,
          )
        }
      }
      val newThread = Screen.OpenThread(
        destOrigin,
        ThreadRow(newId, title, project.title, ThreadStatus.Queued),
      )
      onUi {
        detailCache.remove("$sourceOrigin|${sourceTarget.thread.id}")
        show(newThread)
      }
      val detail = destApi.detail(session(destOrigin), newId, store::save)
      onUi {
        detailCache["$destOrigin|$newId"] = detail
        newThread.detail = detail
        if (screen === newThread) render()
      }
    }
  }

  private fun menuIcon(iconRes: Int, tintColor: Int): View = ImageView(this).apply {
    setImageResource(iconRes)
    imageTintList = ColorStateList.valueOf(tintColor)
    layoutParams = LinearLayout.LayoutParams(dp(16), dp(16))
  }

  private class DotView(context: Context, private val sizePx: Int) : View(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
      setMeasuredDimension(resolveSize(sizePx, widthMeasureSpec), resolveSize(sizePx, heightMeasureSpec))
    }
  }

  private class DotDrawable(
    private val color: Int,
    private val halo: Boolean,
    private val dotRadius: Float,
    private val haloRadius: Float,
    private val sizePx: Int,
  ) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun getIntrinsicWidth(): Int = sizePx

    override fun getIntrinsicHeight(): Int = sizePx

    override fun draw(canvas: Canvas) {
      val cx = bounds.exactCenterX()
      val cy = bounds.exactCenterY()
      if (halo) {
        paint.color = (0x47 shl 24) or (color and 0x00FFFFFF)
        canvas.drawCircle(cx, cy, haloRadius, paint)
      }
      paint.color = color
      canvas.drawCircle(cx, cy, dotRadius, paint)
    }

    override fun setAlpha(alpha: Int) {
      paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
      paint.colorFilter = colorFilter
    }

    @Deprecated("Required by Drawable")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
  }

  private enum class ButtonTone { Primary, Secondary, Danger }

  private class CachedConfig(
    val providers: List<ProviderChoice>,
    val windows: List<UsageWindow>,
    val fetchedAtMs: Long,
  ) {
    fun isExpired(): Boolean = System.currentTimeMillis() - fetchedAtMs > CONFIG_TTL_MS
  }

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
    data object Updates : Screen
  }

  private sealed interface Overlay {
    data class ThreadsMenu(val origin: String) : Overlay
    data class ThreadMenu(val target: Screen.OpenThread) : Overlay
    class Transfer(val target: Screen.OpenThread) : Overlay {
      var selectedOrigin: String? = null
      var targetProjects: List<ProjectChoice>? = null
      var targetProviders: List<ProviderChoice>? = null
      var selectedProject: ProjectChoice? = null
      var settleOriginal: Boolean = true
      var loadingTarget: Boolean = false
      var error: String? = null
    }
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
    const val CONFIG_TTL_MS = 30_000L
    const val UPDATE_CHECK_TTL_MS = 30L * 60_000L
    const val UPDATE_APK_NAME = "t3-watch-update.apk"
    const val ACTION_INSTALL_RESULT = "codes.t3.watch.INSTALL_RESULT"
    val worker = Executors.newFixedThreadPool(4)
  }
}
