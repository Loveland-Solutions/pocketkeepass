package mn.lls.pocketkeepass.security

import java.security.UnrecoverableKeyException
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KeyGoneTest {
    @Test
    fun `an invalidated key comes with a message only`() {
        // AndroidKeyStoreSpi.engineGetKey: `throw new UnrecoverableKeyException(e.getMessage())`.
        assertTrue(isKeyGone(UnrecoverableKeyException("User changed or deleted their auth credentials")))
    }

    @Test
    fun `any other Keystore failure carries its error as the cause, and leaves quick unlock on`() {
        // AndroidKeyStoreProvider: `new UnrecoverableKeyException("Failed to obtain information about key").initCause(e)`.
        val e = UnrecoverableKeyException("Failed to obtain information about key")
        e.initCause(RuntimeException("system error"))
        assertFalse(isKeyGone(e))
    }
}
