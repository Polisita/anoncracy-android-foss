package com.anoncracy.android

import android.app.Application
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import org.json.JSONArray

class ReaderApp : Application() {
    internal val reader by lazy {
        val fixture = BuildConfig.DEBUG && File(noBackupFilesDir, "reader-local-qa").exists()
        PublicReader(this, if (fixture) "http://localhost:18861" else "https://anoncracy.com")
    }
}

// Session cookies and unpublished replies are encrypted independently of backup settings.
internal class Vault(context: Context, namespace: String) {
    private val prefs = context.getSharedPreferences(namespace, Context.MODE_PRIVATE)
    private val key: SecretKey by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey(namespace, null) as? SecretKey
            ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
                init(
                    KeyGenParameterSpec.Builder(
                            namespace,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build()
                )
                generateKey()
            }
    }

    fun put(name: String, value: String?) {
        val edit = prefs.edit()
        if (value == null) edit.remove(name)
        else {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(name.toByteArray())
            edit.putString(
                name,
                Base64.encodeToString(
                    cipher.iv + cipher.doFinal(value.toByteArray()),
                    Base64.NO_WRAP,
                ),
            )
        }
        edit.apply()
    }

    fun get(name: String): String? {
        val bytes =
            prefs.getString(name, null)?.let { Base64.decode(it, Base64.NO_WRAP) } ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(name.toByteArray())
        return cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
    }
}

internal class SessionJar(private val origin: HttpUrl, private val vault: Vault) : CookieJar {
    private val cookies = mutableMapOf<String, Cookie>()
    var remember = false

    init {
        val stored = vault.get("cookies")?.let(::JSONArray)
        if (stored != null) {
            remember = true
            for (i in 0 until stored.length()) Cookie.parse(origin, stored.getString(i))?.let {
                cookies[it.name] = it
            }
        }
    }

    fun hasSession() =
        loadForRequest(origin.newBuilder().addPathSegments("api/v1/auth/me").build()).any {
            it.name == "polisita_session"
        }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> =
        cookies.values.filter {
            it.matches(url) &&
                it.expiresAt > System.currentTimeMillis() &&
                url.host == origin.host &&
                url.port == origin.port
        }

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (url.host != origin.host || url.port != origin.port || url.scheme != origin.scheme)
            return
        // Only authentication responses may establish or rotate the member session.
        if (!url.encodedPath.startsWith("/api/v1/auth/")) return
        for (cookie in cookies.filter { it.name in setOf("polisita_session", "csrf_token") }) this
            .cookies[cookie.name] = cookie
        vault.put(
            "cookies",
            if (remember) JSONArray(this.cookies.values.map { it.toString() }).toString() else null,
        )
    }

    @Synchronized
    fun clear() {
        remember = false
        cookies.clear()
        vault.put("cookies", null)
    }
}
