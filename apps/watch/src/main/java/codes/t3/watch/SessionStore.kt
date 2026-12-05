package codes.t3.watch

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.net.URI
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class SessionStore(context: Context) {
  private val preferences = context.getSharedPreferences("machines", Context.MODE_PRIVATE)
  private val keyStore by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

  fun proofKey(origin: String, create: Boolean = false): KeyPair {
    val alias = proofAlias(origin)
    val entry = keyStore.getEntry(alias, null) as? KeyStore.PrivateKeyEntry
    if (entry != null) return KeyPair(entry.certificate.publicKey, entry.privateKey)
    if (!create) throw WatchIssue("The watch lost its pairing key. Pair again.", true)
    return KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
      initialize(
        KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
          .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
          .setDigests(KeyProperties.DIGEST_SHA256)
          .build(),
      )
      generateKeyPair()
    }
  }

  private val storageKey: SecretKey by lazy {
    (keyStore.getKey(STORAGE_KEY, null) as? SecretKey)
      ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
        init(
          KeyGenParameterSpec.Builder(
            STORAGE_KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
          )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build(),
        )
        generateKey()
      }
  }

  fun read(): List<Pair<Machine, Session?>> =
    preferences.all.entries.sortedBy { it.key }.mapNotNull { (origin, stored) ->
      if (runCatching { httpsOrigin(URI(origin)) }.getOrNull() != origin) return@mapNotNull null
      val restored = runCatching {
        val packed = Base64.getUrlDecoder().decode(stored as String)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, storageKey, GCMParameterSpec(128, packed, 0, 12))
        cipher.updateAAD(origin.toByteArray(Charsets.UTF_8))
        val payload = JSONObject(cipher.doFinal(packed, 12, packed.size - 12).toString(Charsets.UTF_8))
        Session(
          Machine(origin, payload.getString("label"), payload.optBoolean("canRenew")),
          Access(
            payload.getString("accessToken"),
            payload.getLong("expiresAt"),
            payload.optBoolean("canOperate"),
            payload.optBoolean("canReadUsage"),
          ),
        )
      }.getOrNull()
      (restored?.machine ?: Machine(origin, URI(origin).host)) to restored
    }

  fun save(session: Session) {
    try {
      val origin = session.machine.origin
      val data = JSONObject()
        .put("label", session.machine.label)
        .put("canRenew", session.machine.canRenew)
        .put("canOperate", session.access.canOperate)
        .put("canReadUsage", session.access.canReadUsage)
        .put("accessToken", session.access.token)
        .put("expiresAt", session.access.expiresAt)
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.ENCRYPT_MODE, storageKey)
      cipher.updateAAD(origin.toByteArray(Charsets.UTF_8))
      val packed = cipher.iv + cipher.doFinal(data.toString().toByteArray(Charsets.UTF_8))
      check(preferences.edit().putString(origin, encodeBase64(packed)).commit())
    } catch (_: Exception) {
      throw WatchIssue("Couldn’t save the watch’s secure session.")
    }
  }

  fun forget(origin: String) {
    if (!preferences.edit().remove(origin).commit()) {
      throw WatchIssue("Couldn’t remove this machine from the watch.")
    }
    runCatching { keyStore.deleteEntry(proofAlias(origin)) }
  }

  private fun proofAlias(origin: String): String =
    "t3-watch-dpop-" + encodeBase64(
      MessageDigest.getInstance("SHA-256").digest(origin.toByteArray(Charsets.UTF_8)),
    )

  private companion object {
    const val STORAGE_KEY = "t3-watch-sessions"
  }
}
