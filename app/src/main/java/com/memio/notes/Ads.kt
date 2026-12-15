package com.memio.notes

import android.app.Activity
import android.content.Context
import com.google.android.gms.ads.MobileAds
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform

/**
 * Publicidad (AdMob). Antes de pedir anuncios se pide el consentimiento cuando la ley lo exige
 * (por ejemplo en Europa); en el resto de los países el cartel no aparece.
 * Los códigos de AdMob están en app/build.gradle.kts (las versiones de prueba usan anuncios de prueba).
 */
object Ads {
    /** true cuando ya se pueden mostrar anuncios. */
    var ready = false
        private set

    fun prepare(activity: Activity, onReady: () -> Unit) {
        if (ready) { onReady(); return }
        val consent = UserMessagingPlatform.getConsentInformation(activity)
        val start = {
            if (!ready && consent.canRequestAds()) {
                ready = true
                Thread { MobileAds.initialize(activity.applicationContext) {} }.start()
                activity.runOnUiThread(onReady)
            }
        }
        consent.requestConsentInfoUpdate(activity, ConsentRequestParameters.Builder().build(), {
            UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) { start() }
        }, { start() })
        // Si ya se había dado el consentimiento en otra ocasión, no hace falta esperar.
        start()
    }

    /** En los países donde la ley lo pide hay que ofrecer cambiar el consentimiento en cualquier momento. */
    fun privacyOptionsRequired(context: Context) =
        UserMessagingPlatform.getConsentInformation(context).privacyOptionsRequirementStatus ==
            ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED

    fun showPrivacyOptions(activity: Activity) = UserMessagingPlatform.showPrivacyOptionsForm(activity) {}
}
