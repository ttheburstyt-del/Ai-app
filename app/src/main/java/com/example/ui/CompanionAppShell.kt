package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.R
import com.example.data.CompanionAiEngine
import com.example.data.CompanionRepository
import com.example.firebase.signOutUser
import com.example.viewmodel.CompanionViewModel
import com.google.firebase.firestore.FirebaseFirestore

private enum class CompanionTab(
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
) {
    CHAT(R.string.nav_chat, Icons.Rounded.Forum, Icons.Outlined.Forum, "nav_tab_chat"),
    MEMORY(R.string.nav_memory, Icons.Rounded.Memory, Icons.Outlined.Memory, "nav_tab_memory"),
    PERSONA(R.string.nav_persona, Icons.Rounded.Person, Icons.Outlined.Person, "nav_tab_persona")
}

@Composable
fun CompanionAppShell(
    currentUserId: String,
    userDisplayName: String?,
    userEmail: String?
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val viewModel: CompanionViewModel = viewModel(
        key = currentUserId,
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) {
                    "APPLICATION_KEY missing from CreationExtras"
                }
                val databaseId = app.getString(R.string.firestore_database_id)
                val db = FirebaseFirestore.getInstance(databaseId)
                CompanionViewModel(
                    repository = CompanionRepository(db),
                    aiEngine = CompanionAiEngine(),
                    currentUserId = currentUserId,
                    defaultDisplayName = userDisplayName.orEmpty().substringBefore(" ")
                )
            }
        }
    )

    var selectedTab by rememberSaveable { mutableStateOf(CompanionTab.CHAT) }

    // Return to Chat tab on system Back when viewing secondary tabs
    BackHandler(enabled = selectedTab != CompanionTab.CHAT) {
        selectedTab = CompanionTab.CHAT
    }

    val handleSignOut: () -> Unit = {
        signOutUser(
            credentialManager = credentialManager,
            scope = scope
        )
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        if (useRail) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                ) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        CompanionTab.entries.forEach { tab ->
                            val selected = selectedTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { selectedTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(id = tab.labelRes)
                                    )
                                },
                                label = { Text(stringResource(id = tab.labelRes)) },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }

                    CompanionTabContent(
                        selectedTab = selectedTab,
                        viewModel = viewModel,
                        userEmail = userEmail,
                        onOpenMemories = { selectedTab = CompanionTab.MEMORY },
                        onSignOutClick = handleSignOut,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        } else {
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets.safeDrawing,
                bottomBar = {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        windowInsets = WindowInsets.navigationBars
                    ) {
                        CompanionTab.entries.forEach { tab ->
                            val selected = selectedTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { selectedTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(id = tab.labelRes)
                                    )
                                },
                                label = { Text(stringResource(id = tab.labelRes)) },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }
            ) { innerPadding ->
                CompanionTabContent(
                    selectedTab = selectedTab,
                    viewModel = viewModel,
                    userEmail = userEmail,
                    onOpenMemories = { selectedTab = CompanionTab.MEMORY },
                    onSignOutClick = handleSignOut,
                    modifier = Modifier.padding(innerPadding)
                )
            }
        }
    }
}

@Composable
private fun CompanionTabContent(
    selectedTab: CompanionTab,
    viewModel: CompanionViewModel,
    userEmail: String?,
    onOpenMemories: () -> Unit,
    onSignOutClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    when (selectedTab) {
        CompanionTab.CHAT -> ChatScreen(
            viewModel = viewModel,
            onOpenMemories = onOpenMemories,
            modifier = modifier
        )
        CompanionTab.MEMORY -> MemoryVaultScreen(
            viewModel = viewModel,
            modifier = modifier
        )
        CompanionTab.PERSONA -> PersonaSettingsScreen(
            viewModel = viewModel,
            userEmail = userEmail,
            onSignOutClick = onSignOutClick,
            modifier = modifier
        )
    }
}
