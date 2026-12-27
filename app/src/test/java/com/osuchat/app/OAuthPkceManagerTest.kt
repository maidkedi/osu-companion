package com.osuchat.app

import com.osuchat.app.data.network.InMemoryPendingOAuthStateStore
import com.osuchat.app.data.network.OAuthPkceManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OAuthPkceManagerTest {

    @Test
    fun `rejects callback state when no expected state was prepared`() {
        val manager = OAuthPkceManager(InMemoryPendingOAuthStateStore()) { 1_000L }

        assertFalse(manager.isExpectedStateValid("any-state"))
        assertFalse(manager.isExpectedStateValid(""))
        assertFalse(manager.isExpectedStateValid(null))
        assertNull(manager.getCurrentExpectedState())
    }

    @Test
    fun `persisted pending state survives process recreation within TTL`() {
        var nowMs = 10_000L
        val sharedStore = InMemoryPendingOAuthStateStore()

        val beforeDeath = OAuthPkceManager(sharedStore) { nowMs }
        val state = beforeDeath.prepareNewLoginAttempt()
        assertTrue(state.isNotBlank())

        // Simulate Android killing the app process while Custom Tab is open
        nowMs += 60_000L
        val afterRecreation = OAuthPkceManager(sharedStore) { nowMs }

        assertEquals(state, afterRecreation.getCurrentExpectedState())
        assertTrue(afterRecreation.isExpectedStateValid(state))
        assertFalse(afterRecreation.isExpectedStateValid("wrong-state"))
        assertFalse(afterRecreation.isExpectedStateValid(null))
    }

    @Test
    fun `expired pending state is rejected and cleared after 10 minute TTL`() {
        var nowMs = 10_000L
        val sharedStore = InMemoryPendingOAuthStateStore()
        val manager = OAuthPkceManager(sharedStore) { nowMs }

        val state = manager.prepareNewLoginAttempt()
        assertTrue(manager.isExpectedStateValid(state))

        nowMs += OAuthPkceManager.PENDING_STATE_TTL_MS + 1L
        assertFalse(manager.isExpectedStateValid(state))
        assertNull(manager.getCurrentExpectedState())
        assertNull(sharedStore.load())
    }

    @Test
    fun `pending state is cleared on exchange claim and on cancel`() {
        val sharedStore = InMemoryPendingOAuthStateStore()
        val manager = OAuthPkceManager(sharedStore) { 50_000L }

        val state1 = manager.prepareNewLoginAttempt()
        assertTrue(manager.tryClaimCodeForExchange("auth-code-1"))
        assertFalse(manager.isExpectedStateValid(state1))
        assertNull(sharedStore.load())

        val state2 = manager.prepareNewLoginAttempt()
        assertTrue(manager.isExpectedStateValid(state2))
        manager.cancelActiveLoginAttempt()
        assertFalse(manager.isExpectedStateValid(state2))
        assertNull(sharedStore.load())
    }
}
