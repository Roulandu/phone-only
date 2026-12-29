package com.phoneonly

import android.app.Activity
import android.os.Bundle
import android.content.Intent
import com.phoneonly.gui.CalculatorAccess

/** Debug only. Shell may start a calculator trial. No commands, paths or arbitrary prompts. */
class BenchActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (intent.action == "com.phoneonly.TEST_STOP") {
            getSystemService(android.app.NotificationManager::class.java).activeNotifications
                .firstOrNull { it.id == 42 }?.notification?.actions?.firstOrNull()?.actionIntent?.send()
            finish()
            return
        }
        if (state == null) {
            val goal = intent.getStringExtra("goal").orEmpty()
            val model = Model.entries.firstOrNull { it.size == intent.getStringExtra("model") }
            val id = intent.getStringExtra("run").orEmpty()
            val mode = intent.getStringExtra("mode").orEmpty()
            if (Catalog.valid(goal,mode) && model != null && id.matches(Regex("[0-9]{1,20}"))) {
                startActivity(Intent(this,CatalogActivity::class.java).putExtra("goal",goal)
                    .putExtra("mode",mode).putExtra("model",model.size).putExtra("run",id))
            } else if (goal.matches(Regex("[1-9]x[1-9]")) && model != null && id.matches(Regex("[0-9]{1,20}"))) {
                startForegroundService(Intent(this,AgentForegroundService::class.java)
                    .setAction("calculator").putExtra("goal",goal.replace('x','×'))
                    .putExtra("model",model.size).putExtra("run",id))
                if (CalculatorAccess.active != null) openCalculator(this)
            }
        }
        finish()
    }
}
