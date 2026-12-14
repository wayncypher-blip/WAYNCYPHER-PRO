package com.wayncypher.app

import android.Manifest
import android.app.RecoverableSecurityException
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels

class MainActivity : ComponentActivity() {
    val vm: WayVM by viewModels()
    private val h = Handler(Looper.getMainLooper())
    private val reloadRun = Runnable { vm.refresh() }

    private val mediaObserver = object : ContentObserver(h) {
        override fun onChange(selfChange: Boolean) {
            h.removeCallbacks(reloadRun)
            h.postDelayed(reloadRun, 800)
        }
    }

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.updatePermStatus(this)
        vm.refresh()
    }

    private val senderLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == RESULT_OK) vm.pending?.invoke()
        vm.pending = null
        vm.refresh()
    }

    val openFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { handleExternalUri(it) }
    }

    private fun displayNameOf(uri: Uri): String {
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0) ?: "File"
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "File"
    }

    private fun handleExternalUri(uri: Uri) {
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val mime = contentResolver.getType(uri)?.lowercase() ?: ""
        val name = displayNameOf(uri)
        val ext = name.substringAfterLast('.', "").lowercase()
        val isAudio = mime.startsWith("audio/") || ext in setOf("mp3", "wav", "m4a", "aac", "flac", "ogg", "opus", "wma")
        if (isAudio) {
            vm.playUri(uri.toString(), name.substringBeforeLast('.'))
        } else {
            startActivity(VideoActivity.intent(this, listOf(uri.toString()), listOf(name), 0))
        }
    }

    fun requestMediaPermissions() {
        val p = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            p += listOf(
                Manifest.permission.READ_MEDIA_AUDIO,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.POST_NOTIFICATIONS
            )
            if (Build.VERSION.SDK_INT >= 34) p += Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        } else {
            p += Manifest.permission.READ_EXTERNAL_STORAGE
            if (Build.VERSION.SDK_INT <= 29) p += Manifest.permission.WRITE_EXTERNAL_STORAGE
        }
        permLauncher.launch(p.toTypedArray())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestMediaPermissions()
        runCatching {
            contentResolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, mediaObserver)
            contentResolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, mediaObserver)
        }
        vm.refresh()
        if (intent?.action == Intent.ACTION_VIEW && intent.data != null) {
            handleExternalUri(intent.data!!)
        }
        setContent { WayRoot(vm, this) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Intent.ACTION_VIEW && intent.data != null) {
            handleExternalUri(intent.data!!)
        }
    }

    override fun onResume() {
        super.onResume()
        vm.updatePermStatus(this)
        vm.reloadVideoStats()
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null)
        runCatching { contentResolver.unregisterContentObserver(mediaObserver) }
        super.onDestroy()
    }

    /** Runs [action] (a MediaStore write) after obtaining the user's write grant when the OS requires it. */
    fun requestWrite(uri: Uri, action: () -> Unit) {
        if (Build.VERSION.SDK_INT >= 30) {
            vm.pending = action
            senderLauncher.launch(IntentSenderRequest.Builder(MediaStore.createWriteRequest(contentResolver, listOf(uri)).intentSender).build())
        } else try {
            action(); vm.refresh()
        } catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= 29 && e is RecoverableSecurityException) {
                vm.pending = action
                senderLauncher.launch(IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender).build())
            }
        }
    }

    fun requestDelete(uri: Uri, onDone: () -> Unit = {}) {
        if (Build.VERSION.SDK_INT >= 30) {
            vm.pending = onDone
            senderLauncher.launch(IntentSenderRequest.Builder(MediaStore.createDeleteRequest(contentResolver, listOf(uri)).intentSender).build())
        } else try {
            contentResolver.delete(uri, null, null); onDone(); vm.refresh()
        } catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= 29 && e is RecoverableSecurityException) {
                vm.pending = { contentResolver.delete(uri, null, null); onDone() }
                senderLauncher.launch(IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender).build())
            }
        }
    }
}
