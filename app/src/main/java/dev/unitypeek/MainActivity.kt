package dev.unitypeek

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import dev.unitypeek.ui.UnityPeekTheme

class MainActivity : ComponentActivity() {

    /**
     * Android 9 及以下把文件写入公共 Download 目录需要存储权限。
     * 必须在 onCreate 之前（即 STARTED 之前）注册 launcher。
     */
    private val storagePermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* 结果无需特殊处理，导出失败时 UI 会给出提示 */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }

        setContent {
            UnityPeekTheme {
                Surface(modifier = Modifier.fillMaxSize().systemBarsPadding()) {
                    MainScreen()
                }
            }
        }
    }
}