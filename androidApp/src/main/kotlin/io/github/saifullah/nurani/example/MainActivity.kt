package io.github.saifullah.nurani.example

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission

class MainActivity : ComponentActivity() {

    private val askFor = registerForActivityResult(RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { App() }
        // Downloads work without them, but then there is no notification, and on old versions no public folder.
        if (savedInstanceState == null) when {
            Build.VERSION.SDK_INT >= 33 -> askFor.launch(Manifest.permission.POST_NOTIFICATIONS)
            Build.VERSION.SDK_INT <= 28 -> askFor.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }
}
