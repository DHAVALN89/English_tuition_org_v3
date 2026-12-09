package com.englishtuition.bubble

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    companion object {
        const val PREFS_NAME = "english_tuition_bubble_prefs"
        const val KEY_BASE_URL = "base_url"
        const val KEY_ORG_KEY = "org_key"
        const val KEY_AUDIENCE = "audience"
        const val KEY_MODE = "chat_mode"

        const val DEFAULT_BASE_URL = "https://english-tuition-1-w168.onrender.com"
        const val DEFAULT_ORG_KEY = "change-me-org-secret-2026"
        const val DEFAULT_AUDIENCE = "General Workplace"
        const val DEFAULT_MODE = "Work"
        private const val REQ_RECORD_AUDIO = 1001
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        val etBaseUrl = findViewById<EditText>(R.id.etBaseUrl)
        val etOrgKey = findViewById<EditText>(R.id.etOrgKey)
        val spAudience = findViewById<Spinner>(R.id.spAudience)
        val btnEnable = findViewById<Button>(R.id.btnEnableAccessibility)
        val btnMic = findViewById<Button>(R.id.btnEnableMic)
        val btnSave = findViewById<Button>(R.id.btnSaveSettings)

        val audiences = listOf(
            "General Workplace",
            "External Client",
            "CEO / Leadership",
            "Internal Team",
            "HR"
        )
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, audiences)
        spAudience.adapter = adapter

        etBaseUrl.setText(prefs.getString(KEY_BASE_URL, DEFAULT_BASE_URL))
        etOrgKey.setText(prefs.getString(KEY_ORG_KEY, DEFAULT_ORG_KEY))

        val savedAudience = prefs.getString(KEY_AUDIENCE, DEFAULT_AUDIENCE)
        val idx = audiences.indexOf(savedAudience)
        if (idx >= 0) spAudience.setSelection(idx)

        btnEnable.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        btnMic.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED
            ) {
                Toast.makeText(this, "🎤 Microphone permission already granted!", Toast.LENGTH_SHORT).show()
            } else {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.RECORD_AUDIO),
                    REQ_RECORD_AUDIO
                )
            }
        }

        btnSave.setOnClickListener {
            val url = etBaseUrl.text.toString().trim().trimEnd('/')
            val orgKey = etOrgKey.text.toString().trim()
            val audience = spAudience.selectedItem.toString()

            prefs.edit()
                .putString(KEY_BASE_URL, if (url.isNotEmpty()) url else DEFAULT_BASE_URL)
                .putString(KEY_ORG_KEY, if (orgKey.isNotEmpty()) orgKey else DEFAULT_ORG_KEY)
                .putString(KEY_AUDIENCE, audience)
                .apply()

            Toast.makeText(this, "Settings saved!", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_RECORD_AUDIO) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "✅ Microphone enabled for floating bubble!", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Microphone permission denied.", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
