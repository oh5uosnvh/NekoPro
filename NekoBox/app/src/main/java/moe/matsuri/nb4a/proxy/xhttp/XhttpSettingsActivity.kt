package moe.matsuri.nb4a.proxy.xhttp

import android.os.Bundle
import androidx.preference.EditTextPreference
import androidx.preference.PreferenceFragmentCompat
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.preference.EditTextPreferenceModifiers
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import io.nekohasekai.sagernet.ui.profile.ProfileSettingsActivity

class XhttpSettingsActivity : ProfileSettingsActivity<XhttpBean>() {
    override fun createEntity() = XhttpBean().applyDefaultValues()
    private val pbm = xhttpPreferenceBindings()
    override fun XhttpBean.init() = pbm.writeToCacheAll(this)
    override fun XhttpBean.serialize() {
        pbm.fromCacheAll(this)
        initializeDefaultValues()
    }
    override fun PreferenceFragmentCompat.createPreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.xhttp_preferences)
        pbm.setPreferenceFragment(this)
        findPreference<EditTextPreference>("serverPort")!!.setOnBindEditTextListener(EditTextPreferenceModifiers.Port)
        for (key in listOf("password", "sess", "auth")) {
            findPreference<EditTextPreference>(key)!!.apply {
                summaryProvider = PasswordSummaryProvider
                setOnBindEditTextListener(EditTextPreferenceModifiers.PasswordPlain)
            }
        }
    }
}
