package io.nekohasekai.sagernet.ui

import android.content.Context
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.template.BuiltInTemplates

internal fun nodeFilterKeywords(context: Context): List<String> = try {
    NodeNameSearch.keywords(BuiltInTemplates.read(context, BuiltInTemplates.Kind.FILTER))
} catch (error: BuiltInTemplates.TemplateException) {
    Logs.w(error)
    emptyList()
}
