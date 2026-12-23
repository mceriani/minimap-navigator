package it.minimapnav

import android.content.Context
import android.content.pm.PackageManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.net.HttpURLConnection
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * La chiave di Google di chi usa l'app. Non sta nel codice né nell'APK: la scrive lui una volta, e resta solo su questo telefono, cifrata
 * con una chiave che non esce dal chip di sicurezza. Non va mai scritta nei registri né nei messaggi.
 */
class GoogleKey(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("google", Context.MODE_PRIVATE)
    /** Decifrarla ogni volta è lento, e la voce la chiede di continuo. */
    @Volatile private var known: String? = null
    /** Già letta, anche se è andata male: chi la chiede ogni due secondi non deve riprovare ogni volta. */
    @Volatile private var asked = false
    /** Una chiave salvata c'è, ma il telefono non riesce più a decifrarla: va scritta di nuovo. */
    @Volatile var unreadable = false
        private set

    /** La chiave, oppure null se non c'è. */
    fun get(): String? {
        if (!asked) {
            known = read()
            asked = true
        }
        return known
    }

    /** Se prima non si leggeva, la prossima [get] riprova. */
    fun retry() {
        if (known == null) asked = false
    }

    /** Salva [key]; vuota o null la toglie. False se il telefono non riesce a cifrarla: allora non cambia niente. */
    fun set(key: String?): Boolean {
        val k = key?.trim().orEmpty()
        if (k.isEmpty()) {
            prefs.edit().clear().apply()
            known = null
            asked = true
            unreadable = false
            return true
        }
        // Il chip di sicurezza può rispondere con errori di ogni tipo, non solo quelli previsti: nessuno deve chiudere l'app.
        try {
            val c = Cipher.getInstance(CIPHER)
            c.init(Cipher.ENCRYPT_MODE, secret())
            val hidden = c.doFinal(k.toByteArray())
            prefs.edit().putString("chiave", base64(c.iv) + " " + base64(hidden)).apply()
        } catch (e: Exception) {
            Log.w("Google", "Chiave non cifrata: ${e.javaClass.simpleName}")
            return false
        }
        known = k
        asked = true
        unreadable = false
        return true
    }

    /** Aggiunge [key] a una richiesta, con il nome e la firma dell'app: così su Google la si può limitare a questa app sola. */
    fun sign(c: HttpURLConnection, key: String) {
        // Nell'intestazione e non nell'indirizzo, che può finire nei registri.
        c.setRequestProperty("X-Goog-Api-Key", key)
        c.setRequestProperty("X-Android-Package", app.packageName)
        c.setRequestProperty("X-Android-Cert", signature)
    }

    private val signature by lazy {
        val signers = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
        val bytes = signers?.firstOrNull()?.toByteArray() ?: return@lazy ""
        MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02X".format(it) }
    }

    private fun read(): String? {
        unreadable = false
        val (iv, hidden) = prefs.getString("chiave", null)?.split(" ")?.takeIf { it.size == 2 } ?: return null
        return try {
            val c = Cipher.getInstance(CIPHER)
            c.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            String(c.doFinal(Base64.decode(hidden, Base64.NO_WRAP)))
        } catch (e: Exception) {
            // Succede se Android ha buttato la chiave del chip, o se il chip non risponde.
            Log.w("Google", "Chiave illeggibile: ${e.javaClass.simpleName}")
            unreadable = true
            null
        }
    }

    private fun secret(): SecretKey {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
        }.generateKey()
    }

    private fun base64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)

    private companion object {
        const val STORE = "AndroidKeyStore"
        const val ALIAS = "chiave-google"
        const val CIPHER = "AES/GCM/NoPadding"
    }
}
