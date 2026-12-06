package codes.t3.watch

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.net.URI
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class SessionStore(context: Context) {
  private val preferences = context.getSharedPreferences("machines", Context.MODE_PRIVATE)
  private val keyStore by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }
  private val keyCache = ConcurrentHashMap<String, KeyPair>()
  private val cacheLock = Any()
  private var cachedEntries: TreeMap<String, Pair<Machine, Session?>>? = null

  fun proofKey(origin: String, create: Boolean = false): KeyPair {
    keyCache[origin]?.let { return it }
    val alias = proofAlias(origin)
    val entry = keyStore.getEntry(alias, null) as? KeyStore.PrivateKeyEntry
    if (entry != null) {
      return KeyPair(entry.certificate.publicKey, entry.privateKey).also { keyCache[origin] = it }
    }
    if (!create) throw WatchIssue("The watch lost its pairing key. Pair again.", true)
    return KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
      initialize(
        KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
          .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
          .setDigests(KeyProperties.DIGEST_SHA256)
          .build(),
      )
      generateKeyPair()
    }.also { keyCache[origin] = it }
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

  fun read(): List<Pair<Machine, Session?>> = synchronized(cacheLock) {
    ensureLoaded().values.toList()
  }

  fun session(origin: String): Session? = synchronized(cacheLock) {
    ensureLoaded()[origin]?.second
  }

  private fun ensureLoaded(): TreeMap<String, Pair<Machine, Session?>> {
    cachedEntries?.let { return it }
    val loaded = TreeMap<String, Pair<Machine, Session?>>()
    val decoder = URL_DECODER
    for ((origin, stored) in preferences.all) {
      if (runCatching { httpsOrigin(URI(origin)) }.getOrNull() != origin) continue
      val restored = runCatching {
        val packed = decoder.decode(stored as String)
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
      loaded[origin] = (restored?.machine ?: Machine(origin, URI(origin).host)) to restored
    }
    cachedEntries = loaded
    return loaded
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
      synchronized(cacheLock) {
        cachedEntries?.put(origin, session.machine to session)
      }
    } catch (_: Exception) {
      throw WatchIssue("Couldn’t save the watch’s secure session.")
    }
  }

  fun forget(origin: String) {
    if (!preferences.edit().remove(origin).commit()) {
      throw WatchIssue("Couldn’t remove this machine from the watch.")
    }
    synchronized(cacheLock) {
      cachedEntries?.remove(origin)
    }
    keyCache.remove(origin)
    WatchRpcPool.invalidate(origin)
    runCatching { keyStore.deleteEntry(proofAlias(origin)) }
  }

  private fun proofAlias(origin: String): String =
    "t3-watch-dpop-" + encodeBase64(sha256(origin.toByteArray(Charsets.UTF_8)))

  private companion object {
    const val STORAGE_KEY = "t3-watch-sessions"
    val URL_DECODER: Base64.Decoder = Base64.getUrlDecoder()
  }
}
