package sh.portus.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import sh.portus.domain.model.HostId
import sh.portus.domain.model.LastSession
import sh.portus.domain.model.LastSessionState.CLOSED_BY_USER
import sh.portus.domain.model.LastSessionState.DROPPED
import sh.portus.domain.model.LastSessionState.OPEN
import sh.portus.domain.model.after

class LastSessionTest {

    private val nas = HostId("nas")
    private val vps = HostId("vps")

    @Test
    fun `A connection makes it that server's, open, whatever came before`() {
        assertEquals(LastSession(nas, OPEN), null.after(nas, OPEN))
        assertEquals(LastSession(nas, OPEN), LastSession(nas, CLOSED_BY_USER).after(nas, OPEN))
        assertEquals(LastSession(nas, OPEN), LastSession(vps, DROPPED).after(nas, OPEN))
    }

    @Test
    fun `A close or a drop counts only for the server it is about`() {
        assertEquals(LastSession(nas, CLOSED_BY_USER), LastSession(nas, OPEN).after(nas, CLOSED_BY_USER))
        assertEquals(LastSession(nas, DROPPED), LastSession(nas, OPEN).after(nas, DROPPED))
        assertEquals(LastSession(vps, OPEN), LastSession(vps, OPEN).after(nas, CLOSED_BY_USER))
        assertEquals(LastSession(vps, OPEN), LastSession(vps, OPEN).after(nas, DROPPED))
        assertNull(null.after(nas, CLOSED_BY_USER))
        assertNull(null.after(nas, DROPPED))
    }

    @Test
    fun `Open and dropped come back by themselves, closed by the user stays closed`() {
        assertTrue(LastSession(nas, OPEN).resumes)
        assertTrue(LastSession(nas, DROPPED).resumes)
        assertFalse(LastSession(nas, CLOSED_BY_USER).resumes)

        assertTrue(LastSession(nas, CLOSED_BY_USER).closedByUser(nas))
        assertFalse(LastSession(nas, CLOSED_BY_USER).closedByUser(vps))
        assertFalse(LastSession(nas, DROPPED).closedByUser(nas))
    }
}
