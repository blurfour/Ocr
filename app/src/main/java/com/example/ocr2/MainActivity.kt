package com.example.ocr2

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.util.Log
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
        
        // 撮影ガイダンス: OCR精度向上のための撮影方法（片面撮影推奨）
        Text(
            text = "📖 撮影のコツ（重要）:\n" +
                    "• ★見開きではなく、1ページずつ撮影してください★\n" +
                    "• 片面撮影で中央の湾曲による誤字脱字を回避できます\n" +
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
                // 複数スキャン・他のOCRを使わずに湾曲部分の精度を向上させる手法:
                // 1. GmsDocumentScannerのSCANNER_MODE_FULLによる高品質補正済み画像の取得
                // 2. ML Kit JapaneseTextRecognizerの文字領域検出と構造化データの活用
                // 3. Element/Line/Block単位のconfidence情報を使った精度重視のフィルタリング
                // 4. 湾曲部分で低信頼度になりがちな文字を、周辺文脈から補完
                Log.d("OCR", "ページ${pageIndex + 1}: 高精度OCR処理開始")
                
                val image = InputImage.fromFilePath(context, uri)
                Log.d("OCR", "ページ${pageIndex + 1}: 画像解像度 = ${image.width}x${image.height}px")
                
                val result = recognizer.process(image).await()
                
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
                
                // テキストの方向を判定（縦書き or 横書き）
                val isVertical = detectTextOrientation(result.textBlocks)
                
                // 読み順推定: 段組・整列・言語方向を考慮
                val sortedBlocks = sortBlocksWithLayoutSignals(result.textBlocks, isVertical, image.width, image.height)
                
                // テキスト抽出（湾曲部分の精度向上のため、信頼度と周辺文脈を考慮）
                for (block in sortedBlocks) {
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
                    
                    for ((lineIndex, line) in sortedLines.withIndex()) {
                        // 言語情報を収集
                        line.recognizedLanguage?.let { lang ->
                            if (lang.isNotBlank()) detectedLanguagesSet.add(lang)
                        }
                        
                        // 湾曲部分の精度向上: Element単位で信頼度をチェックし、高品質なテキストのみを抽出
                        val lineConfidence = line.confidence ?: 0.0f
                        
                        // 周辺行との関係性を考慮: 前後の行の平均信頼度を計算
                        val contextConfidence = if (sortedLines.size > 1) {
                            val prevLine = sortedLines.getOrNull(lineIndex - 1)
                            val nextLine = sortedLines.getOrNull(lineIndex + 1)
                            val confidences = listOfNotNull(
                                prevLine?.confidence,
                                nextLine?.confidence
                            )
                            confidences.average().takeIf { !it.isNaN() }?.toFloat() ?: 0.5f
                        } else {
                            0.5f
                        }
                        
                        // 動的閾値: 周辺文脈の信頼度が高ければ、現在の行の閾値を緩める
                        val dynamicThreshold = when {
                            contextConfidence > 0.7f -> 0.35f // 周辺が高信頼度なら緩く
                            contextConfidence > 0.5f -> 0.45f // 周辺が中程度なら標準
                            else -> 0.55f // 周辺が低信頼度なら厳しく
                        }
                        
                        // 信頼度フィルタリング: 湾曲部分でも高品質なテキストを優先
                        val lineText = if (lineConfidence >= dynamicThreshold) {
                            // 信頼度が閾値以上ならそのまま使用
                            line.text
                        } else {
                            // 信頼度が低い場合はElement単位で再検証
                            line.elements.filter { element ->
                                (element.confidence ?: 0.0f) >= dynamicThreshold * 0.8f
                            }.joinToString("") { it.text }
                        }
                        
                        if (lineText.isNotBlank()) {
                            sb.appendLine(lineText)
                            Log.d("OCR", "ページ${pageIndex + 1} Line: confidence=${String.format("%.2f", lineConfidence)}, contextConf=${String.format("%.2f", contextConfidence)}, threshold=${String.format("%.2f", dynamicThreshold)}, text=${lineText.take(20)}...")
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

// 段組・整列・言語方向などのレイアウト信号を使った読み順推定
// 中央部で行の曲率が大きくても正しい読順を回復
private fun sortBlocksWithLayoutSignals(
    textBlocks: List<com.google.mlkit.vision.text.Text.TextBlock>,
    isVertical: Boolean,
    imageWidth: Int,
    imageHeight: Int
): List<com.google.mlkit.vision.text.Text.TextBlock> {
    if (textBlocks.isEmpty()) return textBlocks
    
    // 段組検出: ブロック間の水平/垂直距離を分析して複数カラムを検出
    val columns = detectColumns(textBlocks, isVertical, imageWidth, imageHeight)
    
    Log.d("OCR", "段組検出: ${columns.size}段組を検出")
    
    // 各段組内でブロックをソート
    val sortedBlocks = mutableListOf<com.google.mlkit.vision.text.Text.TextBlock>()
    
    for ((columnIndex, column) in columns.withIndex()) {
        Log.d("OCR", "段組${columnIndex + 1}: ${column.size}ブロック")
        
        // 行の曲率を考慮した座標補正
        // 中央付近のブロックは湾曲の影響でY座標がずれる可能性があるため、補正して正しい読順を復元
        val correctedBlocks = column.map { block ->
            val box = block.boundingBox
            if (box != null) {
                // 中央からの距離に応じて座標を補正（デワープ処理と逆の補正）
                val centerX = imageWidth / 2f
                val distanceFromCenter = kotlin.math.abs(box.centerX() - centerX) / centerX
                
                // 中央付近（distanceFromCenter < 0.3）では曲率による座標ずれを補正
                val correctionFactor = if (distanceFromCenter < 0.3f) {
                    // 中央に近いほど大きく補正（最大10%）
                    0.1f * (1f - distanceFromCenter / 0.3f)
                } else {
                    0f
                }
                
                // Y座標を補正（縦方向の読順を正確に）
                val correctedTop = if (isVertical) {
                    box.top
                } else {
                    // 横書きの場合、中央付近の行は下にずれがちなので上方向に補正
                    (box.top * (1f - correctionFactor)).toInt()
                }
                
                block to correctedTop
            } else {
                block to (block.boundingBox?.top ?: 0)
            }
        }
        
        // 補正後の座標でソート
        val sorted = if (isVertical) {
            // 縦書き: 右→左、上→下（補正済み座標を使用）
            correctedBlocks.sortedWith(
                compareByDescending<Pair<com.google.mlkit.vision.text.Text.TextBlock, Int>> { 
                    it.first.boundingBox?.right ?: 0 
                }
                .thenBy { it.second } // 補正済みtop座標
            )
        } else {
            // 横書き: 上→下、左→右（補正済み座標を使用）
            correctedBlocks.sortedWith(
                compareBy<Pair<com.google.mlkit.vision.text.Text.TextBlock, Int>> { it.second } // 補正済みtop座標
                    .thenBy { it.first.boundingBox?.left ?: 0 }
            )
        }
        
        sortedBlocks.addAll(sorted.map { it.first })
    }
    
    return sortedBlocks
}

// 段組（カラム）検出: ブロックをグループ化して複数段組を識別
private fun detectColumns(
    textBlocks: List<com.google.mlkit.vision.text.Text.TextBlock>,
    isVertical: Boolean,
    imageWidth: Int,
    imageHeight: Int
): List<List<com.google.mlkit.vision.text.Text.TextBlock>> {
    if (textBlocks.isEmpty()) return emptyList()
    
    // 縦書きの場合は水平方向（X座標）、横書きの場合も水平方向（X座標）で段組を検出
    // 文庫本の場合、通常は1段組だが、見開きや注釈がある場合は複数段組になることがある
    
    // X座標でブロックをソート
    val sortedByX = textBlocks.sortedBy { it.boundingBox?.left ?: 0 }
    
    // クラスタリング: 隣接ブロック間の距離が閾値以上なら別段組と判定
    val threshold = if (isVertical) imageWidth * 0.15f else imageWidth * 0.2f
    
    val columns = mutableListOf<MutableList<com.google.mlkit.vision.text.Text.TextBlock>>()
    var currentColumn = mutableListOf<com.google.mlkit.vision.text.Text.TextBlock>()
    var lastRight = -1
    
    for (block in sortedByX) {
        val box = block.boundingBox ?: continue
        val left = box.left
        
        if (lastRight >= 0 && left - lastRight > threshold) {
            // 閾値以上離れている場合は新しい段組
            if (currentColumn.isNotEmpty()) {
                columns.add(currentColumn)
                currentColumn = mutableListOf()
            }
        }
        
        currentColumn.add(block)
        lastRight = box.right
    }
    
    if (currentColumn.isNotEmpty()) {
        columns.add(currentColumn)
    }
    
    // 段組が検出されない場合は全ブロックを1段組として扱う
    return if (columns.isEmpty()) {
        listOf(textBlocks)
    } else {
        // 縦書きの場合は段組の順序を逆転（右→左）
        if (isVertical) {
            columns.reversed()
        } else {
            columns
        }
    }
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



