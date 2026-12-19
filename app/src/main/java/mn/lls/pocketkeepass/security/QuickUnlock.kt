package mn.lls.pocketkeepass.security

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.core.content.edit
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Why quick unlock turned itself off for a database, kept to explain it on later unlock screens. */
enum class QuickUnlockLost {
    /** Android deleted the key: biometrics or the screen lock changed. */
    Invalidated,

    /** The stored key hash no longer opens the database: its master key changed. */
    Outdated,
}

/** What the settings dialog shows for quick unlock. */
enum class QuickUnlockSetting {
    /** The device has no strong biometrics set up (or no hardware for them). */
    Unavailable,
    Off,
    On,
}

/**
 * Biometric quick unlock: the database's composite key hash, encrypted with an Android Keystore
 * key that only works right after a strong biometric check (fingerprint, or face on phones where
 * Android rates it as strong).
 *
 * The hash is what the password and key file turn into before key derivation. Unlike the
 * derived key, it keeps working after the database is saved, by us or any other app, because
 * saving changes the key derivation salt but not the master key. It stops working only when the
 * master key changes, and then the engine just says "wrong key".
 *
 * The Keystore key never leaves secure hardware, and Android deletes it when biometrics are
 * added or removed, or the screen lock is turned off. So someone who adds their own fingerprint
 * to the phone can't use it to open the database. After that, the master password is needed
 * again. Only the encrypted hash and its IV are stored on disk, along with the database's
 * location; app data is excluded from backups.
 *
 * There's one slot: the app remembers one database at a time (`RecentDatabase`), and so does
 * this.
 *
 * Quick unlock doesn't last forever: after the phone restarts, and every [intervalDays] days, the
 * master password has to be typed once ([isPasswordDue]), so the user doesn't forget it and a
 * long-lost phone needs more than a fingerprint. That's a rule in the app, not in the Keystore:
 * the key itself keeps working, and the encrypted hash stays, so quick unlock is back as soon as
 * the password has been typed.
 */
class QuickUnlock(context: Context) {
    private val prefs = context.getSharedPreferences("quick_unlock", Context.MODE_PRIVATE)

    // Kept apart from [prefs], which [disable] clears: turning quick unlock off isn't a reason to ask again.
    private val offers = context.getSharedPreferences("quick_unlock_offer", Context.MODE_PRIVATE)
    private val biometrics = BiometricManager.from(context)

    // Also kept apart from [prefs]: turning quick unlock off and on again mustn't restart the clock.
    private val policy = context.getSharedPreferences("quick_unlock_policy", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver

    /** How many days quick unlock works before the master password is needed again. One of [INTERVALS]. */
    var intervalDays: Int
        get() = policy.getInt(INTERVAL, DEFAULT_INTERVAL).takeIf { it in INTERVALS } ?: DEFAULT_INTERVAL
        set(days) = policy.edit { putInt(INTERVAL, days) }

    /**
     * The user just unlocked [database] by typing the master password (or with the key file
     * alone). That also ends [lostReason]'s explanation: it has done its job.
     */
    fun passwordTyped(database: Uri) = policy.edit {
        putString(TYPED_DATABASE, database.toString())
        putInt(TYPED_BOOT, bootCount())
        putLong(TYPED_AT, SystemClock.elapsedRealtime())
        remove(LOST_DATABASE)
        remove(LOST_REASON)
    }

    /**
     * Why quick unlock turned itself off for [database], if it did and the master password
     * hasn't been typed since. Every unlock screen shows it, not only the one where it happened:
     * that may have been an autofill or passkey screen the user closed without reading it.
     */
    fun lostReason(database: Uri): QuickUnlockLost? {
        if (policy.getString(LOST_DATABASE, null) != database.toString()) return null
        return QuickUnlockLost.entries.firstOrNull { it.name == policy.getString(LOST_REASON, null) }
    }

    /**
     * Turns quick unlock off because it no longer works for [database], remembering why for
     * [lostReason]. The question about turning it on is asked again after the next master
     * password unlock.
     */
    fun lost(database: Uri, reason: QuickUnlockLost) {
        wipe()
        Log.i(TAG, "Quick unlock turned itself off: $reason")
        policy.edit {
            putString(LOST_DATABASE, database.toString())
            putString(LOST_REASON, reason.name)
        }
        if (offers.getString(OFFERED, null) == database.toString()) offers.edit { remove(OFFERED) }
    }

    /**
     * Whether quick unlock has to wait for the master password: the phone restarted since it was
     * last typed for [database], or [intervalDays] days have passed, or it was never typed since
     * this rule came in.
     */
    fun isPasswordDue(database: Uri): Boolean {
        val typed = policy.getString(TYPED_DATABASE, null)?.takeIf { it == database.toString() }?.let {
            PasswordTyped(policy.getInt(TYPED_BOOT, -1), policy.getLong(TYPED_AT, 0))
        }
        return isPasswordDue(typed, bootCount(), SystemClock.elapsedRealtime(), intervalDays)
    }

    /** Android's count of phone starts, or -1 if it doesn't say. */
    private fun bootCount(): Int = Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, -1)

    /**
     * Whether to ask, right after the user unlocked [database] with the master password, if
     * they'd like to use biometrics next time: they can, it's off, and they haven't been asked
     * about this database yet.
     */
    fun shouldOffer(database: Uri): Boolean =
        setting(database) == QuickUnlockSetting.Off && offers.getString(OFFERED, null) != database.toString()

    /** Remembers that the user answered [shouldOffer]'s question for [database], whatever they chose. */
    fun offered(database: Uri) = offers.edit { putString(OFFERED, database.toString()) }

    /** Whether strong biometrics are set up on this device right now. */
    val isAvailable: Boolean
        get() = biometrics.canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    /** Whether quick unlock is turned on for [database]. It may still turn out to be invalidated. */
    fun isEnabledFor(database: Uri): Boolean = prefs.getString(DATABASE, null) == database.toString()

    fun setting(database: Uri): QuickUnlockSetting = when {
        !isAvailable -> QuickUnlockSetting.Unavailable
        isEnabledFor(database) -> QuickUnlockSetting.On
        else -> QuickUnlockSetting.Off
    }

    /**
     * The first step of turning quick unlock on: makes a fresh Keystore key (replacing any old
     * one) and a cipher that can encrypt with it once the user passes the biometric prompt.
     * Then pass the cipher from the prompt's result to [store].
     */
    @Throws(GeneralSecurityException::class)
    fun encryptingCipher(): Cipher {
        disable()
        return Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, createKey()) }
    }

    /** Encrypts [keyHash] with an authenticated cipher from [encryptingCipher] and remembers it for [database]. */
    @Throws(GeneralSecurityException::class)
    fun store(database: Uri, cipher: Cipher, keyHash: ByteArray) {
        val sealed = cipher.doFinal(keyHash)
        prefs.edit {
            putString(DATABASE, database.toString())
            putString(IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            putString(SEALED, Base64.encodeToString(sealed, Base64.NO_WRAP))
        }
    }

    /**
     * A cipher that can decrypt [database]'s stored hash once the user passes the biometric
     * prompt, or null if quick unlock no longer works: Android deleted the key because
     * biometrics or the screen lock changed, or what's stored is gone or damaged. In that case
     * quick unlock is turned off.
     *
     * Throws [QuickUnlockUnavailableException] when the Keystore fails for any other reason. That
     * can be passing (the Keystore busy, or still starting up), so quick unlock stays on: turning
     * it off would make the user type the master password and turn it on again for nothing.
     */
    @Throws(QuickUnlockUnavailableException::class)
    fun decryptingCipher(database: Uri): Cipher? {
        if (!isEnabledFor(database)) return null
        val iv = try {
            prefs.getString(IV, null)?.let { Base64.decode(it, Base64.NO_WRAP) }
        } catch (_: IllegalArgumentException) {
            null // not valid base64
        }
        val key = try {
            keyStore().getKey(KEY_ALIAS, null) as? SecretKey
        } catch (e: UnrecoverableKeyException) {
            if (isKeyGone(e)) null else throw unavailable(e)
        } catch (e: GeneralSecurityException) {
            throw unavailable(e)
        } catch (e: IOException) {
            throw unavailable(e) // the Keystore couldn't be loaded
        }
        if (iv == null || key == null) {
            lost(database, QuickUnlockLost.Invalidated)
            return null
        }
        return try {
            Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv)) }
        } catch (_: KeyPermanentlyInvalidatedException) {
            // Biometrics were added or removed, or the screen lock was turned off.
            lost(database, QuickUnlockLost.Invalidated)
            null
        } catch (e: GeneralSecurityException) {
            throw unavailable(e)
        }
    }

    /**
     * Decrypts the stored hash with an authenticated cipher from [decryptingCipher]. The caller
     * wipes the result. Throws [AEADBadTagException] (or [GeneralSecurityException] with
     * nothing stored) if what's stored is damaged or gone, and [QuickUnlockUnavailableException]
     * if the Keystore failed in a way that may pass.
     */
    @Throws(GeneralSecurityException::class, QuickUnlockUnavailableException::class)
    fun keyHash(cipher: Cipher): ByteArray {
        val sealed = prefs.getString(SEALED, null) ?: throw GeneralSecurityException("quick unlock was turned off")
        val bytes = try {
            Base64.decode(sealed, Base64.NO_WRAP)
        } catch (e: IllegalArgumentException) {
            throw GeneralSecurityException(e)
        }
        return try {
            cipher.doFinal(bytes)
        } catch (e: AEADBadTagException) {
            throw e // damaged
        } catch (e: GeneralSecurityException) {
            throw unavailable(e)
        }
    }

    /** A Keystore failure that may pass, logged (it carries no secret) so a report can be traced. */
    private fun unavailable(e: Exception): QuickUnlockUnavailableException {
        Log.w(TAG, "The Keystore failed; quick unlock stays on", e)
        return QuickUnlockUnavailableException(e)
    }

    /**
     * Turns quick unlock off, because the user chose to or changed what it was made for:
     * forgets the encrypted hash, deletes the Keystore key, and drops [lostReason]'s explanation.
     */
    fun disable() {
        wipe()
        policy.edit {
            remove(LOST_DATABASE)
            remove(LOST_REASON)
        }
    }

    private fun wipe() {
        prefs.edit { clear() }
        try {
            keyStore().deleteEntry(KEY_ALIAS)
        } catch (_: GeneralSecurityException) {
            // Nothing to delete, or the Keystore is unavailable. The hash is gone either way.
        }
    }

    private fun keyStore() = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun createKey(strongBox: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P): SecretKey {
        val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            // Every use needs its own biometric check, made with this cipher (no time window).
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    // Strong biometrics only: not the device PIN, which isn't what the user turned on.
                    setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                }
                if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) setIsStrongBoxBacked(true)
            }
            .build()
        return try {
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
        } catch (e: ProviderException) {
            // StrongBoxUnavailableException (API 28) is a ProviderException. Most phones have no separate security chip. The regular Keystore is still hardware-backed on nearly all of them.
            if (strongBox) createKey(strongBox = false) else throw e
        }
    }

    companion object {
        private const val TAG = "QuickUnlock"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "quick_unlock"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128

        private const val DATABASE = "database"
        private const val IV = "iv"
        private const val SEALED = "sealed_key_hash"

        private const val OFFERED = "database"

        private const val INTERVAL = "interval_days"
        private const val TYPED_DATABASE = "typed_database"
        private const val TYPED_BOOT = "typed_boot_count"
        private const val TYPED_AT = "typed_elapsed_ms"
        private const val LOST_DATABASE = "lost_database"
        private const val LOST_REASON = "lost_reason"

        /** The choices for [intervalDays]. No "never": the point is that the password gets typed. */
        val INTERVALS = listOf(1, 3, 7, 14, 30)
        const val DEFAULT_INTERVAL = 14
    }
}

/**
 * The Keystore failed in a way that doesn't mean quick unlock's key is gone: it may work next
 * time, so quick unlock stays on.
 */
class QuickUnlockUnavailableException(cause: Throwable) : Exception(cause)

/**
 * Whether an [UnrecoverableKeyException] from `KeyStore.getKey` means Android deleted the key.
 *
 * Android (`AndroidKeyStoreSpi.engineGetKey`) turns a permanently invalidated key (biometrics or
 * the screen lock changed) into this exception with only a message, and any other Keystore
 * failure (busy, a system error) into this exception with the Keystore's error as its cause.
 * Taking every one for "gone" turned quick unlock off after passing failures.
 */
internal fun isKeyGone(e: UnrecoverableKeyException): Boolean = e.cause == null

/** When the master password was last typed: the phone's boot count then, and its uptime clock. */
internal data class PasswordTyped(val bootCount: Int, val elapsedMs: Long)

/**
 * The rule behind [QuickUnlock.isPasswordDue], apart from Android so it can be tested.
 *
 * Time is measured with the uptime clock (`elapsedRealtime`), which the user can't set back the
 * way they can the date. It starts again from zero at every restart, which is fine: a restart
 * means the password is due anyway. That's spotted by the boot count, or, on a phone that
 * doesn't report one, by the uptime clock being behind where it was.
 */
internal fun isPasswordDue(typed: PasswordTyped?, bootCount: Int, nowMs: Long, intervalDays: Int): Boolean = when {
    typed == null -> true
    typed.bootCount != bootCount -> true // restarted
    nowMs < typed.elapsedMs -> true // restarted, on a phone without a boot count
    else -> nowMs - typed.elapsedMs >= intervalDays * DAY_MS
}

private const val DAY_MS = 24L * 60 * 60 * 1000
