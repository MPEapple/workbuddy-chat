package com.workbuddy.chat

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import com.workbuddy.chat.ui.ChatScreen
import com.workbuddy.chat.ui.SettingsScreen
import com.workbuddy.chat.ui.WorkBuddyTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            WorkBuddyTheme {
                val vm: ChatViewModel = viewModel()
                var settingsOpen by rememberSaveable { mutableStateOf(false) }

                if (settingsOpen) {
                    SettingsScreen(vm = vm, onClose = { settingsOpen = false })
                } else {
                    ChatScreen(vm = vm, onOpenSettings = { settingsOpen = true })
                }
            }
        }
    }
}
