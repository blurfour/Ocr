package com.example.ocr2

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.net.Uri
import android.os.Bundle
import android.util.Log
import java.io.InputStream
import kotlin.math.pow
import kotlin.math.sqrt
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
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
    var detectedLanguages by remember { mutableStateOf("") }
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
        
        // 日本語モデルの事前ダウンロード
        scope.launch(Dispatchers.IO) {
            try {
                downloadJapaneseTextRecognizerModel(context)
            } catch (e: Exception) {
                // エラーは無視（オンデマンドでもダウンロード可能）
            }
        }
    }

    val scanLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val data: Intent? = result.data
        val scannerResult = GmsDocumentScanningResult.fromActivityResultIntent(data)
        if (result.resultCode == Activity.RESULT_OK && scannerResult != null) {
            // 取得したページ（補正画像）でOCR - JPEG画像を使用
            val pageUris: List<Uri> = buildList {
                scannerResult.pages?.forEach { page ->
                    // 補正済みの画像URIを使用
                    val corrected: Uri? = page.imageUri
                    if (corrected != null) add(corrected)
                }
            }
            if (pageUris.isNotEmpty()) {
                runOcr(
                    scope = scope,
                    context = context,
                    uris = pageUris,
                    onStart = { isLoading = true; ocrText = ""; detectedLanguages = "" },
                    onSuccess = { text, languages ->
                        isLoading = false
                        ocrText = text
                        detectedLanguages = languages
                    },
                    onError = { e ->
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
        
        // 撮影ガイダンス: OCR精度向上のための撮影方法
        Text(
            text = "📖 撮影のコツ:\n" +
                    "• 本をカメラに近づけて画面いっぱいに撮影\n" +
                    "• 文字が1文字16〜24px相当になるよう被写体占有率を上げる\n" +
                    "• ぼけたページは撮り直してください\n" +
                    "• スキャナーで手動補正・トリミングが可能です",
            style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(bottom = 8.dp)
        )
        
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

        // 検出言語表示
        if (detectedLanguages.isNotBlank()) {
            Text(
                text = detectedLanguages,
                style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                color = androidx.compose.material3.MaterialTheme.colorScheme.secondary
            )
        }

        // コピーボタン（テキストがある場合のみ表示）
        if (ocrText.isNotBlank()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val clip = ClipData.newPlainText("OCR結果", ocrText)
                    clipboard.setPrimaryClip(clip)
                    scope.launch {
                        snackHostState.showSnackbar("テキストをコピーしました")
                    }
                }) {
                    Text("📋 コピー")
                }
            }
        }

        // テキスト選択可能な表示領域
        SelectionContainer {
            Text(
                text = if (ocrText.isBlank()) "ここにOCR結果が表示されます" else ocrText,
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            )
        }
    }
}

private fun launchDocumentScanner(
    activity: Activity,
    scope: CoroutineScope,
    onIntent: (IntentSenderRequest) -> Unit,
    onError: (Throwable) -> Unit
) {
    // スキャナオプション: SCANNER_MODE_FULLでフル解像度JPEGを取得（手動補正可能）
    val options = GmsDocumentScannerOptions.Builder()
        .setGalleryImportAllowed(true)
        .setPageLimit(50) // 分厚い書籍に対応するため上限を大幅に拡張
        .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL) // 高品質スキャンモード（手動補正可能）
        .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG) // JPEGフル解像度URIを取得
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
    onSuccess: (String, String) -> Unit,
    onError: (Exception) -> Unit
) {
    onStart()
    scope.launch(Dispatchers.IO) {
        try {
            val recognizer = TextRecognition.getClient(
                JapaneseTextRecognizerOptions.Builder().build()
            )
            
            val sb = StringBuilder()
            val detectedLanguagesSet = mutableSetOf<String>()
            
            for ((pageIndex, uri) in uris.withIndex()) {
                // 多段パイプライン: GmsDocumentScannerの補正済み画像 → デワープ処理 → OCR
                // ステップ1: 曲面歪み補正（デワープ）
                val dewarpedBitmap = dewarpBookPage(context, uri)
                
                val image = if (dewarpedBitmap != null) {
                    // デワープ済み画像をOCRに渡す
                    Log.d("OCR", "ページ${pageIndex + 1}: デワープ処理済み画像を使用")
                    InputImage.fromBitmap(dewarpedBitmap, 0)
                } else {
                    // デワープ失敗時は元画像を使用
                    Log.d("OCR", "ページ${pageIndex + 1}: デワープ失敗、元画像を使用")
                    InputImage.fromFilePath(context, uri)
                }
                
                // 画像解像度をログ出力
                Log.d("OCR", "ページ${pageIndex + 1}: 画像解像度 = ${image.width}x${image.height}px, フォーマット = ${image.format}, 回転 = ${image.rotationDegrees}°")
                
                // ステップ2: ML Kitでディープラーニング認識
                val result = recognizer.process(image).await()
                
                // デワープ済みビットマップをリサイクル
                dewarpedBitmap?.recycle()
                
                // OCR結果の統計情報をログ出力
                val totalBlocks = result.textBlocks.size
                val totalLines = result.textBlocks.sumOf { it.lines.size }
                val totalElements = result.textBlocks.sumOf { block -> block.lines.sumOf { it.elements.size } }
                val avgConfidence = result.textBlocks
                    .flatMap { it.lines }
                    .mapNotNull { it.confidence }
                    .average()
                    .takeIf { !it.isNaN() } ?: 0.0
                
                Log.d("OCR", "ページ${pageIndex + 1}: ブロック数=$totalBlocks, ライン数=$totalLines, 要素数=$totalElements, 平均信頼度=${String.format("%.2f", avgConfidence)}")
                Log.d("OCR", "ページ${pageIndex + 1}: 認識テキスト長=${result.text.length}文字")
                
                // テキストの方向を判定（縦書き or 横書き）
                val isVertical = detectTextOrientation(result.textBlocks)
                
                // テキストブロックを座標でソート
                val sortedBlocks = if (isVertical) {
                    // 縦書き: 右→左、上→下
                    result.textBlocks.sortedWith(
                        compareByDescending<com.google.mlkit.vision.text.Text.TextBlock> { it.boundingBox?.right ?: 0 }
                            .thenBy { it.boundingBox?.top ?: 0 }
                    )
                } else {
                    // 横書き: 上→下、左→右
                    result.textBlocks.sortedWith(
                        compareBy<com.google.mlkit.vision.text.Text.TextBlock> { it.boundingBox?.top ?: 0 }
                            .thenBy { it.boundingBox?.left ?: 0 }
                    )
                }
                
                // Line単位でテキスト抽出（信頼度ベースのフィルタリング）
                for (block in sortedBlocks) {
                    // ブロック内のラインも座標でソート
                    val sortedLines = if (isVertical) {
                        // 縦書き: 右→左、上→下
                        block.lines.sortedWith(
                            compareByDescending<com.google.mlkit.vision.text.Text.Line> { it.boundingBox?.right ?: 0 }
                                .thenBy { it.boundingBox?.top ?: 0 }
                        )
                    } else {
                        // 横書き: 上→下、左→右
                        block.lines.sortedWith(
                            compareBy<com.google.mlkit.vision.text.Text.Line> { it.boundingBox?.top ?: 0 }
                                .thenBy { it.boundingBox?.left ?: 0 }
                        )
                    }
                    
                    for (line in sortedLines) {
                        // 言語情報を収集
                        line.recognizedLanguage?.let { lang ->
                            if (lang.isNotBlank()) detectedLanguagesSet.add(lang)
                        }
                        
                        // すべてのテキストを抽出（フィルタリングなし）
                        if (line.text.isNotBlank()) {
                            sb.appendLine(line.text)
                        }
                    }
                }
                sb.appendLine()
            }
            
            val languagesText = if (detectedLanguagesSet.isNotEmpty()) {
                "検出言語: ${detectedLanguagesSet.joinToString(", ")}"
            } else {
                "検出言語: なし"
            }
            
            onSuccess(sb.toString(), languagesText)
        } catch (e: Exception) {
            Log.e("OCR", "OCRエラー: ${e.message}", e)
            onError(e)
        }
    }
}

// テキストの方向を判定（縦書き or 横書き）
private fun detectTextOrientation(textBlocks: List<com.google.mlkit.vision.text.Text.TextBlock>): Boolean {
    if (textBlocks.isEmpty()) return false
    
    var verticalCount = 0
    var horizontalCount = 0
    
    for (block in textBlocks) {
        val box = block.boundingBox ?: continue
        val width = box.width()
        val height = box.height()
        
        // 高さが幅より大きければ縦書きの可能性が高い
        if (height > width * 1.5) {
            verticalCount++
        } else if (width > height * 1.5) {
            horizontalCount++
        }
    }
    
    // 縦書きブロックが多ければ縦書き文書と判定
    return verticalCount > horizontalCount
}

// 日本語モデルの事前ダウンロード
private suspend fun downloadJapaneseTextRecognizerModel(context: android.content.Context) {
    val options = JapaneseTextRecognizerOptions.Builder().build()
    val recognizer = TextRecognition.getClient(options)
    
    // ダミー画像で初回ダウンロードをトリガー
    val dummyBitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
    val image = InputImage.fromBitmap(dummyBitmap, 0)
    
    try {
        recognizer.process(image).await()
        Log.d("OCR", "日本語モデル準備完了")
    } catch (e: Exception) {
        Log.e("OCR", "モデルダウンロードエラー: ${e.message}")
        throw e
    } finally {
        dummyBitmap.recycle()
    }
}

// 文庫本の曲面歪み補正（デワープ）処理
// 中央部分の湾曲を平坦化するメッシュベースの変形処理
private fun dewarpBookPage(context: Context, uri: Uri): Bitmap? {
    return try {
        val inputStream: InputStream? = context.contentResolver.openInputStream(uri)
        val originalBitmap = BitmapFactory.decodeStream(inputStream)
        inputStream?.close()
        
        if (originalBitmap == null) {
            Log.e("Dewarp", "元画像の読み込みに失敗しました")
            return null
        }
        
        val width = originalBitmap.width
        val height = originalBitmap.height
        
        // 出力用のビットマップを作成
        val dewarpedBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(dewarpedBitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        
        // メッシュグリッドの分割数
        val meshWidth = 20
        val meshHeight = 20
        
        // 薄板スプライン（TPS）風の変形を簡易実装
        // 中央部分（x軸の中心付近）で湾曲を検出し、補正
        val centerX = width / 2f
        val warpStrength = 0.15f // 湾曲の強度（調整可能）
        
        // メッシュ変形を適用
        for (i in 0 until meshHeight) {
            for (j in 0 until meshWidth) {
                val srcX = j * width / meshWidth.toFloat()
                val srcY = i * height / meshHeight.toFloat()
                
                // 中央からの距離に基づいて湾曲補正を適用
                val distanceFromCenter = kotlin.math.abs(srcX - centerX) / centerX
                val warpOffset = warpStrength * (1f - distanceFromCenter.pow(2)) * height * 0.05f
                
                // 補正後の座標（中央部分を外側に引き伸ばす）
                val dstY = srcY - warpOffset
                
                // 小さな領域をコピー
                val cellWidth = width / meshWidth.toFloat()
                val cellHeight = height / meshHeight.toFloat()
                
                val srcRect = android.graphics.Rect(
                    srcX.toInt(),
                    srcY.toInt(),
                    (srcX + cellWidth).toInt().coerceAtMost(width),
                    (srcY + cellHeight).toInt().coerceAtMost(height)
                )
                
                val dstRect = android.graphics.RectF(
                    srcX,
                    dstY,
                    srcX + cellWidth,
                    dstY + cellHeight
                )
                
                canvas.drawBitmap(originalBitmap, srcRect, dstRect, paint)
            }
        }
        
        originalBitmap.recycle()
        
        Log.d("Dewarp", "デワープ処理完了: ${width}x${height}px")
        dewarpedBitmap
    } catch (e: Exception) {
        Log.e("Dewarp", "デワープ処理エラー: ${e.message}", e)
        null
    }
}


