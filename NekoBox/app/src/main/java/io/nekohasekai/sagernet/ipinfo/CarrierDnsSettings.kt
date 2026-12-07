package io.nekohasekai.sagernet.ipinfo

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.text.InputType
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

internal object CarrierDnsSettings {
    @Volatile var key: String = ""
        private set
    fun show(activity: AppCompatActivity) = with(activity) {
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; val pad = (16 * resources.displayMetrics.density).toInt(); setPadding(pad,0,pad,0) }
        content.addView(TextView(this).apply { text = "仅三网模式会把待查域名发送给 BOCE 并消耗账户波点。每次取移动、联通、电信各一个测点。Key 只在本次应用进程内使用，不写入备份。其他两站可手动核对，不混入自动结果。" })
        val field = EditText(this).apply { isSingleLine = true; hint = "BOCE API Key"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; if (Build.VERSION.SDK_INT >= 26) importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO; setText(key) }
        content.addView(field)
        listOf("BOCE 官方文档" to "https://www.boce.com/document/api/140/133", "AntPing 网页查询" to "https://antping.com/ping", "TCPing 网页查询" to "https://www.tcping.cn/").forEach { (name,url) -> content.addView(Button(this).apply { text = name; setOnClickListener { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } } }) }
        AlertDialog.Builder(this).setTitle("配置拨测").setView(ScrollView(this).apply { addView(content) }).setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok) { _,_ -> key = field.text.toString().trim() }.show()
        Unit
    }
}
