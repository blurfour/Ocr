package com.example.ocr2

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.ocr2.ui.theme.Ocr2Theme
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            Ocr2Theme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    OcrScreen(modifier = Modifier.padding(innerPadding))
                }
            }
        }
    }
}

@Composable
private fun OcrScreen(modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var hasCameraPermission by remember { mutableStateOf(false) }
    val snackHostState = remember { SnackbarHostState() }
    var ocrText by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }

    val permissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    LaunchedEffect(Unit) {
        hasCameraPermission = ContextCompat.checkSelfPermission(
            context, Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val scanLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val data: Intent? = result.data
        val scannerResult = GmsDocumentScanningResult.fromActivityResultIntent(data)
        if (result.resultCode == Activity.RESULT_OK && scannerResult != null) {
            // 取得したページ（補正画像）でOCR
            val pageUris: List<Uri> = buildList {
                scannerResult.pages?.forEach { page ->
                    // 補正済みの画像URIを優先
                    val corrected: Uri? = page.imageUri
                    if (corrected != null) add(corrected)
                }
            }
            if (pageUris.isNotEmpty()) {
                runOcr(
                    scope = scope,
                    context = context,
                    uris = pageUris,
                    onStart = { isLoading = true; ocrText = "" },
                    onSuccess = {
                    isLoading = false; ocrText = it
                }, onError = { e ->
                    isLoading = false
                    scope.launch { snackHostState.showSnackbar(e.message ?: "OCRに失敗しました") }
                }
                )
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(PaddingValues(16.dp)),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        SnackbarHost(hostState = snackHostState)
        Button(onClick = {
            if (!hasCameraPermission) {
                permissionLauncher.launch(Manifest.permission.CAMERA)
                return@Button
            }
            val activity = (context as? Activity)
            if (activity == null) {
                scope.launch { snackHostState.showSnackbar("Activityが取得できませんでした") }
                return@Button
            }
            launchDocumentScanner(activity = activity, scope = scope, onIntent = { request ->
                scanLauncher.launch(request)
            }, onError = { e ->
                scope.launch { snackHostState.showSnackbar(e.message ?: "スキャナの起動に失敗しました") }
            })
        }) {
            Text(text = if (isLoading) "処理中..." else "スキャン開始")
        }

        if (isLoading) {
            CircularProgressIndicator()
        }

        Text(text = if (ocrText.isBlank()) "ここにOCR結果が表示されます" else ocrText)
    }
}

private fun launchDocumentScanner(
    activity: Activity,
    scope: CoroutineScope,
    onIntent: (IntentSenderRequest) -> Unit,
    onError: (Throwable) -> Unit
) {
    // スキャナオプション: 単一/複数ページ、ギャラリー保存など必要に応じて設定
    val options = GmsDocumentScannerOptions.Builder()
        .setGalleryImportAllowed(true)
        .setPageLimit(10) // 厚い本でもページ分割に耐えるよう上限は適宜調整
        .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
        .build()

    val scanner = GmsDocumentScanning.getClient(options)
    scanner.getStartScanIntent(activity)
        .addOnSuccessListener { intentSender ->
            onIntent(IntentSenderRequest.Builder(intentSender).build())
        }
        .addOnFailureListener { e -> onError(e) }
}

private fun runOcr(
    scope: CoroutineScope,
    context: android.content.Context,
    uris: List<Uri>,
    onStart: () -> Unit,
    onSuccess: (String) -> Unit,
    onError: (Exception) -> Unit
) {
    onStart()
    scope.launch(Dispatchers.IO) {
        try {
            val recognizer = TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
            val sb = StringBuilder()
            for (uri in uris) {
                val image = InputImage.fromFilePath(context, uri)
                val result = recognizer.process(image).await()
                sb.appendLine(result.text)
                sb.appendLine()
            }
            onSuccess(sb.toString())
        } catch (e: Exception) {
            onError(e)
        }
    }
}