package com.mangatranslator.app

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import android.widget.AdapterView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.TextRecognizerOptions
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.mangatranslator.app.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Manga Translator
 *
 * Fully free, fully offline-after-first-use manga/comic translator.
 * Uses Google ML Kit's on-device Text Recognition (OCR) for Latin, Japanese,
 * Chinese and Korean scripts, and ML Kit's on-device Translation to put the
 * result into Indonesian (or English). No API keys, no paid backend, no
 * per-image network call once the small language models are downloaded once.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    // ---- Image state -------------------------------------------------
    private var originalBitmap: Bitmap? = null
    private var translatedBitmap: Bitmap? = null
    private var isShowingTranslated = false
    private var cameraPhotoUri: Uri? = null
    private var lastSavedUri: Uri? = null

    // ---- ML Kit recognizers (built lazily, reused, closed in onDestroy) ----
    private val latinRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }
    private val japaneseRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    }
    private val chineseRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }
    private val koreanRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
    }

    // Cache of translators keyed by "src-tgt" so we don't rebuild per request.
    private val translatorCache = HashMap<String, Translator>()

    // ---- Activity result launchers ------------------------------------
    private val pickImageLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            uri?.let { loadImageFromUri(it) }
        }

    private val takePictureLauncher =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
            if (success) {
                cameraPhotoUri?.let { loadImageFromUri(it) }
            }
        }

    private val requestCameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) launchCamera() else showSnack("Izin kamera ditolak")
        }

    private val requestStoragePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                translatedBitmap?.let { persistBitmapToGallery(it) }
            } else {
                showSnack("Izin penyimpanan ditolak")
            }
        }

    // =====================================================================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)

        binding.btnGallery.setOnClickListener { pickImageLauncher.launch("image/*") }
        binding.btnCamera.setOnClickListener { ensureCameraPermissionThenLaunch() }
        binding.btnTranslate.setOnClickListener { translateCurrentImage() }
        binding.btnToggleView.setOnClickListener { toggleOriginalTranslated() }
        binding.btnSave.setOnClickListener { requestSaveTranslatedImage() }
        binding.btnShare.setOnClickListener { shareTranslatedImage() }

        binding.spinnerSourceLang.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {}
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        latinRecognizer.close()
        japaneseRecognizer.close()
        chineseRecognizer.close()
        koreanRecognizer.close()
        translatorCache.values.forEach { it.close() }
        translatorCache.clear()
    }

    // ---- Camera / gallery ----------------------------------------------

    private fun ensureCameraPermissionThenLaunch() {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            launchCamera()
        } else {
            requestCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun launchCamera() {
        val photoFile = File(cacheDir, "manga_capture_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", photoFile)
        cameraPhotoUri = uri
        takePictureLauncher.launch(uri)
    }

    // ---- Loading & preparing the source image ---------------------------

    private fun loadImageFromUri(uri: Uri) {
        lifecycleScope.launch {
            setBusy(true, "")
            val bmp = withContext(Dispatchers.IO) { decodeAndOrientBitmap(uri) }
            setBusy(false, "")
            if (bmp == null) {
                showSnack("Gagal membuka gambar")
                return@launch
            }
            originalBitmap = bmp
            translatedBitmap = null
            isShowingTranslated = false
            binding.textPlaceholder.visibility = View.GONE
            binding.imagePreview.setImageBitmap(bmp)
            binding.btnTranslate.isEnabled = true
            binding.btnToggleView.visibility = View.GONE
            binding.btnSave.visibility = View.GONE
            binding.btnShare.visibility = View.GONE
            binding.textStatus.text = ""
        }
    }

    /** Decodes a (possibly huge) image at a safe sample size and applies EXIF rotation. */
    private fun decodeAndOrientBitmap(uri: Uri): Bitmap? {
        return try {
            val maxDim = 2048
            val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, boundsOptions)
            }
            var sample = 1
            val (w, h) = boundsOptions.outWidth to boundsOptions.outHeight
            if (w > 0 && h > 0) {
                while ((w / sample) > maxDim || (h / sample) > maxDim) {
                    sample *= 2
                }
            }
            val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sample }
            val rawBitmap = contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOptions)
            } ?: return null

            val rotationDegrees = try {
                contentResolver.openInputStream(uri)?.use { stream ->
                    val exif = ExifInterface(stream)
                    when (exif.getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270
                        else -> 0
                    }
                } ?: 0
            } catch (e: Exception) {
                0
            }

            if (rotationDegrees == 0) {
                rawBitmap
            } else {
                val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
                Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)
            }
        } catch (e: Exception) {
            null
        }
    }

    // ---- Translation pipeline -------------------------------------------

    private fun translateCurrentImage() {
        val bitmap = originalBitmap ?: return
        val sourceSelection = binding.spinnerSourceLang.selectedItemPosition
        val targetSelection = binding.spinnerTargetLang.selectedItemPosition
        val targetCode = if (targetSelection == 1) TranslateLanguage.ENGLISH else TranslateLanguage.INDONESIAN

        lifecycleScope.launch {
            try {
                setBusy(true, getString(R.string.status_recognizing))

                val (text, detectedCode) = recognizeText(bitmap, sourceSelection)

                if (text.textBlocks.isEmpty()) {
                    setBusy(false, getString(R.string.status_no_text_found))
                    return@launch
                }

                setBusy(true, getString(R.string.status_translating))

                val translatedBlocks = translateBlocks(text.textBlocks, detectedCode, targetCode)

                setBusy(true, getString(R.string.status_rendering))

                val overlay = withContext(Dispatchers.Default) {
                    renderTranslatedOverlay(bitmap, translatedBlocks)
                }

                translatedBitmap = overlay
                isShowingTranslated = true
                binding.imagePreview.setImageBitmap(overlay)
                binding.btnToggleView.text = getString(R.string.toggle_show_original)
                binding.btnToggleView.visibility = View.VISIBLE
                binding.btnSave.visibility = View.VISIBLE
                binding.btnShare.visibility = View.VISIBLE

                setBusy(false, getString(R.string.status_done))
            } catch (e: Exception) {
                setBusy(false, "")
                showSnack(getString(R.string.error_generic, e.message ?: e.toString()))
            }
        }
    }

    /**
     * Runs OCR with the chosen script, or — when "auto detect" is selected —
     * runs all four script recognizers in parallel and keeps whichever one
     * found the most text, which in practice is a reliable signal for which
     * script the page is actually written in.
     */
    private suspend fun recognizeText(bitmap: Bitmap, sourceSelection: Int): Pair<Text, String> {
        val image = InputImage.fromBitmap(bitmap, 0)

        if (sourceSelection != 0) {
            val (recognizer, code) = when (sourceSelection) {
                1 -> japaneseRecognizer to TranslateLanguage.JAPANESE
                2 -> koreanRecognizer to TranslateLanguage.KOREAN
                3 -> chineseRecognizer to TranslateLanguage.CHINESE
                else -> latinRecognizer to TranslateLanguage.ENGLISH
            }
            val result = recognizer.process(image).await()
            return result to code
        }

        // Auto-detect: race all recognizers, pick the richest result.
        return coroutineScopeRecognizeAll(image)
    }

    private suspend fun coroutineScopeRecognizeAll(image: InputImage): Pair<Text, String> =
        kotlinx.coroutines.coroutineScope {
            val candidates = listOf(
                async { runCatching { latinRecognizer.process(image).await() }.getOrNull() to TranslateLanguage.ENGLISH },
                async { runCatching { japaneseRecognizer.process(image).await() }.getOrNull() to TranslateLanguage.JAPANESE },
                async { runCatching { chineseRecognizer.process(image).await() }.getOrNull() to TranslateLanguage.CHINESE },
                async { runCatching { koreanRecognizer.process(image).await() }.getOrNull() to TranslateLanguage.KOREAN },
            ).awaitAll()

            val best = candidates
                .mapNotNull { (text, code) -> if (text != null) Pair(text, code) else null }
                .maxByOrNull { (text, _) -> text.textBlocks.sumOf { it.text.length } }

            best ?: throw IllegalStateException("Semua mesin OCR gagal memproses gambar ini")
        }

    private suspend fun translateBlocks(
        blocks: List<Text.TextBlock>,
        sourceCode: String,
        targetCode: String
    ): List<Pair<Text.TextBlock, String>> {
        if (sourceCode == targetCode) {
            return blocks.map { it to it.text }
        }

        val translator = getOrCreateTranslator(sourceCode, targetCode)
        translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()

        return blocks.map { block ->
            val translated = try {
                translator.translate(block.text).await()
            } catch (e: Exception) {
                block.text
            }
            block to translated
        }
    }

    private fun getOrCreateTranslator(sourceCode: String, targetCode: String): Translator {
        val key = "$sourceCode-$targetCode"
        return translatorCache.getOrPut(key) {
            val options = TranslatorOptions.Builder()
                .setSourceLanguage(sourceCode)
                .setTargetLanguage(targetCode)
                .build()
            Translation.getClient(options)
        }
    }

    // ---- Drawing the translated overlay ---------------------------------

    private fun renderTranslatedOverlay(
        source: Bitmap,
        blocks: List<Pair<Text.TextBlock, String>>
    ): Bitmap {
        val result = source.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(result)

        val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#DDDDDD")
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
        }

        for ((block, translated) in blocks) {
            if (translated.isBlank()) continue
            val box = block.boundingBox ?: continue
            val padding = 6
            val rectF = RectF(
                max(0, box.left - padding).toFloat(),
                max(0, box.top - padding).toFloat(),
                min(result.width, box.right + padding).toFloat(),
                min(result.height, box.bottom + padding).toFloat()
            )
            if (rectF.width() <= 0f || rectF.height() <= 0f) continue

            canvas.drawRoundRect(rectF, 10f, 10f, bubblePaint)
            canvas.drawRoundRect(rectF, 10f, 10f, borderPaint)

            drawFittedText(canvas, textPaint, translated, rectF)
        }

        return result
    }

    /**
     * Draws [text] inside [rect], shrinking the font size until the wrapped
     * text fits both the width and height of the box (down to a sensible
     * minimum), then centers it vertically.
     */
    private fun drawFittedText(canvas: Canvas, basePaint: TextPaint, text: String, rect: RectF) {
        val boxWidth = rect.width().toInt().coerceAtLeast(1)
        val boxHeight = rect.height()

        var textSize = min(boxHeight * 0.6f, 48f)
        val minTextSize = 10f
        var layout: StaticLayout

        while (true) {
            val paint = TextPaint(basePaint).apply { this.textSize = textSize }
            layout = buildStaticLayout(text, paint, boxWidth)
            if (layout.height <= boxHeight || textSize <= minTextSize) break
            textSize -= 1f
        }

        canvas.save()
        val verticalOffset = rect.top + max(0f, (boxHeight - layout.height) / 2f)
        canvas.translate(rect.left, verticalOffset)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun buildStaticLayout(text: String, paint: TextPaint, width: Int): StaticLayout {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            StaticLayout.Builder
                .obtain(text, 0, text.length, paint, width)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(0f, 1f)
                .setIncludePad(false)
                .build()
        } else {
            @Suppress("DEPRECATION")
            StaticLayout(text, paint, width, Layout.Alignment.ALIGN_CENTER, 1f, 0f, false)
        }
    }

    // ---- Toggle / save / share -------------------------------------------

    private fun toggleOriginalTranslated() {
        val orig = originalBitmap ?: return
        val translated = translatedBitmap ?: return
        isShowingTranslated = !isShowingTranslated
        if (isShowingTranslated) {
            binding.imagePreview.setImageBitmap(translated)
            binding.btnToggleView.text = getString(R.string.toggle_show_original)
        } else {
            binding.imagePreview.setImageBitmap(orig)
            binding.btnToggleView.text = getString(R.string.toggle_show_translated)
        }
    }

    private fun requestSaveTranslatedImage() {
        val bmp = translatedBitmap ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            persistBitmapToGallery(bmp)
        } else {
            if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                persistBitmapToGallery(bmp)
            } else {
                requestStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
    }

    private fun persistBitmapToGallery(bitmap: Bitmap) {
        lifecycleScope.launch {
            val uri = withContext(Dispatchers.IO) { saveBitmapViaMediaStore(bitmap) }
            if (uri != null) {
                lastSavedUri = uri
                showSnack(getString(R.string.saved_to_gallery))
            } else {
                showSnack("Gagal menyimpan gambar")
            }
        }
    }

    private fun saveBitmapViaMediaStore(bitmap: Bitmap): Uri? {
        val filename = "manga_translated_${
            SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        }.jpg"

        return try {
            val resolver = contentResolver
            val contentValues = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(
                        MediaStore.MediaColumns.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + "/MangaTranslator"
                    )
                }
            }
            val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val uri = resolver.insert(collection, contentValues) ?: return null
            resolver.openOutputStream(uri)?.use { out: OutputStream ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
            uri
        } catch (e: Exception) {
            null
        }
    }

    private fun shareTranslatedImage() {
        val bmp = translatedBitmap ?: return
        lifecycleScope.launch {
            val uri = withContext(Dispatchers.IO) { writeBitmapToCacheForSharing(bmp) }
            if (uri == null) {
                showSnack("Gagal menyiapkan berkas untuk dibagikan")
                return@launch
            }
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, getString(R.string.btn_share)))
        }
    }

    private fun writeBitmapToCacheForSharing(bitmap: Bitmap): Uri? {
        return try {
            val shareDir = File(cacheDir, "shared").apply { mkdirs() }
            val file = File(shareDir, "manga_translated_${System.currentTimeMillis()}.jpg")
            FileOutputStream(file).use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out) }
            FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        } catch (e: Exception) {
            null
        }
    }

    // ---- UI helpers -------------------------------------------------------

    private fun setBusy(busy: Boolean, statusText: String) {
        binding.progressBar.visibility = if (busy) View.VISIBLE else View.GONE
        binding.btnTranslate.isEnabled = !busy && originalBitmap != null
        binding.btnGallery.isEnabled = !busy
        binding.btnCamera.isEnabled = !busy
        binding.textStatus.text = statusText
    }

    private fun showSnack(message: String) {
        Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
    }
}
