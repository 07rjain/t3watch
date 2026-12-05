package codes.t3.watch

/** Dark theme tokens copied from apps/mobile (T3 Code Android). */
internal object T3Theme {
  const val SCREEN = 0xFF0A0A0A.toInt()
  const val CARD = 0xFF111111.toInt()
  const val GROUPED_CARD = 0xFF1A1B1B.toInt()
  const val USER_BUBBLE = 0xFF161616.toInt()
  const val INPUT = 0xFF111111.toInt()
  const val SUBTLE = 0xFF111111.toInt()
  const val BORDER = 0xFF191919.toInt()
  const val INPUT_BORDER = 0xFF1E1E1E.toInt()
  const val SEPARATOR = 0x8C191919.toInt()
  const val RIPPLE = 0x24F5F5F5.toInt()

  const val FOREGROUND = 0xFFF5F5F5.toInt()
  const val FOREGROUND_MUTED = 0xFF838383.toInt()
  const val FOREGROUND_TERTIARY = 0xFF818181.toInt()
  const val CHEVRON = 0x6B818181.toInt()

  const val PRIMARY = 0xFF346BF1.toInt()
  const val PRIMARY_FG = 0xFFFFFFFF.toInt()
  const val PRIMARY_TEXT = 0xFF4B7CF3.toInt()
  const val CONTRAST = 0xFFF5F5F5.toInt()
  const val CONTRAST_FG = 0xFF0A0A0A.toInt()

  const val WARNING_BG = 0xFF312108.toInt()
  const val WARNING_BORDER = 0x52FE9A00.toInt()
  const val WARNING_FG = 0xFFFFB900.toInt()

  const val DANGER_BG = 0xFF301214.toInt()
  const val DANGER_BORDER = 0x52FB414A.toInt()
  const val DANGER_FG = 0xFFFF6467.toInt()

  const val STATUS_CONNECTED = 0xFF34D399.toInt()
  const val STATUS_DONE = 0xFF6EE7B7.toInt()
  const val STATUS_WORKING = 0xFF38BDF8.toInt()
  const val STATUS_INPUT = 0xFFA5B4FC.toInt()
  const val STATUS_REQUEST = 0xFFF0ABFC.toInt()

  const val USAGE_LOW_WARN = 0xFFF59E0B.toInt()
  const val USAGE_LOW_DANGER = 0xFFEF4444.toInt()

  fun statusColor(status: ThreadStatus): Int = when (status) {
    ThreadStatus.Approval -> WARNING_FG
    ThreadStatus.Input -> STATUS_INPUT
    ThreadStatus.Review -> STATUS_REQUEST
    ThreadStatus.Failed -> DANGER_FG
    ThreadStatus.Running, ThreadStatus.Queued -> STATUS_WORKING
    ThreadStatus.Waiting -> FOREGROUND_MUTED
    ThreadStatus.Done -> STATUS_DONE
    ThreadStatus.Stopped, ThreadStatus.Idle, ThreadStatus.Other -> FOREGROUND_TERTIARY
  }

  fun providerColor(driver: String): Int = when (driver) {
    "claudeAgent", "claude" -> 0xFFD97757.toInt()
    "codex" -> 0xFFE6E6E6.toInt()
    "grok" -> 0xFFA1A1AA.toInt()
    "cursor" -> 0xFF8B8B8B.toInt()
    "opencode" -> 0xFF5B9BBD.toInt()
    "antigravity" -> 0xFF8C7BD1.toInt()
    "pi" -> 0xFF4D9F8A.toInt()
    "muse" -> 0xFF0866FF.toInt()
    else -> FOREGROUND
  }

  fun usageBarColor(driver: String, remainingPercent: Int): Int = when {
    remainingPercent <= 10 -> USAGE_LOW_DANGER
    remainingPercent <= 30 -> USAGE_LOW_WARN
    else -> providerColor(driver)
  }

  fun withAlpha(color: Int, alpha: Float): Int =
    ((alpha.coerceIn(0f, 1f) * 255).toInt() shl 24) or (color and 0x00FFFFFF)
}
