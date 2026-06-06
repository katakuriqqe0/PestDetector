package com.example.pestdetector

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity

class LibraryActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_library)

        // Кнопка "Назад" у верхній панелі
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = "Довідник шкідників"
    }

    // Обробка натискання кнопки "Назад"
    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
