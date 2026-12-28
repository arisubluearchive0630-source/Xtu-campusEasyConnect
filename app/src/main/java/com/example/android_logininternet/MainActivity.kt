package com.example.android_logininternet

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.example.android_logininternet.background.CampusLoginService
import com.example.android_logininternet.ui.HomeScreen
import com.example.android_logininternet.ui.theme.Android_logininternetTheme
import com.example.android_logininternet.vm.LoginViewModel

class MainActivity : ComponentActivity() {
    private val loginViewModel: LoginViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            Android_logininternetTheme {
                HomeScreen(loginViewModel)
            }
        }
    }

    override fun onStart() {
        CampusLoginService.setAppVisible(true)
        super.onStart()
    }

    override fun onStop() {
        if (CampusLoginService.running.value) loginViewModel.handoffToBackground()
        super.onStop()
        CampusLoginService.setAppVisible(false)
    }
}
