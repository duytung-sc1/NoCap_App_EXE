package com.nocap.app

import com.nocap.app.data.research.shouldApplyResearchChange
import com.nocap.app.data.research.shouldBlockOrphanMembership
import com.nocap.app.data.research.shouldDeferMissingAnnotation
import com.nocap.app.data.research.researchHighlightRemoteId
import org.junit.Assert.*
import org.junit.Test

class ResearchReconciliationTest {
    @Test fun localPendingIsNotOverwrittenEvenByNewerServerRecord() {
        assertFalse(shouldApplyResearchChange(true, 3, 4))
        assertTrue(shouldApplyResearchChange(false, 3, 4))
        assertFalse(shouldApplyResearchChange(false, 4, 4))
        assertFalse(shouldApplyResearchChange(false, 4, 3))
    }
    @Test fun retryOfAttemptedOperationIsNotChangedByParentDeletion() {
        assertTrue(shouldBlockOrphanMembership(false, true))
        assertFalse(shouldBlockOrphanMembership(true, true))
        assertFalse(shouldBlockOrphanMembership(false, false))
    }
    @Test fun missingOrRemotelyDeletedNoteDefersOnlyUnsentMemberships() {
        assertTrue(shouldDeferMissingAnnotation(false, false, false))
        assertTrue(shouldDeferMissingAnnotation(false, true, true))
        assertFalse(shouldDeferMissingAnnotation(false, true, false))
        assertFalse(shouldDeferMissingAnnotation(true, false, true))
    }
    @Test fun highlightIdentityMatchesWebAndLegacyAndroid() {
        assertEquals("a841f9a0-ebb7-3f58-b4d3-af4c79f56cda",researchHighlightRemoteId("note-1"))
    }
}
