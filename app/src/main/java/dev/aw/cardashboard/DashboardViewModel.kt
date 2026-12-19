package dev.aw.cardashboard

import android.app.Application
import androidx.lifecycle.AndroidViewModel

class DashboardViewModel(app: Application) : AndroidViewModel(app) {
    val controller = ObdController(app)
    override fun onCleared() = controller.close()
}
