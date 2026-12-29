package com.phoneonly

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.*
import android.view.*
import android.widget.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.phoneonly.gui.CalculatorAccess
import kotlinx.coroutines.*
import java.util.UUID

internal object Catalog {
    val groups = listOf("MINT","PLUM","PEAR")
    val codes = groups.flatMap { word -> (1..3).map { word+it } }
        .zip(listOf("374","829","516","681","452","297","783","945","163")).toMap()
    var session: String? = null
    fun items(prefix: String) = codes.keys.filter { it.startsWith(prefix) }.reversed()
    fun valid(goal: String, mode: String) = goal in codes && mode in listOf("search","browse")
}

@Composable
internal fun CatalogCard(activity: Activity, model: Model, enabled: Boolean) {
    var mode by remember { mutableStateOf("search") }
    var group by remember { mutableStateOf("MINT") }
    var number by remember { mutableStateOf(2) }
    var notice by remember { mutableStateOf("") }
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Text("通用操作 · 离线资料卡", style=MaterialTheme.typography.titleMedium)
        Text("只在本应用内查找并读回编号，最多五步。可在任务页或通知栏停止。")
        Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            for ((key,title) in listOf("search" to "输入筛选","browse" to "滚动查找")) {
                FilterChip(mode==key,{ mode=key },label={ Text(title) },enabled=enabled)
            }
        }
        Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            for (prefix in Catalog.groups) {
                FilterChip(group==prefix,{ group=prefix },label={ Text(prefix) },enabled=enabled)
            }
        }
        Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            for (n in 1..3) FilterChip(n==number,{ number=n },label={ Text(n.toString()) },enabled=enabled)
        }
        Button({
            if (CalculatorAccess.active==null) notice="请先手动开启 Phone Only 无障碍服务"
            else activity.startActivity(Intent(activity,CatalogActivity::class.java)
                .putExtra("goal",group+number).putExtra("mode",mode).putExtra("model",model.size))
        },enabled=enabled) { Text("查找 "+group+number+" · "+model.size) }
        if (notice.isNotEmpty()) Text(notice)
    }
}

/** Private offline sample. The agent gets no callbacks about which label or code is visible. */
class CatalogActivity : Activity() {
    private val observer = MainScope()
    private val nonce = UUID.randomUUID().toString()
    private lateinit var body: LinearLayout
    private lateinit var mode: String
    private lateinit var goal: String
    private val dp get() = resources.displayMetrics.density
    private fun px(n: Int) = (n*dp).toInt()
    private fun label(value: String, viewId: Int = View.NO_ID) = TextView(this).apply {
        text = value
        id = viewId
        textSize = 18f
        setTextColor(Color.rgb(19,60,54))
        setPadding(0,px(6),0,px(6))
    }
    private fun button(title: String, viewId: Int, block: () -> Unit) = Button(this).apply {
        text = title
        id = viewId
        isAllCaps = false
        setOnClickListener { block() }
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        goal = intent.getStringExtra("goal").orEmpty()
        mode = intent.getStringExtra("mode").orEmpty()
        val model = Model.entries.singleOrNull { it.size==intent.getStringExtra("model") }
        if (state!=null || !Catalog.valid(goal,mode) || model==null || CalculatorStatus.busy.value ||
            Catalog.session!=null || LocalRun.state.value.busy || CalculatorAccess.active==null) {
            finish()
            return
        }
        Catalog.session = nonce
        buildPage(model)
        startAgent(model)
    }

    private fun buildPage(model: Model) {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(243,248,246))
            setPadding(px(24),px(32),px(24),px(24))
            fitsSystemWindows = true
        }
        val header = LinearLayout(this)
        header.addView(label("离线资料卡   /   查找 "+goal+"   ·   "+model.size),LinearLayout.LayoutParams(0,-2,1f))
        header.addView(button("停止并返回",View.NO_ID) { finish() })
        column.addView(header)
        val status = label("正在准备资料页")
        column.addView(status)
        var started = false
        observer.launch {
            CalculatorStatus.busy.collect { running ->
                if (running) started = true
                if (!running && started && intent.hasExtra("run")) finish()
            }
        }
        observer.launch {
            CalculatorStatus.message.collect { if (started) status.text=it }
        }
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            id = R.id.task_scope
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = nonce
            isSaveFromParentEnabled = false
        }
        column.addView(body,LinearLayout.LayoutParams(-1,0,1f))
        setContentView(column)
        if (mode=="search") search() else browse()
    }

    private fun startAgent(model: Model) {
        startForegroundService(Intent(this,AgentForegroundService::class.java).setAction("catalog")
            .putExtra("session",nonce).putExtra("model",model.size).putExtra("mode",mode)
            .putExtra("goal",goal).putExtra("run",intent.getStringExtra("run")))
    }

    private fun search() {
        body.addView(label("输入资料组名筛选，再打开目标卡片"))
        val groups = LinearLayout(this)
        for (name in Catalog.groups) {
            groups.addView(label(name,R.id.task_option),LinearLayout.LayoutParams(0,-2,1f))
        }
        body.addView(groups)
        val input = EditText(this).apply {
            id = R.id.task_field
            isSingleLine = true
            showSoftInputOnFocus = false
            filters = arrayOf(InputFilter.LengthFilter(8),InputFilter.AllCaps())
        }
        body.addView(input)
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(results)
        input.addTextChangedListener(object: TextWatcher {
            override fun beforeTextChanged(s: CharSequence?,start: Int,count: Int,after: Int) = Unit
            override fun onTextChanged(s: CharSequence?,start: Int,before: Int,count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                results.removeAllViews()
                val prefix = s.toString()
                if (prefix in Catalog.groups) Catalog.items(prefix).forEach { results.addView(item(it)) }
            }
        })
    }

    private fun browse() {
        body.addView(label("向上滚动列表，打开目标卡片后等待读数"))
        val scroll = ScrollView(this).apply { id=R.id.task_scroll }
        val pages = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        val intro = label("本地目录\n\nMINT     PLUM     PEAR\n\n向上滚动查看 9 张资料卡")
        pages.addView(intro,LinearLayout.LayoutParams(-1,px(240)))
        val grid = GridLayout(this).apply { columnCount=3 }
        for (name in Catalog.codes.keys.reversed()) {
            val entry = item(name)
            grid.addView(entry,GridLayout.LayoutParams().apply {
                width=0
                columnSpec=GridLayout.spec(GridLayout.UNDEFINED,1f)
            })
        }
        pages.addView(grid,LinearLayout.LayoutParams(-1,px(240)))
        scroll.addView(pages)
        body.addView(scroll,LinearLayout.LayoutParams(-1,px(240)))
    }

    private fun item(name: String) = button(name,R.id.task_item) {
        body.removeAllViews()
        body.addView(label(name,R.id.task_title))
        if (mode=="search") {
            body.addView(label("详情已打开，返回摘要查看所选资料编号"))
            body.addView(button("返回摘要",R.id.task_back) { showCode(name) })
        } else {
            body.addView(label("正在载入演示资料…",R.id.task_loading))
            // Simulate a slow local view without network or model callbacks.
            body.postDelayed({ if (Catalog.session==nonce) showCode(name) },4300L)
        }
    }

    private fun showCode(name: String) {
        body.removeAllViews()
        body.addView(label("资料摘要"))
        body.addView(label(name,R.id.task_title))
        body.addView(label("资料编号"))
        body.addView(label(Catalog.codes.getValue(name),R.id.task_value))
    }

    override fun onDestroy() {
        observer.cancel()
        super.onDestroy()
    }

    override fun onPause() {
        if (Catalog.session==nonce) {
            Catalog.session = null
            CalculatorStatus.stop?.invoke()
            if (!isFinishing) finish()
        }
        super.onPause()
    }
}
