package com.memio.notes

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams

/**
 * Compra única «Quitar publicidad» con Google Play.
 * El producto se crea en Play Console → Monetizar → Productos integrados en la aplicación, con el id [PRODUCT].
 * La compra queda en la cuenta de Google: al reinstalar o cambiar de celular se recupera sola.
 */
object Purchases {
    const val PRODUCT = "remove_ads"
    private const val PREF = "ad_free"

    private var client: BillingClient? = null
    private var details: ProductDetails? = null
    private val main = Handler(Looper.getMainLooper())

    /** Se llama (en el hilo principal) cuando cambia el precio o el estado de la compra. */
    var onChanged: (() -> Unit)? = null

    fun adFree(context: Context) = NoteStore.prefs(context).getBoolean(PREF, false)

    /** Precio con su moneda, como lo muestra Google Play (por ejemplo «US$ 1,99»), o null si todavía no se sabe. */
    fun price(): String? = details?.oneTimePurchaseOfferDetails?.formattedPrice

    fun connect(context: Context) {
        val app = context.applicationContext
        val billing = client ?: BillingClient.newBuilder(app)
            .setListener { result, purchases ->
                when (result.responseCode) {
                    BillingClient.BillingResponseCode.OK -> purchases?.forEach { handle(app, it) }
                    BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> refresh(app)
                }
            }
            .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
            .build()
            .also { client = it }
        if (billing.isReady) {
            refresh(app)
            return
        }
        billing.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) refresh(app)
            }
            override fun onBillingServiceDisconnected() {}
        })
    }

    /** Abre la ventana de pago de Google Play. Devuelve false si la tienda no está disponible. */
    fun buy(activity: Activity): Boolean {
        val product = details ?: return false
        val billing = client?.takeIf { it.isReady } ?: return false
        val params = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(product).build()))
            .build()
        return billing.launchBillingFlow(activity, params).responseCode == BillingClient.BillingResponseCode.OK
    }

    private fun refresh(app: Context) {
        val billing = client ?: return
        billing.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build()
        ) { result, purchases ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) return@queryPurchasesAsync
            val owned = purchases.firstOrNull { PRODUCT in it.products && it.purchaseState == Purchase.PurchaseState.PURCHASED }
            // Sin compra (o con la compra reembolsada) vuelven los anuncios.
            if (owned != null) handle(app, owned) else setAdFree(app, false)
        }
        if (details == null) {
            val product = QueryProductDetailsParams.Product.newBuilder()
                .setProductId(PRODUCT).setProductType(BillingClient.ProductType.INAPP).build()
            billing.queryProductDetailsAsync(QueryProductDetailsParams.newBuilder().setProductList(listOf(product)).build()) { result, found ->
                if (result.responseCode != BillingClient.BillingResponseCode.OK) return@queryProductDetailsAsync
                details = found.productDetailsList.firstOrNull()
                main.post { onChanged?.invoke() }
            }
        }
    }

    private fun handle(app: Context, purchase: Purchase) {
        // Un pago pendiente (por ejemplo en efectivo) todavía no cuenta.
        if (PRODUCT !in purchase.products || purchase.purchaseState != Purchase.PurchaseState.PURCHASED) return
        setAdFree(app, true)
        // Google devuelve el dinero si la compra no se confirma en 3 días.
        if (!purchase.isAcknowledged) {
            client?.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(purchase.purchaseToken).build()) {}
        }
    }

    private fun setAdFree(app: Context, value: Boolean) {
        if (adFree(app) == value) return
        NoteStore.prefs(app).edit().putBoolean(PREF, value).apply()
        main.post { onChanged?.invoke() }
    }
}
