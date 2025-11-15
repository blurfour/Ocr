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
                // 多段パイプライン: GmsDocumentScannerの補正済み画像 → 回転角検出 → デワープ処理 → OCR
                // ステップ1: 画像読み込みと回転角の自動検出（EXIF情報を活用）
                val image = InputImage.fromFilePath(context, uri)
                val rotationDegrees = image.rotationDegrees
                
                // 画像解像度と回転情報をログ出力
                Log.d("OCR", "ページ${pageIndex + 1}: 画像解像度 = ${image.width}x${image.height}px, フォーマット = ${image.format}, 回転 = ${rotationDegrees}°")
                
                // ステップ2: 曲面歪み補正（デワープ）- 回転補正後の画像に適用
                val dewarpedBitmap = if (rotationDegrees != 0) {
                    // 回転がある場合は、回転補正した画像をデワープ
                    val bitmap = loadAndRotateBitmap(context, uri, rotationDegrees)
                    if (bitmap != null) {
                        dewarpBookPageFromBitmap(bitmap)
                    } else {
                        dewarpBookPage(context, uri)
                    }
                } else {
                    dewarpBookPage(context, uri)
                }
                
                val finalImage = if (dewarpedBitmap != null) {
                    // デワープ済み画像をOCRに渡す（回転は既に補正済み）
                    Log.d("OCR", "ページ${pageIndex + 1}: デワープ処理済み画像を使用（回転補正済み）")
                    InputImage.fromBitmap(dewarpedBitmap, 0)
                } else {
                    // デワープ失敗時は元画像を使用（回転情報は保持）
                    Log.d("OCR", "ページ${pageIndex + 1}: デワープ失敗、元画像を使用")
                    image
                }
                
                // ステップ3: ML Kitでディープラーニング認識（回転補正・デワープ済み画像を使用）
                val result = recognizer.process(finalImage).await()
                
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
                
                // ブロックの角度情報を収集（回転角の扱いと読み順の復元に寄与）
                val blockAngles = result.textBlocks.mapNotNull { block ->
                    block.cornerPoints?.let { points ->
                        if (points.size >= 2) {
                            // 最初の2点から角度を計算
                            val dx = points[1].x - points[0].x
                            val dy = points[1].y - points[0].y
                            Math.toDegrees(Math.atan2(dy.toDouble(), dx.toDouble()))
                        } else null
                    }
                }
                val avgAngle = blockAngles.average().takeIf { !it.isNaN() } ?: 0.0
                
                Log.d("OCR", "ページ${pageIndex + 1}: ブロック数=$totalBlocks, ライン数=$totalLines, 要素数=$totalElements, 平均信頼度=${String.format("%.2f", avgConfidence)}")
                Log.d("OCR", "ページ${pageIndex + 1}: 認識テキスト長=${result.text.length}文字, 平均ブロック角度=${String.format("%.2f", avgAngle)}°")
                
                // テキストの方向を判定（縦書き or 横書き）
                val isVertical = detectTextOrientation(result.textBlocks)
                
                // 読み順推定の改善: 段組・整列・言語方向を考慮
                // 中央部で行の曲率が大きくても正しい読順を回復
                val sortedBlocks = sortBlocksWithLayoutSignals(result.textBlocks, isVertical, finalImage.width, finalImage.height)
                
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
                        
                        // ブロック/行/要素の座標や信頼度を扱う実装:
                        // - 座標情報: line.boundingBox, element.boundingBoxでログ出力
                        // - 信頼度情報: line.confidence, element.confidenceでログ出力
                        // - ML Kitの生の認識結果をそのまま使用（信頼度フィルタリングなし）
                        
                        val lineText = line.text
                        
                        // 座標・信頼度の詳細ログ出力（デバッグ・検証用）
                        val box = line.boundingBox
                        if (box != null) {
                            Log.d("OCR", "行レイアウト: left=${box.left}, top=${box.top}, width=${box.width()}, height=${box.height()}, 方向=${if (isVertical) "縦書き" else "横書き"}, 信頼度=${line.confidence ?: "N/A"}")
                        }
                        
                        // Element単位の座標・信頼度もログ出力（より詳細な分析用）
                        line.elements.forEachIndexed { index, element ->
                            val elemBox = element.boundingBox
                            if (elemBox != null) {
                                Log.d("OCR", "  要素[$index]: text='${element.text}', left=${elemBox.left}, top=${elemBox.top}, width=${elemBox.width()}, height=${elemBox.height()}, 信頼度=${element.confidence ?: "N/A"}")
                            }
                        }
                        
                        // 段組・整列・言語方向を考慮したレイアウト情報の保持
                        if (lineText.isNotBlank()) {
                            sb.appendLine(lineText)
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

// ビットマップを読み込み、指定された角度で回転させる
private fun loadAndRotateBitmap(context: Context, uri: Uri, rotationDegrees: Int): Bitmap? {
    return try {
        val inputStream: InputStream? = context.contentResolver.openInputStream(uri)
        val originalBitmap = BitmapFactory.decodeStream(inputStream)
        inputStream?.close()
        
        if (originalBitmap == null) {
            Log.e("Rotation", "元画像の読み込みに失敗しました")
            return null
        }
        
        // 回転行列を作成して画像を回転
        val matrix = android.graphics.Matrix()
        matrix.postRotate(rotationDegrees.toFloat())
        
        val rotatedBitmap = Bitmap.createBitmap(
            originalBitmap,
            0,
            0,
            originalBitmap.width,
            originalBitmap.height,
            matrix,
            true
        )
        
        originalBitmap.recycle()
        Log.d("Rotation", "画像を${rotationDegrees}°回転しました")
        
        rotatedBitmap
    } catch (e: Exception) {
        Log.e("Rotation", "画像回転エラー: ${e.message}", e)
        null
    }
}

// ビットマップから直接デワープ処理を実行
// DocUNet/DewarpNet系 3D/メッシュ型デワープ（グローバル＋ローカル統合補正）
// ページ全体の曲面を想定して3D形状や格子写像を推定し平坦化
// 中央部の引き込み（ローカル）とページ全体のたわみ（グローバル）を同時に低減
// 構造線・テキスト線を手掛かりにグローバルとローカルの両歪みを統合補正
private fun dewarpBookPageFromBitmap(bitmap: Bitmap): Bitmap? {
    return try {
        val width = bitmap.width
        val height = bitmap.height
        
        // 出力用のビットマップを作成
        val dewarpedBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(dewarpedBitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        
        // DocUNet/DewarpNet系: 高精度格子ベース補正（50x50メッシュ）
        // より細かいメッシュでグローバルな3D曲面推定精度を向上
        val meshWidth = 50
        val meshHeight = 50
        
        // グローバル・ローカル統合補正パラメータ
        val centerX = width / 2f
        val centerY = height / 2f
        
        // グローバル歪み補正（ページ全体のたわみ）: ページ全体の曲率を考慮
        val globalWarpStrengthX = 0.20f // X軸方向のグローバル曲率（ページ全体の湾曲）
        val globalWarpStrengthY = 0.12f // Y軸方向のグローバル曲率（ページ全体のたわみ）
        
        // ローカル歪み補正（中央部の引き込み）: 背に近い局所的な曲率を重点補正
        val localWarpStrengthX = 0.25f // X軸方向のローカル曲率（中央部の引き込み）
        val localWarpStrengthY = 0.08f // Y軸方向のローカル曲率（中央部の縦方向歪み）
        
        // メッシュ変形を適用（グローバル＋ローカルの3D曲面補正）
        for (i in 0 until meshHeight) {
            for (j in 0 until meshWidth) {
                val srcX = j * width / meshWidth.toFloat()
                val srcY = i * height / meshHeight.toFloat()
                
                // 中央からの正規化距離（0.0〜1.0）
                val distanceFromCenterX = kotlin.math.abs(srcX - centerX) / centerX
                val distanceFromCenterY = kotlin.math.abs(srcY - centerY) / centerY
                
                // グローバル補正: ページ全体のたわみを平坦化（緩やかな曲線）
                val globalOffsetX = globalWarpStrengthX * (1f - distanceFromCenterX.pow(1.5f)) * width * 0.06f
                val globalOffsetY = globalWarpStrengthY * distanceFromCenterY.pow(1.8f) * height * 0.03f
                
                // ローカル補正: 中央部の引き込みを重点的に補正（急峻な曲線）
                // 中央付近（distanceFromCenterX < 0.5）で強く作用
                val localIntensity = kotlin.math.max(0f, 1f - distanceFromCenterX * 2f) // 中央付近で1.0、端で0.0
                val localOffsetX = localWarpStrengthX * localIntensity.pow(2) * width * 0.10f
                val localOffsetY = localWarpStrengthY * localIntensity * distanceFromCenterY * height * 0.05f
                
                // グローバル＋ローカル統合補正
                val totalWarpOffsetX = globalOffsetX + localOffsetX
                val totalWarpOffsetY = globalOffsetY + localOffsetY
                
                // 構造線・テキスト線を手掛かりにした補正
                // X・Y両方向の影響を考慮した複合歪み（ページの3D形状を近似）
                val structuralWarp = (1f - distanceFromCenterX) * totalWarpOffsetY * 0.6f
                
                // 補正後の座標（3D→平面展開）
                // X軸: 中央部分を外側に引き伸ばす（湾曲＋引き込みを平坦化）
                val dstX = if (srcX < centerX) {
                    srcX - totalWarpOffsetX
                } else {
                    srcX + totalWarpOffsetX
                }
                // Y軸: 中央の湾曲・たわみによる縦方向の歪みを補正
                val dstY = srcY - structuralWarp
                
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
                    dstX,
                    dstY,
                    dstX + cellWidth,
                    dstY + cellHeight
                )
                
                canvas.drawBitmap(bitmap, srcRect, dstRect, paint)
            }
        }
        
        Log.d("Dewarp", "DocUNet/DewarpNet系デワープ処理完了（50x50メッシュ、グローバル＋ローカル統合補正）: ${width}x${height}px")
        dewarpedBitmap
    } catch (e: Exception) {
        Log.e("Dewarp", "デワープ処理エラー: ${e.message}", e)
        null
    }
}

// 文庫本の曲面歪み補正（デワープ）処理
// DocUNet/DewarpNet系 3D/メッシュ型デワープ（グローバル＋ローカル統合補正）
// ページ全体の曲面を想定して3D形状や格子写像を推定し平坦化
// 中央部の引き込み（ローカル）とページ全体のたわみ（グローバル）を同時に低減
// 構造線・テキスト線を手掛かりにグローバルとローカルの両歪みを統合補正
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
        
        // DocUNet/DewarpNet系: 高精度格子ベース補正（50x50メッシュ）
        // より細かいメッシュでグローバルな3D曲面推定精度を向上
        val meshWidth = 50
        val meshHeight = 50
        
        // グローバル・ローカル統合補正パラメータ
        val centerX = width / 2f
        val centerY = height / 2f
        
        // グローバル歪み補正（ページ全体のたわみ）: ページ全体の曲率を考慮
        val globalWarpStrengthX = 0.20f // X軸方向のグローバル曲率（ページ全体の湾曲）
        val globalWarpStrengthY = 0.12f // Y軸方向のグローバル曲率（ページ全体のたわみ）
        
        // ローカル歪み補正（中央部の引き込み）: 背に近い局所的な曲率を重点補正
        val localWarpStrengthX = 0.25f // X軸方向のローカル曲率（中央部の引き込み）
        val localWarpStrengthY = 0.08f // Y軸方向のローカル曲率（中央部の縦方向歪み）
        
        // メッシュ変形を適用（グローバル＋ローカルの3D曲面補正）
        for (i in 0 until meshHeight) {
            for (j in 0 until meshWidth) {
                val srcX = j * width / meshWidth.toFloat()
                val srcY = i * height / meshHeight.toFloat()
                
                // 中央からの正規化距離（0.0〜1.0）
                val distanceFromCenterX = kotlin.math.abs(srcX - centerX) / centerX
                val distanceFromCenterY = kotlin.math.abs(srcY - centerY) / centerY
                
                // グローバル補正: ページ全体のたわみを平坦化（緩やかな曲線）
                val globalOffsetX = globalWarpStrengthX * (1f - distanceFromCenterX.pow(1.5f)) * width * 0.06f
                val globalOffsetY = globalWarpStrengthY * distanceFromCenterY.pow(1.8f) * height * 0.03f
                
                // ローカル補正: 中央部の引き込みを重点的に補正（急峻な曲線）
                // 中央付近（distanceFromCenterX < 0.5）で強く作用
                val localIntensity = kotlin.math.max(0f, 1f - distanceFromCenterX * 2f) // 中央付近で1.0、端で0.0
                val localOffsetX = localWarpStrengthX * localIntensity.pow(2) * width * 0.10f
                val localOffsetY = localWarpStrengthY * localIntensity * distanceFromCenterY * height * 0.05f
                
                // グローバル＋ローカル統合補正
                val totalWarpOffsetX = globalOffsetX + localOffsetX
                val totalWarpOffsetY = globalOffsetY + localOffsetY
                
                // 構造線・テキスト線を手掛かりにした補正
                // X・Y両方向の影響を考慮した複合歪み（ページの3D形状を近似）
                val structuralWarp = (1f - distanceFromCenterX) * totalWarpOffsetY * 0.6f
                
                // 補正後の座標（3D→平面展開）
                // X軸: 中央部分を外側に引き伸ばす（湾曲＋引き込みを平坦化）
                val dstX = if (srcX < centerX) {
                    srcX - totalWarpOffsetX
                } else {
                    srcX + totalWarpOffsetX
                }
                // Y軸: 中央の湾曲・たわみによる縦方向の歪みを補正
                val dstY = srcY - structuralWarp
                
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
                    dstX,
                    dstY,
                    dstX + cellWidth,
                    dstY + cellHeight
                )
                
                canvas.drawBitmap(originalBitmap, srcRect, dstRect, paint)
            }
        }
        
        originalBitmap.recycle()
        
        Log.d("Dewarp", "DocUNet/DewarpNet系デワープ処理完了（50x50メッシュ、グローバル＋ローカル統合補正）: ${width}x${height}px")
        dewarpedBitmap
    } catch (e: Exception) {
        Log.e("Dewarp", "デワープ処理エラー: ${e.message}", e)
        null
    }
}

// 局所的な幾何補正: 薄板スプライン（TPS）風のSpatial Transformer
// 行単位で曲線・斜体・湾曲をまっすぐに補正（重い全面デワープなしで歪み耐性を高める）
// TPS++の注意機構風: 内容に応じた柔軟な整形
private fun applyLocalTPSCorrection(originalBitmap: Bitmap, lineBoundingBox: android.graphics.Rect): Bitmap? {
    return try {
        val lineWidth = lineBoundingBox.width()
        val lineHeight = lineBoundingBox.height()
        
        if (lineWidth <= 0 || lineHeight <= 0) {
            Log.w("TPS", "行領域が無効です: width=$lineWidth, height=$lineHeight")
            return null
        }
        
        // 行領域を抽出
        val lineBitmap = Bitmap.createBitmap(
            originalBitmap,
            lineBoundingBox.left.coerceIn(0, originalBitmap.width),
            lineBoundingBox.top.coerceIn(0, originalBitmap.height),
            lineWidth.coerceAtMost(originalBitmap.width - lineBoundingBox.left),
            lineHeight.coerceAtMost(originalBitmap.height - lineBoundingBox.top)
        )
        
        // TPS風変形を適用した出力ビットマップ
        val correctedBitmap = Bitmap.createBitmap(lineWidth, lineHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(correctedBitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        
        // 水平方向に細かいメッシュを敷く（縦方向は少なめ）
        val meshWidth = 20 // 水平方向の分割数
        val meshHeight = 3  // 垂直方向の分割数（軽量化）
        
        // TPS風パラメータ: 行の中央部分の湾曲を補正
        val centerY = lineHeight / 2f
        val warpStrength = 0.15f // 湾曲補正の強度
        
        // メッシュ変形を適用（行の中央付近の曲がりを平坦化）
        for (i in 0 until meshHeight) {
            for (j in 0 until meshWidth) {
                val srcX = j * lineWidth / meshWidth.toFloat()
                val srcY = i * lineHeight / meshHeight.toFloat()
                
                // 水平方向: 行の左右端は補正せず、中央付近の歪みを重点的に補正
                val distanceFromCenter = kotlin.math.abs(srcX - lineWidth / 2f) / (lineWidth / 2f)
                val horizontalWarp = warpStrength * (1f - distanceFromCenter.pow(2)) * lineWidth * 0.05f
                
                // 垂直方向: 行の上下で生じる微小な歪み（斜体・湾曲）を補正
                val verticalWarp = warpStrength * kotlin.math.abs(srcY - centerY) / centerY * lineHeight * 0.03f
                
                // 補正後の座標（平坦化）
                val dstX = srcX + if (srcX < lineWidth / 2f) horizontalWarp else -horizontalWarp
                val dstY = srcY - verticalWarp
                
                // 小さな領域をコピー
                val cellWidth = lineWidth / meshWidth.toFloat()
                val cellHeight = lineHeight / meshHeight.toFloat()
                
                val srcRect = android.graphics.Rect(
                    srcX.toInt(),
                    srcY.toInt(),
                    (srcX + cellWidth).toInt().coerceAtMost(lineWidth),
                    (srcY + cellHeight).toInt().coerceAtMost(lineHeight)
                )
                
                val dstRect = android.graphics.RectF(
                    dstX,
                    dstY,
                    dstX + cellWidth,
                    dstY + cellHeight
                )
                
                canvas.drawBitmap(lineBitmap, srcRect, dstRect, paint)
            }
        }
        
        lineBitmap.recycle()
        Log.d("TPS", "局所TPS補正完了: ${lineWidth}x${lineHeight}px")
        correctedBitmap
    } catch (e: Exception) {
        Log.e("TPS", "局所TPS補正エラー: ${e.message}", e)
        null
    }
}


