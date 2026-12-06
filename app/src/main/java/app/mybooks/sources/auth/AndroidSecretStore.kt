package app.mybooks.sources.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** AES-GCM envelopes bound to both provider and key, with a non-exportable Android Keystore key. */
class AndroidSecretStore(context: Context) : SecretStore {
    private val directory = File(context.noBackupFilesDir, "provider-secrets")

    @Synchronized override fun read(key: String): String? {
        val file = file(key)
        if (!file.baseFile.exists()) return null
        try {
            val envelope = JSONObject(file.openRead().use { it.readBytes().toString(Charsets.UTF_8) })
            check(envelope.getInt("v") == 1)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, Base64.decode(envelope.getString("iv"), Base64.NO_WRAP)))
            cipher.updateAAD(key.toByteArray(Charsets.UTF_8))
            return cipher.doFinal(Base64.decode(envelope.getString("data"), Base64.NO_WRAP)).toString(Charsets.UTF_8)
        } catch (_: Exception) {
            throw IllegalStateException("The saved sign-in could not be unlocked. Sign out and sign in again.")
        }
    }

    @Synchronized override fun write(key: String, value: String) {
        val file = file(key)
        check(directory.isDirectory || directory.mkdirs()) { "Cannot save this sign-in on the phone." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        cipher.updateAAD(key.toByteArray(Charsets.UTF_8))
        val envelope = JSONObject().put("v", 1)
            .put("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .put("data", Base64.encodeToString(cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP))
        val out = file.startWrite()
        try { out.write(envelope.toString().toByteArray(Charsets.UTF_8)); file.finishWrite(out) }
        catch (e: Exception) { file.failWrite(out); throw IllegalStateException("Cannot save this sign-in on the phone.") }
    }

    @Synchronized override fun delete(key: String) { file(key).delete() }

    private fun file(key: String): AtomicFile {
        require(key.matches(Regex("[a-zA-Z0-9._-]{1,100}"))) { "Invalid credential key." }
        return AtomicFile(File(directory, "$key.json"))
    }

    private fun secretKey(): SecretKey = synchronized(KEY_LOCK) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
        }.generateKey()
    }

    companion object {
        private const val ALIAS = "mybooks.provider-secrets.v1"
        private val KEY_LOCK = Any()
    }
}
