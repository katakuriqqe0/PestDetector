package com.example.pestdetector

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.cardview.widget.CardView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.support.image.ImageProcessor
import org.tensorflow.lite.support.image.TensorImage
import org.tensorflow.lite.support.image.ops.ResizeOp
import org.tensorflow.lite.support.tensorbuffer.TensorBuffer
import java.io.FileInputStream
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "PestDetector"
        private const val PREFS_NAME = "pest_detector_prefs"
        private const val KEY_DARK_MODE = "dark_mode"
    }

    private lateinit var imageView: ImageView
    private lateinit var tvResult: TextView
    private lateinit var tvActionPlan: TextView
    private lateinit var infoCard: CardView
    private lateinit var hintPill: View
    private var interpreter: Interpreter? = null

    // --- ActivityResult контракти (замість deprecated startActivityForResult) ---

    private val requestCameraPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            openCamera()
        } else {
            Toast.makeText(this, "Дайте доступ до камери в налаштуваннях", Toast.LENGTH_SHORT).show()
        }
    }

    private val cameraLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val bitmap = result.data?.extras?.get("data") as? Bitmap
            if (bitmap != null) {
                showAndProcessBitmap(bitmap)
            } else {
                tvResult.text = "Фото не отримано"
            }
        }
    }

    private val galleryLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val uri = result.data?.data
            if (uri != null) {
                try {
                    val bitmap = loadFromUri(uri)
                    showAndProcessBitmap(bitmap)
                } catch (e: Exception) {
                    Log.e(TAG, "Помилка завантаження зображення з галереї", e)
                    tvResult.text = "Помилка завантаження зображення"
                }
            } else {
                tvResult.text = "Зображення не вибрано"
            }
        }
    }

    private val labels by lazy {
        try {
            assets.open("labels.txt").bufferedReader().readLines().filter { it.isNotBlank() }
        } catch (e: Exception) {
            Log.e(TAG, "Не вдалося завантажити labels.txt", e)
            emptyList<String>()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Відновлюємо тему ДО setContentView, щоб не було мигання
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val isDarkMode = prefs.getBoolean(KEY_DARK_MODE, false)
        AppCompatDelegate.setDefaultNightMode(
            if (isDarkMode) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        )

        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Ініціалізація View
        imageView = findViewById(R.id.imageView)
        tvResult = findViewById(R.id.tvResult)
        tvActionPlan = findViewById(R.id.tvAdviceText)
        infoCard = findViewById(R.id.infoCard)
        hintPill = findViewById(R.id.hintPill)
        val btnCapture = findViewById<MaterialButton>(R.id.btnCapture)
        val btnLibrary = findViewById<View>(R.id.btnLibrary)
        val switchTheme = findViewById<SwitchMaterial>(R.id.switchTheme)

        // --- ЛОГІКА ТЕМИ (через SharedPreferences — працює стабільно) ---
        switchTheme.setOnCheckedChangeListener(null) // прибираємо listener перед встановленням
        switchTheme.isChecked = isDarkMode
        switchTheme.setOnCheckedChangeListener { _, isChecked ->
            // Зберігаємо стан
            prefs.edit().putBoolean(KEY_DARK_MODE, isChecked).apply()
            // Змінюємо тему
            AppCompatDelegate.setDefaultNightMode(
                if (isChecked) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
            )
        }

        // --- ЛОГІКА БІБЛІОТЕКИ ---
        btnLibrary.setOnClickListener {
            startActivity(android.content.Intent(this, LibraryActivity::class.java))
        }

        // Завантаження моделі
        try {
            val modelBuffer = loadModelFile()
            val options = Interpreter.Options().setNumThreads(4)
            interpreter = Interpreter(modelBuffer, options)
            Log.d(TAG, "Модель завантажено успішно. Labels: ${labels.size}")
        } catch (e: Exception) {
            Log.e(TAG, "ПОМИЛКА завантаження моделі", e)
            tvResult.text = "Модель не завантажено: ${e.message}"
        }

        // Кнопка Камера
        btnCapture.setOnClickListener {
            capturePhoto()
        }

        // Кнопка Галерея (натискання на рамку фото)
        findViewById<View>(R.id.cardView).setOnClickListener {
            val intent = android.content.Intent(android.content.Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
            galleryLauncher.launch(intent)
        }
    }

    private fun capturePhoto() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            openCamera()
        } else {
            requestCameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun openCamera() {
        // НЕ використовуємо resolveActivity — на Android 11+ воно повертає null
        // через package visibility restrictions, навіть якщо камера реально є
        try {
            val intent = android.content.Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            cameraLauncher.launch(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Не вдалося відкрити камеру", e)
            Toast.makeText(this, "Камеру не знайдено", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showAndProcessBitmap(bitmap: Bitmap) {
        // Прибираємо placeholder фон, тінт, падінг для коректного відображення зображення
        imageView.background = null
        imageView.clearColorFilter()
        imageView.imageTintList = null
        imageView.setPadding(0, 0, 0, 0)
        imageView.scaleType = ImageView.ScaleType.CENTER_CROP
        imageView.setImageBitmap(bitmap)
        // Ховаємо підказку "Торкнись, щоб обрати з галереї"
        hintPill.visibility = View.GONE
        processImage(bitmap)
    }

    private fun loadFromUri(uri: Uri): Bitmap {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(contentResolver, uri)
            ImageDecoder.decodeBitmap(source).copy(Bitmap.Config.ARGB_8888, true)
        } else {
            @Suppress("DEPRECATION")
            MediaStore.Images.Media.getBitmap(contentResolver, uri)
        }
    }

    private fun processImage(bitmap: Bitmap) {
        if (interpreter == null) {
            tvResult.text = "Модель не завантажено"
            Log.e(TAG, "processImage: interpreter == null")
            return
        }
        if (labels.isEmpty()) {
            tvResult.text = "Немає файлу міток"
            Log.e(TAG, "processImage: labels порожні")
            return
        }
        try {
            val imageProcessor = ImageProcessor.Builder()
                .add(ResizeOp(224, 224, ResizeOp.ResizeMethod.BILINEAR))
                .build()

            var tensorImage = TensorImage(org.tensorflow.lite.DataType.FLOAT32)
            tensorImage.load(bitmap)
            tensorImage = imageProcessor.process(tensorImage)

            val outputBuffer = TensorBuffer.createFixedSize(intArrayOf(1, labels.size), org.tensorflow.lite.DataType.FLOAT32)
            interpreter?.run(tensorImage.buffer, outputBuffer.buffer)

            val results = outputBuffer.floatArray
            Log.d(TAG, "Результати інференсу: ${results.toList()}")

            val maxIndex = results.indices.maxByOrNull { results[it] } ?: -1

            if (maxIndex != -1 && results[maxIndex] > 0.35) {
                val labelName = labels[maxIndex]
                val confidence = (results[maxIndex] * 100).toInt()
                tvResult.text = "${getDisplayName(labelName)} ($confidence%)"
                tvActionPlan.text = getActionPlan(labelName)
                infoCard.visibility = View.VISIBLE
            } else {
                tvResult.text = "Не розпізнано"
                infoCard.visibility = View.GONE
            }
        } catch (e: Exception) {
            Log.e(TAG, "Помилка аналізу зображення", e)
            tvResult.text = "Помилка аналізу: ${e.message}"
        }
    }

    private fun getActionPlan(pest: String): String {
        return when (pest.lowercase().trim()) {
            "ants" -> "Мурахи: самі по собі не завдають великої шкоди, але вони розносять і захищають попелицю. Боротьба: нанесіть на стовбури дерев спеціальний клей-пастку (липкі пояси). Можна також використовувати солодкі приманки з додаванням борної кислоти."
            "aphids" -> "Попелиця: швидко розмножується і висмоктує соки. Боротьба: на початкових етапах змивайте колонії сильним струменем води. Сильно вражені пагони краще відрізати. Для обробки використовуйте мильний розчин, настій часнику або безпечні біоінсектициди."
            "armyworm" -> "Армійський черв'як: активний переважно вночі, дуже швидко знищує листя. Боротьба: регулярно оглядайте рослини ввечері та збирайте личинки вручну. Застосовуйте біопрепарати (наприклад, Лепідоцид), які знищують гусінь, не шкодячи рослині."
            "bees" -> "Бджоли: це надзвичайно корисні комахи-запилювачі, які необхідні для гарного врожаю! Жодних дій не потрібно. Будь ласка, бережіть їх і уникайте розпилення хімічних інсектицидів на вашій ділянці під час цвітіння рослин."
            "beetle" -> "Жук: об'їдають листя і коріння. Боротьба: найефективніший і безпечний спосіб – регулярний ручний збір дорослих особин та личинок рано вранці. Для масового ураження використовуйте біоінсектициди. Обов'язково перекопуйте ґрунт восени."
            "bollworm" -> "Бавовникова совка: личинки пошкоджують бутони, квіти та плоди, виїдаючи їх зсередини. Боротьба: своєчасно видаляйте і знищуйте всі пошкоджені плоди та бутони. Для відлову метеликів використовуйте феромонні пастки. Проти гусені застосовуйте біопрепарати."
            "caterpillar" -> "Гусениця: масово об'їдають листя, сповільнюючи ріст рослини. Боротьба: невелику кількість можна легко зібрати вручну. Якщо гусені багато, обробіть рослини біопрепаратами (Лепідоцид), настоєм полину або тютюновим пилом."
            "earthworms" -> "Дощові черв'яки: це найкращі друзі садівника! Вони переробляють органіку, розпушують ґрунт і збагачують його корисними речовинами (гумусом). Жодної боротьби не потрібно. Залишайте їх у спокої."
            "earwig" -> "Щипавка (вуховертка): вночі може обгризати молоде листя. Боротьба: розкладіть біля рослин вологі ганчірки, скручений гофрований картон або перевернуті горщики з соломою. Вдень щипавки сховаються туди, і ви зможете їх легко зібрати та знищити."
            "grasshopper" -> "Коник/сарана: можуть повністю знищити молоді пагони та листя. Боротьба: накривайте цінні та молоді культури дрібною сіткою. Регулярно скошуйте траву та прибирайте бур'яни навколо грядок, щоб позбавити їх місць для розмноження."
            "mites" -> "Павутинний кліщ: мікроскопічний шкідник, що обплітає листя павутинням. Любить сухе повітря. Боротьба: регулярно обприскуйте листя водою з нижнього боку. Використовуйте акарициди, мильний розчин або настій цибулиння."
            "mosquito" -> "Комар: переносить хвороби і заважає працювати в саду. Боротьба: ліквідуйте всі джерела стоячої води (старі відра, калюжі), де розмножуються личинки. Використовуйте захисні сітки та спеціальні пастки."
            "moth" -> "Міль / Метелик: дорослі особини часто безпечні, але їх гусінь завдає шкоди врожаю. Боротьба: розвішуйте світлові або феромонні пастки в саду, щоб відловлювати самців метеликів і запобігати їх розмноженню."
            "sawfly" -> "Пильщик: личинки можуть швидко обгризти листя до жилок. Боротьба: негайно зрізайте і спалюйте пошкоджене листя разом з личинками. Обробіть рослини настоєм гірчиці, золи або біоінсектицидами."
            "slug" -> "Слимак: активний у вологу погоду та вночі, виїдає дірки в листі. Боротьба: посипайте землю навколо рослин деревною золою, товченою яєчною шкаралупою або хвоєю. Встановіть пастки, вкопавши в землю стаканчики з пивом."
            "snail" -> "Равлик: пошкоджує ніжне листя та плоди. Боротьба: найкраще збирати їх вручну рано вранці або після дощу. Використовуйте мідну стрічку навколо горщиків або грядок, оскільки мідь відлякує равликів."
            "stem_borer" -> "Стебловий бурильник: личинки виїдають стебло зсередини, через що рослина в'яне. Боротьба: лікуванню піддається важко. Негайно зрізайте уражені стебла і спалюйте їх. Восени ретельно прибирайте всі рослинні рештки."
            else -> "Комаху не розпізнано з достатньою впевненістю. Спробуйте зробити чіткіше фото при хорошому освітленні або піднесіть камеру ближче до об'єкта."
        }
    }

    private fun getDisplayName(pest: String): String {
        return when (pest.lowercase().trim()) {
            "ants" -> "Мурахи"
            "aphids" -> "Попелиця"
            "armyworm" -> "Армійський черв'як"
            "bees" -> "Бджоли"
            "beetle" -> "Жук"
            "bollworm" -> "Бавовникова совка"
            "caterpillar" -> "Гусениця"
            "earthworms" -> "Дощові черв'яки"
            "earwig" -> "Щипавка"
            "grasshopper" -> "Коник / сарана"
            "mites" -> "Кліщі"
            "mosquito" -> "Комар"
            "moth" -> "Міль / Метелик"
            "sawfly" -> "Пильщик"
            "slug" -> "Слимак"
            "snail" -> "Равлик"
            "stem_borer" -> "Стебловий бурильник"
            else -> pest.replace("_", " ")
        }
    }

    private fun loadModelFile(): MappedByteBuffer {
        val assetFileDescriptor = assets.openFd("pest_model.tflite")
        return assetFileDescriptor.use { afd ->
            FileInputStream(afd.fileDescriptor).channel.map(
                FileChannel.MapMode.READ_ONLY,
                afd.startOffset,
                afd.declaredLength
            )
        }
    }
}
