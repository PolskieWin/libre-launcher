package org.libre.launcher

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity

class MissingStorageActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.storage_test_no_sdcard)
    }
}
