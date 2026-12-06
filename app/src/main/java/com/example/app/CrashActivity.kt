package com.example.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.app.databinding.ActivityCrashBinding

class CrashActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_CRASH_LOG = "extra_crash_log"
    }

    private lateinit var binding: ActivityCrashBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCrashBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val logText = intent.getStringExtra(EXTRA_CRASH_LOG) ?: "Sin detalles de error."
        binding.tvCrashLog.text = logText

        binding.btnCopyCrash.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("CamtwoCrash", logText))
            Toast.makeText(this, "Reporte copiado", Toast.LENGTH_SHORT).show()
        }

        binding.btnRestartApp.setOnClickListener {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
            startActivity(intent)
            finish()
        }
    }
}
