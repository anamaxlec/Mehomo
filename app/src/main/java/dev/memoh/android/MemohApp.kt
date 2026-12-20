package dev.memoh.android

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.spring
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavType
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.memoh.core.designsystem.component.MemohCornerFab
import dev.memoh.core.designsystem.motion.MemohMotion
import dev.memoh.feature.chat.ChatControlsSheet
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import dev.memoh.core.designsystem.component.MemohActionButton
import dev.memoh.core.designsystem.component.MemohDialog
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Compress
import androidx.core.content.FileProvider
import android.net.Uri
import android.widget.Toast
import dev.memoh.feature.chat.ChatScreen
import dev.memoh.feature.chat.ChatViewModel
import dev.memoh.feature.login.CloudLoginScreen
import dev.memoh.feature.login.LoginStep
import dev.memoh.feature.login.LoginViewModel
import dev.memoh.feature.login.SelfHostedLoginScreen
import dev.memoh.feature.login.ServerPickerScreen
import dev.memoh.feature.login.TeamPickerScreen
import dev.memoh.feature.sessions.SessionsScreen
import dev.memoh.feature.sessions.SessionsViewModel
import dev.memoh.feature.sessions.BotFeature
import dev.memoh.feature.sessions.BotFeatureViewModel
import dev.memoh.feature.sessions.BotFeatureScreen
import dev.memoh.feature.sessions.BotFeatureState
import dev.memoh.feature.sessions.WorkspaceViewModel
import dev.memoh.feature.sessions.WorkspaceScreen
import dev.memoh.core.model.WorkspaceSurface
import dev.memoh.feature.settings.SettingsViewModel
import dev.memoh.feature.bots.ManagementPage
import dev.memoh.feature.bots.ManagementScreen
import dev.memoh.feature.bots.ManagementViewModel
import dev.memoh.feature.bots.OfflineHistoryScreen
import dev.memoh.feature.bots.OfflineHistoryViewModel
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch

/**
 * The app's navigation graph.
 *
 * Two levels, and they behave differently on purpose:
 *
 *  - **Sections** (sessions / memory / schedules / settings) are peers, switched
 *    from the floating bar. Switching replaces the content rather than pushing,
 *    because a back stack of four top-level tabs is not a history a user wants
 *    to walk back through.
 *  - **Detail** (the chat screen) is pushed onto a stack, so back returns to the
 *    list it came from.
 *
 * The bar itself lives here rather than in each screen so it does not rebuild or
 * flicker as the section changes, and so its scroll-collapse state survives the
 * switch.
 */
@Composable
fun MemohApp(sharedContent: SharedContent? = null, onShareConsumed: () -> Unit = {},
    chatTarget: ChatTarget? = null, onTargetConsumed: () -> Unit = {},
    providerImport: dev.memoh.core.model.ProviderImport? = null, onProviderImportConsumed: () -> Unit = {},
    newChatRequest: String? = null, onNewChatConsumed: () -> Unit = {},
    recentChatRequest: String? = null, onRecentChatConsumed: () -> Unit = {}) {
    val navController = rememberNavController()
    val settings: SettingsViewModel = hiltViewModel()
    val updates: AppUpdateViewModel = hiltViewModel()
    val updateState by updates.state.collectAsState()
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { updates.check() }
    val session by settings.session.collectAsState()
    var manualProviderImport by remember { mutableStateOf<dev.memoh.core.model.ProviderImport?>(null) }
    val activeProviderImport = providerImport ?: manualProviderImport
    val providerImporter: dev.memoh.feature.bots.ProviderImportViewModel = hiltViewModel()
    val providerImportState by providerImporter.state.collectAsState()
    LaunchedEffect(activeProviderImport, session.account?.accountId) { providerImporter.reset() }
    if (activeProviderImport != null && session.loggedIn) dev.memoh.feature.bots.ProviderImportDialog(
        activeProviderImport, session.account?.username.orEmpty() + " · " + session.endpoint?.origin.orEmpty(), providerImportState,
        { providerImporter.confirm(activeProviderImport) }, { onProviderImportConsumed(); manualProviderImport = null; providerImporter.reset() },
        { onProviderImportConsumed(); manualProviderImport = null; providerImporter.reset(); navController.navigate(Routes.management("", ManagementPage.Providers.name)) })
    val configured by settings.floatingSections.collectAsState()
    val sections = configured.mapNotNull { name -> MainSection.entries.firstOrNull { it.name == name } }
        .ifEmpty { listOf(MainSection.Chats, MainSection.Profile) }
    val navigation = rememberSectionNavigationState()
    val start = remember { if (session.loggedIn) Routes.MAIN else Routes.LOGIN }
    var selectedShare by rememberSaveable(stateSaver = ShareSelectionSaver) { mutableStateOf<Pair<ChatTarget, SharedContent>?>(null) }
    val openPrefilledSession: (String, String, String) -> Unit = { bot, id, prompt ->
        session.account?.let { account ->
            selectedShare = ChatTarget(account.accountId, bot, id) to SharedContent(java.util.UUID.randomUUID().toString(), prompt, emptyList())
            navController.navigate(Routes.chat(bot, id))
        }
    }
    if (session.loggedIn && sharedContent != null) ShareTargetDialog(session.account!!.accountId, session.account!!.teamId.orEmpty(), onShareConsumed) { bot, id, prompt ->
        val content = sharedContent.copy(text = listOf(prompt, sharedContent.text).filter(String::isNotBlank).joinToString("\n\n"))
        selectedShare = ChatTarget(session.account!!.accountId, bot, id) to content
        onShareConsumed()
        navController.navigate(Routes.chat(bot, id))
    }
    LaunchedEffect(chatTarget, session.loggedIn) {
        if (session.loggedIn && chatTarget != null) {
            if (session.account?.accountId == chatTarget.accountId)
                navController.navigate(Routes.chat(chatTarget.botId, chatTarget.sessionId)) { launchSingleTop = true }
            else Toast.makeText(navController.context, "此会话属于其他账号，请先切换账号", Toast.LENGTH_SHORT).show()
            onTargetConsumed()
        }
    }
    LaunchedEffect(newChatRequest, session.loggedIn) {
        if (newChatRequest != null && session.loggedIn && navController.currentDestination?.route != Routes.MAIN)
            navController.navigate(Routes.MAIN) { popUpTo(Routes.MAIN) { inclusive = false }; launchSingleTop = true }
    }
    LaunchedEffect(recentChatRequest, session.loggedIn, session.account?.accountId) {
        val account = session.account
        if (recentChatRequest != null && session.loggedIn && account != null) {
            val target = LauncherShortcuts.recent(navController.context, account.accountId, account.teamId.orEmpty())
            if (target == null) Toast.makeText(navController.context, "还没有最近访问的会话", Toast.LENGTH_SHORT).show()
            else navController.navigate(Routes.chat(target.botId, target.sessionId)) { launchSingleTop = true }
            onRecentChatConsumed()
        }
    }
    var previousAccount by remember { mutableStateOf(session.account?.accountId) }
    LaunchedEffect(session.account?.accountId) {
        if (selectedShare?.first?.accountId != session.account?.accountId) selectedShare = null
        if (previousAccount != null && session.loggedIn && previousAccount != session.account?.accountId) {
            navController.navigate(Routes.MAIN) { popUpTo(navController.graph.id) { inclusive = true } }
        }
        previousAccount = session.account?.accountId
    }
    LaunchedEffect(session.loggedIn) {
        if (!session.loggedIn && navController.currentDestination?.route != Routes.LOGIN) {
            navController.navigate(Routes.LOGIN) { popUpTo(navController.graph.id) { inclusive = true } }
        }
    }

    FloatingNavigationHost(navController = navController, startDestination = start,
        sections = sections, navigation = navigation, enabled = session.loggedIn,
        cornerContent = {
            val owner = runCatching { navController.getBackStackEntry(Routes.MAIN) }.getOrNull()
            if (owner != null) NewSessionCornerAction(owner, navigation,
                onOpenSession = { bot, id -> navController.navigate(Routes.chat(bot, id)) },
                modifier = Modifier.align(Alignment.CenterEnd))
        }) {
        memohComposable(Routes.LOGIN) {
            val viewModel: LoginViewModel = hiltViewModel()
            val state by viewModel.state.collectAsState()
            val signedIn by viewModel.signedIn.collectAsState()

            // The shell takes over as soon as credentials land.
            androidx.compose.runtime.LaunchedEffect(signedIn) {
                if (signedIn) {
                    navController.navigate(Routes.MAIN) {
                        popUpTo(Routes.LOGIN) { inclusive = true }
                    }
                }
            }

            androidx.activity.compose.BackHandler(state.step == LoginStep.Cloud || state.step == LoginStep.SelfHosted) { viewModel.backToPicker() }
            LoginStepContent(state.step) { step -> when (step) {
                LoginStep.ServerPicker -> ServerPickerScreen(
                    onSelectCloud = viewModel::showCloud,
                    onSelectSelfHosted = viewModel::showSelfHosted,
                )

                LoginStep.SelfHosted -> SelfHostedLoginScreen(
                    state = state.form,
                    onUrlChange = viewModel::onUrlChange,
                    onUsernameChange = viewModel::onUsernameChange,
                    onPasswordChange = viewModel::onPasswordChange,
                    onSubmit = viewModel::submitSelfHosted,
                    onBack = viewModel::backToPicker,
                )

                LoginStep.Cloud -> CloudLoginScreen(
                    state = state.form,
                    onEmailChange = viewModel::onEmailChange,
                    onCodeChange = viewModel::onCodeChange,
                    onSendCode = viewModel::sendEmailCode,
                    onVerify = { if (state.form.mfaToken != null) viewModel.verifyMfa() else viewModel.verifyEmailCode() },
                    onBack = viewModel::backToPicker,
                )

                LoginStep.TeamPicker -> TeamPickerScreen(
                    teams = state.teams,
                    busy = state.form.busy,
                    onSelect = viewModel::selectTeam,
                )
            } }
        }

        memohComposable(Routes.MAIN) { entry ->
            val shortcutsSessions: SessionsViewModel = hiltViewModel(entry)
            val shortcutsState by shortcutsSessions.state.collectAsState()
            val shortcutsChat: ChatViewModel = hiltViewModel(entry)
            val shortcutsContext = LocalContext.current
            LaunchedEffect(newChatRequest, shortcutsState.initialized, shortcutsState.loading, shortcutsState.creating,
                shortcutsState.deletingSelected, shortcutsState.bot?.id) {
                if (newChatRequest != null && session.loggedIn && shortcutsState.initialized && !shortcutsState.loading &&
                    !shortcutsState.creating && !shortcutsState.deletingSelected) {
                    val bot = shortcutsState.bot
                    onNewChatConsumed()
                    if (bot == null) Toast.makeText(shortcutsContext, "没有可用的 Bot", Toast.LENGTH_SHORT).show()
                    else shortcutsSessions.createSession { created ->
                        shortcutsChat.open(bot.id, created.id, created)
                        navController.navigate(Routes.chat(bot.id, created.id))
                    }
                }
            }
            MainShell(
                navigation = navigation,
                updates = updates,
                onOpenSession = { botId, sessionId ->
                    navController.navigate(Routes.chat(botId, sessionId))
                },
                onOpenManagement = { botId, page -> navController.navigate(Routes.management(botId, page.name)) },
                onOpenSettings = { navController.navigate(Routes.settings(it)) },
                onPrefillSession = openPrefilledSession,
            )
        }

        memohComposable(Routes.SETTINGS, arguments = listOf(navArgument("category") { type = NavType.StringType })) { entry ->
            val category = SettingsCategory.entries.firstOrNull { it.name == entry.arguments?.getString("category") }
                ?: SettingsCategory.Appearance
            val owner = remember(entry) { navController.getBackStackEntry(Routes.MAIN) }
            val preferences: SettingsViewModel = hiltViewModel(owner)
            val sessions: SessionsViewModel = hiltViewModel(owner)
            val state by sessions.state.collectAsState()
            val botId = state.bot?.id.orEmpty()
            SettingsCategoryScreen(category, preferences, state.bot,
                onBack = { navController.popBackStack() },
                onOpenManagement = { navController.navigate(Routes.management(botId, it.name)) },
                onOpenHistory = { navController.navigate(Routes.HISTORY) },
                onOpenFeature = { navController.navigate(Routes.feature(botId, it.name)) })
        }

        memohComposable(Routes.HISTORY) { entry ->
            val vm: OfflineHistoryViewModel = hiltViewModel()
            val owner = remember(entry) { navController.getBackStackEntry(Routes.MAIN) }
            val historyChat: ChatViewModel = hiltViewModel(owner)
            val state by vm.state.collectAsState()
            androidx.compose.runtime.DisposableEffect(vm) {
                vm.refresh()
                onDispose { vm.release() }
            }
            OfflineHistoryScreen(state, vm, onBack = { navController.popBackStack() },
                onOpen = { bot, id, match, turn ->
                    if (match != null && turn != null) historyChat.queueCachedSearchNavigation(bot, id, match, turn)
                    else historyChat.clearCachedSearchNavigation()
                    navController.navigate(Routes.chat(bot, id))
                })
        }

        memohComposable(Routes.MANAGEMENT, arguments = listOf(navArgument("botId") { type = NavType.StringType }, navArgument("page") { type = NavType.StringType })) { entry ->
            val botId = entry.arguments?.getString("botId").orEmpty().takeUnless { it == "account" }.orEmpty()
            val page = ManagementPage.entries.firstOrNull { it.name == entry.arguments?.getString("page") } ?: ManagementPage.Bot
            val vm: ManagementViewModel = hiltViewModel()
            val state by vm.state.collectAsState()
            LaunchedEffect(botId, page) { vm.open(botId, page) }
            DisposableEffect(Unit) { onDispose { vm.cancelAuthorization() } }
            ManagementScreen(state, vm, onBack = { navController.popBackStack() },
                onOpenBot = { navController.navigate(Routes.management(it, ManagementPage.Bot.name)) },
                onOpenPage = { navController.navigate(Routes.management(botId, it.name)) },
                onOpenApps = { navController.navigate(Routes.feature(botId, BotFeature.Apps.name)) },
                onProviderImport = { manualProviderImport = it })
        }

        memohComposable(Routes.FEATURE, arguments = listOf(navArgument("botId") { type = NavType.StringType }, navArgument("feature") { type = NavType.StringType },
            navArgument("path") { type = NavType.StringType; nullable = true; defaultValue = null })) { entry ->
            val botId = entry.arguments?.getString("botId").orEmpty()
            val feature = BotFeature.entries.firstOrNull { it.name == entry.arguments?.getString("feature") } ?: BotFeature.Memory
            val viewModel: BotFeatureViewModel = hiltViewModel()
            val state by viewModel.state.collectAsState()
            val path = entry.arguments?.getString("path")
            LaunchedEffect(botId, feature, path) {
                if (feature == BotFeature.Files && path != null) viewModel.openFileLink(botId, path) else viewModel.open(botId, feature)
            }
            BotFeatureScreen(state.forScreen(botId, feature, viewModel), viewModel, onBack = { navController.popBackStack() },
                onOpenConnectors = { navController.navigate(Routes.management(botId, ManagementPage.Connectors.name)) },
                onTryApp = { name -> viewModel.startAppDemo(name) { created, prompt -> openPrefilledSession(botId, created.id, prompt) } },
                onOpenSession = { navController.navigate(Routes.chat(botId, it)) })
        }

        memohComposable(Routes.WORKSPACE, arguments = listOf(navArgument("botId") { type = NavType.StringType }, navArgument("surface") { type = NavType.StringType },
            navArgument("address") { type = NavType.StringType; nullable = true; defaultValue = null })) { entry ->
            val botId = entry.arguments?.getString("botId").orEmpty()
            val surface = WorkspaceSurface.entries.firstOrNull { it.name == entry.arguments?.getString("surface") } ?: WorkspaceSurface.Terminal
            val viewModel: WorkspaceViewModel = hiltViewModel()
            WorkspaceScreen(botId, "", surface, viewModel, onBack = { navController.popBackStack() }, bottomControlSpace = true, initialAddress = entry.arguments?.getString("address"))
        }

        memohComposable(
            route = Routes.CHAT,
            arguments = listOf(
                navArgument(Routes.ARG_BOT_ID) { type = NavType.StringType },
                navArgument(Routes.ARG_SESSION_ID) { type = NavType.StringType },
            ),
        ) { entry ->
            val botId = entry.arguments?.getString(Routes.ARG_BOT_ID).orEmpty()
            val sessionId = entry.arguments?.getString(Routes.ARG_SESSION_ID).orEmpty()
            // Keep one current chat on the signed-in shell, including while its
            // destination is popped. Reopening it must not discard a live run.
            val chatOwner = remember(entry) { navController.getBackStackEntry(Routes.MAIN) }
            val viewModel: ChatViewModel = hiltViewModel(chatOwner)
            val observedState by viewModel.state.collectAsState()
            val cachedSearchNavigation by viewModel.cachedSearchNavigation.collectAsState()
            val initialState = remember(botId, sessionId) { dev.memoh.feature.chat.ChatUiState(botId = botId) }
            val state = observedState.takeIf { it.botId == botId && it.session?.id == sessionId }
                ?: initialState
            ChatSessionLifecycle(viewModel, state.session?.id)
            val context = LocalContext.current
            LaunchedEffect(session.account?.accountId, session.account?.teamId, botId, sessionId, state.session?.id) {
                val account = session.account
                if (session.loggedIn && account != null && state.session?.id == sessionId)
                    LauncherShortcuts.record(context, account.accountId, account.teamId.orEmpty(), botId, sessionId)
            }
            var controlsOpen by remember { mutableStateOf(false) }
            var pendingImages by remember { mutableStateOf<List<Uri>>(emptyList()) }
            var capturePath by rememberSaveable { mutableStateOf<String?>(null) }
            var voiceAccount by rememberSaveable { mutableStateOf<String?>(null) }
            var voiceBot by rememberSaveable { mutableStateOf<String?>(null) }
            var voiceSession by rememberSaveable { mutableStateOf<String?>(null) }
            val voiceInput = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                val spoken = if (result.resultCode == android.app.Activity.RESULT_OK)
                    result.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty() else ""
                if (spoken.isNotBlank()) {
                    val current = viewModel.state.value
                    if (voiceAccount == session.account?.accountId && voiceBot == current.botId && voiceSession == current.session?.id) {
                        viewModel.setDraft(listOf(current.draft, spoken).filter(String::isNotBlank).joinToString(" "))
                    } else Toast.makeText(context, "会话已切换，未插入语音结果", Toast.LENGTH_SHORT).show()
                }
                voiceAccount = null; voiceBot = null; voiceSession = null
            }
            val attachmentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                if (uris.any { context.contentResolver.getType(it)?.startsWith("image/") == true }) pendingImages = uris
                else viewModel.attach(context, uris)
            }
            val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
                val file = capturePath?.let { java.io.File(it) }
                capturePath = null
                if (success && file != null) viewModel.attach(context, listOf(FileProvider.getUriForFile(context, "${context.packageName}.files", file)), onConsumed = { file.delete() })
                else file?.delete()
            }
            if (pendingImages.isNotEmpty()) MemohDialog(onDismissRequest = { pendingImages = emptyList() }, title = "添加图片",
                text = { Text("原图保留文件内容；压缩会将静态图片缩至最长边 2048 px，文件较小时保留原图。") },
                confirmButton = { MemohActionButton("保留原图", Icons.Filled.Image, {
                    val selected = pendingImages; pendingImages = emptyList(); viewModel.attach(context, selected)
                }, primary = true) },
                dismissButton = { MemohActionButton("压缩", Icons.Filled.Compress, {
                    val selected = pendingImages; pendingImages = emptyList(); viewModel.attach(context, selected, compressImages = true)
                }) })
            LaunchedEffect(state.navigateSession) {
                state.navigateSession?.let { destination ->
                    viewModel.clearNavigation()
                    if (destination.isNew) viewModel.open(botId, destination.session.id, destination.session)
                    navController.navigate(Routes.chat(botId, destination.session.id))
                }
            }
            LaunchedEffect(selectedShare?.second?.id, state.session?.id, state.draftRestoring) {
                selectedShare?.takeIf { it.first.accountId == session.account?.accountId && it.first.botId == botId && it.first.sessionId == sessionId &&
                    state.session?.id == sessionId && !state.draftRestoring }?.let {
                    viewModel.importShared(context, it.second.text, it.second.uris)
                    selectedShare = null
                }
            }
            if (controlsOpen) ChatControlsSheet(state, viewModel, { controlsOpen = false })
            if (state.contextInspectorOpen) dev.memoh.feature.chat.components.ContextInspectorSheet(state,
                viewModel::loadContextLifecycle, viewModel::closeContextInspector, viewModel::refreshSessionInfo, viewModel::compact)

            androidx.compose.runtime.LaunchedEffect(botId, sessionId) {
                viewModel.prepareOpen(botId, sessionId)
            }

            androidx.compose.runtime.CompositionLocalProvider(
                dev.memoh.core.markdown.LocalMarkdownImageLoader provides remember(viewModel) { viewModel::loadMedia },
                dev.memoh.feature.chat.components.LocalChatBotId provides botId,
                dev.memoh.feature.chat.components.LocalSpecPrompt provides if (state.canEditDraft) { prompt ->
                    viewModel.stagePrompt(botId, sessionId, prompt)
                } else null,
            ) {
            androidx.compose.runtime.CompositionLocalProvider(
                dev.memoh.core.designsystem.component.LocalErrorActionHandler provides (if (state.botPermissions?.contains("manage") == true) { action ->
                    navController.navigate(Routes.management(botId, dev.memoh.feature.bots.managementPageForError(action).name))
                } else null),
                dev.memoh.core.markdown.LocalWorkspaceLinkHandler provides { link ->
                when (link) {
                    is dev.memoh.core.markdown.WorkspaceLink.File -> navController.navigate(Routes.feature(botId, BotFeature.Files.name, link.path))
                    is dev.memoh.core.markdown.WorkspaceLink.Preview -> navController.navigate(Routes.workspace(botId, WorkspaceSurface.Browser.name, link.address))
                    else -> Unit
                }
            }) { ChatScreen(
                state = state,
                onBack = { navController.popBackStack() },
                onSend = viewModel::send,
                onStop = viewModel::abort,
                onDraftChange = viewModel::setDraft,
                onLoadOlder = viewModel::loadOlder,
                onRetryHistory = viewModel::retryHistory,
                onRetryRuntime = viewModel::retryRuntimeSync,
                onRegenerate = viewModel::regenerate,
                onEditMessage = viewModel::editMessage,
                onFork = viewModel::fork,
                onApprove = { runId, approvalId, optionId ->
                    viewModel.respondToApproval(runId, approvalId, approve = true, optionId = optionId)
                },
                onReject = { runId, approvalId, reason ->
                    viewModel.respondToApproval(runId, approvalId, approve = false, reason = reason)
                },
                onUserInput = { runId, userInputId, answers ->
                    viewModel.respondToUserInput(runId, userInputId, answers)
                },
                onCancelUserInput = { runId, userInputId ->
                    viewModel.respondToUserInput(runId, userInputId, answers = null, canceled = true)
                },
                onDismissError = viewModel::clearError,
                onSelectModel = viewModel::selectModel,
                onSelectTarget = viewModel::selectWorkspaceTarget,
                onSelectWorkdir = viewModel::selectWorkdir,
                onSelectAgent = viewModel::selectAgent,
                onSelectEffort = viewModel::selectReasoningEffort,
                onOpenControls = { controlsOpen = true },
                onDismissCommandOutput = viewModel::dismissCommandOutput,
                onPromoteQueue = viewModel::promoteQueue,
                onRemoveQueued = viewModel::deleteQueue,
                onNewSession = viewModel::newSession,
                onRefreshContext = viewModel::refreshSessionInfo,
                onInspectContext = viewModel::openContextInspector,
                onPinShortcut = {
                    val account = session.account
                    val requested = account != null && LauncherShortcuts.pin(context, account.accountId, botId, sessionId,
                        state.session?.title.orEmpty())
                    if (!requested) Toast.makeText(context, "当前启动器不支持固定快捷方式", Toast.LENGTH_SHORT).show()
                },
                onOpenFeature = { navController.navigate(Routes.feature(botId, it)) },
                onRefreshSuggestions = viewModel::refreshSuggestions,
                onConfigureExample = { navController.navigate(Routes.management(botId, exampleSettingsPage(it).name)) },
                onPickAttachment = { images -> attachmentPicker.launch(if (images) arrayOf("image/*") else arrayOf("*/*")) },
                onVoiceInput = {
                    voiceAccount = session.account?.accountId; voiceBot = botId; voiceSession = sessionId
                    try {
                        voiceInput.launch(android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
                    } catch (_: android.content.ActivityNotFoundException) {
                        voiceAccount = null; voiceBot = null; voiceSession = null
                        Toast.makeText(context, "设备没有可用的语音识别服务", Toast.LENGTH_SHORT).show()
                    }
                },
                onTakePhoto = {
                    val file = java.io.File.createTempFile("photo-", ".jpg", java.io.File(context.cacheDir, "capture").apply { mkdirs() })
                    capturePath = file.absolutePath
                    try { camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.files", file)) }
                    catch (e: android.content.ActivityNotFoundException) { capturePath = null; file.delete(); Toast.makeText(context, "没有可用的相机应用", Toast.LENGTH_SHORT).show() }
                },
                onRemoveAttachment = viewModel::removeAttachment,
                onCancelAttachments = viewModel::cancelAttachments,
                onConfirmFolder = viewModel::confirmFolderChange,
                onCancelFolder = viewModel::cancelFolderChange,
                onRefreshSlashCatalog = viewModel::refreshSlashCatalog,
                onQuickAction = viewModel::quickAction,
                onToggleSavedTurn = viewModel::toggleSavedTurn,
                onRemoveSavedItem = viewModel::removeSavedItem,
                onLoadSearchCache = viewModel::cachedSearchHistory,
                externalSearchHit = cachedSearchNavigation?.takeIf { it.accountId == session.account?.accountId && it.botId == botId && it.sessionId == sessionId }?.match,
                externalCachedTurn = cachedSearchNavigation?.takeIf { it.accountId == session.account?.accountId && it.botId == botId && it.sessionId == sessionId }?.turn,
                onExternalSearchConsumed = viewModel::clearCachedSearchNavigation,
                onOpenSurface = { navController.navigate(Routes.workspace(botId, it.name)) },
            ) }
            }
        }
    }
    AppUpdateReminder(updateState, updates::dismissReminder)
}

/** Only entering/resuming a session restarts observation; task/model updates remain in the loop. */
@Composable
internal fun ChatSessionLifecycle(viewModel: ChatViewModel, sessionId: String?) {
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, viewModel, sessionId) {
        if (sessionId == null) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { viewModel.observeSession() }
    }
}

/**
 * The signed-in shell: one section at a time, with the floating switcher.
 *
 * Section changes replace content; conversations and management pages use the
 * root back stack. Both share the floating controls owned by MemohApp.
 */
@Composable
private fun MainShell(
    navigation: SectionNavigationState,
    updates: AppUpdateViewModel,
    onOpenSession: (botId: String, sessionId: String) -> Unit,
    onOpenManagement: (botId: String, page: ManagementPage) -> Unit,
    onOpenSettings: (SettingsCategory) -> Unit,
    onPrefillSession: (String, String, String) -> Unit,
) {
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    fun openSection(section: MainSection, motion: SectionMotion) {
        navigation.openSection(section, motion)
    }

    // The session FAB uses the same scroll-collapse state as the root switcher.
    val sessions: SessionsViewModel = hiltViewModel()
    val chat: ChatViewModel = hiltViewModel()
    val navigationScope = rememberCoroutineScope()
    val openPreparedSession: (String, String) -> Unit = { bot, id ->
        navigationScope.launch {
            chat.prepareOpen(bot, id)
            onOpenSession(bot, id)
        }
    }
    val prepareCreatedSession: (String, dev.memoh.core.model.Session) -> Unit = { bot, created ->
        chat.open(bot, created.id, created)
    }
    val sessionsState by sessions.state.collectAsState()
    val settings: SettingsViewModel = hiltViewModel()
    val features: BotFeatureViewModel = hiltViewModel()
    val workspace: WorkspaceViewModel = hiltViewModel()
    val featureState by features.state.collectAsState()
    LaunchedEffect(Unit) { sessions.start() }
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateAsState()
    DisposableEffect(lifecycleOwner, sessionsState.bot?.id) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    features.observeActivity(sessionsState.bot?.id.orEmpty(), sessions::onActivity)
                    sessions.observeRuns()
                    sessions.sync()
                }
                Lifecycle.Event.ON_STOP -> { features.stopObserving(); sessions.stopObservingRuns() }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer); features.stopObserving(); sessions.stopObservingRuns() }
    }
    val section = navigation.destination.section
    val requestedFeature = section.feature
        ?: BotFeature.Schedules.takeIf { section == MainSection.Chats && sessionsState.tab == dev.memoh.feature.sessions.BotTab.Schedules }
        ?: BotFeature.Files.takeIf { section == MainSection.Chats && sessionsState.tab == dev.memoh.feature.sessions.BotTab.Files }
    LaunchedEffect(requestedFeature, sessionsState.bot?.id) {
        if (requestedFeature != null) features.open(sessionsState.bot?.id.orEmpty(), requestedFeature)
    }

    val pageStates = rememberSaveableStateHolder()

    Scaffold(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            key(navigation.contentKey) { SectionContent(
                modifier = Modifier.fillMaxSize(),
                destination = navigation.destination,
                backDestination = SectionDestination(MainSection.Profile, SectionMotion.Pop)
                    .takeIf { section.feature != null && lifecycleState == Lifecycle.State.RESUMED },
                onBack = { openSection(MainSection.Profile, SectionMotion.Pop) },
                rtl = rtl,
            ) { destination ->
                val sectionState = destination.section
                pageStates.SaveableStateProvider("${sectionState.name}:${sessionsState.bot?.id.orEmpty()}") {
                    when (sectionState) {
                        MainSection.Chats -> SessionsSection(
                            viewModel = sessions,
                            state = sessionsState,
                            onOpenSession = openPreparedSession,
                            onSessionCreated = prepareCreatedSession,
                            onPrefillSession = onPrefillSession,
                            onConfigureExample = { onOpenManagement(sessionsState.bot?.id.orEmpty(), exampleSettingsPage(it)) },
                            onBarExpandedChange = { navigation.barExpanded = it },
                            onBotSettings = { openSection(MainSection.Profile, SectionMotion.Push) },
                            scheduleContent = { BotFeatureScreen(featureState.forScreen(sessionsState.bot?.id.orEmpty(), BotFeature.Schedules, features), features, showTitle = false,
                                onOpenSession = { openPreparedSession(sessionsState.bot?.id.orEmpty(), it) }) },
                            fileContent = { BotFeatureScreen(featureState.forScreen(sessionsState.bot?.id.orEmpty(), BotFeature.Files, features), features, showTitle = false) },
                            onOpenFolder = { folder ->
                                features.openFolder(sessionsState.bot?.id.orEmpty(), folder.path ?: "/data")
                                sessions.selectTab(dev.memoh.feature.sessions.BotTab.Files)
                            },
                        )

                        MainSection.Profile -> ProfileScreen(
                            settings = settings,
                            updates = updates,
                            bot = sessionsState.bot,
                            bots = sessionsState.bots,
                            onSelectBot = sessions::selectBot,
                            onOpenSettings = onOpenSettings,
                        )
                        MainSection.Terminal, MainSection.Desktop, MainSection.Browser -> WorkspaceScreen(
                            sessionsState.bot?.id.orEmpty(), sessionsState.bot?.displayName ?: sessionsState.bot?.name.orEmpty(),
                            WorkspaceSurface.valueOf(sectionState.name), workspace, bottomControlSpace = true)
                        else -> if (sectionState.feature != null) BotFeatureScreen(
                            featureState.forScreen(sessionsState.bot?.id.orEmpty(), sectionState.feature, features), features,
                            onBack = { openSection(MainSection.Profile, SectionMotion.Pop) },
                            onOpenConnectors = { onOpenManagement(sessionsState.bot?.id.orEmpty(), ManagementPage.Connectors) },
                            onTryApp = { name -> features.startAppDemo(name) { created, prompt -> onPrefillSession(sessionsState.bot?.id.orEmpty(), created.id, prompt) } },
                            onOpenSession = { openPreparedSession(sessionsState.bot?.id.orEmpty(), it) })
                        else PendingSectionScreen(section = sectionState)
                    }
                }
            } }

        }
    }
}

/** Shares the bar's overlay and transition while retaining the MAIN-owned ViewModels. */
@Composable
private fun NewSessionCornerAction(owner: androidx.navigation.NavBackStackEntry,
    navigation: SectionNavigationState, onOpenSession: (String, String) -> Unit,
    modifier: Modifier = Modifier) {
    val sessions: SessionsViewModel = hiltViewModel(owner)
    val chat: ChatViewModel = hiltViewModel(owner)
    val state by sessions.state.collectAsState()
    NewSessionCornerAction(state, navigation, onClick = {
        sessions.createSession { created ->
            val botId = state.bot?.id.orEmpty()
            chat.open(botId, created.id, created)
            onOpenSession(botId, created.id)
        }
    }, modifier = modifier)
}

@Composable
internal fun NewSessionCornerAction(state: dev.memoh.feature.sessions.SessionsUiState,
    navigation: SectionNavigationState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    // Compose the action with the switcher on the very first shell frame. Bot
    // readiness changes its availability, rather than starting a second entrance.
    val visible = navigation.destination.section == MainSection.Chats &&
        state.tab == dev.memoh.feature.sessions.BotTab.Chats && !state.selecting &&
        (state.bot != null || !state.initialized)
    androidx.compose.animation.AnimatedVisibility(visible, modifier,
        enter = MemohMotion.controlEnter(), exit = MemohMotion.controlExit()) {
        MemohCornerFab(Icons.Filled.Add, "新建会话", onClick,
            collapsed = !navigation.barExpanded,
            enabled = state.bot != null && !state.creating && !state.deletingSelected)
    }
}

private fun BotFeatureState.forScreen(botId: String, feature: BotFeature, viewModel: BotFeatureViewModel): BotFeatureState =
    if (this.botId == botId && this.feature == feature) this
    else viewModel.cachedState(botId, feature)
        ?: BotFeatureState(botId = botId, feature = feature, loading = botId.isNotBlank())

@Composable
private fun SessionsSection(
    viewModel: SessionsViewModel,
    state: dev.memoh.feature.sessions.SessionsUiState,
    onOpenSession: (botId: String, sessionId: String) -> Unit,
    onSessionCreated: (String, dev.memoh.core.model.Session) -> Unit,
    onPrefillSession: (String, String, String) -> Unit,
    onConfigureExample: (String) -> Unit,
    onBarExpandedChange: (Boolean) -> Unit,
    onBotSettings: () -> Unit,
    scheduleContent: @Composable () -> Unit,
    fileContent: @Composable () -> Unit,
    onOpenFolder: (dev.memoh.core.model.Workdir) -> Unit,
) {
    val folders: dev.memoh.feature.sessions.FolderEditorViewModel = hiltViewModel()
    val folderState by folders.state.collectAsState()
    var folderEditorOpen by remember(state.bot?.id) { mutableStateOf(false) }
    var examplesOpen by rememberSaveable(state.bot?.id) { mutableStateOf(false) }
    if (examplesOpen) dev.memoh.core.designsystem.component.ChatExampleGallery(state.exampleCapabilities, loading = state.examplesLoading, onPick = { example ->
        examplesOpen = false
        val missing = example.missing(state.exampleCapabilities)
        if (missing.isNotEmpty()) onConfigureExample(missing.first())
        else viewModel.createSession { created ->
            onSessionCreated(state.bot?.id.orEmpty(), created)
            onPrefillSession(state.bot?.id.orEmpty(), created.id, example.prompt)
        }
    }, onDismiss = { examplesOpen = false })
    DisposableEffect(folders) { onDispose { folders.stop() } }
    LaunchedEffect(folderState.saved, folderEditorOpen) {
        if (folderEditorOpen && folderState.saved) { folderEditorOpen = false; folders.stop(); viewModel.refresh() }
    }
    if (folderEditorOpen) dev.memoh.feature.sessions.FolderEditorSheet(folderState, folders) { folderEditorOpen = false; folders.stop() }
    SessionsScreen(
        state = state,
        onSelectBot = viewModel::selectBot,
        onOpenSession = { session ->
            onOpenSession(state.bot?.id.orEmpty(), session.id)
        },
        onRename = viewModel::rename,
        onBeginRename = viewModel::beginRename,
        onCancelRename = viewModel::cancelRename,
        onBeginDelete = viewModel::beginDelete,
        onCancelDelete = viewModel::cancelDelete,
        onConfirmDelete = viewModel::delete,
        onBeginSelection = viewModel::beginSelection,
        onToggleSelection = viewModel::toggleSelection,
        onSelectVisible = viewModel::selectVisible,
        onCancelSelection = viewModel::cancelSelection,
        onDeleteSelected = viewModel::deleteSelected,
        onOpenExamples = { viewModel.loadExampleCapabilities(); examplesOpen = true },
        onDismissError = viewModel::dismissError,
        onRetry = viewModel::refresh,
        onLoadMore = viewModel::loadMore,
        onSearchAllTitles = viewModel::searchAllTitles,
        onStopTitleSearch = viewModel::stopTitleSearch,
        onSelectTab = viewModel::selectTab,
        onQueryChange = viewModel::setQuery,
        onBotSettings = onBotSettings,
        scheduleContent = scheduleContent,
        fileContent = fileContent,
        onOpenFolder = onOpenFolder,
        onCreateFolder = { folders.open(state.bot?.id.orEmpty(), null); folderEditorOpen = true },
        onEditFolder = { folder -> folders.open(state.bot?.id.orEmpty(), folder); folderEditorOpen = true },
        onNewFolderSession = { folder -> viewModel.createSession(folder.id) {
            onSessionCreated(state.bot?.id.orEmpty(), it)
            onOpenSession(state.bot?.id.orEmpty(), it.id)
        } },
        onBarExpandedChange = onBarExpandedChange,
    )
}

private fun exampleSettingsPage(capability: String): ManagementPage = when (capability) {
    "web_search" -> ManagementPage.Services
    "workspace" -> ManagementPage.Workspace
    "email" -> ManagementPage.Connectors
    "channel" -> ManagementPage.Channels
    else -> ManagementPage.Bot
}
