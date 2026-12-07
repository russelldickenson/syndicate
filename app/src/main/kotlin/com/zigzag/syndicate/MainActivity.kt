package com.zigzag.syndicate

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.core.view.WindowCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.zigzag.syndicate.core.domain.model.ThemeMode
import com.zigzag.syndicate.core.domain.model.UserSettings
import com.zigzag.syndicate.core.domain.repository.FeedRepository
import com.zigzag.syndicate.core.domain.repository.NetworkMonitor
import com.zigzag.syndicate.core.domain.repository.SettingsRepository
import com.zigzag.syndicate.core.ui.theme.SyndicateTheme
import com.zigzag.syndicate.navigation.AppNavigation
import com.zigzag.syndicate.navigation.SharedFeed
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

private val sharedUrlRegex = Regex("""https?://\S+""")
private val sharedUrlTrailingChars = charArrayOf('.', ',', ';', ':', '!', '?', ')', ']', '}', '"', '\'')

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val pendingShare = mutableStateOf<SharedFeed?>(null)
    private var shareRequestId = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Only the initial launch is a share; configuration changes re-deliver the
        // same intent and must not reopen the add-feed flow.
        if (savedInstanceState == null) {
            handleShareIntent(intent)
        }
        setContent {
            val appViewModel: AppViewModel = hiltViewModel()
            val settings by appViewModel.settings.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val useDarkTheme = when (settings.themeMode) {
                ThemeMode.SYSTEM -> systemDark
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }

            DisposableEffect(useDarkTheme) {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.isAppearanceLightStatusBars = !useDarkTheme
                controller.isAppearanceLightNavigationBars = !useDarkTheme
                onDispose { }
            }

            LaunchedEffect(Unit) { appViewModel.refreshOnStartup() }

            SyndicateTheme(themeMode = settings.themeMode) {
                AppNavigation(
                    pendingShare = pendingShare.value,
                    onShareHandled = { pendingShare.value = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        val url = intent?.sharedUrl() ?: return
        pendingShare.value = SharedFeed(url, ++shareRequestId)
    }
}

private fun Intent.sharedUrl(): String? {
    val text = getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim().orEmpty()
    if (text.isEmpty()) return null
    // Browsers and other apps often send a title alongside the link, so pull out
    // the first http(s) URL and ignore surrounding prose.
    val url = sharedUrlRegex.find(text)?.value ?: text
    return url.trimEnd(*sharedUrlTrailingChars).takeIf { it.isNotEmpty() }
}

@HiltViewModel
class AppViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val feedRepository: FeedRepository,
    private val networkMonitor: NetworkMonitor,
) : ViewModel() {

    val settings: StateFlow<UserSettings> =
        settingsRepository.observeSettings()
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                initialValue = UserSettings(),
            )

    private var refreshStarted = false

    fun refreshOnStartup() {
        if (refreshStarted) return
        refreshStarted = true
        viewModelScope.launch {
            if (!settingsRepository.observeSettings().first().refreshOnStartup) return@launch
            if (networkMonitor.isOnline.firstOrNull() == false) return@launch
            runCatching { feedRepository.refreshAll() }
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
